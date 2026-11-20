# Integración DB-Shield → Jira Cloud

Gestión de incidentes: cada ataque bloqueado por el proxy y cada registro en cuarentena se convierte en un ticket
del proyecto de Jira del usuario. Al restaurar o depurar el registro desde DB-Shield, el ticket se comenta y se cierra solo.

```
Proxy SQL bloquea ataque ─┐                         ┌─▶ Ticket "[DB-Shield] Inyección SQL bloqueado en tienda" (prioridad Alta)
                          ├─▶ JiraIntegrationService ┤      repeticiones → comentarios en el mismo ticket
Cuarentena lista registro ┘   (cada 60 s / async)    └─▶ Ticket "[DB-Shield] Registro en cuarentena en tienda (users #42)"
DBA restaura / depura ───────────────────────────────────▶ comentario + transición a "Hecho"
```

## Uso
1. Crear un sitio gratis de Jira Cloud (`tugrupo.atlassian.net`, plan Free hasta 10 usuarios) y un proyecto, p. ej. clave `SEC`.
2. Crear un token de API en id.atlassian.com → Seguridad → Tokens de API.
3. DB-Shield → menú **Jira** → sitio, correo, token y clave del proyecto → **Verificar y guardar**
   (comprueba `/myself` y el proyecto, y elige el tipo de incidencia Tarea/Task).
4. **Enviar ticket de prueba** para confirmar.

## Comportamiento
| Evento | Acción en Jira |
|---|---|
| Ataque nuevo (base + regla + origen) | Crea ticket con prioridad: Escalada/sistema → Highest, Inyección SQL / Escritura peligrosa → High, resto → Medium |
| Mismo ataque mientras el ticket está abierto (24 h) | Comentario "+N bloqueo(s) más…", suma repeticiones |
| Ticket cerrado a mano en Jira | El siguiente ataque abre un ticket nuevo |
| Registro nuevo en cuarentena | Ticket (al listar la cuarentena; no se escanean bases en segundo plano) |
| Restaurar / Depurar en DB-Shield | Comentario con el DBA y la acción + transición a la categoría "Hecho" |
| Base inaccesible (2 chequeos seguidos fallidos, cada 5 min) | Ticket prioridad Highest; se cierra solo al recuperar la conexión |
| Proxy SQL sin latido (> 2 min) | Ticket Highest para usuarios con bases protegidas; se cierra solo al volver |
| Certificado CA importado vencido / vence en ≤ 15 días | Ticket Highest / High; se cierra al importar uno vigente |
| Clave API (dbs_/dbr_) vencida / vence en ≤ 7 días | Ticket High / Medium; se cierra al revocarla o pasado el periodo de aviso |

- Solo se procesan ataques posteriores a la conexión (no se inunda Jira con el historial).
- Máximo 25 tickets nuevos por usuario y ciclo. Sondeo cada 60 s en un hilo propio (no bloquea las rutas del proxy).
- Si el proyecto no tiene el campo prioridad (proyectos team-managed), se crea sin prioridad.

## Asignación y notificaciones
Jira no notifica a una persona por las acciones de su propio token. En la configuración se puede indicar
**"Asignar tickets a (correo)"**: DB-Shield busca ese usuario entre los asignables del proyecto
(`/rest/api/3/user/assignable/search`) y guarda su `accountId`; Jira le avisa por correo y en la app móvil.
Si el proyecto no admite prioridad o asignado al crear, se reintenta sin esos campos.

## Seguridad
- Token cifrado con AES-GCM (`SecretCipherPort` → `ConnectionCredentials`), nunca se devuelve al navegador.
- Solo sitios `https://*.atlassian.net` (validado en el servicio y con CHECK en la base); sin seguir redirecciones (evita SSRF).
- Los tickets no incluyen consultas SQL, contraseñas ni datos de los registros: solo base, regla, categoría, origen y fechas.
- Tráfico solo saliente; no se abre ningún puerto. Altas, cambios y bajas de la configuración quedan en la bitácora.

## Arquitectura (hexagonal)
| Capa | Archivo |
|---|---|
| Puerto de salida | `application/port/out/IssueTrackerPort.java`, `SecretCipherPort.java` |
| Servicio | `application/service/JiraIntegrationService.java` |
| Adaptador REST | `infrastructure/adapter/out/jira/JiraRestAdapter.java` (API v3: `/myself`, `/project/{key}`, `POST /issue`, `/comment`, `/transitions`) |
| API web | `infrastructure/adapter/in/web/controller/JiraController.java` (`GET/PUT/DELETE /api/v1/jira/config`, `POST /api/v1/jira/test`) |
| Enganche cuarentena | `ThreatController` (listar → tickets, restaurar/depurar → cierre) |
| Fallas operativas | `application/port/out/OperationalHealthPort.java` + `infrastructure/adapter/out/health/OperationalHealthAdapter.java` |
| Migración | `V10__integracion_jira.sql` (`sistema.jira_config`, `sistema.jira_tickets`), `V11__jira_asignacion_y_fallas.sql` |
| Frontend | `frontend/src/pages/Jira.tsx` |
| Pruebas | `JiraIntegrationServiceTest` (validación de sitio/proyecto, agrupación, prioridad, crear/comentar/reabrir, abrir y cerrar tickets de falla) |
