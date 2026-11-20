#!/usr/bin/env python3
"""
Genera los reportes del workflow 01 (Terraform) a partir de las salidas REALES de
las herramientas, guardadas en terraform/ci-out/:

  fmt.status, validate.status, test.status   -> código de salida de cada comando
  test.txt                                    -> salida de `terraform test`
  tflint.json                                 -> `tflint --format json`
  tfsec.json                                  -> `tfsec --include-passed --format json`
  plan.json                                   -> `terraform show -json tfplan`
  infracost.json (opcional)                   -> `infracost breakdown --format json`

Escribe reports/terraform-tests-report.md y reports/terraform-cost-report.md.
"""

import glob
import json
import os
import re
import sys
from datetime import datetime, timezone

TF_DIR = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(TF_DIR, "ci-out")
REPORTS = os.path.join(os.path.dirname(TF_DIR), "reports")
HOURS = 730  # horas por mes usadas por AWS e Infracost

# Precios públicos on-demand de AWS en us-east-1 (USD), usados SOLO si no hay
# INFRACOST_API_KEY. Fuente: aws.amazon.com/ec2/pricing, /rds/postgresql/pricing,
# /ebs/pricing, /s3/pricing y /vpc/pricing (IPv4 público).
EC2_HOURLY = {"t3.micro": 0.0104, "t3.small": 0.0208, "t3.medium": 0.0416, "t3.large": 0.0832}
RDS_HOURLY = {"db.t3.micro": 0.018, "db.t3.small": 0.036, "db.t3.medium": 0.072, "db.t3.large": 0.145}
EBS_GP3_GB = 0.08
RDS_GP3_GB = 0.115
S3_STD_GB = 0.023
PUBLIC_IPV4_HOURLY = 0.005
S3_ASSUMED_GB = 50  # supuesto de uso: respaldos almacenados


def read(name, default=""):
    path = os.path.join(OUT, name)
    return open(path, encoding="utf-8", errors="replace").read() if os.path.exists(path) else default


def status(name):
    value = read(name, "1").strip()
    return value == "0"


def load_json(name):
    try:
        return json.loads(read(name) or "null")
    except json.JSONDecodeError:
        return None


def mark(ok):
    return "✅ SUPERADO" if ok else "❌ FALLIDO"


# --------------------------------------------------------------------------- tests
def terraform_test_rows():
    """Cada `run` del archivo .tftest.hcl con su resultado y número de aserciones."""
    output = read("test.txt")
    results = dict(re.findall(r'run "([^"]+)"\.\.\. (pass|fail|skip)', output))
    rows = []
    for path in sorted(glob.glob(os.path.join(TF_DIR, "tests", "*.tftest.hcl"))):
        text = open(path, encoding="utf-8").read()
        blocks = re.split(r'(?m)^run "', text)[1:]
        for block in blocks:
            name = block.split('"', 1)[0]
            asserts = block.count("assert {")
            messages = re.findall(r'error_message\s*=\s*"([^"]+)"', block)
            rows.append((os.path.basename(path), name, asserts, results.get(name, "no ejecutado"), messages))
    summary = re.search(r"(\d+) passed, (\d+) failed(?:, (\d+) skipped)?", output)
    return rows, summary


def tests_report():
    fmt_ok, validate_ok, test_ok = status("fmt.status"), status("validate.status"), status("test.status")
    tflint = load_json("tflint.json") or {}
    tfsec = load_json("tfsec.json") or {}
    plan = load_json("plan.json") or {}
    rows, summary = terraform_test_rows()

    issues = tflint.get("issues") or []
    results = tfsec.get("results") or []
    passed = [r for r in results if r.get("status") == 1]
    failed = [r for r in results if r.get("status") == 0]
    ignored = [r for r in results if r.get("status") == 2]
    changes = plan.get("resource_changes") or []

    test_pass = sum(1 for r in rows if r[3] == "pass")
    asserts_ok = sum(r[2] for r in rows if r[3] == "pass")
    asserts_total = sum(r[2] for r in rows)

    lines = [
        "# 🛡️ Reporte de Tests de Infraestructura Terraform — DB-Shield",
        "",
        f"**Fecha (UTC):** {datetime.now(timezone.utc):%Y-%m-%d %H:%M}  ",
        f"**Commit:** `{os.getenv('GITHUB_SHA', 'local')[:7]}`  ",
        f"**Terraform:** {os.getenv('TF_VERSION', '-')} · proveedor AWS simulado (`mock_provider`) para tests y plan sin credenciales",
        "",
        "## Resumen",
        "",
        "| Prueba | Herramienta | Resultado | Estado |",
        "|---|---|---|:---:|",
        f"| Formato del código | `terraform fmt -check` | {'Sin diferencias' if fmt_ok else 'Hay archivos sin formatear'} | {mark(fmt_ok)} |",
        f"| Sintaxis y tipos | `terraform validate` | {'Configuración válida' if validate_ok else 'Errores de validación'} | {mark(validate_ok)} |",
        f"| Tests de infraestructura | `terraform test` | {test_pass}/{len(rows)} escenarios · {asserts_ok}/{asserts_total} aserciones | {mark(test_ok and test_pass == len(rows))} |",
        f"| Buenas prácticas AWS | TFLint | {len(issues)} hallazgos | {mark(len(issues) == 0)} |",
        f"| Seguridad (CIS/AWS) | tfsec | {len(passed)} superados · {len(failed)} fallidos · {len(ignored)} excepciones documentadas | {mark(len(failed) == 0)} |",
        f"| Plan de ejecución | `terraform plan` | {len(changes)} recursos a crear | {mark(bool(changes))} |",
        "",
        "## Escenarios de `terraform test`",
        "",
        "| Escenario | Aserciones | Estado | Qué verifica |",
        "|---|:---:|:---:|---|",
    ]
    for _, name, asserts, result, messages in rows:
        icon = {"pass": "✅", "fail": "❌"}.get(result, "⏭️")
        lines.append(f"| `{name}` | {asserts} | {icon} {result} | {'<br>'.join(messages)} |")
    if summary:
        lines += ["", f"> `terraform test`: {summary.group(0)}"]

    lines += ["", "## Controles de seguridad tfsec", "", "| Estado | Severidad | Regla | Recurso |", "|:---:|---|---|---|"]
    order = {"CRITICAL": 0, "HIGH": 1, "MEDIUM": 2, "LOW": 3}
    for label, group in (("❌", failed), ("✅", passed), ("📝", ignored)):
        for r in sorted(group, key=lambda x: (order.get(x.get("severity"), 9), x.get("long_id", ""))):
            lines.append(f"| {label} | {r.get('severity', '')} | `{r.get('long_id', '')}` | `{r.get('resource') or '-'}` |")
    lines += ["", "📝 = excepción justificada con comentario `#tfsec:ignore` en `terraform/main.tf`."]

    if issues:
        lines += ["", "## Hallazgos de TFLint", ""]
        for issue in issues:
            lines.append(f"- `{issue.get('rule', {}).get('name')}`: {issue.get('message')}")

    lines += ["", "## Recursos del plan", "", "| Recurso | Acción |", "|---|---|"]
    for change in changes:
        lines.append(f"| `{change['address']}` | {', '.join(change['change']['actions'])} |")
    return "\n".join(lines) + "\n"


# --------------------------------------------------------------------------- costos
def cost_rows_from_plan(plan):
    rows = []
    for change in plan.get("resource_changes") or []:
        after = change["change"].get("after") or {}
        address, kind = change["address"], change["type"]
        if kind == "aws_instance":
            itype = after.get("instance_type")
            if itype in EC2_HOURLY:
                rows.append((address, f"EC2 `{itype}` Linux on-demand", f"{HOURS} h", EC2_HOURLY[itype] * HOURS))
            for disk in after.get("root_block_device") or []:
                size = disk.get("volume_size") or 8
                rows.append((address + " (disco raíz)", f"EBS {disk.get('volume_type', 'gp3')} {size} GB", f"{size} GB-mes", size * EBS_GP3_GB))
            if after.get("associate_public_ip_address"):
                rows.append((address + " (IPv4 pública)", "Dirección IPv4 pública", f"{HOURS} h", PUBLIC_IPV4_HOURLY * HOURS))
        elif kind == "aws_db_instance":
            klass = after.get("instance_class")
            if klass in RDS_HOURLY:
                rows.append((address, f"RDS PostgreSQL `{klass}` Single-AZ", f"{HOURS} h", RDS_HOURLY[klass] * HOURS))
            size = after.get("allocated_storage") or 20
            rows.append((address + " (almacenamiento)", f"RDS {after.get('storage_type', 'gp3')} {size} GB", f"{size} GB-mes", size * RDS_GP3_GB))
        elif kind == "aws_s3_bucket":
            rows.append((address, "S3 Standard (respaldos)", f"{S3_ASSUMED_GB} GB-mes (supuesto)", S3_ASSUMED_GB * S3_STD_GB))
    return rows


def cost_report():
    plan = load_json("plan.json") or {}
    infracost = load_json("infracost.json")
    lines = [
        "# 💰 Reporte de Costos de la Infraestructura — DB-Shield",
        "",
        f"**Fecha (UTC):** {datetime.now(timezone.utc):%Y-%m-%d %H:%M} · **Región:** us-east-1 · **Moneda:** USD",
        "",
    ]
    if infracost and infracost.get("projects"):
        total = float(infracost.get("totalMonthlyCost") or 0)
        lines += [
            "**Fuente:** Infracost (precios oficiales de AWS sobre el plan de Terraform).",
            "",
            "| Recurso | Costo mensual (USD) |",
            "|---|---:|",
        ]
        for project in infracost["projects"]:
            for resource in project.get("breakdown", {}).get("resources", []):
                cost = resource.get("monthlyCost")
                if cost is not None:
                    lines.append(f"| `{resource['name']}` | {float(cost):.2f} |")
        lines += [f"| **Total mensual** | **{total:.2f}** |", f"| **Total anual** | **{total * 12:.2f}** |"]
    else:
        rows = cost_rows_from_plan(plan)
        total = sum(r[3] for r in rows)
        lines += [
            "**Fuente:** estimación calculada sobre los recursos del `terraform plan` con precios públicos "
            "on-demand de AWS (us-east-1). Para el cálculo automático con Infracost configura el secret "
            "`INFRACOST_API_KEY` (cuenta gratuita en infracost.io).",
            "",
            "| Recurso | Configuración (del plan) | Uso mensual | Costo mensual (USD) |",
            "|---|---|---|---:|",
        ]
        for address, desc, usage, cost in rows:
            lines.append(f"| `{address}` | {desc} | {usage} | {cost:.2f} |")
        lines += [
            f"| **Total mensual** | | | **{total:.2f}** |",
            f"| **Total anual** | | | **{total * 12:.2f}** |",
            "",
            "Sin costo directo: VPC, subredes, tablas de rutas, grupos de seguridad, Internet Gateway, "
            "grupo de subredes RDS y configuración del bucket. No incluye transferencia de datos de salida.",
        ]
    lines += [
        "",
        "## Comparación con el despliegue actual",
        "",
        "La aplicación corre hoy en un VPS (8 GB RAM) que ejecuta en contenedores el backend, la base "
        "PostgreSQL 16, Redis, Prometheus, Grafana y el proxy SQL, con despliegue automático (workflow 07).",
    ]
    return "\n".join(lines) + "\n"


def main():
    os.makedirs(REPORTS, exist_ok=True)
    with open(os.path.join(REPORTS, "terraform-tests-report.md"), "w", encoding="utf-8") as handle:
        handle.write(tests_report())
    with open(os.path.join(REPORTS, "terraform-cost-report.md"), "w", encoding="utf-8") as handle:
        handle.write(cost_report())
    print("[OK] reports/terraform-tests-report.md y reports/terraform-cost-report.md generados.")


if __name__ == "__main__":
    sys.exit(main())
