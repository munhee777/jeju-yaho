package org.example.hotelbooking;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.oracle.OracleContainer;

import java.time.Duration;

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

    static {
        ORACLE.start();
        REDIS.start();
    }

    @DynamicPropertySource
    static void containerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", ORACLE::getJdbcUrl);
        registry.add("spring.datasource.username", ORACLE::getUsername);
        registry.add("spring.datasource.password", ORACLE::getPassword);
        // 테스트 설정마다 컨텍스트(커넥션 풀)가 캐시에 남으므로, 쉬는 커넥션을 쥐고 있지 않게 해 Oracle 접속 한도를 넘지 않는다
        registry.add("spring.datasource.hikari.minimum-idle", () -> 2);
        registry.add("spring.datasource.hikari.idle-timeout", () -> 10_000);
        // RedissonConfig가 이 속성을 직접 읽으므로 ServiceConnection 대신 속성으로 넣는다
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
    }
}
