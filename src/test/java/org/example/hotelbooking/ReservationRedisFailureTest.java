package org.example.hotelbooking;

import org.example.hotelbooking.domain.accommodation.repository.AccommodationRepository;
import org.example.hotelbooking.domain.member.entity.Member;
import org.example.hotelbooking.domain.member.repository.MemberRepository;
import org.example.hotelbooking.domain.member.repository.RoleRepository;
import org.example.hotelbooking.domain.member.service.MailService;
import org.example.hotelbooking.domain.payment.dto.PaymentConfirmRequest;
import org.example.hotelbooking.domain.payment.service.PaymentService;
import org.example.hotelbooking.domain.payment.service.TossPaymentService;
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
import org.mockito.Mockito;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.redisson.client.RedisException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.connection.ReactiveRedisConnectionFactory;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/** DB에 저장된 뒤의 Redis 오류가 예약 결과를 실패로 바꾸지 않는지 확인한다. */
class ReservationRedisFailureTest extends IntegrationTestSupport {

    private static final LocalDate CHECK_IN = LocalDate.of(2027, 4, 1);

    @Autowired ReservationLockFacade lockFacade;
    @Autowired ReservationService reservationService;
    @Autowired PaymentService paymentService;
    @Autowired RoomRepository roomRepository;
    @Autowired RoomInventoryRepository inventoryRepository;
    @Autowired AccommodationRepository accommodationRepository;
    @Autowired MemberRepository memberRepository;
    @Autowired RoleRepository roleRepository;
    @Autowired JdbcTemplate jdbc;
    @MockitoSpyBean RedissonClient redissonClient;
    @MockitoSpyBean RedisConnectionFactory redisConnectionFactory;
    @MockitoBean TossPaymentService tossPaymentService;
    @MockitoBean MailService mailService;

    private Long roomId;
    private Member member;

    @BeforeEach
    void createTestRoomAndMember() {
        String contentId = jdbc.queryForObject("SELECT MIN(CONTENT_ID) FROM ACCOMMODATION", String.class);
        Room room = roomRepository.save(Room.builder()
                .accommodation(accommodationRepository.findById(contentId).orElseThrow())
                .roomTitle("Redis 오류 테스트 객실")
                .pricePerNight(10_000)
                .build());
        roomId = room.getRoomId();
        inventoryRepository.save(RoomInventory.builder().room(room).inventoryDate(CHECK_IN).availableCount(5).build());
        member = memberRepository.save(Member.builder()
                .email("redis-failure-" + UUID.randomUUID() + "@example.test")
                .password("not-used")
                .name("레디스오류테스트")
                .role(roleRepository.findByRoleName("ROLE_USER").orElseThrow())
                .status("ACTIVE")
                .build());
    }

    @AfterEach
    void deleteTestData() {
        Mockito.reset(redissonClient, redisConnectionFactory);
        jdbc.update("DELETE FROM RESERVATION WHERE ROOM_ID = ?", roomId);
        jdbc.update("DELETE FROM ROOM_INVENTORY WHERE ROOM_ID = ?", roomId);
        jdbc.update("DELETE FROM ROOM WHERE ROOM_ID = ?", roomId);
        jdbc.update("DELETE FROM MEMBER WHERE MEMBER_ID = ?", member.getMemberId());
    }

    @Test
    @DisplayName("예약 저장 뒤 락 해제가 실패해도 예약은 성공으로 응답한다")
    void unlockFailsAfterReserve() {
        failOnUnlock();

        Throwable error = catchThrowable(
                () -> lockFacade.reservePendingWithLock(member.getMemberId(), roomId, CHECK_IN, CHECK_IN.plusDays(1)));

        assertSavedAndSucceeded("락 해제 실패", error, "PENDING");
    }

    @Test
    @DisplayName("예약 저장 뒤 목록 캐시 삭제가 실패해도 예약은 성공으로 응답한다")
    void cacheEvictFailsAfterReserve() {
        // 캐시 삭제는 비동기 연결을 사용한다
        ReactiveRedisConnectionFactory reactive = (ReactiveRedisConnectionFactory) redisConnectionFactory;
        doThrow(new RedisConnectionFailureException("캐시 삭제 실패")).when(reactive).getReactiveConnection();

        Throwable error = catchThrowable(
                () -> lockFacade.reservePendingWithLock(member.getMemberId(), roomId, CHECK_IN, CHECK_IN.plusDays(1)));

        verify(reactive, timeout(5_000).atLeastOnce()).getReactiveConnection(); // 실제로 실패를 거쳤는지 확인
        assertSavedAndSucceeded("캐시 삭제 실패", error, "PENDING");
    }

    @Test
    @DisplayName("결제 확정 저장 뒤 락 해제가 실패해도 자동 환불하지 않는다")
    void unlockFailsAfterPaymentConfirm() {
        String orderId = reservationService
                .reservePending(member.getMemberId(), roomId, CHECK_IN, CHECK_IN.plusDays(1)).orderId();
        PaymentConfirmRequest request = new PaymentConfirmRequest();
        ReflectionTestUtils.setField(request, "paymentKey", "test-payment-key");
        ReflectionTestUtils.setField(request, "orderId", orderId);
        ReflectionTestUtils.setField(request, "amount", 10_000);
        failOnUnlock();

        Throwable error = catchThrowable(() -> paymentService.confirm(member.getEmail(), request));

        long refunds = mockingDetails(tossPaymentService).getInvocations().stream()
                .filter(i -> i.getMethod().getName().equals("cancelPayment")).count();
        System.out.println("[재현] 결제 확정 중 환불 호출 " + refunds + "회, DB 상태 " + jdbc.queryForList(
                "SELECT STATUS FROM RESERVATION WHERE ROOM_ID = ?", String.class, roomId));
        assertThat(refunds).as("환불 호출 수").isZero();
        assertSavedAndSucceeded("결제 확정 중 락 해제 실패", error, "COMPLETED");
    }

    /** 락은 실제로 풀되 응답을 받지 못한 상황 */
    private void failOnUnlock() {
        doAnswer(invocation -> {
            RLock real = (RLock) invocation.callRealMethod();
            RLock broken = Mockito.spy(real);
            doAnswer(unlock -> {
                real.unlock();
                throw new RedisException("락 해제 실패");
            }).when(broken).unlock();
            return broken;
        }).when(redissonClient).getLock(anyString());
    }

    private void assertSavedAndSucceeded(String scenario, Throwable error, String status) {
        List<String> statuses = jdbc.queryForList(
                "SELECT STATUS FROM RESERVATION WHERE ROOM_ID = ?", String.class, roomId);
        Integer remaining = jdbc.queryForObject(
                "SELECT AVAILABLE_COUNT FROM ROOM_INVENTORY WHERE ROOM_ID = ?", Integer.class, roomId);
        System.out.printf("[재현] %s → DB 예약 %s, 남은 재고 %d/5, 호출 결과 %s%n", scenario, statuses, remaining,
                error == null ? "성공" : "실패(" + error.getClass().getSimpleName() + ": " + error.getMessage() + ")");

        assertThat(statuses).containsExactly(status);
        assertThat(remaining).isEqualTo(4);
        assertThat(error).as("호출 결과").isNull();
    }
}
