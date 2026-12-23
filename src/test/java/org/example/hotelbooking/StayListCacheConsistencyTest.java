package org.example.hotelbooking;

import org.example.hotelbooking.domain.accommodation.dto.StayResponseDto;
import org.example.hotelbooking.domain.accommodation.repository.AccommodationRepository;
import org.example.hotelbooking.domain.accommodation.service.StayService;
import org.example.hotelbooking.domain.member.entity.Member;
import org.example.hotelbooking.domain.member.repository.MemberRepository;
import org.example.hotelbooking.domain.member.repository.RoleRepository;
import org.example.hotelbooking.domain.reservation.facade.ReservationLockFacade;
import org.example.hotelbooking.domain.room.entity.Room;
import org.example.hotelbooking.domain.room.entity.RoomInventory;
import org.example.hotelbooking.domain.room.repository.RoomInventoryRepository;
import org.example.hotelbooking.domain.room.repository.RoomRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 실제 Redis 캐시에서 예약·선점 해제 후 숙소 목록의 잔여 객실 수가 바로 바뀌는지 확인한다.
 */
class StayListCacheConsistencyTest extends IntegrationTestSupport {

    private static final LocalDate CHECK_IN = LocalDate.now().plusYears(1);
    private static final LocalDate CHECK_OUT = CHECK_IN.plusDays(1);

    @Autowired StayService stayService;
    @Autowired ReservationLockFacade lockFacade;
    @Autowired RoomRepository roomRepository;
    @Autowired RoomInventoryRepository inventoryRepository;
    @Autowired AccommodationRepository accommodationRepository;
    @Autowired MemberRepository memberRepository;
    @Autowired RoleRepository roleRepository;
    @Autowired StringRedisTemplate redis;
    @Autowired JdbcTemplate jdbc;

    private Long roomId;
    private Long memberId;

    @AfterEach
    void deleteTestData() {
        jdbc.update("DELETE FROM RESERVATION WHERE ROOM_ID = ?", roomId);
        jdbc.update("DELETE FROM ROOM_INVENTORY WHERE ROOM_ID = ?", roomId);
        jdbc.update("DELETE FROM ROOM WHERE ROOM_ID = ?", roomId);
        jdbc.update("DELETE FROM MEMBER WHERE MEMBER_ID = ?", memberId);
    }

    @Test
    @DisplayName("예약하면 목록 캐시가 비워져 줄어든 재고가, 선점을 풀면 돌아온 재고가 바로 보인다")
    void stayListReflectsInventoryChanges() {
        Room room = roomRepository.save(Room.builder()
                .accommodation(accommodationRepository.findById("TEST-1").orElseThrow())
                .roomTitle("캐시 테스트 객실")
                .pricePerNight(10_000)
                .build());
        roomId = room.getRoomId();
        inventoryRepository.save(RoomInventory.builder().room(room).inventoryDate(CHECK_IN).availableCount(3).build());
        memberId = memberRepository.save(Member.builder()
                .email("cache-" + UUID.randomUUID() + "@example.test")
                .password("not-used")
                .name("캐시테스트")
                .role(roleRepository.findByRoleName("ROLE_USER").orElseThrow())
                .status("ACTIVE")
                .build()).getMemberId();

        // 캐시가 크면 비우는 데 시간이 걸린다. 다 비우기 전에 예약이 끝나면 아래 조회가 예전 재고를 읽는다
        redis.opsForValue().multiSet(IntStream.range(0, 20_000).boxed()
                .collect(Collectors.toMap(i -> "stayListCache::filler-" + i, i -> "[]")));
        assertThat(remainingRooms()).isEqualTo(3);
        assertThat(redis.keys("stayListCache::*")).as("목록이 Redis에 캐싱됨").isNotEmpty();

        lockFacade.reservePendingWithLock(memberId, roomId, CHECK_IN, CHECK_OUT);
        assertThat(remainingRooms()).as("예약 직후 목록").isEqualTo(2);

        Long reservationId = jdbc.queryForObject("SELECT RESERVATION_ID FROM RESERVATION WHERE ROOM_ID = ?", Long.class, roomId);
        lockFacade.releasePendingWithLock(roomId, reservationId, null);
        assertThat(remainingRooms()).as("선점 해제 직후 목록").isEqualTo(3);
    }

    private long remainingRooms() {
        List<StayResponseDto> stays = stayService.getStays(null, null, null, CHECK_IN, CHECK_OUT, null);
        return stays.stream().filter(s -> s.getContentId().equals("TEST-1"))
                .findFirst().orElseThrow().getRemainingRooms();
    }
}
