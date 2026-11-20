"""Pruebas estructurales del registro revocable y cachÃ© de auditorÃ­a.

No sustituyen las pruebas Java ni el despliegue con Docker.
"""
from pathlib import Path
import unittest, json, xml.etree.ElementTree as ET
try:
    import yaml
except ImportError:
    yaml = None

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / 'backend/src/main/java/com/dbshield'

class SessionCacheConfigurationTest(unittest.TestCase):
    def test_jwt_uses_server_side_session_registry(self):
        code = (JAVA/'infrastructure/security/JwtService.java').read_text()
        self.assertIn('UUID.randomUUID()', code)
        self.assertIn('.id(id)', code)
        self.assertIn('sessions.create(', code)
        self.assertIn('sessions.isActive(', code)
        self.assertIn('parseSignedClaims', code)
        filt = (JAVA/'infrastructure/security/JwtRequestFilter.java').read_text()
        self.assertIn('path.equals("/api/v1/auth/login")', filt)
        self.assertNotIn('startsWith("/api/v1/auth/")', filt)
        self.assertIn('SessionStoreUnavailableException', filt)

    def test_auth_routes_are_not_permit_all(self):
        s = (JAVA/'infrastructure/security/SecurityConfig.java').read_text()
        self.assertIn('.requestMatchers("/api/v1/auth/**").authenticated()', s)
        self.assertNotIn('.requestMatchers("/api/v1/auth/**").permitAll()', s)
        for uri in ('/logout', '/logout-all', '/sessions'):
            self.assertIn(uri, (JAVA/'infrastructure/adapter/in/web/controller/SessionController.java').read_text())

    def test_redis_sessions_are_ttl_based_and_user_scoped(self):
        s = (JAVA/'infrastructure/security/RedisSessionRegistry.java').read_text()
        self.assertIn('SHA-256', s)
        self.assertIn('redis.delete(key(username))', s)
        self.assertNotIn('toLowerCase', s)
        self.assertNotIn('opsForSet', s)
        lua = (ROOT/'backend/src/main/resources/redis/session-create.lua').read_text()
        self.assertIn("redis.call('PEXPIRE'", lua)
        self.assertIn("redis.call('HSET'", lua)

    def test_cache_has_ttl_and_only_summarizes_audits(self):
        c = (JAVA/'infrastructure/config/RedisCacheConfig.java').read_text()
        self.assertIn('Duration.ofSeconds(30)', c)
        self.assertIn('"dbshield:cache:v1:"', c)
        service = (JAVA/'infrastructure/service/AuditSummaryService.java').read_text()
        self.assertIn('@Cacheable(cacheNames = "audit-summary"', service)
        self.assertIn('audits.count()', service)
        self.assertNotIn('findAll()', service)
        pom = ET.parse(ROOT/'backend/pom.xml').getroot()
        ns = {'m':'http://maven.apache.org/POM/4.0.0'}
        names = [next((z.text for z in x if z.tag.split('}')[-1] == 'artifactId'), '') for x in pom.findall('m:dependencies/m:dependency', ns)]
        self.assertEqual(names.count('spring-boot-starter-cache'), 1)

    def test_frontend_session_routes_and_logout_revocation(self):
        app = (ROOT/'frontend/src/App.tsx').read_text()
        self.assertIn('path="sessions"', app)
        auth = (ROOT/'frontend/src/context/AuthContext.tsx').read_text()
        self.assertIn("await api.post('/auth/logout'", auth)
        self.assertIn('Authorization: `Bearer ${previousToken}`', auth)
        ui = (ROOT/'frontend/src/pages/Sessions.tsx').read_text()
        for phrase in ('/auth/sessions','/auth/logout-all','/audit-log/summary'):
            self.assertIn(phrase, ui)

    @unittest.skipUnless(yaml is not None, 'PyYAML necesario')
    def test_yaml_and_grafana_panels_are_valid(self):
        config = yaml.safe_load((ROOT/'backend/src/main/resources/application.yml').read_text())
        self.assertEqual(config['dbshield']['redis']['enabled'], '${DBSHIELD_REDIS_ENABLED:false}')
        self.assertIn('cors', config['dbshield'])
        panels = json.loads((ROOT/'monitoring/grafana/dashboards/dbshield.json').read_text())['panels']
        self.assertEqual(len(panels), 20)
        self.assertEqual(len({p['id'] for p in panels}), 20)
        self.assertIn('dbshield_cache_audit_summary_db_reads_total', panels[-2]['targets'][0]['expr'])

if __name__ == '__main__': unittest.main()
