#!/usr/bin/env python3
"""Comprobación de sesiones y caché con una cuenta existente; sin guardar claves/token.

El usuario escribe la contraseña por consola. Requiere Docker DB-Shield levantado.
Cierra solamente la sesión creada por esta prueba (no otras sesiones).
"""
import argparse
import getpass
import json
import sys
from urllib.request import Request, urlopen
from urllib.error import HTTPError, URLError


def request(base, path, method='GET', data=None, token=None):
    headers = {'Accept': 'application/json'}
    if data is not None:
        headers['Content-Type'] = 'application/json'
    if token:
        headers['Authorization'] = f'Bearer {token}'
    payload = None if data is None else json.dumps(data).encode()
    query = Request(base + path, data=payload, method=method, headers=headers)
    try:
        with urlopen(query, timeout=10) as res:
            body = res.read(200000)
            return res.status, (json.loads(body) if body else None)
    except HTTPError as err:
        return err.code, None


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--url', default='http://localhost:8080/api/v1',
                        help='Base local API; no introduzcas un dominio de terceros')
    args = parser.parse_args()
    url = args.url.rstrip('/')
    if not (url.startswith('http://localhost:') or url.startswith('http://127.0.0.1:')):
        print('Por seguridad, usa localhost o 127.0.0.1 y SSH túnel si es necesario.', file=sys.stderr)
        return 2
    user = input('Usuario de prueba DB-Shield: ').strip()
    password = getpass.getpass('Contraseña (no aparece ni se guarda): ')
    if not user or not password:
        print('Usuario y contraseña obligatorios')
        return 2
    token = None
    try:
        status, body = request(url, '/auth/login', 'POST', {'username': user, 'password': password})
        password = ''
        if status != 200 or not isinstance(body, dict):
            print(f'[ERROR] No se pudo iniciar sesión (HTTP {status}). No repitas una contraseña incorrecta muchas veces.')
            return 1
        token = body.get('token')
        if not isinstance(token, str):
            print('[ERROR] No se recibió un JWT')
            return 1
        print('[OK] Sesión nueva registrada')
        status, sessions = request(url, '/auth/sessions', token=token)
        if status != 200 or not isinstance(sessions, list) or not sessions:
            print(f'[ERROR] Sesiones no disponibles (HTTP {status})')
            return 1
        print(f'[OK] {len(sessions)} sesión(es) listada(s) para la cuenta')
        if body.get('role') in ('ADMIN_DBA', 'ROLE_ADMIN_DBA'):
            status_a, a = request(url, '/audit-log/summary', token=token)
            status_b, b = request(url, '/audit-log/summary', token=token)
            if status_a == 200 and status_b == 200 and a == b and isinstance(a, dict):
                print('[OK] Dos lecturas del resumen muestran el mismo cálculo (caché de 30s si Redis está activo)')
            else:
                print('[ERROR] Dos consultas del resumen no coinciden o falló la consulta')
                return 1
        status, _ = request(url, '/auth/logout', 'POST', {}, token=token)
        if status != 204:
            print(f'[ERROR] No fue posible revocar la sesión (HTTP {status})')
            return 1
        print('[OK] Sesión cerrada en servidor')
        status, _ = request(url, '/auth/sessions', token=token)
        if status != 401:
            print(f'[ERROR] La sesión revocada sigue aceptándose (HTTP {status})')
            return 1
        print('[OK] Un JWT revocado recibe HTTP 401. Comprobación completa.')
        return 0
    except (URLError, TimeoutError, OSError, ValueError) as err:
        print('[ERROR] No se pudo conectar con la API local; revisa Docker y el puerto 8080')
        return 1


if __name__ == '__main__':
    sys.exit(main())
