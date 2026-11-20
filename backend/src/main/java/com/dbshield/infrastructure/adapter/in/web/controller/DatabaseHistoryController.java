package com.dbshield.infrastructure.adapter.in.web.controller;
import com.dbshield.infrastructure.service.DatabaseAccessService;
import com.dbshield.infrastructure.adapter.out.persistence.ProxyHistoryRepository;
import com.dbshield.infrastructure.adapter.out.persistence.entity.ProxyHistoryEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.*;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import java.security.Principal;
import java.util.Map;
@RestController @RequestMapping("/api/v1/databases") @RequiredArgsConstructor
public class DatabaseHistoryController {
    private final DatabaseAccessService access;
    private final ProxyHistoryRepository events;
    @GetMapping("/{id}/history") public Map<String,Object> history(Principal user,@PathVariable long id,
        @RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="50") int size,
        @RequestParam(required=false) String decision) {
        var db=access.require(user.getName(),id,false);
        if(page<0 || page>100000 || size<1 || size>200 || decision!=null && !decision.equals("allowed") && !decision.equals("blocked"))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Filtro inválido");
        // access.require ya verificó que quien consulta es el dueño de la conexión (o un DBA).
        // Base externa: eventos por su puerto de proxy (connectionId). Base interna: sus eventos no
        // llevan connectionId, así que se identifican por el nombre de base y usuario de la conexión;
        // como la propiedad ya está comprobada, el dueño ve los bloqueos de su propia base sin ser DBA.
        Specification<ProxyHistoryEvent> spec=(root,q,cb) -> db.getProxyPort()!=null
            ? cb.equal(root.get("connectionId"),id)
            : cb.and(cb.isNull(root.get("connectionId")),cb.equal(root.get("databaseName"),db.getName()),
                cb.equal(root.get("databaseUser"),db.getUsername()));
        if(decision!=null) spec=spec.and((root,q,cb)->cb.equal(root.get("decision"),decision));
        var result=events.findAll(spec,PageRequest.of(page,size,Sort.by(Sort.Direction.DESC,"timestamp").and(Sort.by("id"))));
        return Map.of("content",result.getContent(),"totalElements",result.getTotalElements(),"totalPages",result.getTotalPages(),
            "number",page,"size",size,"scope","Decisiones inspeccionadas por el proxy; no implica ejecución SQL exitosa");
    }
}
