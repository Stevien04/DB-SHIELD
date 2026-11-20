# Guía de Contribuciones y Gobernanza del Proyecto DB-Shield

**Curso:** Base de Datos II  
**Institución:** Universidad Privada de Tacna - EPIS  
**Docente:** Mtro. Patrick Cuadros Quiroga  

---

## 👥 Equipo de Desarrollo y Matriz de Responsabilidad

El desarrollo del proyecto DB-Shield se distribuye de manera equitativa (50% / 50%) conforme a los lineamientos del curso y los criterios de evaluación:

| Integrante | Rol Principal | Módulos y Responsabilidades Asignadas | % Contribución Estimada |
|---|---|---|---|
| **Marca Aguilar, Stevie Gerald** (2023076802) | Arquitecto de Software & Backend Lead | - Arquitectura Hexagonal y Core de Dominio (`backend/domain`).<br>- Adaptadores JDBC y Scanner en Memoria con Apache Tika.<br>- Automatización de Infraestructura con Terraform e Infracost.<br>- Proxy SQL y políticas de intercepción de amenazas en tiempo real.<br>- Documentación Técnica SAD (FD04) y Formato FD01. | **50%** |
| **Rivas Gutierrez, Soanny Geraldine** (2023078694) | DBA & Frontend / DevSecOps Lead | - Interfaz de Usuario y Dashboard interactivo en React/TypeScript.<br>- Esquemas de Base de Datos y Automatización con Liquibase.<br>- Estrategia de Copias de Seguridad y verificación de integridad.<br>- Bitácora de Auditoría Chained Hashing y control de identidades JWT.<br>- Especificación de Requerimientos SRS (FD03) y Formato FD02. | **50%** |

---

## 🌿 Flujo de Trabajo Git (GitFlow Simplificado)

Para garantizar la trazabilidad de las contribuciones en GitHub:
1. **Rama `main`:** Rama de producción estable. Protegida con revisiones y ejecución obligatoria de workflows CI/CD.
2. **Ramas de Funcionalidad (`feature/*`):**
   - `feature/hexagonal-backend-scanner` (Marca Aguilar, Stevie Gerald)
   - `feature/liquibase-schema-migrations` (Rivas Gutierrez, Soanny Geraldine)
   - `feature/terraform-infrastructure-infracost` (Marca Aguilar, Stevie Gerald)
   - `feature/backup-disaster-recovery` (Rivas Gutierrez, Soanny Geraldine)
   - `feature/dashboard-metrics-frontend` (Rivas Gutierrez, Soanny Geraldine)
   - `feature/sql-proxy-threat-interception` (Marca Aguilar, Stevie Gerald)

---

## 📏 Estándares de Commits (Conventional Commits)
Cada commit debe seguir el estándar:
```text
<tipo>(<alcance>): <descripción breve en imperativo>

Ejemplos:
feat(terraform): configure vpc, rds and add infracost workflow
feat(liquibase): add master changelog with users and threats tables
feat(backup): implement automated pg_dump with sha256 checksum and restore test
feat(dashboard): add live health metrics, proxy events and threat sla charts
docs(readme): generate data dictionary and mermaid architecture diagrams
```
