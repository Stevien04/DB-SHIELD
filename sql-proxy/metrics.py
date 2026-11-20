"""Métricas Prometheus internas del proxy PostgreSQL de DB-Shield.

Solo contadores agregados: no expone SQL, identidades, IP ni bases de datos.
"""
import asyncio
from collections import Counter
import time

RULES = (
    "CONSULTA_DEMASIADO_GRANDE", "SQL_INVALIDO", "OPERACION_NO_PERMITIDA",
    "ESCRITURA_SIN_FILTRO", "ESCRITURA_CATALOGO_NO_PERMITIDA",
    "CREACION_NO_PERMITIDA", "UNION_NO_PERMITIDO", "TAUTOLOGIA_OR",
    "FUNCION_PELIGROSA", "CAMBIO_SEGURIDAD_NO_PERMITIDO", "OTRA",
)


class ProxyMetrics:
    """Contadores de proceso. Prometheus interpreta reinicios mediante rate/increase."""

    def __init__(self):
        self.started_at = time.time()
        self.allowed = 0
        self.blocked = 0
        self.blocked_rules = Counter()
        self.active_clients = lambda: 0
        self.active_routes = lambda: 0

    def inspect(self, reason=None):
        if reason is None:
            self.allowed += 1
        else:
            self.blocked += 1
            self.blocked_rules[reason if reason in RULES else "OTRA"] += 1

    def render(self):
        lines = [
            "# HELP dbshield_proxy_queries_total Consultas SQL inspeccionadas por resultado de politica.",
            "# TYPE dbshield_proxy_queries_total counter",
            f'dbshield_proxy_queries_total{{decision="allowed"}} {self.allowed}',
            f'dbshield_proxy_queries_total{{decision="blocked"}} {self.blocked}',
            "# HELP dbshield_proxy_blocked_queries_total Consultas rechazadas por regla de seguridad.",
            "# TYPE dbshield_proxy_blocked_queries_total counter",
        ]
        for rule in RULES:
            lines.append(f'dbshield_proxy_blocked_queries_total{{rule="{rule}"}} {self.blocked_rules[rule]}')
        lines.extend([
            "# HELP dbshield_proxy_active_clients Clientes conectados al proxy.",
            "# TYPE dbshield_proxy_active_clients gauge",
            f"dbshield_proxy_active_clients {int(self.active_clients())}",
            "# HELP dbshield_proxy_active_routes Rutas externas activas.",
            "# TYPE dbshield_proxy_active_routes gauge",
            f"dbshield_proxy_active_routes {int(self.active_routes())}",
            "# HELP dbshield_proxy_process_start_time_seconds Inicio del proceso proxy (Unix).",
            "# TYPE dbshield_proxy_process_start_time_seconds gauge",
            f"dbshield_proxy_process_start_time_seconds {self.started_at:.3f}",
            "",
        ])
        return "\n".join(lines).encode("utf-8")

    async def http_handler(self, reader, writer):
        """GET /metrics. Exponer solamente en la red Docker, sin mapeo host."""
        try:
            line = await asyncio.wait_for(reader.readline(), timeout=3)
            parts = line.decode("ascii", errors="replace").split()
            if len(parts) != 3 or len(line) > 1024:
                status, content_type, body = "400 Bad Request", "text/plain", b"Bad request\n"
            elif parts[0] == "GET" and parts[1] == "/metrics":
                status, content_type, body = "200 OK", "text/plain; version=0.0.4; charset=utf-8", self.render()
            else:
                status, content_type, body = "404 Not Found", "text/plain", b"Not found\n"
            response = (f"HTTP/1.1 {status}\r\nContent-Type: {content_type}\r\n"
                        f"Content-Length: {len(body)}\r\nConnection: close\r\n\r\n").encode("ascii")
            writer.write(response + body)
            await writer.drain()
        except (asyncio.TimeoutError, ConnectionError, UnicodeError, ValueError, OSError):
            pass
        finally:
            writer.close()
            try:
                await writer.wait_closed()
            except (ConnectionError, OSError):
                pass
