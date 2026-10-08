# 🎤 Guía Maestra de Presentación y Sustentación del Proyecto DB-Shield

**Curso:** Base de Datos II  
**Institución:** Universidad Privada de Tacna - Facultad de Ingeniería (EPIS)  
**Docente Evaluador:** Mtro. Patrick Cuadros Quiroga  
**Proyecto:** DB-Shield (Antivirus y Firewall Perimetral para Gestores de Bases de Datos Relacionales)  
**Expositores:**  
- Marca Aguilar, Stevie Gerald (2023076802)  
- Rivas Gutierrez, Soanny Geraldine (2023078694)  

---

## 📽️ Estructura de Diapositivas (Plan de Exposición de 15 Minutos)

### Diapositiva 1: Portada y Presentación
- **Título:** DB-Shield: Seguridad Activa, Auditoría Inmutable y Cuarentena en Tiempo Real para RDBMS.
- **Subtítulo:** Proyecto Final de Base de Datos II.
- **Datos institucionales:** Universidad Privada de Tacna, EPIS, Tacna - Perú, 2026.

### Diapositiva 2: La Problemática (¿Por qué fallan las soluciones tradicionales?)
- **El Punto Ciego de la Ciberseguridad:** Los WAFs y Firewalls perimetrales operan en la capa de red o HTTP; no tienen visibilidad interna de lo que sucede dentro del motor de base de datos.
- **Inyecciones SQL de 2do Orden:** Cargas maliciosas almacenadas en texto plano o campos opacos que detonan tras ser consultadas.
- **Malware Camuflado en BLOBs:** Archivos ejecutables o ransomware encapsulados en campos binarios (`BYTEA`, `BLOB`) evadiendo antivirus tradicionales.
- **Alteración de Bitácoras:** DBAs o atacantes con privilegios que pueden ejecutar `DELETE FROM audit_logs` borrando su huella forense.
- **Latencia Crítica:** Cuarentenas manuales que implican caídas de servicio prolongadas (Downtime no planificado).

### Diapositiva 3: Objetivos Medibles (Criterios SMART)
- **SLA de Cuarentena:** Mitigación y aislamiento lógico de registros infectados en **< 2.0 segundos** (Promedio real: ~850 ms).
- **Inspección en Memoria:** Análisis de cabeceras mágicas (magic-bytes) y firmas SHA-256 en streams RAM con **0 lecturas/escrituras en disco físico**.
- **Inmutabilidad Criptográfica:** Bitácora forense basada en encadenamiento recursivo SHA-256 (*chained hashing*) con **100% de detección ante manipulaciones**.
- **Resiliencia Operativa:** Estrategia de backup con **RPO < 15 min**, **RTO < 5 min** y validación en seco (*dry-run restore*).

### Diapositiva 4: Arquitectura del Sistema (Arquitectura Hexagonal Pura)
- **Desacoplamiento Estricto:** La capa de Dominio (`domain`) no tiene dependencias de Spring Boot, JPA ni drivers JDBC (garantizado con pruebas `ArchUnit`).
- **Puertos y Adaptadores:**
  - *Inbound Ports:* Controladores REST, autenticación JWT/OAuth2, SQL Proxy.
  - *Outbound Ports:* Adaptador JDBC Dinámico, Escáner Apache Tika en memoria, Repositorio de Auditoría Criptográfica.

### Diapositiva 5: El Motor de Cuarentena Lógica y SLA < 2s
- **Estrategia sin Caída de Servicio:** En lugar de eliminar o mover físicamente filas entre servidores, DB-Shield activa banderas lógicas de aislamiento (`is_quarantined = TRUE`) en las tablas monitoreadas.
- **Beneficio:** Cero impacto en llaves foráneas o integridad referencial; aislamiento inmediato para los usuarios regulares mientras el DBA analiza la amenaza en la Bóveda de Cuarentena.

### Diapositiva 6: Proxy SQL Transparente y Análisis AST
- **Intercepción Asíncrona:** Un proxy intermedio en Python Asyncio recibe el tráfico de clientes SQL estándar (DBeaver, microservicios, pgAdmin) en el puerto `6543`.
- **Parsing con Árbol de Sintaxis Abstracta (AST):** Evalúa sentencias antes de enviarlas al motor de base de datos, bloqueando comandos destructivos (`DROP TABLE`, `TRUNCATE`, boolean SQLi) en menos de 15 ms de overhead.

### Diapositiva 7: Bitácora Inmutable (Chained Hashing)
- **Garantía Forense:** Cada evento genera un hash calculado como:  
  `current_hash = SHA-256(previous_hash + timestamp + user + action + details)`.
- Si alguien altera un registro histórico de forma clandestina, la cadena se rompe y el sistema alerta de inmediato al auditor.

### Diapositiva 8: Automatización DevOps y DevSecOps (GitHub Actions)
- **Terraform:** Aprovisionamiento de VPC, subredes, RDS PostgreSQL y VPS con **Reporte de Tests Superados** (`tfsec`/`tflint`) y **Reporte de Costos** con Infracost ($87.94 USD/mes).
- **Liquibase:** Control de versiones de esquema declarativo con **Reporte de Ejecución** de changesets.
- **Backups Automatizados:** Volcados lógicos con compresión gzip, hash SHA-256 y verificación de restauración en frío.
- **CI/CD Release & Deploy:** Creación automática de GitHub Release y despliegue continuo.

### Diapositiva 9: Demostración en Vivo (Flujo Práctico)
*(Explicar los pasos de la prueba en directo, ver sección de Demo abajo).*

### Diapositiva 10: Métricas de Resultados y Dashboard
- Estadísticas del Dashboard en React: Conexiones monitoreadas, eventos interceptados, porcentaje de efectividad, tiempos de respuesta y registros auditados.

### Diapositiva 11: Conclusiones y Cumplimiento Normativo
- Cumplimiento de estándares internacionales: PCI-DSS v4.0 (Req. 10), ISO/IEC 27001 y Ley N° 29733 de Protección de Datos Personales en el Perú.
- Solución reproducible, escalable y con costo eficiente en la nube.

---

## 🎬 Guion de Demostración en Vivo (Live Demo Script)

| Minuto | Acción del Expositor | Pantalla / Módulo | Lo que debe resaltar verbalmente |
|---|---|---|---|
| **00:00 - 02:00** | Iniciar sesión como Administrador DBA (`admin` / `admin123`) o con Google OAuth. | Pantalla de Login (`/login`) y Dashboard (`/dashboard`). | *"Accedemos a la consola central asegurada con tokens JWT stateless y control de acceso basado en roles (RBAC)."* |
| **02:00 - 04:00** | Mostrar el Dashboard de Salud y Utilización del Producto. | Panel Dashboard (`/dashboard`). | *"Aquí observamos el estado de salud en tiempo real de las bases de datos clientes, el throughput del proxy y la tasa de mitigación."* |
| **04:00 - 07:00** | Simular la inserción o escaneo de un registro con malware o payload en BLOB. | Consola de Escaneo (`/scanner`) y Bóveda (`/quarantine`). | *"El escáner en memoria con Apache Tika detecta el payload. Nótese el tiempo de cuarentena: 780 ms, cumpliendo holgadamente el SLA menor a 2 segundos."* |
| **07:00 - 10:00** | Conectar un cliente SQL al Proxy transparente y lanzar una consulta riesgosa. | Proxy Panel (`/proxy`) y Terminal SQL. | *"El proxy transparente analiza el AST y bloquea la sentencia antes de que toque las tablas de producción, registrando el evento en el DAM."* |
| **10:00 - 12:00** | Consultar la Bitácora Inmutable y validar la cadena criptográfica. | Módulo Auditoría (`/audit-log`). | *"Cada registro está encadenado al anterior mediante SHA-256. Demostramos la integridad matemática de no repudio."* |
| **12:00 - 15:00** | Mostrar los workflows de GitHub Actions (Terraform, Liquibase, Backup). | Pestaña Actions de GitHub. | *"Toda la infraestructura y persistencia está respaldada por CI/CD determinista con reportes de costos, ejecución de esquemas y tests de restauración."* |
