package org.example.hotelbooking.domain.reservation;

import org.example.hotelbooking.domain.member.entity.Member;
import org.example.hotelbooking.domain.reservation.entity.Reservation;
import org.example.hotelbooking.domain.reservation.repository.ReservationRepository;
import org.example.hotelbooking.domain.reservation.service.ReservationService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class CancelTargetTest {

    private static final long GUEST = 1L, HOST = 2L, STRANGER = 3L;

    @Mock ReservationRepository reservationRepository;
    @InjectMocks ReservationService reservationService;

    private final LocalDate today = LocalDate.now(ZoneId.of("Asia/Seoul"));

    @Test
    @DisplayName("같은 체크인 당일 예약도 게스트는 20%, 숙소 관리자는 100% 환불")
    void rateDependsOnWhoCancels() {
        givenReservation(today, today.plusDays(1));

        assertThat(reservationService.getCancelTarget(10L, GUEST).refundAmount()).isEqualTo(20_000);
        assertThat(reservationService.getCancelTarget(10L, HOST).refundAmount()).isEqualTo(100_000);
    }

    @Test
    @DisplayName("체크인 날짜가 지나면 게스트는 취소할 수 없고 숙소 관리자는 가능하다")
    void afterCheckInOnlyHost() {
        givenReservation(today.minusDays(1), today.plusDays(2));

        assertThatThrownBy(() -> reservationService.getCancelTarget(10L, GUEST))
                .isInstanceOf(IllegalStateException.class);
        assertThat(reservationService.getCancelTarget(10L, HOST).refundRate()).isEqualTo(100);
    }

    @Test
    @DisplayName("예약자도 숙소 관리자도 아니면 취소할 수 없다")
    void strangerRejected() {
        givenReservation(today.plusDays(20), today.plusDays(21));

        assertThatThrownBy(() -> reservationService.getCancelTarget(10L, STRANGER))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private void givenReservation(LocalDate checkIn, LocalDate checkOut) {
        Reservation reservation = mock(Reservation.class, RETURNS_DEEP_STUBS);
        Member guest = mock(Member.class);
        Member host = mock(Member.class);
        lenient().when(guest.getMemberId()).thenReturn(GUEST);
        lenient().when(host.getMemberId()).thenReturn(HOST);
        lenient().when(reservation.getMember()).thenReturn(guest);
        lenient().when(reservation.getRoom().getAccommodation().getHost()).thenReturn(host);
        lenient().when(reservation.getStatus()).thenReturn(Reservation.COMPLETED);
        lenient().when(reservation.getCheckInDate()).thenReturn(checkIn);
        lenient().when(reservation.getCheckOutDate()).thenReturn(checkOut);
        lenient().when(reservation.getTotalPrice()).thenReturn(100_000);
        lenient().when(reservation.getCreatedAt()).thenReturn(null);
        lenient().when(reservation.getPaymentKey()).thenReturn("pay_key");
        when(reservationRepository.findById(10L)).thenReturn(Optional.of(reservation));
    }
}
