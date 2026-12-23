package org.example.hotelbooking;

import org.example.hotelbooking.domain.accommodation.repository.AccommodationRepository;
import org.example.hotelbooking.domain.member.entity.Member;
import org.example.hotelbooking.domain.member.repository.MemberRepository;
import org.example.hotelbooking.domain.member.repository.RoleRepository;
import org.example.hotelbooking.domain.reservation.facade.ReservationLockFacade;
import org.example.hotelbooking.domain.reservation.service.ReservationService;
import org.example.hotelbooking.domain.room.entity.Room;
import org.example.hotelbooking.domain.room.entity.RoomInventory;
import org.example.hotelbooking.domain.room.repository.RoomInventoryRepository;
import org.example.hotelbooking.domain.room.repository.RoomRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

/**
 * 같은 객실(재고 10, 2박)에 예약 1000건을 동시에 보내 결과와 응답 시간을 잰다.
 * 개선 전 코드에서도 같은 파일로 재기 위해 판정(assert) 없이 수치만 남긴다. 정합성 판정은 ReservationConcurrencyTest.
 *
 * 실행: LOAD_TEST=true ./gradlew test --tests '*ReservationLoadTest'  (결과: build/load-result.tsv)
 */
@EnabledIfEnvironmentVariable(named = "LOAD_TEST", matches = "true")
class ReservationLoadTest extends IntegrationTestSupport {

    private static final int REQUESTS = 1000;
    private static final int STOCK = 10;
    private static final LocalDate CHECK_IN = LocalDate.now().plusYears(1);
    private static final LocalDate CHECK_OUT = CHECK_IN.plusDays(2);

    @Autowired ReservationLockFacade lockFacade;
    @Autowired ReservationService reservationService;
    @Autowired RoomRepository roomRepository;
    @Autowired RoomInventoryRepository inventoryRepository;
    @Autowired AccommodationRepository accommodationRepository;
    @Autowired RoleRepository roleRepository;
    @Autowired JdbcTemplate jdbc;
    @MockitoSpyBean MemberRepository memberRepository;

    private Long memberId;
    private final List<String> report = new ArrayList<>();

    @Test
    void measure() throws Exception {
        memberId = memberRepository.save(Member.builder()
                .email("load-" + UUID.randomUUID() + "@example.test")
                .password("not-used")
                .name("부하테스트")
                .role(roleRepository.findByRoleName("ROLE_USER").orElseThrow())
                .status("ACTIVE")
                .build()).getMemberId();
        report.add("scenario\trequests\tstock\tsuccess\toversold\tsoldOut\tlockTimeout\totherError\tremaining\ttotalMs\tp50Ms\tp95Ms");

        // 첫 측정에 JVM·커넥션 풀 준비 시간이 섞이지 않도록 예열
        run(null, 100, roomId -> lockFacade.reservePendingWithLock(memberId, roomId, CHECK_IN, CHECK_OUT));

        run("A_normal", REQUESTS, roomId -> lockFacade.reservePendingWithLock(memberId, roomId, CHECK_IN, CHECK_OUT));

        // 첫 요청 하나만 트랜잭션 안에서 4초 지연
        AtomicBoolean delayed = new AtomicBoolean();
        var realMethod = Mockito.mockingDetails(memberRepository).getMockCreationSettings().getDefaultAnswer();
        doAnswer(invocation -> {
            if (delayed.compareAndSet(false, true)) {
                Thread.sleep(4_000);
            }
            return realMethod.answer(invocation);
        }).when(memberRepository).findById(any());
        run("B_slow", REQUESTS, roomId -> lockFacade.reservePendingWithLock(memberId, roomId, CHECK_IN, CHECK_OUT));
        Mockito.reset(memberRepository);

        run("C_noLock", REQUESTS, roomId -> reservationService.reservePending(memberId, roomId, CHECK_IN, CHECK_OUT));

        Files.write(Path.of("build/load-result.tsv"), report);
    }

    private interface Booking {
        Object book(Long roomId);
    }

    private void run(String name, int requests, Booking booking) throws InterruptedException, ExecutionException, IOException {
        Room room = roomRepository.save(Room.builder()
                .accommodation(accommodationRepository.findById("TEST-1").orElseThrow())
                .roomTitle("부하 테스트 객실")
                .pricePerNight(10_000)
                .build());
        Long roomId = room.getRoomId();
        inventoryRepository.saveAll(CHECK_IN.datesUntil(CHECK_OUT)
                .map(date -> RoomInventory.builder().room(room).inventoryDate(date).availableCount(STOCK).build())
                .toList());

        record Result(String outcome, long millis) {}
        ExecutorService pool = Executors.newFixedThreadPool(requests);
        CountDownLatch ready = new CountDownLatch(requests);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Result>> futures = new ArrayList<>();
        for (int i = 0; i < requests; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                start.await();
                long begin = System.nanoTime();
                String outcome = "success";
                try {
                    booking.book(roomId);
                } catch (Exception e) {
                    String message = String.valueOf(e.getMessage());
                    outcome = message.contains("처리량이 많아") ? "lockTimeout"
                            : message.contains("예약할 수 없") || message.contains("객실") ? "soldOut"
                            : "otherError:" + e.getClass().getSimpleName() + " " + message;
                }
                return new Result(outcome, (System.nanoTime() - begin) / 1_000_000);
            }));
        }
        ready.await();
        long begin = System.nanoTime();
        start.countDown();
        List<Result> results = new ArrayList<>();
        for (Future<Result> future : futures) {
            results.add(future.get());
        }
        long totalMs = (System.nanoTime() - begin) / 1_000_000;
        pool.shutdown();

        int rows = jdbc.queryForObject("SELECT COUNT(*) FROM RESERVATION WHERE ROOM_ID = ?", Integer.class, roomId);
        List<Integer> remaining = jdbc.queryForList(
                "SELECT AVAILABLE_COUNT FROM ROOM_INVENTORY WHERE ROOM_ID = ? ORDER BY INVENTORY_DATE", Integer.class, roomId);
        jdbc.update("DELETE FROM RESERVATION WHERE ROOM_ID = ?", roomId);
        jdbc.update("DELETE FROM ROOM_INVENTORY WHERE ROOM_ID = ?", roomId);
        jdbc.update("DELETE FROM ROOM WHERE ROOM_ID = ?", roomId);
        if (name == null) {
            return;
        }

        long[] latency = results.stream().mapToLong(Result::millis).sorted().toArray();
        results.stream().map(Result::outcome).filter(o -> o.startsWith("otherError")).distinct().limit(5)
                .forEach(o -> System.out.println("[" + name + "] " + o));
        String line = String.join("\t", name, "" + requests, "" + STOCK, "" + rows, "" + Math.max(rows - STOCK, 0),
                "" + count(results.stream().map(Result::outcome), "soldOut"),
                "" + count(results.stream().map(Result::outcome), "lockTimeout"),
                "" + count(results.stream().map(Result::outcome), "otherError"),
                remaining.toString(), "" + totalMs,
                "" + latency[requests / 2], "" + latency[requests * 95 / 100]);
        report.add(line);
        System.out.println("[측정] " + line);
    }

    private long count(java.util.stream.Stream<String> outcomes, String prefix) {
        return outcomes.filter(o -> o.startsWith(prefix)).count();
    }
}
