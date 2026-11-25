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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

/**
 * 실제 Oracle + Redis를 사용하는 예약 동시성 통합 테스트.
 * 전용 객실/회원을 만들어 사용하고 끝나면 삭제한다.
 *
 * 실행: RUN_INTEGRATION=true SPRING_DATA_REDIS_PORT=6380 ./gradlew test --tests '*ReservationConcurrencyTest'
 */
@SpringBootTest(properties = "spring.jpa.show-sql=false")
@EnabledIfEnvironmentVariable(named = "RUN_INTEGRATION", matches = "true")
class ReservationConcurrencyTest {

    private static final LocalDate CHECK_IN = LocalDate.of(2027, 3, 1);
    private static final LocalDate CHECK_OUT = CHECK_IN.plusDays(2); // 2박
    private static final String SLOW_THREAD = "slow-booking";

    @Autowired ReservationLockFacade lockFacade;
    @Autowired ReservationService reservationService;
    @Autowired RoomRepository roomRepository;
    @Autowired RoomInventoryRepository inventoryRepository;
    @Autowired AccommodationRepository accommodationRepository;
    @Autowired RoleRepository roleRepository;
    @Autowired JdbcTemplate jdbc;
    @MockitoSpyBean MemberRepository memberRepository;

    private Long roomId;
    private Long memberId;

    @BeforeEach
    void createTestRoomAndMember() {
        String contentId = jdbc.queryForObject("SELECT MIN(CONTENT_ID) FROM ACCOMMODATION", String.class);
        roomId = roomRepository.save(Room.builder()
                .accommodation(accommodationRepository.findById(contentId).orElseThrow())
                .roomTitle("동시성 테스트 객실")
                .pricePerNight(10_000)
                .build()).getRoomId();
        memberId = memberRepository.save(Member.builder()
                .email("concurrency-" + UUID.randomUUID() + "@example.test")
                .password("not-used")
                .name("동시성테스트")
                .role(roleRepository.findByRoleName("ROLE_USER").orElseThrow())
                .status("ACTIVE")
                .build()).getMemberId();
    }

    @AfterEach
    void deleteTestData() {
        jdbc.update("DELETE FROM RESERVATION WHERE ROOM_ID = ?", roomId);
        jdbc.update("DELETE FROM ROOM_INVENTORY WHERE ROOM_ID = ?", roomId);
        jdbc.update("DELETE FROM ROOM WHERE ROOM_ID = ?", roomId);
        jdbc.update("DELETE FROM MEMBER WHERE MEMBER_ID = ?", memberId);
    }

    @Test
    @DisplayName("분산 락 경로: 100건이 동시에 와도 재고(5)만큼만 성공한다")
    void withLock() throws Exception {
        stock(5);

        int success = runConcurrently(100,
                () -> lockFacade.reservePendingWithLock(memberId, roomId, CHECK_IN, CHECK_OUT));

        assertConsistent(success, 5);
    }

    @Test
    @DisplayName("DB 최종 방어: 분산 락 없이 동시에 들어와도 재고(5)를 넘기지 않는다")
    void withoutLock() throws Exception {
        stock(5);

        int success = runConcurrently(30,
                () -> reservationService.reservePending(memberId, roomId, CHECK_IN, CHECK_OUT));

        assertConsistent(success, 5);
    }

    @Test
    @DisplayName("처리가 3초를 넘겨도 마지막 객실이 두 번 팔리지 않는다")
    void slowTransaction() throws Exception {
        stock(1);
        // 첫 번째 요청만 트랜잭션 중간(재고 처리 후, 커밋 전)에서 4초 지연시킨다
        CountDownLatch insideTransaction = new CountDownLatch(1);
        var realMethod = Mockito.mockingDetails(memberRepository).getMockCreationSettings().getDefaultAnswer();
        doAnswer(invocation -> {
            if (Thread.currentThread().getName().equals(SLOW_THREAD)) {
                insideTransaction.countDown();
                Thread.sleep(4_000);
            }
            return realMethod.answer(invocation);
        }).when(memberRepository).findById(any());

        AtomicInteger success = new AtomicInteger();
        Runnable book = () -> {
            try {
                lockFacade.reservePendingWithLock(memberId, roomId, CHECK_IN, CHECK_OUT);
                success.incrementAndGet();
            } catch (Exception ignored) {
            }
        };
        Thread slow = new Thread(book, SLOW_THREAD);
        slow.start();
        assertThat(insideTransaction.await(20, TimeUnit.SECONDS)).isTrue();
        Thread.sleep(3_300); // 고정 유지 시간(3초)이 지난 시점에 두 번째 요청
        Thread second = new Thread(book, "second-booking");
        second.start();
        slow.join(30_000);
        second.join(30_000);

        assertConsistent(success.get(), 1);
    }

    @Test
    @DisplayName("같은 예약의 선점 해제가 동시에 실행돼도 재고는 한 번만 돌아온다")
    void concurrentRelease() throws Exception {
        stock(1);
        reservationService.reservePending(memberId, roomId, CHECK_IN, CHECK_OUT);
        Long reservationId = jdbc.queryForObject(
                "SELECT RESERVATION_ID FROM RESERVATION WHERE ROOM_ID = ?", Long.class, roomId);

        runConcurrently(10, () -> {
            reservationService.releasePending(reservationId);
            return null;
        });

        assertThat(jdbc.queryForList(
                "SELECT AVAILABLE_COUNT FROM ROOM_INVENTORY WHERE ROOM_ID = ?", Integer.class, roomId))
                .as("해제 후 재고").containsOnly(1);
    }

    private void stock(int count) {
        Room room = roomRepository.findById(roomId).orElseThrow();
        inventoryRepository.saveAll(CHECK_IN.datesUntil(CHECK_OUT)
                .map(date -> RoomInventory.builder().room(room).inventoryDate(date).availableCount(count).build())
                .toList());
    }

    private int runConcurrently(int requests, Callable<?> task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(32);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < requests; i++) {
            futures.add(pool.submit(() -> {
                start.await();
                return task.call();
            }));
        }
        start.countDown();
        int success = 0;
        for (Future<?> future : futures) {
            try {
                future.get(60, TimeUnit.SECONDS);
                success++;
            } catch (ExecutionException expected) {
                // 매진 또는 락 대기 초과
            }
        }
        pool.shutdown();
        return success;
    }

    /** 성공 수 = 예약 행 수 = 줄어든 재고 이어야 한다 */
    private void assertConsistent(int success, int initialStock) {
        int rows = jdbc.queryForObject("SELECT COUNT(*) FROM RESERVATION WHERE ROOM_ID = ?", Integer.class, roomId);
        List<Integer> remaining = jdbc.queryForList(
                "SELECT AVAILABLE_COUNT FROM ROOM_INVENTORY WHERE ROOM_ID = ? ORDER BY INVENTORY_DATE", Integer.class, roomId);
        System.out.printf("[결과] 재고 %d | 성공 %d | 예약 행 %d | 남은 재고 %s%n", initialStock, success, rows, remaining);

        assertThat(rows).as("예약 행 수").isEqualTo(success);
        assertThat(success).as("성공한 예약 수").isEqualTo(initialStock);
        assertThat(remaining).as("남은 재고").containsOnly(0);
    }
}
