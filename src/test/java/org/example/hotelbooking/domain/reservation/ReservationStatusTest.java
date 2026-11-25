package org.example.hotelbooking.domain.reservation;

import org.example.hotelbooking.domain.reservation.entity.Reservation;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ReservationStatusTest {

    @ParameterizedTest
    @ValueSource(strings = {Reservation.PENDING, Reservation.EXPIRED, Reservation.CANCELED})
    @DisplayName("결제 완료 상태가 아니면 취소할 수 없다 (재고 이중 반환 방지)")
    void onlyCompletedCanBeCanceled(String status) {
        Reservation reservation = Reservation.builder().status(status).build();

        assertThatThrownBy(reservation::cancel).isInstanceOf(IllegalStateException.class);
        assertThat(reservation.getStatus()).isEqualTo(status);
    }

    @Test
    @DisplayName("확정하면 결제 키를 저장하고, 확정된 예약은 취소할 수 있다")
    void confirmStoresPaymentKey() {
        Reservation reservation = Reservation.builder().status(Reservation.PENDING).build();

        reservation.confirm("pay_key");
        assertThat(reservation.getPaymentKey()).isEqualTo("pay_key");

        reservation.cancel();
        assertThat(reservation.getStatus()).isEqualTo(Reservation.CANCELED);
    }
}
