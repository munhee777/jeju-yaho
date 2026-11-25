package org.example.hotelbooking.domain.reservation;

import org.example.hotelbooking.domain.reservation.policy.RefundPolicy;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.LocalDate;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

class RefundPolicyTest {

    private final LocalDate today = LocalDate.of(2026, 12, 1);
    private final LocalDateTime now = today.atTime(12, 0);
    private final LocalDateTime longAgo = now.minusDays(30);

    @ParameterizedTest(name = "체크인 {0}일 전 → {1}%")
    @CsvSource({"30,100", "10,100", "9,90", "7,90", "6,70", "5,70", "4,50", "3,50", "2,20", "1,20", "0,20"})
    void guestRateByDaysLeft(int daysLeft, int expected) {
        assertThat(RefundPolicy.refundRate(false, longAgo, now, today, today.plusDays(daysLeft)))
                .isEqualTo(expected);
    }

    @Test
    @DisplayName("예약 후 24시간 이내면 체크인 전날까지 전액 환불")
    void freeWithin24Hours() {
        LocalDateTime justBooked = now.minusHours(23);

        assertThat(RefundPolicy.refundRate(false, justBooked, now, today, today.plusDays(1))).isEqualTo(100);
        // 체크인 당일은 24시간 이내여도 무료취소 대상이 아니다
        assertThat(RefundPolicy.refundRate(false, justBooked, now, today, today)).isEqualTo(20);
        // 정확히 24시간이 지나면 일반 기준
        assertThat(RefundPolicy.refundRate(false, now.minusHours(24), now, today, today.plusDays(1))).isEqualTo(20);
    }

    @Test
    @DisplayName("숙소 관리자가 취소하면 항상 전액 환불")
    void hostCancelIsFullRefund() {
        assertThat(RefundPolicy.refundRate(true, longAgo, now, today, today)).isEqualTo(100);
    }

    @Test
    @DisplayName("환불액은 원 단위 미만을 버리고, 큰 금액도 넘치지 않는다")
    void refundAmount() {
        assertThat(RefundPolicy.refundAmount(99_999, 70)).isEqualTo(69_999);
        assertThat(RefundPolicy.refundAmount(100_000_000, 90)).isEqualTo(90_000_000);
    }
}
