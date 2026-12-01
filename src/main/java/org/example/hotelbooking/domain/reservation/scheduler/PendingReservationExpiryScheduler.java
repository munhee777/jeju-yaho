package org.example.hotelbooking.domain.reservation.scheduler;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.example.hotelbooking.domain.payment.service.PaymentService;
import org.example.hotelbooking.domain.reservation.entity.Reservation;
import org.example.hotelbooking.domain.reservation.repository.ReservationRepository;
import org.example.hotelbooking.global.alert.AdminAlertService;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 결제 시간이 지난 PENDING 예약을 정리한다. 결제되지 않은 예약은 재고 선점을 풀고,
 * 승인을 요청한 예약은 결제를 조회해 확정·해제하며, 확인하지 못하면 다음 주기에 다시 시도한다.
 * 승인을 요청한 예약은 만료 전에도 조회해, 결제가 확인되면 바로 확정한다.
 * 해제는 객실 락 안에서 수행되므로, 같은 시점의 결제 확정과 경합해도 재고가 어긋나지 않는다.
 * 환불에 실패한 건도 다시 시도한다. 분산 락으로 여러 서버가 동시에 실행하지 않는다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PendingReservationExpiryScheduler {

    private final ReservationRepository reservationRepository;
    private final PaymentService paymentService;
    private final RedissonClient redissonClient;
    private final AdminAlertService adminAlertService;

    @Scheduled(fixedDelay = 60_000)
    public void releaseExpiredPendingReservations() {
        // 서버가 여러 대여도 한 번에 한 대만 실행한다. 다른 서버가 처리 중이면 이번 주기는 건너뛴다
        RLock lock = redissonClient.getLock("scheduler:pending-reservations");
        if (!lock.tryLock()) {
            return;
        }
        try {
            settlePendingReservations();
            reservationRepository.findByStatus(Reservation.REFUND_REQUIRED).forEach(this::retryRefund);
        } finally {
            lock.unlock();
        }
    }

    private void settlePendingReservations() {
        LocalDateTime now = LocalDateTime.now();
        for (Reservation reservation : reservationRepository.findPendingToSettle(now, now.minusMinutes(1))) {
            boolean settled = false;
            try {
                settled = paymentService.settlePending(reservation, reservation.getExpiresAt().isBefore(now));
            } catch (Exception e) {
                // 한 건이 실패해도 나머지는 계속 처리하고, 다음 주기에 다시 시도된다
                log.warn("만료 예약 정리 실패 - reservationId: {}", reservation.getReservationId(), e);
            }
            if (!settled && reservation.getExpiresAt().isBefore(now.minusMinutes(5))) {
                adminAlertService.notifyOnce("pending:" + reservation.getOrderId(), "결제 예약 정리 지연",
                        "예약 ID " + reservation.getReservationId() + "가 결제 시간이 지나고도 정리되지 않았습니다. "
                                + "토스 결제 상태를 확인해 주세요.");
            }
        }
    }

    private void retryRefund(Reservation reservation) {
        try {
            paymentService.retryRefund(reservation);
        } catch (Exception e) {
            log.warn("환불 재시도 실패 - reservationId: {}", reservation.getReservationId(), e);
        }
    }
}
