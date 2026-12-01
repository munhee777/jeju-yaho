package org.example.hotelbooking.config;

import org.springframework.data.redis.cache.RedisCache;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.cache.RedisCacheWriter;

import java.util.Arrays;
import java.util.concurrent.Callable;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Stream;

/**
 * 캐시에 값이 없을 때 같은 키는 한 요청만 DB를 읽고, 기다린 요청은 그 결과를 캐시에서 읽는다. (@Cacheable(sync = true)에서 사용)
 * nonLocking RedisCacheWriter는 sync = true여도 동시 조회를 합치지 않는다.
 * 서버 한 대 안에서만 합치므로, 서버를 늘리면 서버 수만큼 조회한다.
 */
class SingleLoadRedisCache extends RedisCache {

    // 검색어가 키에 들어가 키 종류가 끝없이 늘 수 있어, 키마다 락을 만들지 않고 정해진 개수를 나눠 쓴다
    private final Lock[] locks = Stream.generate(ReentrantLock::new).limit(64).toArray(Lock[]::new);

    SingleLoadRedisCache(String name, RedisCacheWriter cacheWriter, RedisCacheConfiguration configuration) {
        super(name, cacheWriter, configuration);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T get(Object key, Callable<T> loader) {
        ValueWrapper cached = super.get(key);
        if (cached != null) {
            return (T) cached.get(); // 적중은 기다리지 않는다
        }
        Lock lock = locks[Math.floorMod(key.hashCode(), locks.length)];
        lock.lock();
        try {
            return super.get(key, loader); // 캐시를 다시 확인한 뒤에도 없을 때만 loader를 실행한다
        } finally {
            lock.unlock();
        }
    }
}
