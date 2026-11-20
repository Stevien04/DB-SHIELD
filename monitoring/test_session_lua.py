"""Run production Lua scripts against a Redis-compatible test server, never production."""
from pathlib import Path
import time, unittest
try:
    import fakeredis
except ImportError:
    fakeredis = None
ROOT = Path(__file__).resolve().parents[1]
@unittest.skipUnless(fakeredis, "Install monitoring/requirements-test.txt")
class AtomicSessionScriptsTest(unittest.TestCase):
    def setUp(self):
        self.redis = fakeredis.FakeRedis()
        self.scripts = {n: (ROOT/'backend/src/main/resources/redis'/('session-'+n+'.lua')).read_text() for n in ('create','active','list')}
    def run_script(self, name, key, *args):
        return self.redis.eval(self.scripts[name],1,key,*args)
    def test_expiry_does_not_get_shortened_by_a_shorter_session(self):
        now = int(time.time()*1000)
        self.assertEqual(1,self.run_script('create','account','long',now,now+60000))
        self.assertEqual(1,self.run_script('create','account','short',now,now+5000))
        self.assertGreater(self.redis.pttl('account'),55000)
        self.assertEqual(4,len(self.run_script('list','account')))
    def test_revoke_all_has_no_secondary_index_or_orphan(self):
        now=int(time.time()*1000)
        self.run_script('create','account','old',now,now+60000)
        self.redis.delete('account')
        self.assertEqual(0,self.run_script('active','account','old'))
        self.run_script('create','account','new',now,now+60000)
        self.assertEqual([b'new',str(now).encode()+b':'+str(now+60000).encode()],self.run_script('list','account'))
    def test_expired_entries_are_pruned_and_count_is_bounded(self):
        now=int(time.time()*1000)
        self.redis.hset('account','expired',f'{now-200}:{now-100}')
        self.assertEqual([],self.run_script('list','account'))
        for n in range(100): self.assertEqual(1,self.run_script('create','account',str(n),now,now+60000))
        self.assertEqual(-1,self.run_script('create','account','overflow',now,now+60000))
        self.assertEqual(200,len(self.run_script('list','account')))
if __name__=='__main__': unittest.main()
