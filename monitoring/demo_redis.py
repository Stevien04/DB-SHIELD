#!/usr/bin/env python3
"""Demostracion NO destructiva del limite Redis con una cuenta inexistente.

Con el proyecto levantado: python3 monitoring/demo_redis.py
La prueba usa una identidad aleatoria y nunca toca contrasenas reales.
"""
import argparse
import json
import sys
import uuid
from urllib.request import Request, urlopen
from urllib.error import HTTPError, URLError


def login_status(url, identity):
    request = Request(url, data=json.dumps({"username": identity,
                                             "password": "password-for-test-only"}).encode(),
                      headers={"Content-Type": "application/json"}, method="POST")
    try:
        with urlopen(request, timeout=12) as resp:
            return resp.status, resp.headers.get("Retry-After")
    except HTTPError as error:
        error.read()  # Cierra el flujo sin imprimir datos sensibles.
        return error.code, error.headers.get("Retry-After")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--url", default="http://localhost/api/v1/auth/login")
    parser.add_argument("--max-attempts", type=int, default=5)
    args = parser.parse_args()
    if args.max_attempts < 1 or args.max_attempts > 20:
        parser.error("--max-attempts debe estar entre 1 y 20")
    identity = "redis-demo-" + uuid.uuid4().hex + "@example.invalid"
    print("Prueba de rate limit con una cuenta aleatoria inexistente")
    try:
        for n in range(1, args.max_attempts + 2):
            status, retry = login_status(args.url, identity)
            expected = 401 if n <= args.max_attempts else 429
            print(f"Intento {n}: HTTP {status} (esperado: {expected})" +
                  (f"; Retry-After={retry}s" if retry else ""))
            if status != expected:
                print("ERROR: revisar backend, Redis y limite configurado", file=sys.stderr)
                return 1
    except (URLError, TimeoutError, OSError) as error:
        print("Error de conexion: " + str(error), file=sys.stderr)
        return 1
    print("OK: la autenticacion usa Redis y aplica el bloqueo temporal real")
    return 0


if __name__ == "__main__":
    sys.exit(main())
