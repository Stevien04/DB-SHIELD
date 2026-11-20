"""Pruebas del endpoint interno Prometheus sin dependencias adicionales."""
import asyncio
import unittest
from metrics import ProxyMetrics, RULES


class ProxyMetricsTest(unittest.TestCase):
    def setUp(self):
        self.metrics = ProxyMetrics()

    def test_counts_allowed_and_blocked(self):
        self.metrics.inspect()
        self.metrics.inspect('SQL_INVALIDO')
        self.metrics.inspect('SQL_INVALIDO')
        data = self.metrics.render().decode()
        self.assertIn('dbshield_proxy_queries_total{decision="allowed"} 1\n', data)
        self.assertIn('dbshield_proxy_queries_total{decision="blocked"} 2\n', data)
        self.assertIn('dbshield_proxy_blocked_queries_total{rule="SQL_INVALIDO"} 2\n', data)

    def test_initial_metrics_are_zero_and_gauges_are_current(self):
        self.metrics.active_clients = lambda: 2
        self.metrics.active_routes = lambda: 3
        data = self.metrics.render().decode()
        self.assertIn('dbshield_proxy_queries_total{decision="blocked"} 0', data)
        self.assertIn('dbshield_proxy_active_clients 2\n', data)
        self.assertIn('dbshield_proxy_active_routes 3\n', data)
        self.assertEqual(len(RULES), 11)

    def test_untrusted_rule_is_collapsed_to_fixed_label(self):
        dangerous = 'SQL_INJECTED"} 999\nprivate_token=abc'
        self.metrics.inspect(dangerous)
        data = self.metrics.render().decode()
        self.assertNotIn(dangerous, data)
        self.assertNotIn('private_token', data)
        self.assertIn('dbshield_proxy_blocked_queries_total{rule="OTRA"} 1\n', data)


class ProxyMetricsHTTPTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.metrics = ProxyMetrics()
        self.server = await asyncio.start_server(self.metrics.http_handler, '127.0.0.1', 0)
        self.port = self.server.sockets[0].getsockname()[1]

    async def asyncTearDown(self):
        self.server.close()
        await self.server.wait_closed()

    async def request(self, request):
        reader, writer = await asyncio.open_connection('127.0.0.1', self.port)
        writer.write(request)
        await writer.drain()
        body = await asyncio.wait_for(reader.read(), 4)
        writer.close()
        await writer.wait_closed()
        return body

    async def test_scrape_returns_prometheus_text(self):
        response = await self.request(b'GET /metrics HTTP/1.1\r\nHost: localhost\r\n\r\n')
        head, body = response.split(b'\r\n\r\n', 1)
        self.assertIn(b'HTTP/1.1 200 OK', head)
        self.assertIn(b'text/plain; version=0.0.4', head)
        self.assertIn(f'Content-Length: {len(body)}'.encode(), head)
        self.assertIn(b'dbshield_proxy_queries_total', body)

    async def test_unrecognized_route_never_exposes_metrics(self):
        response = await self.request(b'GET / HTTP/1.1\r\nHost: localhost\r\n\r\n')
        self.assertIn(b'404 Not Found', response)
        self.assertNotIn(b'dbshield_proxy_queries_total', response)

    async def test_invalid_request_is_rejected(self):
        response = await self.request(b'nothttp\r\n')
        self.assertIn(b'400 Bad Request', response)


if __name__ == '__main__':
    unittest.main()
