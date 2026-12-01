package org.example.hotelbooking;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.oracle.OracleContainer;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;

/**
 * Oracle·Redis 컨테이너를 띄워 실제 DB/Redis로 도는 통합 테스트의 부모 클래스. (Docker 필요, 없으면 건너뜀)
 * 컨테이너는 JVM당 한 번만 띄워 모든 통합 테스트가 같이 쓴다. 스키마·공통 데이터는 src/test/resources/schema.sql, seed.sql.
 */
@SpringBootTest(properties = "spring.jpa.show-sql=false")
@Testcontainers(disabledWithoutDocker = true)
public abstract class IntegrationTestSupport {

    static final OracleContainer ORACLE = new OracleContainer("gvenzl/oracle-free:23-slim-faststart")
            .withInitScripts("schema.sql", "seed.sql")
            .withStartupTimeout(Duration.ofMinutes(5)); // 첫 기동은 1분 가까이 걸린다

    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:8.8.4-alpine")
            .withExposedPorts(6379);

    private static final String TEST_JWT_SECRET = Base64.getEncoder()
            .encodeToString("integration-test-only-jwt-signing-key-0123456789".getBytes(StandardCharsets.UTF_8));

    static {
        ORACLE.start();
        REDIS.start();
    }

    // 부하 테스트는 LOAD_REDIS_PORT로 이 컴퓨터에서 직접 실행한 Redis를 쓴다.
    // Docker Desktop(macOS)의 포트 전달은 대량의 캐시 응답을 보내는 중에 수십 초씩 멈춰 측정을 망친다.
    private static final String LOAD_REDIS_PORT = System.getenv("LOAD_REDIS_PORT");

    static String redisHost() {
        return LOAD_REDIS_PORT == null ? REDIS.getHost() : "127.0.0.1";
    }

    static int redisPort() {
        return LOAD_REDIS_PORT == null ? REDIS.getMappedPort(6379) : Integer.parseInt(LOAD_REDIS_PORT);
    }

    @DynamicPropertySource
    static void containerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", ORACLE::getJdbcUrl);
        registry.add("spring.datasource.username", ORACLE::getUsername);
        registry.add("spring.datasource.password", ORACLE::getPassword);
        // 테스트 설정마다 컨텍스트(커넥션 풀)가 캐시에 남으므로, 쉬는 커넥션을 쥐고 있지 않게 해 Oracle 접속 한도를 넘지 않는다
        registry.add("spring.datasource.hikari.minimum-idle", () -> 2);
        registry.add("spring.datasource.hikari.idle-timeout", () -> 10_000);
        // 비밀 설정 파일 없이도 돌아야 한다. 파일이 있어도 아래 값이 우선해 테스트가 실제 키를 쓰지 않는다
        registry.add("jwt.secret", () -> TEST_JWT_SECRET);
        for (String key : new String[]{"kakao.client.id", "spring.mail.username",
                "toss.secret.key", "spring.ai.openai.api-key"}) {
            registry.add(key, () -> "test-value");
        }
        // RedissonConfig가 이 속성을 직접 읽으므로 ServiceConnection 대신 속성으로 넣는다
        registry.add("spring.data.redis.host", IntegrationTestSupport::redisHost);
        registry.add("spring.data.redis.port", IntegrationTestSupport::redisPort);
    }
}
