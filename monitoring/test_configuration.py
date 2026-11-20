"""Pruebas estáticas de consistencia del pipeline de observabilidad."""
import json
from pathlib import Path
import unittest
import xml.etree.ElementTree as ET

try:
    import yaml
except ImportError:
    yaml = None

ROOT = Path(__file__).resolve().parents[1]


class MonitoringConfigurationTest(unittest.TestCase):
    def test_dashboard_has_unique_ids_and_non_overlapping_panels(self):
        d = json.loads((ROOT / 'monitoring/grafana/dashboards/dbshield.json').read_text())
        self.assertEqual(d['uid'], 'dbshield-observabilidad')
        self.assertGreaterEqual(len(d['panels']), 12)
        self.assertEqual(len({p['id'] for p in d['panels']}), len(d['panels']))
        rectangles = []
        for panel in d['panels']:
            x,y,w,h = (panel['gridPos'][k] for k in ('x','y','w','h'))
            self.assertTrue(0 <= x < 24 and 0 < w <= 24-x and h > 0)
            for px,py,pw,ph in rectangles:
                self.assertFalse(x < px+pw and x+w > px and y < py+ph and y+h > py,
                                 f'Panel superpuesto: {panel["title"]}')
            rectangles.append((x,y,w,h))
            self.assertEqual(panel['datasource']['uid'], 'dbshield-prometheus')
        promql = '\n'.join(t['expr'] for p in d['panels'] for t in p['targets'])
        self.assertIn('dbshield_proxy_queries_total', promql)
        self.assertIn('dbshield_proxy_blocked_queries_total', promql)
        self.assertIn('dbshield_audit_records', promql)

    def test_backend_has_actuator_prometheus_dependencies_once(self):
        tree = ET.parse(ROOT / 'backend/pom.xml').getroot()
        namespace = {'m': 'http://maven.apache.org/POM/4.0.0'}
        dependencies = []
        for dep in tree.findall('m:dependencies/m:dependency', namespace):
            node = dep.find('m:artifactId', namespace)
            if node is None:
                node = dep.find('artifactId')
            dependencies.append(node.text)
        for dep in ('spring-boot-starter-actuator', 'micrometer-registry-prometheus', 'mysql-connector-j'):
            self.assertEqual(dependencies.count(dep), 1, dep)

    @unittest.skipUnless(yaml is not None, 'Instala PyYAML para validar YAML')
    def test_compose_and_scrape_configs(self):
        compose = yaml.safe_load((ROOT / 'docker-compose.yml').read_text())
        vps = yaml.safe_load((ROOT / 'deploy-vps-compose.yml').read_text())
        scrape = yaml.safe_load((ROOT / 'monitoring/prometheus/prometheus.yml').read_text())
        jobs = {j['job_name']: j for j in scrape['scrape_configs']}
        self.assertEqual(set(jobs), {'dbshield-backend', 'dbshield-sql-proxy'})
        self.assertEqual(jobs['dbshield-backend']['static_configs'][0]['targets'], ['backend:9091'])
        self.assertEqual(jobs['dbshield-sql-proxy']['static_configs'][0]['targets'], ['sql-proxy:9102'])
        for stack in (compose, vps):
            self.assertTrue({'backend','sql-proxy','prometheus','grafana','internal-db'}.issubset(stack['services']))
            for service in ('prometheus','sql-proxy','backend'):
                ports = stack['services'][service].get('ports', [])
                self.assertFalse(any('9102:' in str(port) or '9091:' in str(port) or '9090:' in str(port) for port in ports))
            grafana = stack['services']['grafana']
            self.assertTrue(any(str(port).startswith('127.0.0.1:3000:') for port in grafana['ports']))
            initializer = stack['services']['proxy-events-init']
            self.assertEqual(initializer['restart'], 'no')
            self.assertIn('chown -R 65532:65532 /events', initializer['command'][-1])
            for service in ('backend', 'sql-proxy'):
                self.assertEqual(stack['services'][service]['depends_on']['proxy-events-init']['condition'],
                                 'service_completed_successfully')
        self.assertIn('metrics.py', (ROOT / 'sql-proxy/Dockerfile').read_text())
        environment = (ROOT / '.env.example').read_text()
        for name in ('DB_PASSWORD=', 'JWT_SECRET=', 'GRAFANA_ADMIN_PASSWORD='):
            self.assertIn(name + '\n', environment)
        for name in ('DB_USER', 'DB_PASSWORD', 'JWT_SECRET'):
            self.assertIn('${' + name + ':?', (ROOT / 'deploy-vps-compose.yml').read_text())

    @unittest.skipUnless(yaml is not None, 'Instala PyYAML para validar YAML')
    def test_grafana_provisioning_matches_dashboard_uid(self):
        datasource = yaml.safe_load((ROOT / 'monitoring/grafana/provisioning/datasources/prometheus.yml').read_text())
        provider = yaml.safe_load((ROOT / 'monitoring/grafana/provisioning/dashboards/providers.yml').read_text())
        self.assertEqual(datasource['datasources'][0]['uid'], 'dbshield-prometheus')
        self.assertEqual(provider['providers'][0]['options']['path'], '/var/lib/grafana/dashboards')


if __name__ == '__main__':
    unittest.main()
