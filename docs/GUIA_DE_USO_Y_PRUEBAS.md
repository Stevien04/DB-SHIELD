# DB-Shield — Guía de uso y pruebas

Esta guía explica **qué es DB-Shield, para qué sirve, cómo funciona** y **cómo probar cada módulo y cada botón** paso a paso. Los comandos funcionan en PowerShell y en Git Bash, ejecutándolos dentro de la carpeta `DB-Shield-Corregido`.

---

## 1. ¿Qué es y para qué sirve?

**DB-Shield es un sistema de seguridad para bases de datos.** Se coloca entre las aplicaciones y la base de datos (como un “antivirus” o firewall para SQL) y:

1. **Inspecciona cada consulta SQL** antes de que llegue a la base.
2. **Bloquea las peligrosas**: inyección SQL (`OR 1=1`, `UNION`), borrados masivos (`DELETE` sin `WHERE`), `DROP TABLE`, funciones peligrosas (`pg_sleep`, `pg_read_file`), cambios de permisos, etc.
3. **Registra todo** en un historial y en una bitácora que no se puede alterar sin que se detecte.
4. **Avisa** al administrador por Telegram y muestra métricas en tiempo real en Grafana.

**Problema que resuelve:** una aplicación vulnerable (por ejemplo, un formulario con inyección SQL) podría borrar o robar datos. Con DB-Shield, esa consulta maliciosa se detiene antes de tocar la base, aunque la aplicación tenga el error.

**Usuarios del sistema:**

| Rol | Qué puede hacer |
|---|---|
| **Administrador (ADMIN_DBA)** | Gestiona usuarios, ve todas las bases, reportes, bitácora, telemetría, Telegram y restaura/elimina registros en cuarentena. |
| **Cliente (USER)** | Registra sus propias bases, las protege con el proxy, monitorea su actividad, crea claves de API y ve su cuarentena. |

---

## 2. ¿Cómo funciona?

```
 Aplicación / usuario ──SQL──►  PROXY SQL DB-Shield  ──solo si es segura──►  Base de datos
                                     │  analiza el árbol sintáctico (no el texto)
                                     │  decide: PERMITIDA o BLOQUEADA (+ regla)
                                     ▼
                              Cola de eventos ──► BACKEND (Spring Boot) ──► PostgreSQL interno
                                                     │   · historial del proxy
                                                     │   · bitácora con cadena de hashes
                                                     │   · sesiones y caché en Redis
                                                     ├──► Telegram (alertas al celular)
                                                     └──► Prometheus ──► Grafana (dashboard)

 Navegador ──► FRONTEND (React) ──► API REST del backend (JWT)
```

| Componente | Tecnología | Función |
|---|---|---|
| Frontend | React + TypeScript | Pantallas del sistema (http://localhost) |
| Backend | Java 21 + Spring Boot (arquitectura hexagonal) | API, seguridad, auditoría, alertas |
| Proxy SQL | Python + pglast | Analiza y bloquea consultas PostgreSQL |
| PostgreSQL interno | PostgreSQL 16 | Usuarios, conexiones, historial y bitácora |
| Redis | Redis 7 | Sesiones, bloqueo por fuerza bruta y caché |
| Prometheus + Grafana | — | Métricas y dashboard |
| Telegram | Bot API | Alertas al celular y comando `/estado` |

**Requisitos no funcionales implementados:** sesiones (JWT + Redis), historiales (proxy y bitácora), caché (Redis, 30 s), logs (bitácora encadenada, Syslog, rotación de logs) y telemetría (Prometheus, Grafana, panel en vivo).

**Integraciones con herramientas externas:** Grafana/Prometheus, Telegram y Google Sign-In.

---

## 3. Levantar el sistema

Requisitos: **Docker Desktop** encendido.

```bash
docker compose up -d --build
```

```bash
docker compose ps
```

Todos los servicios deben aparecer como `Up` (internal-db y redis como `healthy`). Diagnóstico automático:

```bash
python monitoring/check_live.py
```

Debe terminar con `Resultado: servicios verificados`.

| Servicio | Dirección |
|---|---|
| Aplicación | http://localhost |
| Grafana | http://localhost:3000 |
| Proxy SQL (ruta principal) | `localhost:5432` |

Para apagar todo:

```bash
docker compose down
```

### Credenciales

| Dónde | Usuario | Contraseña |
|---|---|---|
| DB-Shield | `admin` | `admin123` |
| DB-Shield | `Razself@gmail.com` | `123456` |
| Grafana | `admin` | `admin123` (valor de `GRAFANA_ADMIN_PASSWORD` en `.env`) |
| Base de prueba `tienda_demo` | `tienda_app` | `tienda123` |

---

## 4. Preparar la base de prueba (solo la primera vez)

Para probar el proxy se usa una base de ejemplo llamada `tienda_demo` con una tabla `clientes`. Si ya existe, omite este paso (los comandos mostrarán “ya existe”).

```bash
docker compose exec internal-db psql -U dbshield_user -d dbshield -c "CREATE DATABASE tienda_demo"
```

```bash
docker compose exec internal-db psql -U dbshield_user -d tienda_demo -c "CREATE TABLE clientes(id serial PRIMARY KEY, nombre text, email text, saldo numeric); INSERT INTO clientes(nombre, email, saldo) SELECT 'Cliente ' || g, 'cliente' || g || '@demo.pe', g * 10 FROM generate_series(1, 20) g;"
```

```bash
docker compose exec internal-db psql -U dbshield_user -d tienda_demo -c "CREATE ROLE tienda_app LOGIN PASSWORD 'tienda123'; GRANT CONNECT ON DATABASE tienda_demo TO tienda_app; GRANT SELECT, INSERT, UPDATE, DELETE ON clientes TO tienda_app; GRANT USAGE ON SEQUENCE clientes_id_seq TO tienda_app;"
```

Luego regístrala en DB-Shield (ver **6.2 → Gestionar conexiones**) con estos datos:

| Campo | Valor |
|---|---|
| Nombre real de la base de datos | `tienda_demo` |
| Motor | PostgreSQL |
| Host | `internal-db` |
| Puerto | `5432` |
| Usuario / Contraseña | `tienda_app` / `tienda123` |
| SSL | desactivado |

---

## 5. Pantalla de inicio de sesión

| Prueba | Pasos | Resultado esperado |
|---|---|---|
| **Login correcto** | Usuario `admin`, contraseña `admin123`, botón **Login**. | Entra al sistema en la pantalla **Usuarios**. |
| **Ojo de la contraseña** | Clic en el ícono del ojo. | Muestra u oculta la contraseña escrita. |
| **Contraseña incorrecta** | `admin` + `clave-mala`. | Mensaje “Credenciales inválidas”. Queda registrado como `LOGIN_FAILED` en la bitácora. |
| **Inyección SQL en el login** | Usuario `admin' OR 1=1 --`, cualquier contraseña. | Mensaje **“¡ATAQUE BLOQUEADO! WAF interceptó intento de Inyección SQL.”** Si Telegram está configurado, llega una alerta 🚨. |
| **Fuerza bruta** | Usuario inventado (por ejemplo `atacante`) y 6 contraseñas incorrectas seguidas. | Al superar 5 intentos: “Demasiados intentos de acceso. Espera aproximadamente 10 minuto(s)”. Lo controla Redis. Si Telegram está configurado, llega una alerta ⚠️. *Usa un usuario inventado para no bloquear la cuenta admin.* |
| **Crear cuenta** | Enlace **Crear cuenta** → completa nombre, correo, contraseña (mín. 6), celular (9 dígitos), país y ciudad → enviar. | Se crea un usuario **Cliente** y entra al sistema. Prueba también dejar campos vacíos o un celular de 8 dígitos: aparecen los errores de validación. |
| **Continuar con Google** | Botón **Continuar con Google**. | Solo funciona si `GOOGLE_CLIENT_ID` está configurado en `.env` (ver `docs/antecedentes/documentacion/GOOGLE_SIGNIN.md`). |
| “Recordarme” y “forgot password ?” | — | Son elementos visuales: no tienen función implementada. |

---

## 6. Módulos del administrador

Inicia sesión como `admin` / `admin123`. El menú lateral muestra: Usuarios, Base de Datos, Reportes, Proxy, API, Telegram y Mis sesiones. El botón **Salir** (abajo) cierra la sesión en el servidor.

### 6.1 Usuarios

**Para qué sirve:** administrar las cuentas, sus roles y su acceso.

| Elemento / botón | Cómo probarlo | Resultado esperado |
|---|---|---|
| Tarjetas superiores | Observa los números. | Usuarios registrados, habilitados, suspendidos y conexiones registradas, con datos reales. |
| **Actualizar** | Clic. | Vuelve a consultar el servidor. |
| **Crear usuario** | Clic → correo `prueba@demo.pe`, contraseña de 8+ caracteres, rol Cliente → **Crear cuenta**. | Aparece en la tabla y un mensaje verde de confirmación. |
| Buscador | Escribe `prueba`. | La tabla se filtra. |
| Clic en el **correo** de un usuario | Clic en `prueba@demo.pe`. | Abre **Detalles del Usuario**: nombre, país, ciudad, teléfono y rol. Cambia el país a Perú, la ciudad a Tacna y el teléfono a `987654321` → **Guardar cambios**. Con un teléfono de 8 dígitos muestra un error. |
| **Historial** | Clic en Historial de `admin`. | Lista real de acciones de ese usuario (LOGIN, LOGIN_FAILED, etc.). |
| **Suspender** | Clic en Suspender de `prueba@demo.pe` → escribe un motivo → **Confirmar suspensión**. | Queda “Suspendido” con motivo y fecha. Sus sesiones se cierran y ya no puede iniciar sesión. Tu propia cuenta no muestra este botón. |
| **Reactivar** | Clic en Reactivar. | Vuelve a “Habilitado”. |

### 6.2 Base de Datos

**Para qué sirve:** visión general de las bases protegidas y del rendimiento del servidor.

| Elemento / botón | Cómo probarlo | Resultado esperado |
|---|---|---|
| Tarjetas | Observa. | Usuarios, total de bases, protegidas por proxy y consultas bloqueadas (total y últimas 24 h). |
| **Rendimiento del Servidor (En vivo)** | Espera unos segundos. | CPU, memoria JVM y latencia HTTP reales del backend; se actualiza cada 5 s. El indicador verde dice “Activo”. |
| Tabla **Gestión de Inquilinos** + buscador | Busca un correo. | Por usuario: bases registradas, consultas inspeccionadas y bloqueadas. |
| **Ver BDs** | Clic en el usuario dueño de `tienda_demo`. | Modal con sus bases: host, motor, si está protegida por proxy, consultas permitidas/bloqueadas y estado. |
| **Gestionar conexiones →** | Clic. | Abre la pantalla de conexiones (ver tabla siguiente). |

**Pantalla de conexiones (Bases de Datos Protegidas):**

| Botón | Cómo probarlo | Resultado esperado |
|---|---|---|
| **Conectar BD** | Completa los datos de `tienda_demo` (sección 4) → **Conectar BD**. | Prueba la conexión real; si es correcta, aparece en la lista. Con una contraseña incorrecta muestra “Error de Conexión”. |
| Certificado SSL | Activa SSL e importa un `.pem`/`.crt`. | Solo para bases en la nube (por ejemplo Aiven). Rechaza archivos con claves privadas o de más de 256 KB. **Quitar certificado** lo elimina. |
| **Editar** | Clic → cambia un dato → **Guardar Cambios**. | Vuelve a verificar la conexión antes de guardar. |
| **Deshabilitar / Habilitar** | Clic y confirma. | Cambia el estado de la conexión; una base deshabilitada no se puede usar. |

### 6.3 Reportes

**Para qué sirve:** ver el estado de seguridad con gráficos y revisar historiales y la bitácora.

| Elemento / botón | Cómo probarlo | Resultado esperado |
|---|---|---|
| 4 gráficos circulares | Observa. | % de consultas seguras, % de ataques interceptados, CPU y memoria del backend (datos reales; se actualizan cada 15 s). |
| **Tipos de ataques bloqueados** | Ejecuta antes las pruebas del proxy (sección 8). | Barras por tipo: inyección SQL, operaciones destructivas, escritura sin WHERE, funciones peligrosas, evasión de privilegios. |
| **Buscador de Actividad** | Escribe `tienda`. | Filtra las bases; muestra consultas totales, amenazas bloqueadas y estado (Protegida / Sin proxy). |
| Clic en una base | Clic en `tienda_demo`. | Modal **Historial**: cada consulta con fecha, IP, usuario de BD y resultado (verde = permitida, rojo = ataque bloqueado con su regla). |
| Filtros del historial | Cambia la fecha, desmarca **Consultas permitidas** o **Ataques**. | La lista se filtra. **Todas las fechas** quita el filtro de fecha. |
| **Exportar PDF** | Clic. | Abre el reporte para imprimir o guardar como PDF (permite ventanas emergentes si el navegador lo pide). |
| **Bitácora de acciones** | Filtra por usuario `admin` o acción `LOGIN`. | Registros reales con paginación (**Anterior / Siguiente**). |
| **Verificar integridad** | Clic. | “Cadena enlazada; contenido verificado…”. Comprueba que nadie alteró la bitácora (cada registro guarda el hash del anterior). |

### 6.4 Proxy

**Para qué sirve:** activar la protección del proxy para una base registrada.

| Botón | Cómo probarlo | Resultado esperado |
|---|---|---|
| Selector **Base de datos a proteger** | Elige una base. | Muestra su estado de protección. |
| **Habilitar proxy para esta base** | Clic. | Para bases **PostgreSQL con SSL** asigna un puerto propio (15432–15463) y muestra la cadena de conexión que debe usar la aplicación. Con `tienda_demo` (sin SSL) muestra el aviso de que primero hay que activar SSL; para la demo se usa la ruta principal del proxy (`localhost:5432`, sección 8). |

### 6.5 API

**Para qué sirve:** que otra aplicación consulte una base protegida a través de DB-Shield usando una clave.

| Botón | Cómo probarlo | Resultado esperado |
|---|---|---|
| **Crear clave de API** | Elige la base, deja “solo lectura” (o marca *Permitir INSERT, UPDATE y DELETE*) → crear. | Muestra la clave **una sola vez** y un ejemplo de uso. Vence en 30 días y se guarda como huella, nunca en texto plano. |
| **Ocultar clave** | Clic. | Oculta la clave en pantalla. |
| **Revocar** | Clic en una clave. | La clave deja de funcionar. |
| Uso de la clave | `POST /api/v1/integration/query` con cabecera `X-API-Key`. | Solo ejecuta consultas si la base tiene el proxy habilitado; si no, responde que primero se habilite el proxy. |

### 6.6 Telegram

**Para qué sirve:** recibir alertas de seguridad en el celular.

| Elemento / botón | Cómo probarlo | Resultado esperado |
|---|---|---|
| Estado | Observa la tarjeta. | “Integración activa” o el motivo por el que está inactiva (falta token o chat). |
| **Enviar mensaje de prueba** | Clic (con Telegram configurado). | Llega “DB-Shield · Prueba de integración” al celular. Si falla, muestra el motivo exacto. |
| Contadores | Tras provocar ataques. | Alertas enviadas, fallidas, agrupadas (anti-spam), descartadas y en cola. |
| Comando **/estado** | Escríbelo al bot en Telegram. | Responde con consultas bloqueadas, permitidas y logins fallidos de las últimas 24 h. |

Configuración: `TELEGRAM_BOT_TOKEN` y `TELEGRAM_CHAT_ID` en `.env`, luego `docker compose up -d backend`. Guía completa: `docs/TELEGRAM_INTEGRATION.md`. **Importante:** algunas redes (por ejemplo, la del laboratorio) bloquean Telegram; usa datos móviles o el hotspot del celular.

### 6.7 Mis sesiones

**Para qué sirve:** controlar en qué dispositivos está abierta tu cuenta.

| Botón | Cómo probarlo | Resultado esperado |
|---|---|---|
| Lista de sesiones | Inicia sesión con la misma cuenta en otra ventana de incógnito. | Aparecen 2 sesiones: “(actual)” y “(otro dispositivo)”. |
| **Revocar** | Revoca la del otro dispositivo. | En la ventana de incógnito, la siguiente acción te devuelve al login. |
| **Cerrar todas** | Clic y confirma. | Cierra todas las sesiones, incluida la actual. |
| **Resumen de auditoría (caché Redis)** | Pulsa **Actualizar** dos veces seguidas. | La hora del “último cálculo” no cambia durante 30 s: el dato viene de la caché Redis. |

---

## 7. Módulos del cliente (rol USER)

Crea un usuario Cliente (6.1 o “Crear cuenta”) e inicia sesión con él. Su menú tiene: Bases de Datos, Cuarentena, DAM Monitor, Proxy, API y Mis sesiones. **Un cliente solo ve sus propias bases.**

| Módulo | Para qué sirve | Cómo probarlo |
|---|---|---|
| **Bases de Datos** | Registrar y administrar sus conexiones. | Igual que la pantalla de conexiones (6.2). Registra `tienda_demo` con `tienda_app` / `tienda123`. |
| **DAM Monitor** | Monitorear la actividad de la base en vivo y ejecutar consultas de solo lectura. | Elige la base → verás las sesiones activas reales. Escribe `SELECT * FROM clientes` → **Ejecutar SELECT** → tabla con hasta 50 filas. Escribe `DELETE FROM clientes` → la rechaza (solo permite lectura). |
| **Cuarentena** (Bóveda de Cuarentena) | Ver los ataques bloqueados y los registros aislados. | Elige la base → tabla de bloqueos reales (se actualiza cada 5 s). **Inspeccionar** muestra fecha, regla, motivo, usuario y origen. La sección “Registros en cuarentena” muestra filas marcadas en tablas de cuarentena; **Restaurar** y **Eliminar** solo los puede usar un administrador. |
| **Proxy / API / Mis sesiones** | Igual que en 6.4, 6.5 y 6.7. | Solo con sus propias bases. |

---

## 8. Probar el proxy SQL (la función principal)

Estos comandos envían consultas a `tienda_demo` **a través del proxy** (`sql-proxy`), como lo haría una aplicación.

**Consulta normal → se permite:**

```bash
docker compose exec -e PGPASSWORD=tienda123 internal-db psql -h sql-proxy -U tienda_app -d tienda_demo -c "SELECT nombre, saldo FROM clientes WHERE id = 3"
```

Devuelve la fila de “Cliente 3”.

**Ataques → se bloquean** (cada uno responde `ERROR: DB-Shield bloqueó la consulta. Regla: ...`):

| Ataque | Comando (cambia solo el texto entre comillas) | Regla |
|---|---|---|
| Inyección SQL | `"SELECT * FROM clientes WHERE id = 5 OR 1=1"` | TAUTOLOGIA_OR |
| Inyección con UNION | `"SELECT nombre FROM clientes UNION SELECT usename FROM pg_user"` | UNION_NO_PERMITIDO |
| Borrado masivo | `"DELETE FROM clientes"` | ESCRITURA_SIN_FILTRO |
| Actualización masiva | `"UPDATE clientes SET saldo = 0"` | ESCRITURA_SIN_FILTRO |
| Borrar la tabla | `"DROP TABLE clientes"` | OPERACION_NO_PERMITIDA |
| Denegación de servicio | `"SELECT pg_sleep(5)"` | FUNCION_PELIGROSA |
| Escalar privilegios | `"GRANT ALL ON clientes TO PUBLIC"` | OPERACION_NO_PERMITIDA |

Ejemplo completo:

```bash
docker compose exec -e PGPASSWORD=tienda123 internal-db psql -h sql-proxy -U tienda_app -d tienda_demo -c "DROP TABLE clientes"
```

**Comprueba que la tabla sigue intacta** (el `DROP` nunca llegó a la base):

```bash
docker compose exec -e PGPASSWORD=tienda123 internal-db psql -h sql-proxy -U tienda_app -d tienda_demo -c "SELECT count(*) FROM clientes"
```

**Qué revisar después (en 5–10 segundos):**

- **Reportes:** suben “Ataques interceptados” y las barras por tipo; el historial de `tienda_demo` muestra cada bloqueo con su regla.
- **Base de Datos:** sube “Consultas bloqueadas”.
- **Cuarentena** (como cliente dueño de la base): aparecen los bloqueos reales.
- **Telegram:** llega una alerta 🚨 por cada tipo de bloqueo (si está configurado).
- **Grafana:** paneles “Bloqueos por minuto” y “Bloqueos por regla”.

---

## 9. Grafana (telemetría)

1. Abre http://localhost:3000 e inicia sesión con `admin` / `admin123`.
2. Menú **Dashboards → DB-Shield | Observabilidad**.
3. Revisa: estado del backend y del proxy (UP), consultas bloqueadas y permitidas, bloqueos por regla, peticiones y latencia HTTP, memoria y CPU de la JVM, intentos fallidos de login, accesos bloqueados por Redis y alertas enviadas a Telegram.
4. Ejecuta los ataques de la sección 8 o la prueba de fuerza bruta (sección 5) y observa cómo cambian las gráficas (Prometheus recoge datos cada pocos segundos).

---

## 10. Lista de verificación rápida

| # | Prueba | ✔ |
|---|---|---|
| 1 | `docker compose ps` con todos los servicios arriba y `check_live.py` sin errores | ☐ |
| 2 | Login correcto, incorrecto, con inyección SQL y bloqueo por fuerza bruta | ☐ |
| 3 | Crear, editar, suspender, reactivar y ver historial de un usuario | ☐ |
| 4 | Registrar `tienda_demo`, editarla, deshabilitarla y habilitarla | ☐ |
| 5 | Consulta normal permitida y 7 ataques bloqueados por el proxy | ☐ |
| 6 | Reportes: gráficos, barras, historial, filtros, PDF y verificación de integridad | ☐ |
| 7 | Rendimiento en vivo en Base de Datos | ☐ |
| 8 | DAM Monitor: SELECT ejecutado y DELETE rechazado | ☐ |
| 9 | Cuarentena: bloqueos visibles e Inspeccionar | ☐ |
| 10 | Mis sesiones: dos sesiones, revocar una, caché de 30 s | ☐ |
| 11 | API: crear, ocultar y revocar una clave | ☐ |
| 12 | Telegram: mensaje de prueba, alerta de ataque y `/estado` | ☐ |
| 13 | Grafana: dashboard con datos y cambios tras los ataques | ☐ |

---

## 11. Problemas frecuentes

| Problema | Solución |
|---|---|
| “Demasiados intentos de acceso” en tu cuenta | Espera 10 minutos o reinicia Redis: `docker compose restart redis`. |
| Telegram “inactiva” o no llegan mensajes | Revisa `TELEGRAM_BOT_TOKEN` y `TELEGRAM_CHAT_ID` en `.env`, escribe `/start` al bot y usa una red que no bloquee Telegram. |
| Los gráficos están en 0 | Aún no hay tráfico: ejecuta las pruebas de la sección 8. |
| “Habilitar proxy” pide SSL | Es lo esperado para bases sin SSL; usa la ruta principal `localhost:5432` para la demo. |
| Una pantalla no carga datos | Comprueba `docker compose ps` y los registros: `docker compose logs backend --tail 50`. |
