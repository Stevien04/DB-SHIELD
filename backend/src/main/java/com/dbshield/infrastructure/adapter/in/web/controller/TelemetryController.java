package com.dbshield.infrastructure.adapter.in.web.controller;
import com.dbshield.infrastructure.observability.InMemoryLogAppender;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import java.lang.management.ManagementFactory;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;

@RestController @RequestMapping("/api/v1/admin/telemetry") @RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN_DBA')")
public class TelemetryController {
    private final MeterRegistry metrics;
    @GetMapping public Map<String,Object> snapshot() {
        Map<String,Object> result=new LinkedHashMap<>();
        var cpu=metrics.find("process.cpu.usage").gauge();
        double usage=cpu==null?Double.NaN:cpu.value();
        result.put("cpuPercent",Double.isFinite(usage) && usage>=0?usage*100:null);
        var systemCpu=metrics.find("system.cpu.usage").gauge();
        double sys=systemCpu==null?Double.NaN:systemCpu.value();
        result.put("systemCpuPercent",Double.isFinite(sys) && sys>=0?sys*100:null);
        result.put("availableProcessors",Runtime.getRuntime().availableProcessors());
        var memory=ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
        result.put("heapUsedBytes",memory.getUsed());
        result.put("heapMaxBytes",memory.getMax()>0?memory.getMax():null);
        result.put("nonHeapUsedBytes",ManagementFactory.getMemoryMXBean().getNonHeapMemoryUsage().getUsed());
        result.put("uptimeSeconds",ManagementFactory.getRuntimeMXBean().getUptime()/1000.0);
        result.put("liveThreads",ManagementFactory.getThreadMXBean().getThreadCount());
        long gcCount=0, gcMillis=0;
        for (var gc:ManagementFactory.getGarbageCollectorMXBeans()) {
            if (gc.getCollectionCount()>0) gcCount+=gc.getCollectionCount();
            if (gc.getCollectionTime()>0) gcMillis+=gc.getCollectionTime();
        }
        result.put("gcCollections",gcCount);
        result.put("gcTimeMs",gcMillis);
        long count=0, errors=0, clientErrors=0; double total=0, max=0;
        for(var timer:metrics.find("http.server.requests").timers()) {
            count+=timer.count(); total+=timer.totalTime(TimeUnit.MILLISECONDS);
            max=Math.max(max,timer.max(TimeUnit.MILLISECONDS));
            String outcome=timer.getId().getTag("outcome");
            if ("SERVER_ERROR".equals(outcome)) errors+=timer.count();
            if ("CLIENT_ERROR".equals(outcome)) clientErrors+=timer.count();
        }
        result.put("httpRequests",count);
        result.put("meanHttpLatencyMs",count==0?null:total/count);
        result.put("maxHttpLatencyMs",count==0?null:max);
        result.put("httpServerErrors",errors);
        result.put("httpClientErrors",clientErrors);
        result.put("logsByLevel",InMemoryLogAppender.countsByLevel());
        result.put("javaVersion",System.getProperty("java.version"));
        result.put("sampledAt",Instant.now().toString());
        result.put("googleConfigured",!System.getenv().getOrDefault("GOOGLE_CLIENT_ID","").isBlank());
        return result;
    }
}
