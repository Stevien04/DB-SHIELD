# DB-SHIELD: Problemática Detallada y Objetivos Medibles

**Asignatura:** Base de Datos II  
**Institución:** Universidad Privada de Tacna - Facultad de Ingeniería (EPIS)  
**Docente:** Mtro. Patrick Cuadros Quiroga  
**Proyecto:** DB-Shield (Antivirus y Firewall Transparente para Gestores de Bases de Datos Relacionales)  
**Integrantes:**  
- Marca Aguilar, Stevie Gerald (2023076802)  
- Rivas Gutierrez, Soanny Geraldine (2023078694)  

---

## 1. Problemática Detallada y Sustentada

### 1.1 Contexto y Antecedentes
En los entornos corporativos contemporáneos, la base de datos relacional (RDBMS) constituye el núcleo donde reside el activo más valioso de cualquier organización: información financiera, registros de identidad personal (PII), transacciones comerciales y registros médicos confidenciales. Tradicionalmente, la seguridad de la información ha adoptado una estrategia perimetral basada en Firewalls de Aplicaciones Web (WAF) y Sistemas de Detección de Intrusos en Red (NIDS/NIPS). 

Sin embargo, los informes internacionales de ciberseguridad (incluyendo los reportes anuales de *Verizon DBIR* y el *OWASP Top 10 for Database*) demuestran que **más del 72% de las brechas de datos críticas ocurren una vez que el atacante o un usuario interno malicioso ya cuenta con acceso a la red interna o credenciales comprometidas**.

### 1.2 Brechas Críticas en los RDBMS Actuales
1. **Inyección SQL de Segunda Orden (Second-Order SQLi) y Evasión por Ofuscación:**  
   Los WAFs convencionales analizan peticiones HTTP perimetrales. Si un atacante inyecta una carga maliciosa que se almacena en estado latente (ej. en un campo de texto, comentario o perfil de usuario) y posteriormente es evaluada o concatenada dinámicamente por un procedimiento almacenado, disparador (trigger) o vista analítica interna, el ataque elude completamente el WAF perimetral.

2. **Cargas Maliciosas Ocultas en Objetos Binarios Grandes (BLOBs / CLOBs):**  
   Las bases de datos modernas almacenan documentos (PDFs, imágenes médicas, adjuntos ZIP, ejecutables, firmas digitales). Los motores tradicionales tratan los campos `BLOB`, `BYTEA` o `LONGBLOB` como flujos de bytes opacos sin inspeccionar su contenido. Un atacante puede almacenar malware activo, scripts ejecutables ofuscados o ransomware camuflado como imagen válida (ataques políglotas o steganografía de magic bytes).

3. **Falta de Trazabilidad e Inmutabilidad Forense en Bitácoras:**  
   Los logs tradicionales de auditoría de los motores de base de datos son almacenados en tablas normales o archivos de texto plano en disco. Un usuario con privilegios de administrador de base de datos (DBA) comprometido o un exploit con escalamiento de privilegios puede ejecutar sentencias `DELETE`, `UPDATE` o truncar tablas de logs para borrar su rastro. No existe una garantía matemática de no repudio ni inmutabilidad.

4. **Latencia Crítica en la Detección y Mitigación (Impacto en el Negocio):**  
   Cuando se detecta una vulnerabilidad o fila sospechosa en los sistemas convencionales, el proceso de aislamiento requiere intervención humana manual o el apagado temporal de la tabla/base de datos completa, causando indisponibilidad del servicio (Downtime no planificado). Se requiere un mecanismo de **cuarentena lógica granular a nivel de tupla** que aísle la fila maliciosa en menos de 2 segundos sin detener las operaciones del resto de usuarios legítimos.

---

## 2. Objetivos del Proyecto

### 2.1 Objetivo General
Desarrollar e implementar **DB-Shield**, una solución integral de seguridad activa y auditoría forense para gestores de bases de datos relacionales (RDBMS), construida bajo Arquitectura Hexagonal y aprovisionada mediante prácticas modernas de DevOps/DevSecOps (Terraform, Liquibase, CI/CD y copias de seguridad verificadas), capaz de interceptar, analizar e intervenir amenazas en tiempo real garantizando continuidad operativa e inmutabilidad de los registros.

### 2.2 Objetivos Específicos y Metas Medibles (Criterios SMART)

| Código | Objetivo Específico | Métrica de Medición (KPI) | Meta Cuantitativa / SLA | Método de Verificación |
|---|---|---|---|---|
| **OE-01** | **Cuarentena en Tiempo Real:** Diseñar e implementar un mecanismo de aislamiento lógico inmediato para registros o transacciones catalogadas como de alto riesgo sin requerir reinicio del motor. | Tiempo de latencia desde la detección hasta la activación del flag `is_quarantined`. | **SLA < 2.0 segundos** (Promedio objetivo: < 850 ms) | Test de rendimiento automatizado en suite `QuarantineTimeTest.java`. |
| **OE-02** | **Inspección Profunda de BLOBs:** Desarrollar un motor de escaneo en memoria que identifique ejecutables camuflados y firmas maliciosas sin escribir archivos temporales en disco. | Tasa de detección de magic-bytes maliciosos y virus en payloads de prueba (EICAR / binarios). | **> 98% de precisión** con **0 lecturas/escrituras en disco físico** de la VM. | `TikaBlobScannerAdapterTest` validando streams de entrada RAM. |
| **OE-03** | **Auditoría Forense Inmutable:** Implementar una bitácora de auditoría basada en encadenamiento criptográfico recursivo SHA-256 (*chained hashing*). | Integridad matemática y detección de manipulación de registros históricos. | **100% de alteraciones no autorizadas detectadas** (0 tolerancias a manipulación de logs). | Algoritmo de verificación forense en `AuditLogServiceTest`. |
| **OE-04** | **Proxy SQL Transparente y Mitigación Perimetral:** Implementar un middleware proxy inverso que analice el Árbol de Sintaxis Abstracta (AST) de cada consulta entrante. | Tasa de intercepción de inyecciones SQL destructivas (`DROP`, `TRUNCATE`, boolean SQLi). | **100% de comandos destructivos no autorizados interceptados** con overhead de red **< 15 ms**. | `test_sql_proxy_vps.py` y pruebas de carga con Locust/JMeter. |
| **OE-05** | **Infraestructura como Código y Automatización:** Aprovisionar la arquitectura en nube mediante Terraform con análisis de seguridad y control financiero preventivo. | Cobertura de tests de infraestructura superados y análisis de costos. | **100% de tests `tfsec`/`tflint` superados** y reporte de estimación presupuestaria con Infracost. | Pipeline automatizado `.github/workflows/terraform.yml`. |
| **OE-06** | **Gestión de Esquemas con Liquibase:** Versionar y desplegar los objetos de la base de datos de manera determinista y con capacidad de rollback. | Ejecución exitosa de cambios y trazabilidad de ejecuciones. | **100% de changesets versionados** con reporte automático de ejecución. | Pipeline automatizado `.github/workflows/liquibase.yml`. |
| **OE-07** | **Estrategia de Backup y Recuperación Ante Desastres:** Automatizar copias de seguridad lógicas con validación de restauración en frío. | Tiempo Objetivo de Recuperación (RTO) y Punto Objetivo de Recuperación (RPO). | **RPO < 15 minutos**, **RTO < 5 minutos**, **100% de backups verificados** con prueba de restauración en seco. | Pipeline programado `.github/workflows/database-backup.yml`. |
| **OE-08** | **Despliegue Continuo y Documentación Técnica:** Automatizar el release, empaquetado y documentación viva del código y del esquema. | Cobertura de documentación técnica en GitHub Pages y README.md actualizado. | **100% de clases, métodos y esquemas documentados** automáticamente. | Pipelines `.github/workflows/generate-docs-readme.yml` y `github-pages.yml`. |

---

## 3. Justificación y Valor para el Negocio
- **Seguridad en Profundidad (Defense in Depth):** DB-Shield no sustituye al firewall de red; se sitúa exactamente en la última línea de defensa: los propios datos y el motor RDBMS.
- **Cumplimiento Normativo (Compliance):** Cumple con los requerimientos de auditoría inmutable de estándares internacionales como PCI-DSS v4.0 (Req. 10), HIPAA Security Rule y la Ley Peruana de Protección de Datos Personales (Ley N° 29733).
- **Eficiencia Financiera:** La detección temprana reduce el costo medio de una fuga de datos corporativa, que según IBM Security supera los USD 4.45 millones por incidente en 2024.
