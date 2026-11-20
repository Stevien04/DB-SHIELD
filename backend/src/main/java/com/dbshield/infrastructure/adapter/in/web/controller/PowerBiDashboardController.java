package com.dbshield.infrastructure.adapter.in.web.controller;

import com.dbshield.infrastructure.service.PowerBiDashboardService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.List;
import java.util.Map;

/** Informes de Power BI del usuario, embebidos en el panel. Requiere sesión JWT; cada usuario ve solo los suyos. */
@RestController @RequestMapping("/api/v1/powerbi/dashboards") @RequiredArgsConstructor
public class PowerBiDashboardController {
    private final PowerBiDashboardService dashboards;
    public record DashboardRequest(@NotBlank @Size(max = 100) String name, @NotBlank @Size(max = 4000) String url) {}

    @GetMapping public List<Map<String, Object>> list(Principal user) { return dashboards.list(user.getName()); }
    @PostMapping public Map<String, Object> create(Principal user, @Valid @RequestBody DashboardRequest req) { return dashboards.create(user.getName(), req.name(), req.url()); }
    @DeleteMapping("/{id}") public Map<String, Object> delete(Principal user, @PathVariable long id) { dashboards.delete(user.getName(), id); return Map.of("message", "Informe eliminado."); }
}
