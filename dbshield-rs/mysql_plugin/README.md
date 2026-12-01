# Plugin DB-Shield para MySQL 8.0 / 8.4

DB-Shield dentro del motor de MySQL. Cualquier cliente que se conecte al 3306 pasa por las 10
reglas de `dbshield-core` **antes** de que su sentencia se ejecute. Si una sentencia es peligrosa,
el servidor la rechaza:

```text
ERROR 3164 (HY000): DB-Shield: consulta bloqueada. Regla: TAUTOLOGIA_OR
```

Es un plugin de auditoría (API 0x0401 de MySQL), escrito en Rust. Escucha dos tipos de evento:

- **Conexiones:** sabe qué usuario hace cada consulta, para respetar los usuarios exentos.
- **Inicio de consulta:** decide si la sentencia sigue. Las sentencias preparadas se revisan
  sobre la plantilla con `?`; los valores de los parámetros son datos.

Un hilo del plugin envía las alertas a db-shield.lat con el enlace común (`dbshield-uplink`).
Las alertas nunca llevan el SQL.

## Instalación

En el panel: **Protección → Instalar DB-Shield en mi motor**. Muestra la clave y los pasos:

```bash
curl -fLO https://db-shield.lat/descargas/dbshield-mysql8-linux-x86_64.tar.gz
tar -xzf dbshield-mysql8-linux-x86_64.tar.gz
sudo cp dbshield.so "$(mysql -uroot -p -N -e 'SELECT @@plugin_dir')"
sudo cp dbshield.cnf.example /etc/mysql/dbshield.cnf   # poner la clave
sudo mkdir -p /var/lib/mysql-files/dbshield_events && sudo chown mysql:mysql /var/lib/mysql-files/dbshield_events
mysql -uroot -p -e "INSTALL PLUGIN dbshield SONAME 'dbshield.so'"
```

`INSTALL PLUGIN` queda registrado: el plugin vuelve a cargarse solo al reiniciar MySQL. Para
quitarlo: `UNINSTALL PLUGIN dbshield`.

Las conexiones que ya estaban abiertas antes de `INSTALL PLUGIN` no se revisan (el plugin no
conoce su usuario). Reinicia la aplicación o su pool de conexiones para que quede protegida.

## Configuración (`/etc/mysql/dbshield.cnf`, o la ruta de `DBSHIELD_MYSQL_CONFIG`)

| Clave | Por defecto | Qué hace |
|---|---|---|
| `mode` | `block` | `block` rechaza la sentencia; `detect` solo avisa |
| `exempt_users` | `root, mysql.session, mysql.sys, mysql.infoschema` | Usuarios que no se revisan (migraciones, DBA). La aplicación debe usar otro |
| `events_dir` | `/var/lib/mysql-files/dbshield_events` | Cola de alertas (dueño `mysql`) |
| `control_url` / `agent_key` | vacío | Panel y clave de esta base |
| `control_ca_file` | vacío | CA propia del panel (opcional) |

La configuración se lee al instalar o al arrancar el servidor. Para aplicar cambios, hay que
desinstalar y volver a instalar el plugin.

## Límites

- **Solo MySQL 8.0 y 8.4 en Linux x86-64 con glibc 2.34 o superior.** Ese es el entorno de
  las imágenes oficiales, Ubuntu 22.04+ y RHEL 9. MariaDB no deja abortar consultas desde un
  plugin: ahí la protección es el agente.
- **Las sesiones abiertas antes de `INSTALL PLUGIN` se revisan sin conocer su usuario.** El
  plugin todavía no vio su conexión, así que los usuarios exentos no se respetan en ellas.
  Conviene reconectar la aplicación después de instalarlo.
- **RDS, Aurora y Azure Database for MySQL no permiten plugins propios.** Para esos servicios:
  agente en la nube del usuario y logs del proveedor.

## Probado

MySQL 8.0.46 y 8.4.13 reales:

- Lo legítimo pasa.
- Se bloquean `OR 1=1`, `|| 1=1`, `SLEEP`, `DELETE` sin `WHERE`, `DROP`, el comentario
  ejecutable `/*! */` y la sentencia preparada con `OR 1=1`.
- `root` queda exento.
- Los eventos llegan sin SQL.
- `UNINSTALL` deja el servidor en marcha.
- Los conectores de Python (puro y en C) funcionan con sentencias preparadas.
