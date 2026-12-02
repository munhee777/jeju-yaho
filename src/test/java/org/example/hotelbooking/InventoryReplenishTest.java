package org.example.hotelbooking;

import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.example.hotelbooking.domain.accommodation.repository.AccommodationRepository;
import org.example.hotelbooking.domain.room.entity.Room;
import org.example.hotelbooking.domain.room.entity.RoomInventory;
import org.example.hotelbooking.domain.room.repository.RoomInventoryRepository;
import org.example.hotelbooking.domain.room.repository.RoomRepository;
import org.example.hotelbooking.domain.room.service.RoomService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Oracle 컨테이너를 사용하는 재고 자동 생성 통합 테스트. (실행하면 다른 객실의 빠진 재고도 채워진다)
 * Docker가 켜져 있으면 ./gradlew test 에서 함께 실행된다.
 */
class InventoryReplenishTest extends IntegrationTestSupport {

    @Autowired RoomService roomService;
    @Autowired RoomRepository roomRepository;
    @Autowired RoomInventoryRepository inventoryRepository;
    @Autowired AccommodationRepository accommodationRepository;
    @Autowired JdbcTemplate jdbc;
    @Autowired RedissonClient redisson;
    @Autowired ApplicationContext context;

    private Long roomId;

    @AfterEach
    void deleteTestData() {
        jdbc.update("DELETE FROM ROOM_INVENTORY WHERE ROOM_ID = ?", roomId);
        jdbc.update("DELETE FROM ROOM WHERE ROOM_ID = ?", roomId);
    }

    @Test
    @DisplayName("빠진 날짜만 객실의 최대 재고로 채우고, 예약으로 줄어든 날짜와 재실행에는 영향이 없다")
    void fillsOnlyMissingDates() {
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Seoul"));
        String contentId = jdbc.queryForObject("SELECT MIN(CONTENT_ID) FROM ACCOMMODATION", String.class);
        Room room = roomRepository.save(Room.builder()
                .accommodation(accommodationRepository.findById(contentId).orElseThrow())
                .roomTitle("재고 생성 테스트 객실")
                .pricePerNight(10_000)
                .build());
        roomId = room.getRoomId();
        // 과거 날짜(총 재고 4), 일부 팔린 날짜(1), 중간이 빈 상태
        inventoryRepository.saveAll(List.of(
                inventory(room, today.minusDays(1), 4),
                inventory(room, today.plusDays(3), 1)));

        roomService.replenishInventory();
        roomService.replenishInventory();

        assertThat(count("INVENTORY_DATE >= ?", today)).isEqualTo(RoomService.INVENTORY_DAYS);
        assertThat(count("INVENTORY_DATE >= ? AND AVAILABLE_COUNT = 4", today)).isEqualTo(RoomService.INVENTORY_DAYS - 1);
        assertThat(count("INVENTORY_DATE = ? AND AVAILABLE_COUNT = 1", today.plusDays(3))).isEqualTo(1);
        assertThat(count("INVENTORY_DATE > ?", today.plusDays(RoomService.INVENTORY_DAYS - 1))).isZero();
    }

    @Test
    @DisplayName("다른 서버가 재고를 만드는 중이면 시작 때의 재고 생성은 건너뛴다")
    void skippedWhileAnotherServerRuns() throws Exception {
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Seoul"));
        String contentId = jdbc.queryForObject("SELECT MIN(CONTENT_ID) FROM ACCOMMODATION", String.class);
        Room room = roomRepository.save(Room.builder()
                .accommodation(accommodationRepository.findById(contentId).orElseThrow())
                .roomTitle("재고 생성 락 테스트 객실")
                .pricePerNight(10_000)
                .build());
        roomId = room.getRoomId();
        inventoryRepository.save(inventory(room, today.minusDays(1), 4)); // 최대 재고를 알 수 있어야 채운다
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(1);
        CompletableFuture<Void> otherServer = CompletableFuture.runAsync(() -> {
            RLock lock = redisson.getLock("scheduler:inventory-replenish");
            lock.lock();
            try {
                locked.countDown();
                done.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            } finally {
                lock.unlock();
            }
        });
        assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
        try {
            startUp();
            assertThat(count("INVENTORY_DATE >= ?", today)).as("락을 쥔 동안 만든 재고").isZero();
        } finally {
            done.countDown();
            otherServer.get(10, TimeUnit.SECONDS);
        }

        startUp();

        assertThat(count("INVENTORY_DATE >= ?", today)).isEqualTo(RoomService.INVENTORY_DAYS);
    }

    /** 서버가 시작될 때 보내는 이벤트를 직접 보낸다 */
    private void startUp() {
        context.publishEvent(new ApplicationReadyEvent(
                new SpringApplication(), new String[0], (ConfigurableApplicationContext) context, Duration.ZERO));
    }

    private RoomInventory inventory(Room room, LocalDate date, int count) {
        return RoomInventory.builder().room(room).inventoryDate(date).availableCount(count).build();
    }

    private int count(String condition, LocalDate date) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM ROOM_INVENTORY WHERE ROOM_ID = ? AND " + condition,
                Integer.class, roomId, java.sql.Date.valueOf(date));
    }
}
