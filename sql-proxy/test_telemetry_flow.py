"""Prueba integrada proxy -> contador -> HTTP, con upstream PostgreSQL simulado.

Valida el transporte y la instrumentacion; el analizador SQL real requiere pglast.
"""
import asyncio
import json
import struct
import sys
import tempfile
import types
import unittest
from pathlib import Path
from unittest.mock import patch

from metrics import ProxyMetrics

# Simular SOLO la regla de política: no requiere pglast en el entorno de pruebas.
fake_policy = types.ModuleType('policy')
fake_policy.inspect_sql = lambda sql: 'OPERACION_NO_PERMITIDA' if sql.startswith('DROP') else None
with patch.dict(sys.modules, {'policy': fake_policy}):
    import proxy


def packet(kind, payload):
    return kind + struct.pack('!I', len(payload) + 4) + payload


async def read_frame(reader):
    kind = await reader.readexactly(1)
    size = struct.unpack('!I', await reader.readexactly(4))[0]
    return kind, await reader.readexactly(size - 4)


class ProxyMetricsFlowTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.events_orig = proxy.EVENTS
        self.upstream_host_orig, self.upstream_port_orig = proxy.UPSTREAM, proxy.UPSTREAM_PORT
        self.metric_orig = proxy.METRICS
        proxy.EVENTS = Path(self.temp.name)
        proxy.METRICS = ProxyMetrics()
        proxy.METRICS.active_clients = lambda: proxy.CLIENTS
        proxy.METRICS.active_routes = lambda: len(proxy.ROUTES)
        proxy.UPSTREAM = '127.0.0.1'
        self.upstream = await asyncio.start_server(self.pg_mock, '127.0.0.1', 0)
        proxy.UPSTREAM_PORT = self.upstream.sockets[0].getsockname()[1]
        self.proxy_server = await asyncio.start_server(proxy.serve, '127.0.0.1', 0)
        self.metrics_server = await asyncio.start_server(proxy.METRICS.http_handler, '127.0.0.1', 0)

    async def asyncTearDown(self):
        for server in (self.metrics_server, self.proxy_server, self.upstream):
            server.close()
            await server.wait_closed()
        proxy.EVENTS = self.events_orig
        proxy.UPSTREAM, proxy.UPSTREAM_PORT = self.upstream_host_orig, self.upstream_port_orig
        proxy.METRICS = self.metric_orig
        self.temp.cleanup()

    async def pg_mock(self, reader, writer):
        try:
            length = struct.unpack('!I', await reader.readexactly(4))[0]
            await reader.readexactly(length - 4)
            writer.write(packet(b'R', struct.pack('!I', 0)) + packet(b'Z', b'I'))
            await writer.drain()
            while True:
                kind, body = await read_frame(reader)
                if kind == b'X':
                    return
                if kind == b'Q':
                    if body.startswith(b'DBSHIELD BLOCKED POLICY'):
                        writer.write(packet(b'E', b'SERROR\x00C42601\x00Mblocked\x00\x00'))
                    else:
                        writer.write(packet(b'C', b'SELECT 1\x00'))
                    writer.write(packet(b'Z', b'I'))
                    await writer.drain()
        except (ConnectionError, asyncio.IncompleteReadError):
            pass
        finally:
            writer.close()

    async def test_allowed_and_blocked_queries_increment_real_proxy_metrics(self):
        reader, writer = await asyncio.open_connection('127.0.0.1', self.proxy_server.sockets[0].getsockname()[1])
        options = b'user\x00tester\x00database\x00sandbox\x00\x00'
        startup = struct.pack('!I', 196608) + options
        writer.write(struct.pack('!I', len(startup)+4) + startup)
        await writer.drain()
        self.assertEqual((await asyncio.wait_for(read_frame(reader), 3))[0], b'R')
        self.assertEqual((await asyncio.wait_for(read_frame(reader), 3))[0], b'Z')

        writer.write(packet(b'Q', b'SELECT 1\x00'))
        await writer.drain()
        self.assertEqual((await asyncio.wait_for(read_frame(reader), 3))[0], b'C')
        self.assertEqual((await asyncio.wait_for(read_frame(reader), 3))[0], b'Z')

        writer.write(packet(b'Q', b'DROP TABLE sandbox\x00'))
        await writer.drain()
        self.assertEqual((await asyncio.wait_for(read_frame(reader), 3))[0], b'E')
        self.assertEqual((await asyncio.wait_for(read_frame(reader), 3))[0], b'Z')

        self.assertEqual(proxy.METRICS.allowed, 1)
        self.assertEqual(proxy.METRICS.blocked, 1)
        log = (proxy.EVENTS/'blocked.jsonl').read_text()
        self.assertEqual(json.loads(log)['rule'], 'OPERACION_NO_PERMITIDA')
        self.assertNotIn('DROP TABLE', log)
        queued = [json.loads(p.read_text()) for p in (proxy.EVENTS/'pending-history').glob('*.json')]
        self.assertEqual({'allowed', 'blocked'}, {e['decision'] for e in queued})
        self.assertEqual(2, len(queued))
        self.assertTrue(all('query' not in e and 'password' not in e for e in queued))

        mr, mw = await asyncio.open_connection('127.0.0.1', self.metrics_server.sockets[0].getsockname()[1])
        mw.write(b'GET /metrics HTTP/1.1\r\nHost: localhost\r\n\r\n')
        await mw.drain()
        metrics = await asyncio.wait_for(mr.read(), 3)
        mw.close(); await mw.wait_closed()
        self.assertIn(b'dbshield_proxy_queries_total{decision="allowed"} 1', metrics)
        self.assertIn(b'dbshield_proxy_queries_total{decision="blocked"} 1', metrics)
        writer.write(packet(b'X', b''))
        await writer.drain()
        writer.close(); await writer.wait_closed()


if __name__ == '__main__':
    unittest.main()
