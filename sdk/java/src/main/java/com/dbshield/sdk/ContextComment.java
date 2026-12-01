package com.dbshield.sdk;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Escribe el comentario que leen el agente y la extensión:
 * <pre>/* dbshield: usuario='maria@empresa.com', ip='190.45.1.2', ruta='/buscar' *&#47; </pre>
 *
 * <p>Los valores vienen de la petición web, así que se limpian para que no puedan cerrar
 * el comentario ni alterar la consulta: se quitan los caracteres de control, se cambian
 * {@code * ? ; \ { }} por {@code _} (sin {@code *} no se puede abrir ni cerrar un
 * comentario, tampoco el {@code /*!} ejecutable de MySQL) y la comilla se duplica. La IP
 * solo se envía si tiene forma de IPv4 o IPv6.
 */
public final class ContextComment {
    static final int MAX_VALUE = 200;
    private static final Pattern IP = Pattern.compile("[0-9A-Fa-f:.]{2,45}");

    private ContextComment() {}

    /** Prefijo para la consulta, o cadena vacía si no hay contexto. */
    public static String render(AppContext context) {
        if (context == null) {
            return "";
        }
        List<String> pairs = new ArrayList<>(3);
        String user = clean(context.user());
        if (user != null) pairs.add("usuario='" + user + "'");
        String ip = context.ip() == null ? null : context.ip().trim();
        if (ip != null && IP.matcher(ip).matches() && (ip.contains(".") || ip.contains(":"))) {
            pairs.add("ip='" + ip + "'");
        }
        String route = clean(context.route());
        if (route != null) pairs.add("ruta='" + route + "'");
        return pairs.isEmpty() ? "" : "/* dbshield: " + String.join(", ", pairs) + " */ ";
    }

    static String clean(String value) {
        if (value == null) {
            return null;
        }
        StringBuilder out = new StringBuilder(Math.min(value.length(), MAX_VALUE));
        value.codePoints().limit(MAX_VALUE).forEach(cp -> {
            if (Character.isISOControl(cp) || cp == 0x2028 || cp == 0x2029) {
                return;
            }
            switch (cp) {
                case '*', '?', ';', '\\', '{', '}' -> out.append('_');
                case '\'' -> out.append("''");
                default -> out.appendCodePoint(cp);
            }
        });
        String cleaned = out.toString().trim();
        return cleaned.isEmpty() ? null : cleaned;
    }
}
