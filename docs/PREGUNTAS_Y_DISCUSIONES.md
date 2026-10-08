# 🎯 Balotario Oficial de Resolución de Preguntas y Discusiones Técnicas

**Curso:** Base de Datos II  
**Institución:** Universidad Privada de Tacna - Facultad de Ingeniería (EPIS)  
**Docente:** Mtro. Patrick Cuadros Quiroga  
**Proyecto:** DB-Shield (Antivirus y Firewall Perimetral para Gestores de Bases de Datos Relacionales)  
**Estudiantes:** Marca Aguilar, Stevie Gerald y Rivas Gutierrez, Soanny Geraldine  

---

## 📌 Categoría 1: Arquitectura de Base de Datos y Persistencia

### 1. ¿Por qué se implementó una estrategia de "Cuarentena Lógica" en lugar de mover físicamente los registros infectados a otra tabla o base de datos?
**Respuesta:**  
Mover registros físicamente a otra tabla o base de datos externa rompe de manera inmediata la integridad referencial (llaves foráneas `FOREIGN KEY`) de las bases de datos clientes y exige conocer de antemano el esquema DDL completo de todas las relaciones. Además, la copia física requiere operaciones `INSERT + DELETE` en dos motores distintos, lo que introduce bloqueos de tabla (*table locks*), alta latencia de I/O y riesgo de inconsistencia si falla la red en medio de la transacción.  
La **cuarentena lógica** de DB-Shield utiliza un flag configurable (ej. `is_quarantined = TRUE`) indexado. Es una operación atómica (`UPDATE table SET is_quarantined = TRUE WHERE id = ?`), ejecutada en menos de 850 ms (muy por debajo del SLA < 2.0s), que preserva la integridad referencial mientras que las vistas o consultas de la aplicación cliente simplemente excluyen las tuplas en cuarentena (`WHERE is_quarantined = FALSE`).

### 2. ¿Cómo se asegura que las operaciones de cuarentena cumplan con las propiedades ACID sin provocar bloqueos prolongados?
**Respuesta:**  
La operación de cuarentena se realiza a nivel de tupla (*row-level lock*) gracias al uso del índice sobre la clave primaria o identificador del registro. Se configura el nivel de aislamiento de transacción en `READ COMMITTED` con un timeout estricto de conexión (`queryTimeout = 1.5s`). Al actualizar únicamente la columna de estado, la transacción se confirma (*COMMIT*) en pocos milisegundos, liberando el bloqueo de inmediato y evitando bloqueos en cascada o situaciones de interbloqueo (*deadlocks*).

### 3. ¿Por qué se optó por Liquibase para la automatización de la base de datos en lugar de únicamente scripts SQL sueltos?
**Respuesta:**  
Liquibase proporciona una gestión declarativa y determinista del ciclo de vida de los objetos de base de datos. Controla el historial de ejecuciones a través de las tablas `DATABASECHANGELOG` y `DATABASECHANGELOGLOCK`, asegurando que ningún cambio se ejecute dos veces y garantizando ejecuciones concurrentes seguras. Además, soporta múltiples dialectos (PostgreSQL, MySQL, Oracle) y define etiquetas `<rollback>`, lo que permite revertir cambios de esquema sin pérdida de datos en caso de fallo en el despliegue.

---

## 🔐 Categoría 2: Seguridad, Criptografía y Detección de Amenazas

### 4. ¿En qué se diferencia el "Chained Hashing" de DB-Shield frente a una Blockchain pública o permisionada?
**Respuesta:**  
Una blockchain pública (como Ethereum o Bitcoin) requiere mecanismos de consenso costosos (Proof-of-Work o Proof-of-Stake) y latencias de confirmación de segundos a minutos, lo cual es inaceptable para una base de datos relacional transaccional.  
El *Chained Hashing* de DB-Shield implementa el principio criptográfico subyacente de la blockchain (una cadena de bloques secuencial vinculada recursivamente por hash SHA-256) directamente en la base de datos relacional interna:  
$$\text{CurrentHash}_i = \text{SHA256}(\text{CurrentHash}_{i-1} \parallel \text{Timestamp}_i \parallel \text{User}_i \parallel \text{Action}_i \parallel \text{Details}_i)$$  
Esto proporciona **inmutabilidad matemática y no repudio forense** a la velocidad nativa de inserción en PostgreSQL (microsegundos), sin el costo computacional ni la complejidad de un consenso distribuido.

### 5. ¿Cómo inspecciona DB-Shield los campos binarios (BLOBs) sin escribir archivos temporales en el disco del servidor?
**Respuesta:**  
Escribir archivos temporales en disco (`File.createTempFile()`) introduce un grave vector de vulnerabilidad (ataques de path traversal, retención de malware en el almacenamiento local del host y riesgo de desbordamiento de disco).  
DB-Shield desacopla el flujo de lectura mediante `InputStream` en memoria RAM utilizando Apache Tika. Tika analiza los primeros magic-bytes (cabeceras binarias) del stream y los compara contra firmas conocidas de ejecutables (.exe, .elf, scripts PE, extensiones maliciosas ofuscadas) y calcula el hash criptográfico SHA-256 de los bytes directamente en la memoria JVM sin tocar el disco del host.

### 6. ¿Cómo interviene el Proxy SQL transparente para prevenir inyecciones SQL sin romper las conexiones de los clientes?
**Respuesta:**  
El Proxy SQL opera como un intermediario TCP asíncrono a nivel de socket utilizando la especificación del protocolo de cable (PostgreSQL Wire Protocol / MySQL Wire Protocol). Cuando un cliente (como DBeaver o una aplicación web) envía una consulta, el proxy extrae el payload SQL y lo somete al analizador sintáctico (AST Parser con JSqlParser o expresiones sintácticas regulares). Si la sentencia contiene estructuras maliciosas (`DROP DATABASE`, `OR 1=1`, payloads de subconsultas destructivas no autorizadas), el proxy intercepta la petición, genera un paquete de error SQL estándar con código de seguridad y lo devuelve al cliente sin retransmitirlo al motor de base de datos. De esta forma, la sesión TCP no se desconecta y se protege la base de datos destino con una latencia añadida inferior a 15 ms.

---

## ☁️ Categoría 3: Infraestructura como Código (IaC), Costos y DevOps

### 7. ¿Por qué es fundamental integrar Infracost y tests de seguridad (tfsec) en el pipeline de Terraform?
**Respuesta:**  
En la metodología DevSecOps moderna, la seguridad y el control de costos deben ser preventivos (*Shift-Left*), no reactivos.  
- `tfsec` y `tflint` analizan el código de Terraform antes de cualquier aprovisionamiento real, verificando el cumplimiento de normas de seguridad (cifrado obligatorio de discos EBS con AES-256, RDS en subredes privadas sin IP pública, restricción estricta de Security Groups).  
- `infracost` calcula el impacto presupuestario exacto de cada cambio de infraestructura en dólares antes de hacer el `terraform apply`. Esto evita sorpresas de facturación en la nube (facturas inesperadas por aprovisionar instancias o volúmenes sobredimensionados). En nuestro caso, la arquitectura se optimizó a **$87.94 USD mensuales**.

### 8. ¿Cómo se diseñó la estrategia de Copias de Seguridad para garantizar un RTO < 5 minutos y un RPO < 15 minutos?
**Respuesta:**  
- **RPO (Recovery Point Objective < 15 min):** Se garantiza mediante volcados lógicos programados periódicamente combinados con la retención de registros de transacciones (WAL archiving en PostgreSQL).  
- **RTO (Recovery Time Objective < 5 min):** Se logra mediante scripts automatizados que aplican compresión GZIP en tiempo real durante el volcado y pruebas de restauración en frío (*dry-run restore*). En nuestras pruebas automatizadas, una base de datos operativa de tamaño medio se restaura y valida en menos de 3.5 segundos en un contenedor efímero.

### 9. ¿Cómo se verifica la integridad del archivo de respaldo para garantizar que no esté dañado o corrupto antes de una emergencia?
**Respuesta:**  
El script de respaldo calcula el hash criptográfico SHA-256 inmediatamente después de comprimir el archivo y lo almacena junto al volcado en un archivo `.sha256`. Además, el pipeline ejecuta una **Prueba de Recuperabilidad en Seco (Dry-Run)**: levanta una base de datos temporal, restaura el archivo comprimido, cuenta las tablas y registros restaurados y verifica que la sintaxis no contenga errores. Si la prueba es exitosa, se certifica el respaldo y se sube al almacenamiento seguro S3 con versionado y retención de 30 días.

---

## 🏛️ Categoría 4: Arquitectura de Software y Principios Hexagonales

### 10. ¿Cómo se demuestra que DB-Shield implementa una Arquitectura Hexagonal estricta?
**Respuesta:**  
El núcleo de la aplicación reside en el paquete `domain`, que define las entidades (`User`, `Threat`, `DamEvent`, `AuditLog`) y las interfaces de puertos (`ScannerPort`, `DatabaseAccessPort`, `ThreatManageUseCase`). La capa de dominio está completamente aislada y no contiene ninguna importación de bibliotecas externas como Spring Boot, Hibernate, JDBC o AWS.  
Esta regla de arquitectura no es solo una convención; está validada mediante tests unitarios de arquitectura automatizados con **ArchUnit** (`com.tngtech.archunit`), los cuales fallan la compilación si un desarrollador introduce una dependencia externa dentro de `domain`.
