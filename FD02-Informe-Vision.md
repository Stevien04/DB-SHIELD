UNIVERSIDAD PRIVADA DE TACNA

FACULTAD DE INGENIERÍA

Escuela Profesional de Ingeniería de Sistemas

DB-SHIELD

Curso: BASE DE DATOS II

Docente: Mtro. Patrick Cuadros Quiroga

Integrantes:

Marca Aguilar, Stevie Gerald(2023076802)

Rivas Gutierrez, Soanny Geraldine                       (2023078694)

Tacna – Perú

2026

Sistema DB-SHIELD

Versión 1.0

CONTROL DE VERSIONES

Versión

Hecha por

Revisada por

Aprobada por

Fecha

Motivo

1.0

UDHR

26/08/2026

Versión Original

ÍNDICE GENERAL

1.Introducción1

1.1Propósito1

1.2Alcance1

1.3Definiciones, Siglas y Abreviaturas1

1.4Referencias1

1.5Visión General1

2.Posicionamiento1

2.1Oportunidad de negocio1

2.2Definición del problema2

3.Descripción de los interesados y usuarios3

3.1Resumen de los interesados3

3.2Resumen de los usuarios3

3.3Entorno de usuario4

3.4Perfiles de los interesados4

3.5Perfiles de los Usuarios4

3.6Necesidades de los interesados y usuarios6

4.Vista General del Producto7

4.1Perspectiva del producto7

4.2Resumen de capacidades8

4.3Suposiciones y dependencias8

4.4Costos y precios9

4.5Licenciamiento e instalación9

5.Características del producto9

6.Restricciones10

7.Rangos de calidad10

8.Precedencia y Prioridad10

9.Otros requerimientos del producto10

b) Estándares legales32

c) Estándares de comunicación37

d) Estándares de cumplimiento de la plataforma42

e) Estándares de calidad y seguridad42

CONCLUSIONES46

RECOMENDACIONES46

BIBLIOGRAFÍA46

WEBGRAFÍA46

1. Introducción

Los sistemas de gestión de bases de datos relacionales (RDBMS) son el núcleo de almacenamiento de las organizaciones modernas, pero estructuralmente carecen de defensas nativas contra amenazas persistentes en su capa interna. Las soluciones de seguridad perimetral y los antivirus tradicionales de endpoint operan a nivel de red o sistema de archivos, resultando "ciegos" ante cargas maliciosas que se empaquetan y ocultan directamente en los campos binarios (BLOBs) o en los metadatos de la base de datos. DB-Shield surge como una solución innovadora de auditoría y detección temprana diseñada para operar desde dentro de la capa de persistencia, cerrando esta brecha crítica de ciberseguridad sin interrumpir la operatividad del negocio.

1.1 Propósito

El propósito de este proyecto es diseñar, desarrollar y validar un sistema automatizado de escaneo y mitigación de amenazas (Antivirus de Base de Datos) denominado DB-Shield. El sistema busca empoderar a los administradores de bases de datos (DBA) y equipos de seguridad (DevSecOps) con una herramienta no invasiva capaz de inspeccionar el almacenamiento interno del RDBMS. Su finalidad es identificar, alertar y aislar lógicamente binarios maliciosos y patrones de inyección latente, garantizando la continuidad del servicio y la preservación forense de los incidentes detectados.

1.2 Alcance

El alcance del proyecto comprende la construcción de un motor de análisis asíncrono desarrollado en Java (JDK 17/21 LTS), diseñado para operar inicialmente sobre los gestores PostgreSQL (v14 o superior) y MySQL (v8.0 o superior).

El proyecto incluye:

Inspección de almacenamiento (BLOB Scanner): Extracción, decodificación y análisis en memoria de flujos binarios y cadenas Base64 mediante cálculo criptográfico (SHA-256) y validación del tipo MIME real (Apache Tika).

Análisis estático de rutinas: Generación de árboles de sintaxis abstracta (AST vía JSqlParser/ANTLR) para auditar procedimientos almacenados, vistas y disparadores en busca de inyecciones persistentes (Second-Order SQLi) y ejecuciones del sistema

Cuarentena lógica: Módulo de mitigación no destructivo que aísla los registros comprometidos mediante marcas de estado (banderas de auditoría) para no afectar la integridad referencial.

Auditoría forense: Generación de alertas y bitácoras de incidentes en tiempo real en formatos estandarizados (JSON/Syslog).

1.3 Definiciones, Siglas y Abreviaturas

ST (Abstract Syntax Tree - Árbol de Sintaxis Abstracta): Representación jerárquica en forma de árbol de la estructura sintáctica del código fuente o sentencias SQL, utilizada para realizar análisis estático e identificar patrones anómalos o llamadas a funciones restringidas.

BLOB (Binary Large Object): Tipo de dato utilizado en sistemas gestores de bases de datos para almacenar objetos binarios de gran tamaño (como ejecutables, imágenes, documentos empaquetados o archivos comprimidos).

CLOB (Character Large Object): Tipo de dato utilizado para almacenar grandes cadenas de texto sin estructurar dentro de una celda de base de datos.

DAM (Database Activity Monitoring): Conjunto de herramientas dedicadas a la captura, análisis y monitorización continua del tráfico y registros de actividad en motores de bases de datos.

DBA (Database Administrator): Administrador de bases de datos; profesional responsable del mantenimiento, integridad, desempeño y seguridad del motor RDBMS.

DevSecOps (Development, Security, and Operations): Paradigma de ingeniería de software que integra prácticas y controles continuos de ciberseguridad a lo largo del ciclo de vida del desarrollo.

EDR (Endpoint Detection and Response): Plataforma de seguridad orientada al monitoreo e inspección de comportamiento y archivos a nivel del sistema operativo en equipos terminales y servidores.

JDBC (Java Database Connectivity): API estándar del ecosistema Java que proporciona mecanismos de conectividad y ejecución de consultas independientes del motor de base de datos relacional.

MIME (Multipurpose Internet Mail Extensions): Estándar de tipificación de formatos de archivo y contenido binario a través de cabeceras de datos (determinado mediante bibliotecas de análisis como Apache Tika).

MVP (Minimum Viable Product - Producto Mínimo Viable): Versión funcional inicial del software que incorpora las características críticas necesarias para validar su utilidad técnica en un entorno de pruebas.

RDBMS (Relational Database Management System): Sistema Gestor de Bases de Datos Relacionales (por ejemplo, PostgreSQL o MySQL) que administra tablas estructuradas basadas en el modelo relacional.

Second-Order SQLi (Inyección SQL de Segundo Orden): Técnica avanzada de ataque donde un payload malicioso es almacenado de forma persistente y desatendida en la base de datos para ser ejecutado con retardo cuando una segunda rutina o consulta lo concatena dinámicamente.

SHA-256 (Secure Hash Algorithm 256-bit): Función criptográfica hash unidireccional estandarizada que genera una firma de longitud fija de 256 bits para verificar la identidad e integridad de un archivo o flujo binario.

WAF (Web Application Firewall): Dispositivo o servicio de seguridad perimetral que inspecciona y filtra el tráfico entrante a nivel de capa de aplicación (HTTP/HTTPS) antes de alcanzar los servidores de backend.

1.4 Referencias

National Institute of Standards and Technology (NIST). (2006). Guide to Integrating Forensic Techniques into Incident Response (NIST Special Publication 800-86). U.S. Department of Commerce.

National Institute of Standards and Technology (NIST). (2020). Security and Privacy Controls for Information Systems and Organizations (NIST Special Publication 800-53 Rev. 5). U.S. Department of Commerce.

Ngo, M. V., Truong-Huu, T., Rabadi, D., Loo, J. Y., & Teo, S. G. (2023). Fast and Efficient Malware Detection with Joint Static and Dynamic Features Through Transfer Learning. Applied Cryptography and Network Security (ACNS), 1–28.

OWASP Foundation. (2021). OWASP Top 10:2021 - The Ten Most Critical Web Application Security Risks (A03:2021 – Injection). Open Web Application Security Project.

Teimoor, R. A. (2021). A Review of Database Security Concepts, Risks, and Problems. UHD Journal of Science and Technology, 5(2), 38–46. https://doi.org/10.21928/uhdjst.v5n2y2021.pp38-46

Verizon. (2024). 2024 Data Breach Investigations Report (DBIR). Verizon Enterprise Solutions.

Yan, L., Li, X., Feng, R., Feng, Z., & Hu, J. (2014). Detection Method of the Second-Order SQL Injection in Web Applications. En S. Liu & Z. Duan (Eds.), Structured Object-Oriented Formal Language and Method (LNCS 8332, pp. 154–165). Springer International Publishing. https://doi.org/10.1007/978-3-319-04915-1_11

1.5 Visión General

2. Posicionamiento

DB-Shield se posiciona como una capa de defensa en profundidad (Defense-in-Depth) especializada y no invasiva, diseñada específicamente para entornos de bases de datos relacionales (RDBMS). Su propuesta de valor radica en operar exactamente donde las herramientas de seguridad perimetral (WAF) y de endpoint (EDR) pierden visibilidad: la capa de persistencia y metadatos. Al fusionar capacidades de análisis heurístico y criptográfico de un antivirus tradicional con el análisis sintáctico de rutinas SQL, DB-Shield actúa como un escudo auditor interno que preserva la integridad de los datos sin comprometer la continuidad del servicio gracias a su mecanismo de cuarentena lógica.

2.1 Oportunidad de negocio

En el panorama actual de la ciberseguridad, las bases de datos relacionales representan el activo más crítico y codiciado de cualquier organización. Sin embargo, existe una brecha de seguridad estructural en el mercado actual:

Punto ciego del almacenamiento: Las aplicaciones modernas permiten a los usuarios subir archivos que terminan empaquetados como BLOBs o cadenas Base64 dentro de la base de datos. Los antivirus tradicionales instalados en el servidor no pueden inspeccionar el interior de un archivo de base de datos (.mdf, .ibd) fila por fila para detectar troyanos o ransomware encapsulados.

Latencia de las amenazas: Los ataques de inyección de segundo orden (Second-Order SQLi) no detonan en la primera petición web (lo que engaña al WAF), sino que se almacenan de forma latente en las tablas y se activan posteriormente, abusando de procedimientos almacenados o privilegios de administrador de forma silenciosa.

Inaccesibilidad de soluciones corporativas: Las herramientas tradicionales de Monitoreo de Actividad de Bases de Datos (DAM), como IBM Guardium o Imperva, son extremadamente costosas, complejas de implementar y, a menudo, no inspeccionan directamente las firmas de malware dentro de campos binarios. Además, las soluciones de endpoint convencionales, al detectar un archivo de base de datos infectado, suelen bloquearlo o borrarlo físicamente, causando la caída total del servicio y la corrupción de la base de datos.

La Oportunidad: DB-Shield capitaliza esta brecha ofreciendo una herramienta modular, accesible y automatizada dirigida a equipos de desarrollo (DevSecOps), administradores de bases de datos (DBA) y pequeñas o medianas empresas (PyMEs).

El modelo de negocio presenta múltiples beneficios comerciales:

Reducción de Costos Operativos: Automatiza la auditoría de rutinas y la detección de binarios anómalos, ahorrando cientos de horas-hombre en análisis forense manual.

Prevención de Pérdidas por Indisponibilidad: Su enfoque de "cuarentena lógica" (marcar registros afectados mediante banderas de auditoría en lugar de borrarlos físicamente) garantiza que la organización nunca sufra tiempos de inactividad (downtime) por falsos positivos o borrados accidentales de los archivos de datos.

Cumplimiento Normativo (Compliance): Proporciona trazabilidad inmediata (logs en JSON/Syslog) para facilitar el cumplimiento de normativas de protección de datos (como la Ley N.º 29733 o el GDPR) y auditorías ISO 27001, convirtiéndose en un complemento altamente comercializable bajo un modelo de licenciamiento B2B o servicio de consultoría de seguridad.

2.2 Definición del problema

Los sistemas de gestión de bases de datos relacionales (RDBMS) constituyen el núcleo de almacenamiento y persistencia de información de las organizaciones modernas (Teimoor, 2021). Sin embargo, la arquitectura de seguridad informática tradicional presenta una brecha estructural profunda sobre los datos en reposo y las rutinas de ejecución interna del motor de base de datos (Azemović & Mušić, 2011; Teimoor, 2021).

El problema central radica en que las soluciones de seguridad convencionales (como Firewalls Perimetrales - WAF y Antivirus/EDR de servidor) carecen de visibilidad y capacidad de inspección dentro de la capa interna de almacenamiento del RDBMS (Teimoor, 2021; Yan et al., 2014). Esta limitación tecnológica desencadena tres vulnerabilidades críticas que comprometen la integridad y disponibilidad de la información:

Invisibilidad ante Inyecciones Persistentes (Second-Order SQLi): Las herramientas perimetrales como los WAF no logran detectar los ataques de segundo orden, ya que la carga maliciosa inicial ingresa de forma aparentemente legítima y se almacena en las tablas (Yan et al., 2014). El código malicioso detona con retardo cuando una segunda consulta o procedimiento interno extrae el dato y construye dinámicamente una sentencia SQL, burlando completamente las defensas de red (Yan et al., 2014).

Almacenamiento Ciego de Malware en BLOBs: Las aplicaciones actuales permiten la carga de archivos que terminan empaquetados como objetos binarios (BLOBs) o cadenas Base64 directamente en las celdas de la base de datos. Los escáneres estáticos y dinámicos tradicionales del sistema operativo no pueden inspeccionar el interior de las tablas relacionales para extraer y verificar firmas criptográficas o heurísticas de este código malicioso en reposo (Ngo et al., 2023; Teimoor, 2021).

Riesgo de Indisponibilidad por Mitigación Destructiva: Cuando un antivirus de endpoint o sistema operativo detecta un patrón anómalo en los archivos físicos que componen la base de datos (por ejemplo, .mdf, .ibd o .log), su comportamiento predeterminado es bloquear o eliminar el archivo completo. Esto provoca la caída total del servicio, la pérdida de continuidad del negocio y la corrupción de la base de datos, lo que dificulta severamente el análisis forense válido y la recuperación de esquemas alterados (Azemović & Mušić, 2011; Teimoor, 2021).

3. Descripción de los interesados y usuarios

Esta sección describe a las partes interesadas (stakeholders) y a los usuarios directos que interactuarán con DB-Shield. Se definen sus perfiles, su entorno de trabajo tecnológico y las necesidades específicas que el sistema debe satisfacer para garantizar una adopción exitosa y la mitigación efectiva de amenazas en las bases de datos.

3.1 Resumen de los interesados

Los interesados son aquellas personas, roles o departamentos que, aunque no operen el sistema diariamente, tienen un interés directo en el éxito, financiamiento, cumplimiento normativo y los resultados estratégicos del proyecto.

Rol / Interesado

Descripción

Responsabilidad Principal frente al Sistema

Gerencia de TI / CISO

Director de Seguridad de la Información o Líder de TI de la organización.

Garantizar la protección de los activos de información, justificar el ROI de la herramienta y asegurar el cumplimiento de normativas (Ley N.º 29733, ISO 27001).

Líder de Arquitectura de Software

Encargado del diseño y estabilidad de la infraestructura tecnológica.

Asegurar que la implementación del sistema no degrade el rendimiento (latencia) del gestor de bases de datos ni interrumpa los servicios en producción.

Auditoría Interna / Oficial de Cumplimiento

Personal encargado de velar por el cumplimiento de políticas y recolección de evidencias.

Consumir los reportes forenses y bitácoras (logs) generados por el sistema para auditorías periódicas y respuesta ante incidentes.

3.2 Resumen de los usuarios

Los usuarios son los profesionales técnicos que configurarán, ejecutarán y gestionarán las operaciones diarias del sistema.

Rol / Usuario

Descripción

Interacción Principal con el Sistema

Administrador de Base de Datos (DBA)

Profesional responsable de la disponibilidad, rendimiento y mantenimiento del motor RDBMS.

Configurar las cadenas de conexión (JDBC), definir los intervalos de escaneo y gestionar el desbloqueo o depuración de registros en cuarentena lógica.

Analista de Ciberseguridad (SOC / DevSecOps)

Especialista encargado de monitorear y neutralizar amenazas activas en la infraestructura.

Analizar las alertas de inyección SQL de segundo orden, examinar los hashes de malware detectados y revisar los árboles de sintaxis abstracta (AST) anómalos.

3.3 Entorno de usuario

DB-Shield está diseñado para operar en entornos de servidores empresariales (backend), sin requerir una interfaz gráfica de usuario (GUI) compleja para su ejecución continua. El entorno de trabajo se caracteriza por:

Plataforma de Ejecución: Servidores basados en distribuciones Linux (Ubuntu/Debian) o Windows Server, ejecutando la Máquina Virtual de Java (JVM 17/21).

Modo de Operación: Ejecución en segundo plano (background daemon o tarea cron programada) operando en modo por lotes (batch) o mediante análisis asíncrono para no bloquear los hilos principales del RDBMS.

Conectividad: Interacción directa y local (o mediante red local segura de alta velocidad - Gigabit Ethernet) con motores PostgreSQL (v14+) o MySQL (v8.0+) vía controladores estándar JDBC.

Salida de Datos (Monitoreo): Los usuarios interactuarán con los resultados del sistema a través de consolas de administración de logs o herramientas SIEM (Security Information and Event Management) que consumen las bitácoras estructuradas en formato JSON o Syslog.

3.4 Perfiles de los interesados

3.4.1 Gerencia de TI / CISO

Nivel Técnico: Alto entendimiento estratégico, medio a nivel de código.

Responsabilidades: Proteger la reputación de la empresa y evitar sanciones legales por pérdida o secuestro de información (Ransomware, fugas de datos).

Criterios de Éxito: El sistema debe detectar vulnerabilidades sin generar falsos positivos que detengan la operación comercial, manteniendo una trazabilidad inmutable de los incidentes.

3.4.2 Líder de Arquitectura / Infraestructura

Nivel Técnico: Experto en topologías de red, integración y despliegue de servicios.

Responsabilidades: Mantener la alta disponibilidad y el escalamiento de los servidores.

Criterios de Éxito: DB-Shield debe ser ligero, consumir recursos de CPU/RAM de forma predecible (mediante streaming de flujos) y no requerir la instalación de agentes a nivel del kernel del sistema operativo.

3.5 Perfiles de los Usuarios

3.5.1 Administrador de Base de Datos (DBA)

Nivel Técnico: Experto en RDBMS, SQL, afinamiento de consultas (tuning) y gestión de almacenamiento.

Funciones en el Sistema:

Configurar credenciales de mínimo privilegio para que DB-Shield acceda a las tablas objetivo.

Monitorear el estado de las banderas de cuarentena lógica.

Determinar si un registro aislado lógicamente debe ser eliminado físicamente o restaurado a su estado original.

3.5.2 Analista de Ciberseguridad (SOC / DevSecOps)

Nivel Técnico: Experto en análisis de malware, flujos de red y respuesta a incidentes.

Funciones en el Sistema:

Analizar las bitácoras forenses generadas por el sistema.

Actualizar las bases de firmas criptográficas (hashes SHA-256) y reglas de detección sintáctica para procedimientos almacenados.

Investigar el origen de las inyecciones de segundo orden detectadas para retroalimentar al equipo de desarrollo de software.

3.6 Necesidades de los interesados y usuarios

La siguiente tabla mapea los problemas actuales de los interesados y usuarios con las soluciones específicas que DB-Shield proveerá:

Necesidad / Problema Identificado

Interesado / Usuario Afectado

Solución Propuesta (Funcionalidad de DB-Shield)

Pérdida de disponibilidad por borrado de archivos: Los antivirus de disco bloquean o borran archivos de base de datos enteros (.mdf) ante sospechas, corrompiendo el sistema.

DBA / Líder de Arquitectura

Cuarentena Lógica: Aislamiento a nivel de registro (marcado con bandera de estado) sin alterar el archivo físico de la base de datos ni romper la integridad referencial.

Invisibilidad ante malware encapsulado: No existe forma de auditar si un usuario legítimo subió un archivo malicioso que se guardó en formato BLOB.

Analista SOC / CISO

Inspección BLOB en Memoria: Extracción vía streaming JDBC, validación MIME (Apache Tika) y contrastación de firmas hash (SHA-256) sin escribir el archivo en disco.

Ataques latentes indetectables: Los Firewalls (WAF) no detectan código malicioso almacenado de forma lícita que luego es concatenado por un disparador (trigger).

Analista SOC

Análisis Estático SQL (AST): Parseo y escaneo de rutinas internas (procedimientos y vistas) buscando inyecciones de segundo orden o llamadas al sistema operativo (xp_cmdshell).

Carencia de evidencia forense estructurada: Las herramientas no dejan un rastro claro para auditorías de cumplimiento (Ley N.º 29733 o ISO 27001).

Auditoría Interna / CISO

Generación de Logs Forenses: Salida estructurada de bitácoras en formato JSON/Syslog detallando qué registro fue analizado, cuándo, y qué amenaza se neutralizó.

Sobrecarga del servidor en horas pico: Los escaneos tradicionales consumen toda la RAM y saturan el disco.

DBA / Líder de Arquitectura

Análisis por Lotes y Streaming: Ejecución configurable en horas de baja demanda y procesamiento de datos por fragmentos (chunks) apoyado en hilos virtuales de Java.

4. Vista General del Producto

DB-Shield es un servicio backend automatizado que actúa como una capa de defensa en profundidad para sistemas gestores de bases de datos relacionales (RDBMS). Su enfoque radica en la inspección de datos en reposo y rutinas internas para mitigar amenazas de manera estructurada, garantizando la continuidad operativa y la integridad de la información del negocio.

4.1 Perspectiva del producto

El software opera de forma desacoplada y no invasiva, conectándose a bases de datos PostgreSQL o MySQL mediante interfaces estándar (JDBC). Complementa las soluciones perimetrales (WAF) y de endpoint (EDR) al enfocarse exclusivamente en la capa de persistencia. Sus capacidades principales incluyen:

Inspección de BLOBs en memoria: Extracción de flujos binarios, validación de tipos MIME reales y cálculo de firmas criptográficas (SHA-256) sin necesidad de escritura temporal en disco.

Análisis estático SQL (AST): Detección de inyecciones de segundo orden (Second-Order SQLi) y llamadas críticas al sistema operativo mediante el parseo de árboles de sintaxis abstracta.

Cuarentena lógica no destructiva: Aislamiento de registros comprometidos utilizando banderas de estado, evitando el borrado físico y protegiendo la integridad referencial.

Auditoría forense: Generación de bitácoras de eventos estructuradas (JSON/Syslog) listas para ser integradas con plataformas de monitoreo SIEM.

4.2 Resumen de capacidades

Para el correcto funcionamiento y despliegue del sistema, se establecen las siguientes condiciones operativas:

Suposiciones: Se asume que el motor de base de datos está accesible a nivel de red y que el sistema contará con credenciales de lectura y escritura de mínimo privilegio (limitadas a los campos de auditoría). Se presupone también que las ventanas de escaneo intensivo podrán programarse en horarios de baja carga transaccional.

Dependencias: El producto depende de un entorno de ejecución Java (JDK 17 o 21 LTS), controladores de conectividad JDBC actualizados para el motor objetivo, y acceso a bases de datos de firmas de malware actualizadas para contrastar las amenazas.

4.3 Suposiciones y dependencias

Para garantizar el correcto funcionamiento, despliegue y evaluación del sistema DB-Shield, se establecen las siguientes condiciones y requisitos técnicos:

Suposiciones

Acceso y Conectividad: Se asume que el servidor donde se aloje DB-Shield tendrá acceso de red continuo y seguro (idealmente en la misma red de área local o VPC) hacia el servidor del motor de base de datos objetivo.

Privilegios de Acceso: La organización proveerá una cuenta de servicio dedicada para el sistema con el principio de mínimo privilegio. Esta cuenta solo tendrá permisos de lectura sobre las tablas a auditar y permisos de actualización (escritura) limitados exclusivamente a los campos o banderas de estado para la cuarentena lógica.

Ventanas de Mantenimiento: Se asume que las políticas de la organización permitirán programar los escaneos profundos (análisis masivo de BLOBs) durante ventanas de horario valle o de baja carga transaccional para optimizar el rendimiento.

Dependencias

Entorno de Ejecución: El sistema depende de la disponibilidad de la Máquina Virtual de Java (JVM) en sus versiones JDK 17 o 21 LTS instalada en el servidor host.

Controladores de Base de Datos: Dependencia estricta de los controladores oficiales JDBC actualizados para los motores objetivo (PostgreSQL Driver o MySQL Connector/J).

Bases de Firmas de Malware: Para la efectividad del módulo criptográfico, el sistema depende de la ingesta y actualización periódica de diccionarios o bases de datos de hashes (SHA-256) de malware conocido (fuentes de inteligencia de amenazas).

4.4 Costos y precios

El modelo económico del proyecto abarca tanto el presupuesto de construcción como la estrategia de comercialización del producto final:

Costos de Desarrollo y Mantenimiento:

La inversión total requerida para la construcción del Producto Mínimo Viable (MVP) durante los 4 meses de desarrollo es de S/ 49,600.00. Este monto incluye infraestructura, operatividad y costos de personal especializado.

Los costos operativos y de mantenimiento mensual posteriores al despliegue se estiman en S/ 1,020.00 (cubriendo infraestructura cloud, soporte y actualización de reglas heurísticas).

Estrategia de Precios (Monetización):

Se plantea un modelo de negocio de tipo Suscripción B2B (Software as a Service / Licenciamiento On-Premise) dirigido a PyMEs, firmas de auditoría y equipos DevSecOps.

El precio se estructurará en niveles (Tiers) basados en el volumen de bases de datos monitoreadas, la frecuencia de las actualizaciones de firmas de seguridad y el nivel de soporte técnico (SLA) requerido por la organización.

4.5 Licenciamiento e instalación

El marco legal de uso y los procedimientos técnicos de despliegue están diseñados para minimizar la fricción en la adopción del producto:

Licenciamiento

Dependencias de Terceros: Todas las librerías y componentes tecnológicos subyacentes (como HikariCP, Apache Tika, JSqlParser) están amparados bajo licencias de código abierto permisivas (principalmente Apache License 2.0 y MIT). Esto garantiza que el proyecto puede compilarse, modificarse y distribuirse comercialmente sin infringir derechos de autor ni generar conflictos de propiedad intelectual.

Licencia del Producto Final: DB-Shield se distribuirá bajo una licencia comercial propietaria que otorga el derecho de uso institucional por suscripción, protegiendo el código fuente central del motor de análisis asíncrono desarrollado por el equipo.

Instalación y Despliegue

Naturaleza No Invasiva: A diferencia de los antivirus tradicionales, DB-Shield no requiere la instalación de agentes complejos a nivel del kernel del sistema operativo ni modificaciones en la arquitectura física del servidor de base de datos.

Formatos de Distribución: El sistema se empaqueta y distribuye de dos formas principales:

Ejecutable Independiente: Un archivo .jar autocontenido (gracias a frameworks como Spring Boot o Micronaut).

Contenedor Estándar: Una imagen de Docker lista para ser orquestada en entornos modernos (como Kubernetes o Docker Compose).

Configuración Rápida: La puesta en marcha requiere únicamente la edición de un archivo de configuración centralizado (ej. application.yml o variables de entorno) donde el administrador define las cadenas de conexión JDBC, las credenciales, el intervalo temporal de los escaneos y la ruta de salida para los registros forenses (logs).

5. Características del producto

DB-Shield se distingue por ofrecer un conjunto de funcionalidades especializadas para la protección de la capa de persistencia en bases de datos relacionales, actuando de forma transparente para las aplicaciones cliente:

Análisis Forense de BLOBs en Memoria: Extracción de flujos binarios y cadenas codificadas en Base64 utilizando streaming JDBC. El sistema calcula firmas criptográficas (SHA-256) y valida el tipo MIME real (mediante Apache Tika) para detectar malware encapsulado sin necesidad de descargar temporalmente los archivos en el disco del servidor.

Auditoría Estática de Rutinas (AST): Capacidad para parsear y construir Árboles de Sintaxis Abstracta (AST) de los procedimientos almacenados, disparadores (triggers) y vistas. Esto permite detectar código malicioso persistente, inyecciones de segundo orden (Second-Order SQLi) y ejecuciones restringidas a nivel de sistema operativo (xp_cmdshell, COPY PROGRAM).

Mitigación por Cuarentena Lógica: Módulo de aislamiento no destructivo. En lugar de borrar físicamente el registro o bloquear el archivo de la base de datos (lo que causaría la caída del sistema), DB-Shield actualiza banderas de estado predefinidas para ocultar lógicamente el registro infectado, manteniendo intacta la integridad referencial.

Operación Asíncrona y Programable: Configuración de escaneos mediante trabajos por lotes (batch) apoyados en hilos virtuales de Java, permitiendo ejecutar revisiones exhaustivas durante ventanas de horario valle para no afectar el rendimiento transaccional del gestor.

Registro Centralizado de Incidentes: Generación automática de bitácoras inmutables y estructuradas en formatos estándar (JSON y Syslog), listas para ser consumidas por herramientas de monitoreo SIEM (Security Information and Event Management) y facilitar auditorías normativas.

6. Restricciones

El desarrollo, despliegue y operación del sistema DB-Shield están sujetos a las siguientes restricciones fundamentales:

6.1 Restricciones Técnicas

Ecosistema de Ejecución: El sistema debe ejecutarse obligatoriamente sobre la Máquina Virtual de Java (JVM) en sus versiones JDK 17 o 21 (LTS), para garantizar la compatibilidad con las librerías criptográficas y el manejo eficiente de hilos virtuales.

Motores de Bases de Datos Soportados: En su primera versión (MVP), el análisis está restringido exclusivamente a gestores de bases de datos relacionales PostgreSQL (v14 o superior) y MySQL (v8.0 o superior). Actualmente no se soporta el escaneo en bases de datos NoSQL (ej. MongoDB, Cassandra) ni motores orientados a grafos.

Arquitectura de Permisos: El software no puede operar como administrador total del sistema (root / sa / postgres). Está restringido a usar credenciales de mínimo privilegio con acceso de lectura a las tablas objetivo y permisos de escritura limitados únicamente a las columnas designadas como banderas de cuarentena.

6.2 Restricciones de Cronograma

Plazo de Ejecución Fijo: El diseño, desarrollo, pruebas y validación del Producto Mínimo Viable (MVP) deben completarse en un plazo estricto de 4 meses.

Entregables Críticos: La integración continua y las pruebas de rendimiento (stress testing sobre el procesamiento de BLOBs) deben estar finalizadas antes del inicio del cuarto mes para garantizar un periodo de estabilización y corrección de errores antes de la entrega final.

6.3 Restricciones de Presupuesto

Tope Financiero: El proyecto cuenta con un presupuesto cerrado de desarrollo valorizado en S/ 49,600.00, el cual será autofinanciado por el equipo de dos integrantes.

Limitación de Licenciamiento Comercial: Para no exceder el presupuesto operativo y de ambiente (fijado en S/ 2,240.00 para la etapa de desarrollo), está estrictamente prohibido depender de librerías propietarias o herramientas de terceros que requieran pagos de licenciamiento costosos. Toda la base tecnológica debe apoyarse en componentes de código abierto con licencias permisivas (Apache 2.0, MIT).

7. Rangos de calidad

Los atributos de calidad definen los criterios bajo los cuales se evaluará el comportamiento del sistema DB-Shield. Estos requisitos no funcionales están alineados con el modelo de calidad de software estándar (ISO/IEC 25010) para garantizar que la solución sea robusta, eficiente y confiable.

7.1 Seguridad

Mínimo Privilegio y Confidencialidad: El sistema opera estrictamente con credenciales de lectura para el escaneo y permisos de escritura limitados a las banderas de cuarentena. No extrae, almacena ni expone información de identificación personal (PII), ya que el análisis de BLOBs se realiza en memoria basándose únicamente en hashes criptográficos.

Integridad Inmutable: Las acciones del escáner (detección, aislamiento y errores) se registran de forma inmutable y estructurada (JSON/Syslog), garantizando la cadena de custodia digital y evitando que un usuario malintencionado pueda borrar sus propios rastros en el motor de base de datos.

7.2 Disponibilidad

Arquitectura Desacoplada: Al operar como un servicio externo (vía JDBC), una eventual falla, reinicio o caída del motor de DB-Shield no afectará en absoluto la disponibilidad, el tiempo de actividad (uptime) ni el procesamiento transaccional del RDBMS protegido.

Continuidad Operativa: El diseño de "cuarentena lógica" garantiza que los servicios y aplicaciones de la organización permanezcan disponibles, ya que no se realizan bloqueos físicos ni eliminaciones directas de los archivos de la base de datos que puedan corromper el sistema.

7.3 Rendimiento

Optimización de Memoria (Streaming): Para evitar el desbordamiento del Heap de la JVM (errores OutOfMemory), el análisis de archivos pesados (BLOBs) se procesa por flujos de fragmentos (chunks), manteniendo un consumo de memoria RAM bajo y predecible.

Ejecución Asíncrona: La arquitectura se apoya en hilos virtuales de Java para ejecutar múltiples análisis sintácticos (AST) de forma concurrente, permitiendo configurar los escaneos en horarios valle para minimizar la carga sobre la CPU y los discos del servidor de base de datos.

7.4 Usabilidad

Configuración Centralizada sin Fricción: El sistema carece de interfaces gráficas complejas; se configura rápidamente mediante un único archivo estandarizado (application.yml) o variables de entorno, lo que facilita su adopción por parte de DBAs y equipos DevSecOps.

Interoperabilidad de Logs: La salida de alertas se formatea en estándares ampliamente aceptados en la industria, lo que permite una integración inmediata ("plug-and-play") con cualquier plataforma SIEM (como Splunk, ELK o Wazuh) sin requerir transformaciones de datos complejas.

7.5 Escalabilidad

Despliegue Contenerizado: El empaquetamiento del sistema en imágenes de Docker permite desplegar instancias de DB-Shield de manera ágil en entornos orquestados (como Kubernetes o Docker Swarm).

Escalado Horizontal Modular: Si el volumen de bases de datos a monitorear crece, la arquitectura sin estado (stateless) del motor de análisis permite levantar múltiples instancias concurrentes del escáner, distribuyendo la carga de trabajo sin requerir rediseños estructurales.

8. Precedencia y Prioridad

La construcción e implementación de DB-Shield sigue un orden estricto basado en la mitigación de riesgos críticos para conformar el Producto Mínimo Viable (MVP). La Alta Prioridad abarca el desarrollo del motor principal: conectividad estable vía JDBC, extracción de flujos binarios (BLOBs) en memoria, cálculo de firmas criptográficas (SHA-256) y el mecanismo de cuarentena lógica. La Media Prioridad contempla el análisis estático avanzado (AST) para detectar inyecciones de segundo orden y la generación de bitácoras estructuradas. Finalmente, la Baja Prioridad se asigna a la creación de paneles de visualización gráfica, delegando esta función a plataformas SIEM de terceros.

9. Otros requerimientos del producto

a) Estándares aplicables

ISO/IEC 25010 e ISO/IEC 27037: El sistema se alinea con el modelo de calidad de software (garantizando eficiencia, mantenibilidad y seguridad) y cumple con las directrices para la preservación inmutable de evidencia digital en la recolección de bitácoras.

b) Estándares legales

Ley N.º 29733 (Perú) y GDPR (UE): Cumplimiento estricto con las normativas de protección de datos personales mediante el principio de privacidad desde el diseño, asegurando que el análisis en memoria no extraiga, persista ni exponga información sensible de usuarios finales.

c) Estándares de comunicación

Protocolo de Acceso a Datos: Uso exclusivo del estándar JDBC (Java Database Connectivity) operando sobre TCP/IP para asegurar una interacción nativa, segura y agnóstica con los motores RDBMS.

Formatos de Intercambio de Eventos: Generación de eventos de seguridad bajo los estándares RFC 5424 (Syslog) y formato de serialización JSON, garantizando la interoperabilidad.

d) Estándares de cumplimiento de la plataforma

Entorno de Ejecución: Conformidad total con las especificaciones de la Java Virtual Machine (JVM) para las versiones LTS (JDK 17 o 21).

Empaquetamiento y Orquestación: Compatibilidad con los estándares OCI (Open Container Initiative) para garantizar que el despliegue del software mediante contenedores Docker sea predecible y replicable.

e) Estándares de calidad y seguridad

OWASP Top 10 (2021): El escaneo sintáctico (AST) mitiga directamente los riesgos de la categoría A03 (Inyección), centrándose en las variantes de inyección SQL persistente.

Criptografía Estándar: Implementación de algoritmos de hashing robustos y estandarizados (Familia SHA-2) para la verificación de integridad y detección de malware.

CONCLUSIONES

En conclusión, DB-Shield se consolida como una solución integral, técnica y financieramente viable que cierra de manera efectiva la brecha de seguridad en la capa de persistencia de los sistemas de bases de datos relacionales (RDBMS). Al emplear una arquitectura no invasiva basada en conectividad JDBC, el sistema logra identificar inyecciones latentes de segundo orden y malware encapsulado en campos binarios (BLOBs) sin degradar el rendimiento transaccional del servidor. Su innovador mecanismo de cuarentena lógica garantiza la continuidad del negocio al aislar las amenazas sin eliminar archivos físicos ni romper la integridad referencial, superando así los riesgos de indisponibilidad de los antivirus tradicionales. Sumado a su alta rentabilidad comercial y su capacidad para generar bitácoras forenses estructuradas, DB-Shield empodera a los equipos técnicos, facilitando la auditoría y el estricto cumplimiento de normativas internacionales de ciberseguridad y protección de datos (como ISO/IEC 27001, GDPR y la Ley N.º 29733) de forma automatizada y segura.

RECOMENDACIONES

Despliegue Gradual en Entornos de Prueba: Se recomienda implementar la primera versión funcional (MVP) en un entorno de staging (pre-producción) antes de su paso a producción. Esto permitirá afinar los intervalos de escaneo por lotes y medir el impacto exacto en el rendimiento durante ventanas de alta carga transaccional.

Actualización Continua de Firmas: Para mantener la eficacia del módulo de detección de BLOBs, es imperativo establecer un proceso automatizado (o integraciones con APIs de inteligencia de amenazas) que actualice periódicamente la base de firmas criptográficas (SHA-256) de malware conocido.

Capacitación del Personal Técnico (DBA y SOC): Aunque el sistema no requiere configuraciones complejas, se sugiere brindar sesiones de capacitación conjuntas a los administradores de bases de datos y analistas de ciberseguridad. Esto asegurará una correcta interpretación de las bitácoras forenses y una respuesta ágil ante los registros puestos en cuarentena lógica.

Expansión Futura del Alcance (Roadmap): Para versiones posteriores al MVP, se recomienda investigar la viabilidad de adaptar los motores de análisis y extracción para dar soporte a bases de datos NoSQL (como MongoDB o Cassandra), ampliando así el mercado objetivo hacia arquitecturas de software más modernas.

BIBLIOGRAFÍA

WEBGRAFÍA
