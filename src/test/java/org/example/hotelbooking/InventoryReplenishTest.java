package org.example.hotelbooking;

import org.example.hotelbooking.domain.accommodation.repository.AccommodationRepository;
import org.example.hotelbooking.domain.room.entity.Room;
import org.example.hotelbooking.domain.room.entity.RoomInventory;
import org.example.hotelbooking.domain.room.repository.RoomInventoryRepository;
import org.example.hotelbooking.domain.room.repository.RoomRepository;
import org.example.hotelbooking.domain.room.service.RoomService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 실제 Oracle을 사용하는 재고 자동 생성 통합 테스트. (실행하면 다른 객실의 빠진 재고도 채워진다)
 *
 * 실행: RUN_INTEGRATION=true SPRING_DATA_REDIS_PORT=6380 ./gradlew test --tests '*InventoryReplenishTest'
 */
@SpringBootTest(properties = "spring.jpa.show-sql=false")
@EnabledIfEnvironmentVariable(named = "RUN_INTEGRATION", matches = "true")
class InventoryReplenishTest {

    @Autowired RoomService roomService;
    @Autowired RoomRepository roomRepository;
    @Autowired RoomInventoryRepository inventoryRepository;
    @Autowired AccommodationRepository accommodationRepository;
    @Autowired JdbcTemplate jdbc;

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

    private RoomInventory inventory(Room room, LocalDate date, int count) {
        return RoomInventory.builder().room(room).inventoryDate(date).availableCount(count).build();
    }

    private int count(String condition, LocalDate date) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM ROOM_INVENTORY WHERE ROOM_ID = ? AND " + condition,
                Integer.class, roomId, java.sql.Date.valueOf(date));
    }
}
