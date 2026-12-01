# Agente DB-Shield en la nube del cliente

Es el mismo agente de DB-Shield, pero instalado **dentro de la red del cliente**, junto a su
base: en la VPC de AWS, la VNet de Azure, la red de GCP o un clúster Kubernetes. Sirve a
empresas que quieren:

- **menos latencia:** la aplicación, el agente y la base están en la misma red;
- **su propia red privada:** el tráfico SQL nunca sale de su nube.

```text
                    Red privada del cliente                         │  Internet
                                                                    │
 Aplicación ──► Agente DB-Shield ──TLS verificado──► Base (RDS...)  │
                     │                                              │
                     └──── solo HTTPS SALIENTE ─────────────────────┼──► DB-Shield (backend)
                           rutas · eventos (sin SQL) · latido       │    alertas, panel
```

- **El agente revisa y bloquea allí mismo**, con las mismas 10 reglas, la caché de
  decisiones y el soporte de PostgreSQL y MySQL/MariaDB del agente del VPS.
- **No hay que abrir puertos de entrada en la red del cliente.** El agente pide sus rutas,
  envía sus eventos y su latido; nadie se conecta hacia él desde afuera.
- **Si DB-Shield no responde, el agente sigue protegiendo.** Guarda los eventos en su disco
  y los envía al volver. Solo si la cola llega a 10 000 eventos deja de atender
  consultas, porque prefiere fallar cerrado.
- **Cada agente tiene su propia clave** y solo puede reportar las bases que su dueño le
  asignó. Si una clave se filtra, no sirve para generar alertas sobre bases ajenas.
- **Los eventos no llevan SQL**, igual que siempre.

## Instalación

**1. Crear el agente en DB-Shield** (la clave se muestra una sola vez):

```bash
curl -X POST https://<dbshield>/api/v1/agents -H "Authorization: Bearer <jwt>" \
     -H "Content-Type: application/json" -d '{"name": "VPC producción"}'
# → {"id": 3, "key": "dba_...", ...}
```

**2. Asignarle las bases** (deben estar registradas con SSL verificado). Cada una recibe un
puerto en el agente:

```bash
curl -X PUT https://<dbshield>/api/v1/agents/3/connections/7 -H "Authorization: Bearer <jwt>"
# → {"port": 15432, ...}
```

Al asignarla, la base deja de pasar por el agente del VPS. `DELETE` sobre la misma ruta la
desasigna, y `GET /api/v1/agents` muestra cada agente con su estado (en línea, versión, bases).

**3. Levantar el agente en la red del cliente.**

Con Docker:

```bash
cp .env.example .env        # DBSHIELD_CONTROL_URL, DBSHIELD_AGENT_KEY, AGENT_BIND_IP
docker compose up -d
```

En Kubernetes:

```bash
kubectl create namespace dbshield
kubectl -n dbshield create secret generic dbshield-agent --from-literal=DBSHIELD_AGENT_KEY=dba_...
kubectl -n dbshield apply -f kubernetes.yaml
```

**4. Apuntar la aplicación al agente** en el puerto asignado, en lugar de a la base. El usuario
y la base deben ser los registrados en DB-Shield. Del agente a la base la conexión va con TLS
verificado con la CA registrada (por ejemplo, el bundle de RDS).

**5. Cerrar el acceso directo a la base.** En el security group, firewall o NSG, permitir el
puerto de la base solo desde el agente. Lo que llegue por otro camino lo detecta la revisión
de logs del proveedor (paso 9).

## Requisitos de red

| Dirección | Destino | Puerto |
|---|---|---|
| Entrada | Aplicaciones de la VPC → agente | 15432-15463 (solo los asignados) |
| Salida | Agente → base | 5432 / 3306 |
| Salida | Agente → DB-Shield | 443 (HTTPS) |

Si DB-Shield usa un certificado de una CA propia, se monta el PEM y se define
`DBSHIELD_CONTROL_CA_FILE`. Sin CA válida el agente no se conecta, así que no puede hablar
con un servidor falso.

## Alertas del agente

- Bloqueos y detecciones: las mismas alertas de siempre (panel en vivo, Telegram, Jira).
- **Agente sin reportar:** si pasa más de 2 minutos sin latido, se envía una alerta
  crítica, una sola vez por caída. Al volver, se envía lo que quedó en su cola.

## Limitaciones

- El backend no llega a la red del cliente. Por eso **no funcionan para esas bases** las
  funciones que leen la base desde DB-Shield: el monitor en vivo (`pg_stat_activity`), la
  cuarentena de la extensión y el rastro de auditoría. La protección, los bloqueos y las
  alertas sí funcionan.
- 32 bases por agente (puertos 15432-15463). Para más, se crea otro agente con su clave.
- Una réplica por agente, porque la cola de eventos es local. Para alta disponibilidad se
  instalan dos agentes con claves distintas detrás del balanceador interno.

## Prueba

`test/e2e.sh` levanta todo con contenedores reales y verifica 22 puntos:

- **DB-Shield:** el backend real con PostgreSQL, migraciones Flyway y HTTPS con CA propia.
- **"Nube del cliente":** PostgreSQL con TLS, el agente y una aplicación, en una red a la que
  el backend no tiene acceso.
- **Qué comprueba:** la ruta recibida, el TLS verificado, el bloqueo, el evento en el backend
  y el agente en línea. También que siga protegiendo con el backend caído, que vacíe la
  cola al volver, y que rechace una CA equivocada, una clave falsa y eventos de bases ajenas.

```bash
(cd backend && mvn -q package -DskipTests) && deploy/customer-agent/test/e2e.sh
```
