package com.dbshield.application.port.out;

import com.dbshield.domain.model.SecurityAlert;

/**
 * Puerto de salida para avisar de eventos de seguridad a una herramienta externa.
 * Las implementaciones no deben bloquear ni lanzar excepciones hacia el flujo principal:
 * un fallo de notificación nunca debe impedir un login ni la auditoría.
 */
public interface SecurityAlertPort {
    void notify(SecurityAlert alert);
}
