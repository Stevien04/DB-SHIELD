#!/usr/bin/env python3
"""Diagnóstico no destructivo de Grafana/Prometheus/DB-Shield en Docker Compose.

Ejecutar desde cualquier directorio con Python 3.9+ y Docker Compose v2.
No imprime contraseñas, consultas SQL ni identidades de clientes.
"""
import argparse
import json
from pathlib import Path
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]


def run(compose_file, args):
    return subprocess.run(
        ["docker", "compose", "-f", str(compose_file), *args],
        cwd=ROOT, text=True, capture_output=True, timeout=35, check=False
    )


def fetch_from_proxy(compose_file, url):
    code = (
        "import urllib.request,sys; "
        "r=urllib.request.urlopen(sys.argv[1],timeout=7); "
        "print(r.read().decode('utf-8'))"
    )
    result = run(compose_file, ["exec", "-T", "sql-proxy", "python", "-c", code, url])
    if result.returncode:
        raise RuntimeError(result.stderr.strip() or result.stdout.strip())
    return result.stdout


def check(compose_file):
    failures = 0

    def show(ok, description, detail=""):
        nonlocal failures
        print(("[OK] " if ok else "[ERROR] ") + description + (f": {detail}" if detail else ""))
        if not ok:
            failures += 1

    try:
        conf = run(compose_file, ["config", "--quiet"])
        show(conf.returncode == 0, "Docker Compose válido",
             (conf.stderr or conf.stdout).strip()[:280] if conf.returncode else "")
        if conf.returncode:
            return 1
        redis_check = run(compose_file, ["exec", "-T", "redis", "sh", "-c",
                                         'REDISCLI_AUTH="$REDIS_PASSWORD" redis-cli ping'])
        show(redis_check.returncode == 0 and redis_check.stdout.strip() == "PONG",
             "Redis disponible dentro de Docker (autenticado)")
        proxy = fetch_from_proxy(compose_file, "http://127.0.0.1:9102/metrics")
        show("dbshield_proxy_queries_total" in proxy, "Métricas SQL del proxy disponibles")
        backend = fetch_from_proxy(compose_file, "http://backend:9091/actuator/prometheus")
        show("jvm_memory_used_bytes" in backend, "Métricas JVM de Spring Boot disponibles")
        show("dbshield_audit_records" in backend, "Métrica de auditoría persistida disponible")
        targets = json.loads(fetch_from_proxy(compose_file, "http://prometheus:9090/api/v1/targets"))
        jobs = {}
        for target in targets.get("data", {}).get("activeTargets", []):
            labels = target.get("labels", {})
            if labels.get("job") in ("dbshield-backend", "dbshield-sql-proxy"):
                jobs[labels["job"]] = target.get("health")
        for name in ("dbshield-backend", "dbshield-sql-proxy"):
            show(jobs.get(name) == "up", "Prometheus recolecta " + name, str(jobs.get(name, "SIN TARGET")))
        grafana = json.loads(fetch_from_proxy(compose_file, "http://grafana:3000/api/health"))
        show(grafana.get("database") == "ok", "Grafana responde y accede a su almacenamiento")
    except (FileNotFoundError, subprocess.TimeoutExpired, RuntimeError, OSError,
            ValueError, KeyError) as problem:
        show(False, "No fue posible completar el diagnóstico", str(problem)[:280])
    print("\nResultado: " + ("servicios verificados" if not failures else
                         f"{failures} comprobación(es) sin superar"))
    return 1 if failures else 0


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--compose", default="docker-compose.yml",
                        help="Archivo Compose relativo a la raíz del proyecto")
    opts = parser.parse_args()
    compose_file = ROOT / opts.compose
    if not compose_file.is_file():
        print("No existe el archivo Compose seleccionado", file=sys.stderr)
        return 2
    return check(compose_file)


if __name__ == "__main__":
    sys.exit(main())
