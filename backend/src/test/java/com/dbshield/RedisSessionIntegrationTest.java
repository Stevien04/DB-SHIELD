package com.dbshield;
import com.dbshield.infrastructure.security.RedisSessionRegistry;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="TEST_REDIS_PORT",matches="\\d+")
class RedisSessionIntegrationTest {
    LettuceConnectionFactory connection;
    RedisSessionRegistry sessions;
    String user;
    @BeforeEach void connect() {
        connection=new LettuceConnectionFactory("127.0.0.1",Integer.parseInt(System.getenv("TEST_REDIS_PORT")));
        connection.afterPropertiesSet();
        sessions=new RedisSessionRegistry(new StringRedisTemplate(connection));
        user=UUID.randomUUID().toString();
    }
    @AfterEach void close() { sessions.revokeAll(user); sessions.revokeAll(user.toUpperCase()); connection.destroy(); }
    @Test void exactAccountsTtlAndOwnershipAreEnforced() throws Exception {
        long now=System.currentTimeMillis();
        sessions.create(user,"one",now,now+10000);
        sessions.create(user.toUpperCase(),"foreign",now,now+10000);
        assertEquals(1,sessions.list(user).size());
        sessions.revoke(user,"foreign");
        assertTrue(sessions.isActive(user.toUpperCase(),"foreign"));
        sessions.revoke(user,"one");
        assertFalse(sessions.isActive(user,"one"));
        sessions.create(user,"short",now,now+150);
        Thread.sleep(200);
        assertFalse(sessions.isActive(user,"short"));
        assertTrue(sessions.list(user).isEmpty());
    }
    @Test void racingCreateAndRevokeNeverOrphansSessions() throws Exception {
        long now=System.currentTimeMillis();
        try(var pool=Executors.newFixedThreadPool(4)) {
            var tasks=new ArrayList<Future<?>>();
            for(int i=0;i<80;i++) {
                String id="s"+i;
                tasks.add(pool.submit(()->sessions.create(user,id,now,now+60000)));
                if(i%3==0) tasks.add(pool.submit(()->sessions.revokeAll(user)));
            }
            for(var task:tasks) task.get(15,TimeUnit.SECONDS);
        }
        Set<String> listed=new HashSet<>();
        for(var s:sessions.list(user)) listed.add(s.id());
        for(int i=0;i<80;i++) assertEquals(listed.contains("s"+i),sessions.isActive(user,"s"+i));
        sessions.revokeAll(user);
        for(int i=0;i<80;i++) assertFalse(sessions.isActive(user,"s"+i));
    }
}
