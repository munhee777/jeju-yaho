package org.example.hotelbooking;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/** Redis가 응답하지 않을 때 원래 오류(응답 시간 초과)가 다른 예외에 가려지지 않는지 확인한다. */
@Testcontainers(disabledWithoutDocker = true)
class RedisTimeoutCauseTest {

    @Test
    @DisplayName("Redis가 응답하지 않으면 락 오류의 원인에 응답 시간 초과가 남는다")
    void timeoutCauseIsNotHidden() throws Exception {
        try (GenericContainer<?> redis = new GenericContainer<>("redis:8.8.4-alpine").withExposedPorts(6379)) {
            redis.start();
            Config config = new Config();
            config.useSingleServer().setAddress("redis://" + redis.getHost() + ":" + redis.getMappedPort(6379))
                    .setTimeout(500).setRetryAttempts(0);
            RedissonClient client = Redisson.create(config);
            try {
                redis.getDockerClient().pauseContainerCmd(redis.getContainerId()).exec(); // 연결은 유지된 채 응답이 멈춘다

                Throwable error = catchThrowable(() -> client.getLock("timeout-test").tryLock(1, TimeUnit.SECONDS));

                System.out.println("[재현] 락 오류 원인: " + chain(error));
                assertThat(chain(error)).doesNotContain("NullPointerException").containsIgnoringCase("timeout");
            } finally {
                redis.getDockerClient().unpauseContainerCmd(redis.getContainerId()).exec();
                client.shutdown(0, 1, TimeUnit.SECONDS);
            }
        }
    }

    private static String chain(Throwable error) {
        StringBuilder text = new StringBuilder();
        for (Throwable t = error; t != null; t = t.getCause()) {
            text.append(t.getClass().getSimpleName()).append(": ").append(t.getMessage()).append(" <- ");
        }
        return text.toString();
    }
}
