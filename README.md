# DB-SHIELD — Plataforma de Seguridad y Monitoreo de Bases de Datos

## Descripción del proyecto

**DB-SHIELD** es una plataforma web diseñada para proteger, administrar y monitorear bases de datos. Su principal objetivo es fortalecer la seguridad mediante la inspección de consultas SQL, el control de accesos, la auditoría de actividades y la detección de operaciones potencialmente peligrosas.

El sistema integra herramientas de monitoreo, notificaciones y análisis de datos, permitiendo centralizar la administración y supervisión de la seguridad.

## Funcionalidades principales

- **Gestión de usuarios:** administración de cuentas, roles, permisos y sesiones activas.
- **Protección SQL:** inspección y bloqueo de consultas que incumplen las políticas de seguridad.
- **Dashboard:** visualización de consultas seguras, ataques interceptados y rendimiento del sistema.
- **Administración de bases de datos:** gestión de conexiones y supervisión de consultas.
- **Reportes:** estadísticas de ataques, registros de seguridad e información histórica.
- **Bóveda de cuarentena:** consulta y administración de registros marcados para revisión.
- **Auditoría:** seguimiento de accesos, actividades y eventos de seguridad.
- **Observabilidad:** monitoreo del backend, logs, CPU, memoria y caché.

## Integraciones del sistema

| Herramienta | Funcionalidad |
|---|---|
| Grafana y Prometheus | Monitoreo de métricas mediante dashboards. |
| Redis | Administración de sesiones y caché. |
| Telegram | Notificaciones automáticas de eventos de seguridad. |
| Jira Cloud | Registro y seguimiento de incidencias. |
| Google Sign-In | Inicio de sesión mediante cuentas Google. |
| Power BI | Análisis de información y visualización de reportes. |

## Tecnologías utilizadas

El proyecto utiliza las siguientes tecnologías:

- **Frontend:** React y JavaScript.
- **Backend:** Java 21 y Spring Boot.
- **Base de datos:** PostgreSQL.
- **Proxy de seguridad:** Python.
- **Caché y sesiones:** Redis.
- **Monitoreo:** Grafana y Prometheus.
- **Despliegue:** Docker y Docker Compose.

## Arquitectura del proyecto

DB-SHIELD utiliza una arquitectura modular que separa la interfaz web, la lógica de negocio, la persistencia y los servicios externos.

El frontend permite interactuar con los módulos del sistema, mientras que el backend procesa las solicitudes y administra la información. El proxy SQL inspecciona las consultas que pasan por él, PostgreSQL almacena los registros y Redis gestiona las sesiones y la caché.

Además, Grafana y Prometheus permiten supervisar el rendimiento de los componentes.

## Instalación y ejecución

**1.** Copiar `.env.example` como `.env` y configurar las credenciales necesarias.

**2.** Validar la configuración de Docker:

```bash
docker compose config --quiet
```

**3.** Construir e iniciar los servicios:

```bash
docker compose up -d --build
```

**4.** Verificar el funcionamiento:

```bash
docker compose ps
python monitoring/check_live.py
```

**Acceso a la aplicación:** http://localhost

**Acceso a Grafana:** http://localhost:3000 (o el puerto definido en `GRAFANA_HOST_PORT`). También desde el botón **Abrir Grafana** en Observabilidad; su URL se configura con `VITE_GRAFANA_URL` en `.env` (dirección accesible desde el navegador). Usuario y contraseña: `GRAFANA_ADMIN_USER` / `GRAFANA_ADMIN_PASSWORD`. Para que el admin entre con su cuenta de Google: `GRAFANA_ADMIN_EMAIL` (su correo de Google), `GRAFANA_GOOGLE_ENABLED=true`, `GRAFANA_GOOGLE_CLIENT_SECRET` y la URI de redirección `<VITE_GRAFANA_URL>/login/google` registrada en Google Cloud. Solo pueden entrar cuentas que ya existen en Grafana (no se crean usuarios nuevos). Para usar el formulario de contraseña: `/login?disableAutoLogin=true`.

## Consideraciones de seguridad

DB-SHIELD registra eventos de seguridad y aplica controles sobre las consultas procesadas por el proxy. Sin embargo, las conexiones directas a la base de datos pueden evitar este mecanismo de protección.

Se recomienda configurar contraseñas seguras, revisar los permisos de los usuarios y proteger las credenciales de integración.


## Conclusión

**DB-SHIELD** proporciona una solución centralizada para la protección, administración y monitoreo de bases de datos. Mediante la integración de diferentes tecnologías, permite supervisar actividades, gestionar incidentes y mejorar el seguimiento de eventos de seguridad.