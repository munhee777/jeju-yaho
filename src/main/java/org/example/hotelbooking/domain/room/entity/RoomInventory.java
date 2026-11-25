package org.example.hotelbooking.domain.room.entity;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDate;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "ROOM_INVENTORY")
public class RoomInventory {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "INVENTORY_ID")
    private Long inventoryId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "ROOM_ID", nullable = false)
    private Room room;

    @Column(name = "INVENTORY_DATE", nullable = false)
    private LocalDate inventoryDate; // 예: 2026-10-01

    @Column(name = "AVAILABLE_COUNT", nullable = false)
    private Integer availableCount; // 남은 객실 수

    @Builder
    public RoomInventory(Room room, LocalDate inventoryDate, Integer availableCount) {
        this.room = room;
        this.inventoryDate = inventoryDate;
        this.availableCount = availableCount;
    }

    // 재고 증감은 RoomInventoryRepository의 원자적 UPDATE로만 수행한다. (엔티티에서 읽고 덮어쓰면 갱신이 유실됨)
}
