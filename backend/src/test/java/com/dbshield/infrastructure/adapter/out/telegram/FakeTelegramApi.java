package com.dbshield.infrastructure.adapter.out.telegram;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;

/** Servidor HTTP local que imita la Bot API de Telegram para probar sin Internet. */
public class FakeTelegramApi implements AutoCloseable {
    public record Call(String path, JsonNode body) {}

    private final ObjectMapper json = new ObjectMapper();
    private final HttpServer server;
    private final List<Call> calls = new CopyOnWriteArrayList<>();
    private final Deque<Reply> scripted = new ArrayDeque<>();

    private record Reply(int status, String body) {}

    public FakeTelegramApi() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] raw = exchange.getRequestBody().readAllBytes();
            JsonNode body = raw.length == 0 ? json.createObjectNode() : json.readTree(raw);
            calls.add(new Call(exchange.getRequestURI().getPath(), body));
            Reply reply;
            synchronized (scripted) { reply = scripted.poll(); }
            if (reply == null) {
                reply = exchange.getRequestURI().getPath().endsWith("/getUpdates")
                        ? new Reply(200, "{\"ok\":true,\"result\":[]}")
                        : new Reply(200, "{\"ok\":true,\"result\":{\"message_id\":1}}");
            }
            byte[] out = reply.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(reply.status(), out.length);
            exchange.getResponseBody().write(out);
            exchange.close();
        });
        server.start();
    }

    public String baseUrl() { return "http://127.0.0.1:" + server.getAddress().getPort(); }

    /** Programa la siguiente respuesta (por ejemplo un 429 o 401). */
    public void enqueue(int status, String body) { synchronized (scripted) { scripted.add(new Reply(status, body)); } }

    public List<Call> calls() { return List.copyOf(calls); }

    public List<Call> messages() {
        return calls.stream().filter(c -> c.path().endsWith("/sendMessage")).toList();
    }

    public void reset() { calls.clear(); synchronized (scripted) { scripted.clear(); } }

    /** Espera hasta que llegue un mensaje que cumpla la condición. */
    public Call awaitMessage(Predicate<String> textMatches, Duration timeout) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            for (Call call : messages()) if (textMatches.test(call.body().path("text").asText())) return call;
            Thread.sleep(25);
        }
        throw new AssertionError("No llegó el mensaje esperado. Recibidos: " + messages());
    }

    @Override
    public void close() { server.stop(0); }
}
