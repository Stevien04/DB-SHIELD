# Integración con Telegram

DB-Shield avisa al administrador por **Telegram** cuando ocurre un evento de seguridad y responde
comandos desde el chat. Es una integración **bidireccional** con la Bot API oficial de Telegram
(`https://api.telegram.org`).

> **En una frase:** cuando DB-Shield bloquea un ataque a la base de datos, al administrador le llega una
> alerta al celular; y si escribe `/estado` al bot, recibe un resumen de seguridad de las últimas 24 horas.

## Qué eventos generan alerta

| Evento | Gravedad | Origen en el código |
|---|---|---|
| El proxy SQL bloquea una consulta (DROP, `OR 1=1`, UPDATE sin WHERE, UNION, etc.) | 🚨 Crítica | `ProxyHistoryImporter` → `SecurityAlertFactory.proxyBlocked` |
| Inyección SQL en el formulario de login | 🚨 Crítica | `AuthController` → `SecurityAlertFactory.loginInjection` |
| Cuenta bloqueada por demasiados intentos (fuerza bruta, Redis) | ⚠️ Advertencia | `AuthController` → `SecurityAlertFactory.loginLocked` |
| Botón “Enviar mensaje de prueba” del panel | ℹ️ Informativa | `TelegramIntegrationController` |

Ejemplo de alerta recibida:

```
🚨 DB-Shield · Consulta bloqueada por el proxy
Gravedad: CRÍTICA

Conexión: Ventas producción
Base de datos: ventas
Usuario de BD: app_web
Origen: 10.0.0.8
Regla: TAUTOLOGIA_OR
Motivo: Condición siempre verdadera (OR 1=1): inyección SQL
Acción: La consulta NO llegó a la base de datos

🕒 12/11/2026 10:42:05 (America/Lima)
```

Por privacidad **nunca** se envían contraseñas, tokens ni el texto de la consulta SQL (el proxy no lo guarda).

## Comandos del bot

| Comando | Respuesta |
|---|---|
| `/estado` | Consultas bloqueadas y permitidas, logins fallidos (24 h) y alertas enviadas |
| `/ayuda` o `/start` | Lista de comandos |

Solo responde al chat configurado en `TELEGRAM_CHAT_ID`. Los mensajes de otras personas se ignoran.

## Configuración (5 minutos)

1. **Crear el bot.** En Telegram, abre **@BotFather**, envía `/newbot`, elige un nombre y un usuario
   terminado en `bot`. BotFather te entrega un **token** como `123456789:AAH...`.
2. **Escribirle al bot.** Busca tu bot por su usuario y pulsa **Iniciar** (`/start`).
   Sin este paso Telegram no permite que el bot te escriba.
3. **Obtener tu chat_id.** Con el backend **detenido**, abre en el navegador
   `https://api.telegram.org/bot<TU_TOKEN>/getUpdates` y copia el número de `"chat":{"id": ...}`.
   (Si el backend está corriendo con comandos activos, él consume esos mensajes y la lista sale vacía.)
   Para un grupo: agrega el bot al grupo, escribe algo y el id será negativo (por ejemplo `-100...`).
4. **Configurar `.env`** (copiado desde `.env.example`):

   ```env
   TELEGRAM_BOT_TOKEN=123456789:AAH...
   TELEGRAM_CHAT_ID=987654321
   ```

5. **Reiniciar el backend:**

   ```bash
   docker compose up -d --build backend
   ```

6. **Probar.** Entra como `ADMIN_DBA` → menú **Telegram** → **Enviar mensaje de prueba**.
   Si algo falla, el panel muestra el motivo exacto (por ejemplo “revisa TELEGRAM_CHAT_ID y escribe /start al bot”).

### Variables opcionales

| Variable | Por defecto | Uso |
|---|---|---|
| `DBSHIELD_TELEGRAM_COOLDOWN_SECONDS` | `60` | Alertas iguales dentro de este periodo se agrupan (anti-spam) |
| `DBSHIELD_TELEGRAM_COMMANDS_ENABLED` | `true` | Activa `/estado` y `/ayuda` |
| `DBSHIELD_TELEGRAM_ZONE` | `America/Lima` | Zona horaria de las fechas del mensaje |
| `DBSHIELD_TELEGRAM_ENABLED` | `true` | Interruptor general |

Si falta el token o el chat, la integración queda **inactiva** y DB-Shield sigue funcionando igual.

## Cómo está construida

```
Proxy SQL / Login ──► SecurityAlertPort (puerto, capa application)
                              │
                              ▼
                TelegramAlertAdapter (adaptador, capa infrastructure)
                  · cola asíncrona (el login nunca espera a Telegram)
                  · anti-spam por clave de evento
                  · reintentos ante 429/5xx, sin reintentar token inválido
                  · métrica dbshield_telegram_alerts_total{result}
                              │  HTTPS (Bot API: sendMessage)
                              ▼
                         Telegram 📱
                              ▲  long polling (getUpdates)
                TelegramCommandListener ── /estado, /ayuda
```

- Respeta la arquitectura hexagonal: el dominio (`SecurityAlert`) y el puerto (`SecurityAlertPort`)
  no conocen Telegram; las reglas ArchUnit siguen pasando.
- **Logs:** cada fallo se registra con el motivo, sin exponer el token.
- **Telemetría:** Grafana tiene el panel *Alertas enviadas a Telegram* (sent, failed, grouped, dropped, disabled).
- **Auditoría:** el envío de prueba queda en la bitácora como `TELEGRAM_TEST_PRE`.

Archivos principales:

- `backend/src/main/java/com/dbshield/domain/model/SecurityAlert.java`
- `backend/src/main/java/com/dbshield/application/port/out/SecurityAlertPort.java`
- `backend/src/main/java/com/dbshield/infrastructure/adapter/out/telegram/`
- `backend/src/main/java/com/dbshield/infrastructure/observability/SecurityAlertFactory.java`
- `backend/src/main/java/com/dbshield/infrastructure/adapter/in/web/controller/TelegramIntegrationController.java`
- `frontend/src/pages/TelegramIntegration.tsx`

## Pruebas automáticas

```bash
cd backend
mvn test -Dtest="TelegramAlertAdapterTest,TelegramIntegrationFlowTest,RedisAuthControllerTest"
```

Usan un servidor HTTP local que imita la Bot API, por lo que no necesitan Internet ni un bot real. Cubren:
formato y escape HTML, agrupación anti-spam, reintento ante 429, token inválido sin filtrarlo,
Telegram caído sin afectar al login, comandos solo para el chat autorizado, descarte de mensajes antiguos,
alerta de inyección en el login, alerta de bloqueo del proxy sin duplicados, permisos `ADMIN_DBA` y métrica Prometheus.

## Guion de demostración

1. Mostrar el panel **Telegram** en estado *Integración activa* y pulsar **Enviar mensaje de prueba** → llega al celular.
2. En el login escribir como usuario `admin' OR 1=1 --` → llega la alerta 🚨 de inyección SQL.
3. Con el proxy activo, ejecutar a través del puerto del proxy `SELECT * FROM clientes WHERE id = 5 OR 1=1;`,
   `DELETE FROM clientes;` o `DROP TABLE clientes;` → la consulta es rechazada y llega la alerta con la regla y el motivo.
4. Escribir `/estado` al bot → responde con el resumen de las últimas 24 horas.
5. Abrir Grafana → panel *Alertas enviadas a Telegram* muestra los envíos.
