#!/usr/bin/env python3
"""
DB-SHIELD: Generador Automatizado de Documentación Técnica para README.md

Escribe en README.md, entre <!-- START_AUTOMATED_DOCS --> y <!-- END_AUTOMATED_DOCS -->:
1. Diccionario de Datos   -> convertido desde "Diccionario de datos - DB-SHIELD.docx"
                             (incluye el modelo entidad-relación lógico y físico)
2. Diagrama de Clases de Arquitectura Hexagonal en Mermaid
3. Diagrama de Componentes en Mermaid
4. Diagrama de Despliegue en Mermaid

Las figuras del documento Word se extraen a docs/diccionario/.
Solo usa la biblioteca estándar de Python (zipfile + expresiones regulares).

Curso: Base de Datos II - Universidad Privada de Tacna
"""

import html
import os
import re
import sys
import zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
README_PATH = os.path.join(ROOT, "README.md")
DICTIONARY_DOCX = os.path.join(ROOT, "Diccionario de datos - DB-SHIELD.docx")
FIGURES_DIR = os.path.join(ROOT, "docs", "diccionario")
FIGURES_URL = "docs/diccionario"

# Heading 1/2/3 del Word se publican debajo del título "### 1. Diccionario de Datos".
HEADING_LEVELS = {"Heading1": "####", "Heading2": "#####", "Heading3": "######"}
CAPTION_RE = re.compile(r"^(Tabla|Figura)\s+\d+$")


# --------------------------------------------------------------------------- lectura del .docx
def _text(xml):
    """Texto visible de un fragmento WordprocessingML (runs, tabulaciones y saltos)."""
    xml = re.sub(r"<w:tab/>", " ", xml)
    xml = re.sub(r"<w:br[^>]*/>", " ", xml)
    parts = re.findall(r"<w:t(?:\s[^>]*)?>([^<]*)</w:t>", xml)
    return re.sub(r"\s+", " ", html.unescape("".join(parts))).strip()


def _cell(text):
    return text.replace("|", "\\|") or " "


def _table(xml):
    rows = []
    for row in re.findall(r"<w:tr\b.*?</w:tr>", xml, re.S):
        rows.append([_cell(_text(cell)) for cell in re.findall(r"<w:tc\b.*?</w:tc>", row, re.S)])
    if not rows:
        return []
    width = max(len(r) for r in rows)
    rows = [r + [" "] * (width - len(r)) for r in rows]
    out = ["| " + " | ".join(rows[0]) + " |", "|" + "---|" * width]
    out += ["| " + " | ".join(r) + " |" for r in rows[1:]]
    return out


def convert_dictionary():
    """Convierte el cuerpo del diccionario (desde el primer Título 1) a Markdown."""
    if not os.path.exists(DICTIONARY_DOCX):
        sys.exit(f"[ERROR] No se encontró {os.path.basename(DICTIONARY_DOCX)} en la raíz del repositorio.")
    with zipfile.ZipFile(DICTIONARY_DOCX) as docx:
        document = docx.read("word/document.xml").decode("utf-8")
        rels = docx.read("word/_rels/document.xml.rels").decode("utf-8")
        media = {rid: target for rid, target in re.findall(r'Id="([^"]+)"[^>]*Target="(media/[^"]+)"', rels)}
        media.update({rid: target for target, rid in re.findall(r'Target="(media/[^"]+)"[^>]*Id="([^"]+)"', rels)})
        body = re.search(r"<w:body>(.*)</w:body>", document, re.S).group(1)
        elements = list(re.finditer(r"<w:(p|tbl)\b[^>]*?(?:/>|>.*?</w:\1>)", body, re.S))
        start = next((i for i, m in enumerate(elements) if 'w:val="Heading1"' in m.group(0)), None)
        if start is None:
            sys.exit("[ERROR] El diccionario no tiene títulos con estilo 'Título 1' (Heading1).")

        out, figures, pending_caption = [], 0, None
        os.makedirs(FIGURES_DIR, exist_ok=True)
        for match in elements[start:]:
            xml = match.group(0)
            if match.group(1) == "tbl":
                out.extend(_table(xml))
                out.append("")
                pending_caption = None
                continue
            style = re.search(r'<w:pStyle w:val="([^"]+)"', xml)
            style = style.group(1) if style else ""
            text = _text(xml)
            images = [media[rid] for rid in re.findall(r'r:embed="([^"]+)"', xml) if rid in media]
            if images:
                for target in images:
                    figures += 1
                    name = f"figura-{figures}{os.path.splitext(target)[1].lower()}"
                    with open(os.path.join(FIGURES_DIR, name), "wb") as handle:
                        handle.write(docx.read("word/" + target))
                    alt = pending_caption or f"Figura {figures}"
                    out += [f"![{alt}]({FIGURES_URL}/{name})", ""]
                pending_caption = None
                continue
            if not text:
                continue
            if style in HEADING_LEVELS:
                out += [f"{HEADING_LEVELS[style]} {text}", ""]
            elif CAPTION_RE.match(text):
                out.append(f"**{text}.**")          # el título de la tabla/figura va en el párrafo siguiente
                pending_caption = ""
            elif pending_caption == "":
                out[-1] += f" *{text}*"
                out.append("")
                pending_caption = text
            elif text.startswith("Nota."):
                out += [f"> *Nota.*{text[len('Nota.'):]}", ""]
            elif "<w:numPr>" in xml:
                out.append(f"- {text}")
            else:
                out += [text, ""]
                pending_caption = None
    return "\n".join(out).strip() + "\n", figures


# --------------------------------------------------------------------------- README
def build_block():
    dictionary, figures = convert_dictionary()
    block = "\n".join([
        "<!-- START_AUTOMATED_DOCS -->",
        "## 📚 Documentación Técnica Integral del Sistema (Generación Automatizada)",
        "",
        "> Sección generada por `scripts/generate_readme_docs.py` (workflow 05) a partir de "
        "`Diccionario de datos - DB-SHIELD.docx`. No la edites a mano: modifica el documento Word "
        "y el workflow actualizará el README.",
        "",
        "---",
        "",
        "### 1. 📖 Diccionario de Datos",
        "",
        dictionary,
        "---",
        "",
        ARCHITECTURE_DIAGRAMS.strip(),
        "<!-- END_AUTOMATED_DOCS -->",
    ])
    return block, figures


def update_readme():
    if not os.path.exists(README_PATH):
        sys.exit(f"[ERROR] {README_PATH} no existe.")
    block, figures = build_block()
    with open(README_PATH, encoding="utf-8") as handle:
        content = handle.read()
    pattern = r"<!-- START_AUTOMATED_DOCS -->.*?<!-- END_AUTOMATED_DOCS -->"
    if re.search(pattern, content, re.DOTALL):
        updated = re.sub(pattern, lambda _: block, content, flags=re.DOTALL)
        print("[*] Reemplazando bloque de documentación en README.md...")
    else:
        updated = content.rstrip() + "\n\n" + block + "\n"
        print("[+] Insertando bloque de documentación técnica en README.md...")
    with open(README_PATH, "w", encoding="utf-8", newline="\n") as handle:
        handle.write(updated)
    tables = block.count("\n|---")
    print(f"[OK] README.md actualizado: diccionario con {tables} tablas y {figures} figura(s) "
          f"en {FIGURES_URL}/, más 3 diagramas de arquitectura.")


# --------------------------------------------------------------------------- diagramas de arquitectura
# Vistas de diseño en Mermaid: clases hexagonales, componentes y despliegue.
ARCHITECTURE_DIAGRAMS = r"""
### 2. 🧩 Diagrama de Clases (Arquitectura Hexagonal)

```mermaid
classDiagram
    direction TB

    package "Domain Layer (Núcleo Puro)" {
        class User {
            +Long id
            +String username
            +String role
            +boolean isActive
            +hasPermission(String action) boolean
        }
        class Threat {
            +Long id
            +String targetDatabase
            +String targetTable
            +String recordIdentifier
            +ThreatType type
            +long quarantineLatencyMs
            +quarantine() void
            +restore() void
        }
        class DamEvent {
            +String query
            +String sourceIp
            +boolean isMalicious
            +long executionDurationMs
        }
        class AuditLog {
            +String previousHash
            +String currentHash
            +calculateHash() String
        }
    }

    package "Application Ports (Puertos)" {
        class ScannerPort {
            <<interface>>
            +scanBlob(byte[] data) ThreatReport
            +scanAst(String sql) AstAnalysis
        }
        class DatabaseAccessPort {
            <<interface>>
            +quarantineRecord(String db, String table, String id) boolean
            +restoreRecord(String db, String table, String id) boolean
        }
        class ThreatManageUseCase {
            <<interface>>
            +mitigateThreat(Threat threat) void
            +verifyIntegrityChain() boolean
        }
    }

    package "Infrastructure Adapters (Adaptadores)" {
        class TikaBlobScannerAdapter {
            +scanBlob(InputStream stream) ThreatReport
        }
        class JSqlParserAstAdapter {
            +scanAst(String sql) AstAnalysis
        }
        class DynamicJdbcAdapter {
            +quarantineRecord(String db, String table, String id) boolean
        }
        class ThreatManageService {
            -ScannerPort scanner
            -DatabaseAccessPort dbPort
            +mitigateThreat(Threat threat) void
        }
    }

    ThreatManageUseCase <|.. ThreatManageService
    ThreatManageService --> ScannerPort
    ThreatManageService --> DatabaseAccessPort
    ScannerPort <|.. TikaBlobScannerAdapter
    ScannerPort <|.. JSqlParserAstAdapter
    DatabaseAccessPort <|.. DynamicJdbcAdapter
    ThreatManageService --> Threat
    ThreatManageService --> AuditLog
```

---

### 3. 🏗️ Diagrama de Componentes del Sistema

```mermaid
flowchart TD
    subgraph Cliente["Navegadores & Clientes SQL"]
        UI["Frontend Web SPA (React + Tailwind)"]
        DBeaver["Clientes DB / DBeaver / Apps"]
    end

    subgraph Perímetro["Capa Perimetral & Balanceo"]
        Nginx["Servidor Nginx Reverse Proxy (SSL/TLS 443)"]
        SQLProxy["DB-Shield SQL Proxy Gateway (Python Asyncio :6543)"]
    end

    subgraph BackendCore["Motor Central DB-Shield (Spring Boot 3)"]
        API["REST Controllers & Auth JWT"]
        HexCore["Servicios de Dominio & Casos de Uso"]
        AST["Parser AST (JSqlParser)"]
        TIKA["Escáner BLOB en Memoria (Apache Tika)"]
        CHAIN["Módulo Bitácora Inmutable (SHA-256)"]
    end

    subgraph Persistencia["Capa de Datos"]
        InternalDB[("PostgreSQL Interno DB-Shield")]
        ClientDBs[("Bases de Datos Clientes (Postgres / MySQL)")]
        Backups[("Almacenamiento S3 Backups")]
    end

    UI -->|HTTPS / REST API| Nginx
    Nginx -->|Reverse Proxy| API
    DBeaver -->|Conexión SQL :6543| SQLProxy
    SQLProxy -->|Inspección y Enrutamiento| ClientDBs
    API --> HexCore
    HexCore --> AST
    HexCore --> TIKA
    HexCore --> CHAIN
    CHAIN --> InternalDB
    HexCore -->|JDBC Cuarentena < 2s| ClientDBs
    InternalDB -.->|Volcados Lógicos GZIP| Backups
```

---

### 4. 🚢 Diagrama de Despliegue de Infraestructura

```mermaid
flowchart TB
    subgraph Internet["Red Pública (Internet)"]
        UserBrowser["Navegador Web del Administrador DBA"]
        ExtApps["Aplicaciones y Clientes Externos"]
    end

    subgraph AWS_Cloud["Nube AWS / Infraestructura Terraform (us-east-1)"]
        subgraph PublicSubnet["Subred Pública (10.0.1.0/24)"]
            subgraph VPS["Instancia EC2 / VPS Ubuntu 22.04 LTS"]
                NginxDocker["Contenedor Docker: Nginx (Puertos 80, 443)"]
                FrontDocker["Contenedor Docker: Frontend SPA (React Vite)"]
                BackDocker["Contenedor Docker: Backend Spring Boot JRE 21 (:8080)"]
                ProxyDocker["Contenedor Docker: SQL Proxy Gateway (:6543)"]
            end
        end

        subgraph PrivateSubnet["Subred Privada de Bases de Datos (10.0.10.0/24)"]
            RDSPostgres[("Instancia Gestionada RDS PostgreSQL (:5432)")]
        end

        subgraph ObjectStorage["Almacenamiento Seguro S3"]
            S3Backup["Bucket S3: Versionado + Cifrado AES-256 (Backups)"]
        end
    end

    UserBrowser -->|HTTPS 443| NginxDocker
    ExtApps -->|SQL Wire :6543| ProxyDocker
    NginxDocker --> FrontDocker
    NginxDocker --> BackDocker
    ProxyDocker --> BackDocker
    BackDocker -->|JDBC Privado 5432| RDSPostgres
    BackDocker -.->|Copia Programada GZIP SHA256| S3Backup
```
"""


if __name__ == "__main__":
    update_readme()
