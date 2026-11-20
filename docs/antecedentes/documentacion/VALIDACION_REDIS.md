# Verificaciones de la edicion Redis

Esta edicion integra Redis como base NoSQL de clave-valor para contadores de intentos de acceso. El archivo ZIP **no contiene una instancia de Redis en funcionamiento**; Docker la crea al iniciarlo.

## Verificaciones completadas en el entorno de preparacion

- Validacion sintactica de los archivos YAML locales y VPS, XML de Maven y JSON de Grafana.
- **19 tests de Python superados**, con 2 subpruebas adicionales: verifican los archivos de configuracion, metricas existentes del proxy, dashboard, URLs y presencia del codigo Redis.
- Compilacion independiente con Java 21 de los **tres archivos del limitador** usando stubs (clases de prueba) de las interfaces de Spring Data Redis, y prueba local de normalizacion y hasheo SHA-256. **Esto no reemplaza una compilacion Maven real**.
- Se añadieron **10 pruebas unitarias Java (JUnit/Mockito)** para las rutas de autenticacion y el adaptador Redis. Permanecen sin ejecutar en este entorno por ausencia de Maven y dependencias descargables.

## Verificaciones que faltan antes de presentarlo como funcionando en produccion

1. Tener un equipo con Docker Compose, Maven, Java 21 y acceso a imagenes/dependencias.
2. Configurar `.env` usando `.env.example`, incluyendo `REDIS_PASSWORD` independiente.
3. Ejecutar `cd backend && mvn test` y volver al directorio raiz.
4. Ejecutar `docker compose config --quiet && docker compose up -d --build`.
5. Ejecutar `python3 monitoring/check_live.py` para consultar Redis, Grafana, Prometheus y el proxy.
6. Ejecutar `python3 monitoring/demo_redis.py` para obtener cinco respuestas 401 y una 429, usando un usuario aleatorio que no existe.
7. Acceder a Grafana en `http://localhost:3000`, dashboard DB-Shield (20 paneles); comprobar aparicion de contadores de autenticacion.

**No se garantiza cero fallos** en un entorno que no fue levantado. Cuando el deploy use `deploy-vps-compose.yml`, el servidor monta `backend-live.jar` y `frontend-live`: deben reconstruirse/actualizarse para incluir estas modificaciones. No asumir que editar el ZIP cambia el VPS automaticamente.
