"""Validaciones no destructivas de la integracion Redis en DB-Shield."""
import json
from pathlib import Path
import unittest
import xml.etree.ElementTree as ET

try:
    import yaml
except ImportError:
    yaml = None

ROOT = Path(__file__).resolve().parents[1]


class RedisConfigurationTests(unittest.TestCase):
    @unittest.skipUnless(yaml is not None, 'PyYAML necesario')
    def test_redis_only_internal_and_backend_waits_for_health(self):
        for compose_file in ('docker-compose.yml', 'deploy-vps-compose.yml'):
            with self.subTest(compose_file=compose_file):
                compose = yaml.safe_load((ROOT / compose_file).read_text())
                services = compose['services']
                redis = services['redis']
                backend = services['backend']
                self.assertNotIn('ports', redis)
                self.assertIn('dbshield-net', redis['networks'])
                self.assertIn('redis-data', compose['volumes'])
                self.assertEqual(backend['depends_on']['redis']['condition'], 'service_healthy')
                self.assertIn('requirepass', redis['command'][-1])
                self.assertIn('noeviction', redis['command'][-1])
                self.assertIn('redis-cli ping', str(redis['healthcheck']['test']))
                self.assertIn('${REDIS_PASSWORD:?', (ROOT / compose_file).read_text())
                self.assertIn('DBSHIELD_REDIS_ENABLED', str(backend['environment']))
                self.assertIn('SPRING_DATA_REDIS_HOST', str(backend['environment']))
                self.assertIn('SPRING_DATA_REDIS_PASSWORD', str(backend['environment']))

    def test_maven_dependency_present_once(self):
        pom = ET.parse(ROOT / 'backend/pom.xml').getroot()
        namespace = {'m': 'http://maven.apache.org/POM/4.0.0'}
        names = []
        for dependency in pom.findall('m:dependencies/m:dependency', namespace):
            node = dependency.find('m:artifactId', namespace)
            if node is None:
                node = dependency.find('artifactId')
            names.append(node.text)
        self.assertEqual(names.count('spring-boot-starter-data-redis'), 1)

    @unittest.skipUnless(yaml is not None, 'PyYAML necesario')
    def test_configuration_defaults_and_secrets(self):
        props = yaml.safe_load((ROOT / 'backend/src/main/resources/application.yml').read_text())
        self.assertIn('false', props['dbshield']['redis']['enabled'])
        self.assertIn('5', props['dbshield']['redis']['max-attempts'])
        self.assertIn('600', props['dbshield']['redis']['window-seconds'])
        self.assertIn('600', props['dbshield']['redis']['lock-seconds'])
        text = (ROOT / '.env.example').read_text()
        for entry in ('DB_PASSWORD=', 'JWT_SECRET=', 'REDIS_PASSWORD=', 'GRAFANA_ADMIN_PASSWORD='):
            self.assertIn('\n' + entry + '\n', '\n' + text)
        self.assertFalse((ROOT / '.env').exists(), '.env no debe ir en el ZIP')

    def test_backend_has_real_atomic_lua_and_no_password_in_key(self):
        code = (ROOT / 'backend/src/main/java/com/dbshield/infrastructure/security/RedisLoginAttemptLimiter.java').read_text()
        self.assertIn('redis.call(\'INCR\'', code)
        self.assertIn('redis.call(\'EXPIRE\'', code)
        self.assertIn('redis.call(\'TTL\'', code)
        self.assertIn('redis.execute(reserveScript', code)
        self.assertIn('MessageDigest.getInstance("SHA-256")', code)
        self.assertIn('redis.delete(buildKey(', code)
        controller = (ROOT / 'backend/src/main/java/com/dbshield/infrastructure/adapter/in/web/controller/AuthController.java').read_text()
        self.assertLess(controller.index('loginAttemptLimiter.reserveAttempt'),
                        controller.index('authenticationManager.authenticate'))
        self.assertIn('HttpStatus.TOO_MANY_REQUESTS', controller)
        self.assertIn('HttpStatus.SERVICE_UNAVAILABLE', controller)
        self.assertNotIn('@GetMapping("/fix")', controller)

    def test_frontend_and_grafana_show_blocking(self):
        login = (ROOT / 'frontend/src/pages/Login.tsx').read_text(encoding='utf-8-sig')
        self.assertIn('error.response?.status === 429', login)
        dashboard = json.loads((ROOT / 'monitoring/grafana/dashboards/dbshield.json').read_text())
        self.assertEqual(len(dashboard['panels']), 20)
        self.assertIn('dbshield_auth_logins_total{result="invalid"}',
                      dashboard['panels'][16]['targets'][0]['expr'])
        self.assertIn('dbshield_auth_logins_total{result="blocked"}',
                      dashboard['panels'][17]['targets'][0]['expr'])

    def test_live_checker_includes_redis_and_demo_safe(self):
        monitor = (ROOT / 'monitoring/check_live.py').read_text()
        self.assertIn('Redis disponible dentro de Docker', monitor)
        demo = (ROOT / 'monitoring/demo_redis.py').read_text()
        self.assertIn('uuid.uuid4().hex', demo)
        self.assertIn('example.invalid', demo)
        self.assertIn('expected = 401 if n <= args.max_attempts else 429', demo)


if __name__ == '__main__':
    unittest.main()
