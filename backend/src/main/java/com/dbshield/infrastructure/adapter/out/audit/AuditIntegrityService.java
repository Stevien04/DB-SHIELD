package com.dbshield.infrastructure.adapter.out.audit;
import com.dbshield.infrastructure.adapter.out.persistence.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.Map;
@Service @RequiredArgsConstructor
public class AuditIntegrityService {
    private final AuditLogRepository audits;
    private final AuditChainHeadRepository heads;
    private final ObjectMapper json;
    @Transactional
    public Map<String,Object> verify() {
        var head=heads.lockHead().orElseThrow();
        String previous=AuditHashes.GENESIS; long checked=0,legacy=0,lastId=0;
        int page=0;
        while(true) {
            var rows=audits.findAll(PageRequest.of(page++,500,Sort.by("id")));
            for(var entry:rows) {
                if(!previous.equals(entry.getPreviousHash()))
                    return result(false,checked,legacy,entry.getId(),"Enlace roto");
                if(entry.getHashVersion()==1) legacy++;
                else if(entry.getHashVersion()!=2 || !AuditHashes.hash(entry,json).equals(entry.getHash()))
                    return result(false,checked,legacy,entry.getId(),"Contenido alterado");
                previous=entry.getHash(); lastId=entry.getId(); checked++;
            }
            if(!rows.hasNext()) break;
        }
        boolean valid=lastId==head.getLastId() && previous.equals(head.getLastHash());
        return result(valid,checked,legacy,lastId,valid?"Cadena enlazada; contenido verificado para registros versión 2":"Cola truncada o alterada");
    }
    private Map<String,Object> result(boolean valid,long count,long legacy,long id,String message) {
        return Map.of("valid",valid,"checkedRecords",count,"legacyRecords",legacy,"recordId",id,
            "fullyVerified",valid && legacy==0,"message",message);
    }
}
