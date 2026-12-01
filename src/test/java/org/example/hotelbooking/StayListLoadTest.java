package org.example.hotelbooking;

import org.example.hotelbooking.domain.member.entity.Member;
import org.example.hotelbooking.domain.member.repository.MemberRepository;
import org.example.hotelbooking.domain.member.repository.RoleRepository;
import org.example.hotelbooking.domain.reservation.facade.ReservationLockFacade;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.Queue;
import java.util.concurrent.atomic.LongAdder;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 숙소 목록 API를 k6로 두드려, 같은 코드·같은 커넥션 풀에서 캐시만 켜고 끈 차이를 잰다.
 * 예약이 섞이면 캐시가 계속 비워지므로 초당 0·1·10건의 예약을 함께 보낸다. (k6 필요)
 *
 * 실행: LOAD_TEST=true ./gradlew test --tests '*StayListLoadTest'  (결과: build/stay-list-load.tsv)
 * 메인 목록(조건 없음)에 1,000명: LOAD_TEST=true MAIN_ONLY=true VUS=1000 DURATION=60s ./gradlew test --tests '*StayListLoadTest'
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "spring.jpa.show-sql=false")
@Import(StayListLoadTest.SwitchableCacheConfig.class)
@EnabledIfEnvironmentVariable(named = "LOAD_TEST", matches = "true")
class StayListLoadTest extends IntegrationTestSupport {

    private static final int ACCOMMODATIONS = 214;
    private static final int ROOMS = 574;
    private static final int INVENTORY_DAYS = 90;
    // 실제 데이터(TourAPI)의 분포: 214곳 중 193곳에 소개글이 있고 평균 313자
    private static final int WITH_OVERVIEW = 193;
    private static final int OVERVIEW_LENGTH = 313;
    private static final int[] RESERVATIONS_PER_SECOND = {0, 1, 10};
    private static final boolean MAIN_ONLY = "true".equals(System.getenv("MAIN_ONLY"));

    static final AtomicBoolean cacheEnabled = new AtomicBoolean(true);
    static final LongAdder hits = new LongAdder();
    static final LongAdder misses = new LongAdder();

    @LocalServerPort int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired ReservationLockFacade lockFacade;
    @Autowired MemberRepository memberRepository;
    @Autowired RoleRepository roleRepository;
    @Autowired CacheManager cacheManager;

    private final LocalDate today = LocalDate.now();
    private List<Long> roomIds;
    private Long memberId;

    @Test
    void measure() throws Exception {
        seed();
        int reps = Integer.parseInt(System.getenv().getOrDefault("REPS", "3"));
        String duration = System.getenv().getOrDefault("DURATION", "30s");
        List<String> report = new ArrayList<>(List.of(
                "run\tcache\treservationsPerSec\treserved\treserveFailed\thitRate\trequests\trps\tavgMs\tp95Ms\thttpFailed\tbytesPerResponse"));

        List<String> inconsistencies = new ArrayList<>();
        for (boolean cache : new boolean[]{false, true}) {
            clearCache();
            k6(cache, "20s"); // JVM·DB 예열
        }
        for (int run = 1; run <= reps; run++) {
            for (int rate : RESERVATIONS_PER_SECOND) {
                for (boolean cache : new boolean[]{false, true}) {
                    clearCache();
                    k6(cache, "20s"); // 캐시를 채우는 예열 (측정에서 제외)
                    hits.reset();
                    misses.reset();
                    try (Writer writer = new Writer(rate)) {
                        String result = k6(cache, duration);
                        // 부하가 끝난 뒤에 처리되는 밀린 예약은 건수에 넣지 않는다
                        int reserved = writer.success.get();
                        int reserveFailed = writer.failed.get();
                        writer.close();
                        long lookups = hits.sum() + misses.sum();
                        String hitRate = cache ? String.format("%.1f", 100.0 * hits.sum() / lookups) : "-";
                        String line = String.join("\t", "" + run, cache ? "on" : "off", "" + rate,
                                "" + reserved, "" + reserveFailed, hitRate, result);
                        writer.reasons.forEach((reason, count) -> System.out.println("[예약 실패] " + line.split("\t")[1] + " " + rate + "/s " + count.sum() + "건: " + reason));
                        report.add(line);
                        System.out.println("[측정] " + line);
                        // 밀린 예약까지 끝난 뒤: 성공 응답 수 = DB 예약 수 = 줄어든 재고여야 한다
                        int succeeded = writer.success.get();
                        int rows = jdbc.queryForObject("SELECT COUNT(*) FROM RESERVATION", Integer.class);
                        int sold = jdbc.queryForObject("SELECT SUM(1000 - AVAILABLE_COUNT) FROM ROOM_INVENTORY", Integer.class);
                        List<Long> t = writer.millis.stream().sorted().toList();
                        if (!t.isEmpty()) System.out.println("[예약 시간] " + (cache ? "on" : "off") + " p50 " + t.get(t.size() / 2) + "ms p95 " + t.get(t.size() * 95 / 100)
                                + "ms max " + t.get(t.size() - 1) + "ms, 실패 " + writer.failed.get() + "건 중 같은 객실 처리 중 " + writer.failedWithSameRoom.get() + "건, 커넥션 대기 최대 " + writer.maxPoolWaiting.get());
                        String consistency = "성공 " + succeeded + " / DB 예약 " + rows + " / 줄어든 재고 " + sold;
                        System.out.println("[정합성] " + run + " " + (cache ? "on " : "off ") + rate + "/s " + consistency);
                        if (succeeded != rows || rows != sold) {
                            inconsistencies.add(consistency);
                        }
                    }
                    Files.write(Path.of(MAIN_ONLY ? "build/stay-main-load.tsv" : "build/stay-list-load.tsv"), report);
                    jdbc.update("DELETE FROM RESERVATION");
                    jdbc.update("UPDATE ROOM_INVENTORY SET AVAILABLE_COUNT = 1000");
                }
            }
        }
        assertThat(inconsistencies).as("예약 정합성이 깨진 구간").isEmpty();
    }

    /** 이전 구간의 캐시를 비운다. 예열 전에만 부른다. 본 측정 직전에 비우면 모든 요청이 빈 캐시로 한꺼번에 몰린다. */
    private void clearCache() {
        cacheEnabled.set(true);
        cacheManager.getCache("stayListCache").clear();
    }

    private String k6(boolean cache, String duration) throws IOException, InterruptedException {
        cacheEnabled.set(cache);
        Path out = Files.createTempFile("k6", ".tsv");
        ProcessBuilder builder = new ProcessBuilder("k6", "run", "--quiet",
                "src/test/java/org/example/hotelbooking/k6-script/stay-list-compare.js")
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.appendTo(Path.of("build/k6.log").toFile()));
        builder.environment().putAll(Map.of("BASE_URL", "http://localhost:" + port, "DURATION", duration,
                "TODAY", today.toString(), "OUT", out.toString(),
                "VUS", System.getenv().getOrDefault("VUS", "100"), "MAIN_ONLY", MAIN_ONLY ? "true" : ""));
        assertThat(builder.start().waitFor()).as("k6 종료 코드").isZero();
        return Files.readString(out);
    }

    /** 실제 데이터와 비슷한 규모: 숙소 214곳, 객실 574개, 객실마다 90일 재고 */
    private void seed() {
        String[] regions = {"제주시 애월읍", "서귀포시 중문동", "서귀포시 성산읍", "제주시 조천읍", "제주시 연동"};
        String overview = "제주 바다와 가까운 숙소입니다. 객실에서 해안 풍경을 볼 수 있고 주변에 산책로와 카페가 있습니다. "
                .repeat(10).substring(0, OVERVIEW_LENGTH);
        for (int i = 2; i <= ACCOMMODATIONS; i++) {
            jdbc.update("INSERT INTO ACCOMMODATION (CONTENT_ID, TITLE, LODGING_TYPE, ADDR, OVERVIEW, MAP_X, MAP_Y, APPROVAL_STATUS) "
                            + "VALUES (?, ?, ?, ?, ?, '126.3', '33.4', 'APPROVED')",
                    "TEST-" + i, "테스트 숙소 " + i, "AC0" + (i % 6 + 1), "제주특별자치도 " + regions[i % regions.length],
                    i <= WITH_OVERVIEW + 1 ? overview : null); // TEST-1은 소개글이 없다
        }
        for (int i = 0; i < ROOMS; i++) {
            jdbc.update("INSERT INTO ROOM (CONTENT_ID, ROOM_TITLE, ROOM_MAX_COUNT, PRICE_PER_NIGHT) VALUES (?, ?, '4', ?)",
                    "TEST-" + (i % ACCOMMODATIONS + 1), "객실 " + i, 50_000 + i * 100);
        }
        jdbc.update("INSERT INTO ROOM_INVENTORY (ROOM_ID, INVENTORY_DATE, AVAILABLE_COUNT) "
                + "SELECT r.ROOM_ID, TRUNC(SYSDATE) + d.N, 1000 FROM ROOM r "
                + "CROSS JOIN (SELECT LEVEL - 1 AS N FROM DUAL CONNECT BY LEVEL <= " + INVENTORY_DAYS + ") d");
        jdbc.execute("BEGIN DBMS_STATS.GATHER_SCHEMA_STATS(USER); END;");
        roomIds = jdbc.queryForList("SELECT ROOM_ID FROM ROOM", Long.class);
        memberId = memberRepository.save(Member.builder()
                .email("stay-load@example.test").password("not-used").name("부하테스트")
                .role(roleRepository.findByRoleName("ROLE_USER").orElseThrow()).status("ACTIVE")
                .build()).getMemberId();
    }

    /** 정해진 속도로 예약을 보낸다. 성공할 때마다 목록 캐시 전체가 비워진다. */
    private class Writer implements AutoCloseable {
        final AtomicInteger success = new AtomicInteger();
        final AtomicInteger failed = new AtomicInteger();
        final Map<String, LongAdder> reasons = new ConcurrentHashMap<>();
        // 주기 작업은 앞 실행이 끝나야 다음이 시작되므로, 타이머는 보내기만 하고 예약은 별도 스레드에서 실행한다
        private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        private final ExecutorService workers = Executors.newFixedThreadPool(100);

        final Map<Long, AtomicInteger> inFlight = new ConcurrentHashMap<>();
        final Queue<Long> millis = new ConcurrentLinkedQueue<>();
        final AtomicInteger failedWithSameRoom = new AtomicInteger();
        final AtomicInteger maxPoolWaiting = new AtomicInteger();

        Writer(int perSecond) {
            if (perSecond == 0) {
                return;
            }
            timer.scheduleAtFixedRate(() -> workers.execute(() -> {
                try {
                    Long roomId = roomIds.get(ThreadLocalRandom.current().nextInt(roomIds.size()));
                    LocalDate checkIn = today.plusDays(1 + ThreadLocalRandom.current().nextInt(15));
                    AtomicInteger room = inFlight.computeIfAbsent(roomId, k -> new AtomicInteger());
                    boolean overlap = room.getAndIncrement() > 0;
                    long started = System.currentTimeMillis();
                    try {
                        lockFacade.reservePendingWithLock(memberId, roomId, checkIn, checkIn.plusDays(1));
                    } catch (Exception e) {
                        if (overlap) failedWithSameRoom.incrementAndGet();
                        throw e;
                    } finally {
                        room.decrementAndGet();
                        millis.add(System.currentTimeMillis() - started);
                        var pool = ((com.zaxxer.hikari.HikariDataSource) jdbc.getDataSource()).getHikariPoolMXBean();
                        maxPoolWaiting.accumulateAndGet(pool.getThreadsAwaitingConnection(), Math::max);
                    }
                    success.incrementAndGet();
                } catch (Exception e) {
                    failed.incrementAndGet();
                    String reason = e.getClass().getSimpleName() + " " + String.valueOf(e.getMessage()).lines().findFirst().orElse("");
                    reasons.computeIfAbsent(reason.substring(0, Math.min(160, reason.length())), k -> {
                        e.printStackTrace(System.out); // 어느 단계에서 났는지는 처음 한 건의 전체 원인으로 확인한다
                        return new LongAdder();
                    }).increment();
                }
            }), 0, 1_000_000 / perSecond, TimeUnit.MICROSECONDS);
        }

        @Override
        public void close() throws InterruptedException {
            timer.shutdownNow();
            workers.shutdown();
            assertThat(workers.awaitTermination(60, TimeUnit.SECONDS)).as("밀린 예약 처리 종료").isTrue();
        }
    }

    /** 실제 CacheManager를 감싸 캐시를 끄고 켤 수 있게 하고, 적중 횟수를 센다. */
    @TestConfiguration
    static class SwitchableCacheConfig {
        @Bean
        static BeanPostProcessor switchableCacheManager() {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String beanName) {
                    if (!(bean instanceof CacheManager target)) {
                        return bean;
                    }
                    return new CacheManager() {
                        @Override
                        public Cache getCache(String name) {
                            Cache cache = target.getCache(name);
                            return cache == null ? null : new SwitchableCache(cache);
                        }

                        @Override
                        public Collection<String> getCacheNames() {
                            return target.getCacheNames();
                        }
                    };
                }
            };
        }
    }

    /** 끈 상태에서는 조회·저장·삭제를 모두 건너뛴다. (캐시가 없는 시스템과 같게) */
    record SwitchableCache(Cache target) implements Cache {
        public String getName() { return target.getName(); }
        public Object getNativeCache() { return target.getNativeCache(); }

        public ValueWrapper get(Object key) {
            if (!cacheEnabled.get()) return null;
            ValueWrapper value = target.get(key);
            (value == null ? misses : hits).increment();
            return value;
        }

        public <T> T get(Object key, Class<T> type) { throw new UnsupportedOperationException(); }
        public <T> T get(Object key, Callable<T> loader) {
            if (!cacheEnabled.get()) {
                try {
                    return loader.call();
                } catch (Exception e) {
                    throw new ValueRetrievalException(key, loader, e);
                }
            }
            AtomicBoolean loaded = new AtomicBoolean();
            T value = target.get(key, () -> {
                loaded.set(true);
                return loader.call();
            });
            (loaded.get() ? misses : hits).increment();
            return value;
        }
        public void put(Object key, Object value) { if (cacheEnabled.get()) target.put(key, value); }
        public void evict(Object key) { if (cacheEnabled.get()) target.evict(key); }
        public void clear() { if (cacheEnabled.get()) target.clear(); }
    }
}
