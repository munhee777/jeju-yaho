package org.example.hotelbooking.config;

import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.cache.BatchStrategies;
import org.springframework.data.redis.cache.RedisCache;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.cache.RedisCacheWriter;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.serializer.GenericJackson2JsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializationContext;
import org.springframework.data.redis.serializer.StringRedisSerializer;

import java.time.Duration;

@Configuration
@EnableCaching // 💡 스프링 캐싱 기능을 활성화합니다.
public class RedissonConfig {

    // Redisson도 spring.data.redis.* 설정을 따르도록 해서 캐시와 같은 Redis를 사용 (기본값 127.0.0.1:6379)
    @Value("${spring.data.redis.host:127.0.0.1}")
    private String redisHost;

    @Value("${spring.data.redis.port:6379}")
    private int redisPort;

    // Redisson 빈 (동시성 제어 / 분산 락 용도)
    @Bean
    public RedissonClient redissonClient() {
        Config config = new Config();
        config.useSingleServer().setAddress("redis://" + redisHost + ":" + redisPort);
        return Redisson.create(config);
    }

    // CacheManager 빈 (조회 성능 최적화 / Redis 캐싱 용도)
    @Bean
    public CacheManager cacheManager(RedisConnectionFactory redisConnectionFactory) {
        RedisCacheConfiguration redisCacheConfiguration = RedisCacheConfiguration.defaultCacheConfig()
                // Key를 사람이 읽을 수 있는 문자열(String)로 저장
                .serializeKeysWith(RedisSerializationContext.SerializationPair.fromSerializer(new StringRedisSerializer()))
                // Value를 DTO 객체에서 JSON 형태로 변환하여 저장
                .serializeValuesWith(RedisSerializationContext.SerializationPair.fromSerializer(new GenericJackson2JsonRedisSerializer()))
                // 캐시 데이터의 유효 시간(TTL)을 10분으로 설정
                .entryTtl(Duration.ofMinutes(10));

        // allEntries 삭제 시 기본 KEYS 대신 SCAN으로 지워 Redis를 막지 않는다
        // 기본값은 비동기 삭제라, 예약 직후의 조회가 삭제보다 먼저 도착하면 예전 재고를 읽는다. 다 지운 뒤에 응답하게 한다
        RedisCacheWriter cacheWriter = RedisCacheWriter.create(redisConnectionFactory,
                writer -> writer.batchStrategy(BatchStrategies.scan(1000)).immediateWrites());

        RedisCacheManager cacheManager = new RedisCacheManager(cacheWriter, redisCacheConfiguration) {
            @Override
            protected RedisCache createRedisCache(String name, RedisCacheConfiguration configuration) {
                return new SingleLoadRedisCache(name, cacheWriter,
                        configuration != null ? configuration : redisCacheConfiguration);
            }
        };
        // 캐시 삭제를 트랜잭션 커밋 이후로 미뤄, 커밋 전 데이터가 다시 캐싱되는 것을 막는다
        cacheManager.setTransactionAware(true);
        return cacheManager;
    }
}