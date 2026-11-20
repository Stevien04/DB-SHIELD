package com.dbshield.infrastructure.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.*;
import java.util.*;
import java.util.function.Supplier;

/**
 * Reporte genérico del panel (página "Reportes"). Reutiliza los mismos datos que la API de Power BI
 * (ReportService), ya filtrados por propietario, y los devuelve agregados para dibujarlos en el navegador.
 */
@Service @RequiredArgsConstructor
public class ReportPanelService {
    public static final ZoneId ZONA = ZoneId.of("America/Lima");
    static final int DIAS_TENDENCIA = 14, DIAS_RANKING = 30, ULTIMOS = 10;
    private final ReportService reports;
    private Supplier<LocalDate> today = () -> LocalDate.now(ZONA);

    void setToday(Supplier<LocalDate> today) { this.today = today; }   // pruebas

    public Map<String, Object> panel(String owner) {
        LocalDate hoy = today.get();
        List<Map<String, Object>> bloqueos = reports.bloqueos(owner);
        List<Map<String, Object>> conexiones = reports.conexiones(owner);
        long enCuarentena = reports.cuarentena(owner).stream().filter(r -> Boolean.TRUE.equals(r.get("en_cuarentena"))).count();

        Map<LocalDate, Long> porDia = new TreeMap<>();
        for (int i = DIAS_TENDENCIA - 1; i >= 0; i--) porDia.put(hoy.minusDays(i), 0L);
        Map<String, Long> porCategoria = new LinkedHashMap<>(), porBase = new LinkedHashMap<>();
        long[] porHora = new long[24];
        long hoyTotal = 0, semana = 0, semanaAnterior = 0;

        for (Map<String, Object> b : bloqueos) {
            ZonedDateTime at;
            try { at = OffsetDateTime.parse((String) b.get("fecha_hora")).atZoneSameInstant(ZONA); } catch (Exception e) { continue; }
            LocalDate dia = at.toLocalDate();
            long hace = Duration.between(dia.atStartOfDay(), hoy.atStartOfDay()).toDays();
            if (hace < 0) continue;
            if (hace == 0) hoyTotal++;
            if (hace < 7) semana++; else if (hace < 14) semanaAnterior++;
            porDia.computeIfPresent(dia, (k, v) -> v + 1);
            if (hace < DIAS_RANKING) {
                porCategoria.merge(String.valueOf(b.get("categoria")), 1L, Long::sum);
                porBase.merge(String.valueOf(b.get("conexion")), 1L, Long::sum);
                porHora[at.getHour()]++;
            }
        }

        long protegidas = conexiones.stream().filter(c -> Boolean.TRUE.equals(c.get("protegida_por_proxy"))).count();
        List<Map<String, Object>> ultimos = bloqueos.stream().limit(ULTIMOS).map(b -> {
            Map<String, Object> r = new LinkedHashMap<>();
            for (String k : List.of("fecha_hora", "conexion", "regla", "categoria", "origen")) r.put(k, b.get(k));
            return r;
        }).toList();

        Map<String, Object> kpis = new LinkedHashMap<>();
        kpis.put("ataques_hoy", hoyTotal);
        kpis.put("ataques_7_dias", semana);
        kpis.put("ataques_7_dias_anterior", semanaAnterior);
        kpis.put("bases_total", conexiones.size());
        kpis.put("bases_protegidas", protegidas);
        kpis.put("en_cuarentena", enCuarentena);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("generado", ZonedDateTime.now(ZONA).toOffsetDateTime().toString());
        out.put("kpis", kpis);
        out.put("por_dia", porDia.entrySet().stream().map(e -> Map.<String, Object>of("fecha", e.getKey().toString(), "total", e.getValue())).toList());
        out.put("por_categoria", ranking(porCategoria));
        out.put("por_base", ranking(porBase));
        out.put("por_hora", Arrays.stream(porHora).boxed().toList());
        out.put("ultimos", ultimos);
        return out;
    }

    private static List<Map<String, Object>> ranking(Map<String, Long> counts) {
        return counts.entrySet().stream().sorted(Map.Entry.<String, Long>comparingByValue().reversed())
            .map(e -> Map.<String, Object>of("nombre", e.getKey(), "total", e.getValue())).toList();
    }
}
