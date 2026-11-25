package org.example.hotelbooking.domain.payment;

import org.example.hotelbooking.domain.member.entity.Member;
import org.example.hotelbooking.domain.member.repository.MemberRepository;
import org.example.hotelbooking.domain.payment.service.PaymentService;
import org.example.hotelbooking.domain.payment.service.TossPaymentService;
import org.example.hotelbooking.domain.reservation.facade.ReservationLockFacade;
import org.example.hotelbooking.domain.reservation.service.ReservationService;
import org.example.hotelbooking.domain.reservation.service.ReservationService.CancelTarget;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PaymentServiceCancelTest {

    @Mock TossPaymentService tossPaymentService;
    @Mock ReservationService reservationService;
    @Mock ReservationLockFacade reservationLockFacade;
    @Mock MemberRepository memberRepository;
    @InjectMocks PaymentService paymentService;

    @BeforeEach
    void setUp() {
        Member member = mock(Member.class);
        when(member.getMemberId()).thenReturn(1L);
        when(memberRepository.findByEmail("a@test")).thenReturn(Optional.of(member));
    }

    @Test
    @DisplayName("환불에 성공한 뒤에 예약을 취소한다 (전액이면 cancelAmount 없이)")
    void refundThenCancel() {
        givenTarget("pay_key", 100, 100_000);

        String message = paymentService.cancel("a@test", 10L);

        InOrder order = inOrder(tossPaymentService, reservationLockFacade);
        order.verify(tossPaymentService).cancelPayment(eq("pay_key"), eq("예약 취소"), isNull(),
                startsWith("reservation-cancel-10-100000-"));
        order.verify(reservationLockFacade).cancelReservationWithLock(10L, 1L);
        assertThat(message).contains("100,000원");
    }

    @Test
    @DisplayName("정책상 일부만 환불하면 그 금액을 부분 취소로 요청한다")
    void partialRefund() {
        givenTarget("pay_key", 70, 70_000);

        paymentService.cancel("a@test", 10L);

        verify(tossPaymentService).cancelPayment(eq("pay_key"), any(), eq(70_000), any());
    }

    @Test
    @DisplayName("이미 환불된 결제는 다시 환불하지 않고 DB 취소만 마무리한다 (이중 환불 방지)")
    void neverRefundsTwice() {
        givenTarget("pay_key", 50, 50_000);
        when(tossPaymentService.getRefundedAmount("pay_key")).thenReturn(70_000);

        String message = paymentService.cancel("a@test", 10L);

        verify(tossPaymentService, never()).cancelPayment(any(), any(), any(), any());
        verify(reservationLockFacade).cancelReservationWithLock(10L, 1L);
        assertThat(message).contains("70,000원");
    }

    @Test
    @DisplayName("환불이 실패하면 예약을 취소하지 않는다")
    void refundFailureKeepsReservation() {
        givenTarget("pay_key", 100, 100_000);
        doThrow(new IllegalStateException("toss down"))
                .when(tossPaymentService).cancelPayment(any(), any(), any(), any());

        assertStatus(HttpStatus.BAD_GATEWAY);
        verifyNoInteractions(reservationLockFacade);
    }

    @Test
    @DisplayName("환불 이력을 조회하지 못하면 환불도 취소도 하지 않는다")
    void lookupFailureStops() {
        givenTarget("pay_key", 70, 70_000);
        when(tossPaymentService.getRefundedAmount("pay_key")).thenThrow(new RuntimeException("timeout"));

        assertStatus(HttpStatus.BAD_GATEWAY);
        verify(tossPaymentService, never()).cancelPayment(any(), any(), any(), any());
        verifyNoInteractions(reservationLockFacade);
    }

    @Test
    @DisplayName("취소할 수 없는 예약이면 환불을 요청하지 않는다")
    void notCancelableNeverRefunds() {
        when(reservationService.getCancelTarget(10L, 1L))
                .thenThrow(new IllegalStateException("이미 취소된 예약입니다."));

        assertStatus(HttpStatus.CONFLICT);
        verifyNoInteractions(tossPaymentService, reservationLockFacade);
    }

    @Test
    @DisplayName("결제 키가 없는 예약은 환불 없이 취소하고 그 사실을 알린다")
    void legacyReservationWithoutPaymentKey() {
        givenTarget(null, 100, 100_000);

        String message = paymentService.cancel("a@test", 10L);

        verifyNoInteractions(tossPaymentService);
        verify(reservationLockFacade).cancelReservationWithLock(10L, 1L);
        assertThat(message).contains("자동 환불은 진행되지 않았습니다");
    }

    @Test
    @DisplayName("환불 후 DB 취소가 실패하면 다시 시도하라고 안내한다")
    void databaseFailureAfterRefund() {
        givenTarget("pay_key", 100, 100_000);
        doThrow(new RuntimeException("lock timeout"))
                .when(reservationLockFacade).cancelReservationWithLock(10L, 1L);

        assertStatus(HttpStatus.INTERNAL_SERVER_ERROR);
    }

    private void givenTarget(String paymentKey, int rate, int refundAmount) {
        when(reservationService.getCancelTarget(10L, 1L))
                .thenReturn(new CancelTarget(paymentKey, 100_000, rate, refundAmount));
    }

    private void assertStatus(HttpStatus expected) {
        assertThatThrownBy(() -> paymentService.cancel("a@test", 10L))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(expected));
    }
}
