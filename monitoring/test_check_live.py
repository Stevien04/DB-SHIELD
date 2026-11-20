"""Pruebas del verificador de servicios sin depender de Docker real."""
import contextlib
import io
import json
from pathlib import Path
import unittest
from unittest.mock import patch

from monitoring import check_live


class FakeProcess:
    returncode = 0
    stdout = ""
    stderr = ""


def fake_run(_compose, args):
    if "redis" in args:
        response = FakeProcess()
        response.stdout = "PONG\n"
        return response
    return FakeProcess()


class LiveCheckTests(unittest.TestCase):
    def setUp(self):
        self.compose_file = Path(__file__).resolve().parents[1] / 'docker-compose.yml'

    def test_valid_services_all_pass(self):
        def fake_fetch(_compose, url):
            if '/metrics' in url:
                return 'dbshield_proxy_queries_total{decision="allowed"} 0\n'
            if '/actuator/prometheus' in url:
                return 'jvm_memory_used_bytes 123\ndbshield_audit_records 0\n'
            if '/api/v1/targets' in url:
                return json.dumps({'data': {'activeTargets': [
                    {'labels': {'job': 'dbshield-backend'}, 'health': 'up'},
                    {'labels': {'job': 'dbshield-sql-proxy'}, 'health': 'up'},
                ]}})
            if '/api/health' in url:
                return '{"database":"ok"}'
            raise AssertionError(url)
        with patch.object(check_live, 'run', side_effect=fake_run), \
             patch.object(check_live, 'fetch_from_proxy', side_effect=fake_fetch), \
             contextlib.redirect_stdout(io.StringIO()) as out:
            result = check_live.check(self.compose_file)
        self.assertEqual(result, 0)
        self.assertEqual(out.getvalue().count('[OK]'), 8)

    def test_dropped_prometheus_target_fails_without_disclosing_secrets(self):
        def fake_fetch(_compose, url):
            if '/metrics' in url:
                return 'dbshield_proxy_queries_total{} 0'
            if '/actuator/prometheus' in url:
                return 'jvm_memory_used_bytes 1\ndbshield_audit_records 0'
            if '/api/v1/targets' in url:
                return json.dumps({'data': {'activeTargets': [
                    {'labels': {'job': 'dbshield-backend'}, 'health': 'up'},
                    {'labels': {'job': 'dbshield-sql-proxy'}, 'health': 'down'},
                ]}})
            if '/api/health' in url:
                return '{"database":"ok"}'
            raise AssertionError(url)
        with patch.object(check_live, 'run', side_effect=fake_run), \
             patch.object(check_live, 'fetch_from_proxy', side_effect=fake_fetch), \
             contextlib.redirect_stdout(io.StringIO()) as out:
            result = check_live.check(self.compose_file)
        self.assertEqual(result, 1)
        self.assertIn('[ERROR] Prometheus recolecta dbshield-sql-proxy', out.getvalue())


if __name__ == '__main__':
    unittest.main()
