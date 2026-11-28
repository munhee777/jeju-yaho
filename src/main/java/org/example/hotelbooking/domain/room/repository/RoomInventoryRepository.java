package org.example.hotelbooking.domain.room.repository;

import org.example.hotelbooking.domain.room.entity.RoomInventory;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.List;

public interface RoomInventoryRepository extends JpaRepository<RoomInventory, Long> {

    // 💡 재고 차감: "남은 수가 있을 때만 -1"을 DB에서 한 번에 수행한다. (읽고 계산해서 덮어쓰지 않음)
    // 반환값(갱신된 날짜 수)이 숙박 일수보다 작으면 매진/미판매 날짜가 있는 것이므로 호출자가 롤백해야 한다.
    @Modifying(flushAutomatically = true)
    @Query("UPDATE RoomInventory ri SET ri.availableCount = ri.availableCount - 1 " +
            "WHERE ri.room.roomId = :roomId " +
            "  AND ri.inventoryDate >= :checkIn AND ri.inventoryDate < :checkOut " +
            "  AND ri.availableCount > 0")
    int decreaseAvailable(@Param("roomId") Long roomId,
                          @Param("checkIn") LocalDate checkIn,
                          @Param("checkOut") LocalDate checkOut);

    // 💡 재고 반환 (취소 / 선점 해제)
    @Modifying(flushAutomatically = true)
    @Query("UPDATE RoomInventory ri SET ri.availableCount = ri.availableCount + 1 " +
            "WHERE ri.room.roomId = :roomId " +
            "  AND ri.inventoryDate >= :checkIn AND ri.inventoryDate < :checkOut")
    int increaseAvailable(@Param("roomId") Long roomId,
                          @Param("checkIn") LocalDate checkIn,
                          @Param("checkOut") LocalDate checkOut);

    // 💡 [startDate, startDate + days) 중 재고 행이 없는 날짜만 객실별로 채운다. (기존 행은 건드리지 않음)
    // shortcut: 객실의 총 재고를 따로 저장하지 않아 그 객실 재고의 최댓값을 사용. 재고 수량 변경 기능이 생기면 ROOM에 컬럼을 둘 것.
    @Modifying
    @Query(value = """
            INSERT INTO ROOM_INVENTORY (ROOM_ID, INVENTORY_DATE, AVAILABLE_COUNT)
            SELECT s.ROOM_ID, d.DAY, s.STOCK
              FROM (SELECT ROOM_ID, MAX(AVAILABLE_COUNT) AS STOCK FROM ROOM_INVENTORY GROUP BY ROOM_ID) s
             CROSS JOIN (SELECT CAST(:startDate AS DATE) + LEVEL - 1 AS DAY FROM DUAL CONNECT BY LEVEL <= :days) d
             WHERE NOT EXISTS (SELECT 1 FROM ROOM_INVENTORY ri
                                WHERE ri.ROOM_ID = s.ROOM_ID AND ri.INVENTORY_DATE = d.DAY)
            """, nativeQuery = true)
    int insertMissingDates(@Param("startDate") LocalDate startDate, @Param("days") int days);

    // 💡 Fetch Join을 사용해 RoomInventory를 가져올 때 Room 정보도 한 번에(N+1 방지) 긁어옵니다.
    @Query("SELECT ri FROM RoomInventory ri JOIN FETCH ri.room r " +
            "WHERE r.accommodation.contentId = :contentId " + // ⚠️ Room 엔티티 안의 Accommodation 필드명에 맞게 수정!
            "AND ri.inventoryDate = :date " +
            "AND ri.availableCount > 0")
    List<RoomInventory> findAvailableRooms(
            @Param("contentId") Long contentId,
            @Param("date") LocalDate date
    );

    // 특정 숙소(String contentId)의 체크인 ~ 체크아웃 구간 객실별 재고 조회
    @Query("SELECT ri FROM RoomInventory ri " +
            "WHERE ri.room.accommodation.contentId = :contentId " +
            "  AND ri.inventoryDate >= :checkIn " +
            "  AND ri.inventoryDate < :checkOut")
    List<RoomInventory> findByContentIdAndDateRange(
            @Param("contentId") String contentId,
            @Param("checkIn") LocalDate checkIn,
            @Param("checkOut") LocalDate checkOut
    );

    // 💡JPQL 벌크 연산 도입: 특정 객실(Room)에 딸린 90일치 재고를 한 방에 삭제!
    @Modifying(clearAutomatically = true)
    @Query("DELETE FROM RoomInventory ri WHERE ri.room.roomId = :roomId")
    void deleteByRoom_RoomIdBulk(@Param("roomId") Long roomId);

    // 💡 특정 숙소(Accommodation)에 딸린 모든 객실의 모든 재고를 통째로 한 방에 삭제!
    @Modifying(clearAutomatically = true)
    @Query("DELETE FROM RoomInventory ri WHERE ri.room.accommodation.contentId = :contentId")
    void deleteAllInventoriesByAccommodationIdBulk(@Param("contentId") String contentId);
}
