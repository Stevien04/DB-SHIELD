package com.dbshield.infrastructure.adapter.out.audit;
import com.dbshield.infrastructure.adapter.out.persistence.entity.AuditLogEntity;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
public final class AuditHashes {
    public static final String GENESIS = "0".repeat(64);
    private AuditHashes() {}
    public static String hash(AuditLogEntity e, ObjectMapper json) {
        try {
            String value = e.getHashVersion() == 1
                ? e.getPreviousHash()+e.getUsername()+e.getAction()+e.getDetails()+e.getTimestamp().toString()
                : json.writeValueAsString(Arrays.asList(e.getPreviousHash(),e.getUsername(),e.getAction(),
                    e.getDetails(),e.getTimestamp().toString()));
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception error) { throw new AuditUnavailableException(error); }
    }
}
