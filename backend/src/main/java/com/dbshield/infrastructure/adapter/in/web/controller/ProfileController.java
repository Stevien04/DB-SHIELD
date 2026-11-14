package com.dbshield.infrastructure.adapter.in.web.controller;

import com.dbshield.infrastructure.adapter.out.persistence.UserRepository;
import com.dbshield.infrastructure.adapter.out.persistence.entity.UserEntity;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Perfil propio del usuario autenticado.
 *
 * Esta ruta NO empieza con /api/v1/auth/, por lo que el JwtRequestFilter la procesa
 * y SecurityConfig la exige autenticada (.anyRequest().authenticated()).
 * Cada usuario solo puede ver y editar SU propio perfil: nunca el correo (username)
 * ni el rol, que se quedan como están.
 */
@RestController
@CrossOrigin("*")
@RequestMapping("/api/v1/profile")
@RequiredArgsConstructor
public class ProfileController {

    private final UserRepository userRepository;

    private String currentUsername() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated()) return null;
        String name = auth.getName();
        if (name == null || name.isBlank() || "anonymousUser".equals(name)) return null;
        return name;
    }

    @GetMapping
    public ResponseEntity<?> myProfile() {
        String username = currentUsername();
        if (username == null) return ResponseEntity.status(401).build();
        UserEntity user = userRepository.findByUsername(username).orElse(null);
        if (user == null) return ResponseEntity.status(404).body(Map.of("message", "Usuario no encontrado."));
        return ResponseEntity.ok(profileBody(user));
    }

    @PutMapping
    public ResponseEntity<?> updateMyProfile(@RequestBody Map<String, String> body) {
        String username = currentUsername();
        if (username == null) return ResponseEntity.status(401).build();
        UserEntity user = userRepository.findByUsername(username).orElse(null);
        if (user == null) return ResponseEntity.status(404).body(Map.of("message", "Usuario no encontrado."));

        String phone = trimOrNull(body.get("phone"));
        if (phone != null && !phone.matches("\\d{9}")) {
            return ResponseEntity.badRequest().body(Map.of("message", "El teléfono debe tener exactamente 9 dígitos numéricos."));
        }

        // Solo estos campos son editables. El correo (username) y el rol se mantienen intactos.
        user.setFullName(trimOrNull(body.get("fullName")));
        user.setCountry(trimOrNull(body.get("country")));
        user.setCity(trimOrNull(body.get("city")));
        user.setPhone(phone);
        userRepository.save(user);

        return ResponseEntity.ok(profileBody(user));
    }

    private Map<String, Object> profileBody(UserEntity user) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("username", nn(user.getUsername()));
        out.put("fullName", nn(user.getFullName()));
        out.put("country", nn(user.getCountry()));
        out.put("city", nn(user.getCity()));
        out.put("phone", nn(user.getPhone()));
        return out;
    }

    private static String trimOrNull(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String nn(String value) {
        return value == null ? "" : value;
    }
}
