#!/usr/bin/env python3
"""
Genera database/liquibase/changelog-master.xml a partir de las migraciones SQL
versionadas del backend (backend/src/main/resources/db/migration/V<n>__*.sql).

Así Liquibase (workflow 02) y Flyway (arranque del backend en producción) aplican
exactamente el mismo esquema: un changeSet por migración, en orden de versión.

Uso:  python3 database/liquibase/generate_changelog.py          # reescribe el changelog
      python3 database/liquibase/generate_changelog.py --check  # falla si está desactualizado
"""

import glob
import os
import re
import sys
from xml.sax.saxutils import quoteattr

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
MIGRATIONS = "backend/src/main/resources/db/migration"
OUTPUT = os.path.join(ROOT, "database", "liquibase", "changelog-master.xml")
AUTHOR = "Stevie_Marca_Soanny_Rivas"

HEADER = """<?xml version="1.0" encoding="UTF-8"?>
<databaseChangeLog
  xmlns="http://www.liquibase.org/xml/ns/dbchangelog"
  xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
  xsi:schemaLocation="http://www.liquibase.org/xml/ns/dbchangelog
         http://www.liquibase.org/xml/ns/dbchangelog/dbchangelog-4.26.xsd">

  <!-- ===================================================================== -->
  <!-- DB-SHIELD MASTER CHANGELOG                                            -->
  <!-- Curso: Base de Datos II - Universidad Privada de Tacna                -->
  <!--                                                                       -->
  <!-- ARCHIVO GENERADO por database/liquibase/generate_changelog.py:        -->
  <!-- un changeSet por cada migración SQL versionada del backend            -->
  <!-- (backend/src/main/resources/db/migration). No editar a mano.          -->
  <!-- ===================================================================== -->
"""


def migrations():
    files = glob.glob(os.path.join(ROOT, MIGRATIONS, "V*__*.sql"))
    parsed = []
    for path in files:
        name = os.path.basename(path)
        match = re.match(r"V(\d+)__(.+)\.sql$", name)
        if match:
            parsed.append((int(match.group(1)), match.group(2), name))
    return sorted(parsed)


def render():
    out = [HEADER]
    for version, slug, name in migrations():
        description = slug.replace("_", " ")
        out.append(f"""  <changeSet id="V{version}-{slug.replace('_', '-')}" author="{AUTHOR}">
    <comment>{description} (V{version})</comment>
    <sqlFile path={quoteattr(MIGRATIONS + '/' + name)}
             encoding="UTF-8" splitStatements="false" stripComments="false"/>
  </changeSet>
""")
    out.append("</databaseChangeLog>\n")
    return "\n".join(out)


def main():
    content = render()
    current = open(OUTPUT, encoding="utf-8").read() if os.path.exists(OUTPUT) else ""
    if "--check" in sys.argv:
        if current != content:
            sys.exit("[ERROR] changelog-master.xml no coincide con las migraciones. "
                     "Ejecuta: python3 database/liquibase/generate_changelog.py")
        print(f"[OK] changelog-master.xml al día ({len(migrations())} migraciones).")
        return
    with open(OUTPUT, "w", encoding="utf-8", newline="\n") as handle:
        handle.write(content)
    print(f"[OK] changelog-master.xml generado con {len(migrations())} changesets.")


if __name__ == "__main__":
    main()
