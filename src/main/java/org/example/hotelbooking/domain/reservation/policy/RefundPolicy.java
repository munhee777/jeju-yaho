package org.example.hotelbooking.domain.reservation.policy;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

/**
 * 예약 취소 환불 정책.
 *
 * 소비자분쟁해결기준(숙박업)의 '성수기 주중' 구간을 계절/요일 구분 없이 단순화해 적용하고,
 * 예약 후 24시간 이내(체크인 전날까지) 무료취소를 더했다.
 *
 *  체크인까지 10일 이상 : 100%
 *            7~9일     :  90%
 *            5~6일     :  70%
 *            3~4일     :  50%
 *            당일~2일  :  20%
 *  숙소 관리자(호스트)의 취소 : 항상 100%
 */
public final class RefundPolicy {

    private RefundPolicy() {
    }

    /**
     * @param bookedAt 예약 생성 시각 (now와 같은 시간대 기준)
     * @param today    한국 시간 기준 오늘 날짜
     */
    public static int refundRate(boolean cancelledByHost, LocalDateTime bookedAt, LocalDateTime now,
                                 LocalDate today, LocalDate checkIn) {
        if (cancelledByHost) {
            return 100;
        }
        long daysLeft = ChronoUnit.DAYS.between(today, checkIn);

        boolean within24Hours = bookedAt != null && now.isBefore(bookedAt.plusHours(24));
        if (within24Hours && daysLeft >= 1) {
            return 100;
        }
        if (daysLeft >= 10) return 100;
        if (daysLeft >= 7) return 90;
        if (daysLeft >= 5) return 70;
        if (daysLeft >= 3) return 50;
        return 20;
    }

    // 원 단위 미만은 버림
    public static int refundAmount(int totalPrice, int rate) {
        return Math.toIntExact((long) totalPrice * rate / 100);
    }
}
