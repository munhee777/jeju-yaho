package org.example.hotelbooking.domain.reservation.scheduler;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.example.hotelbooking.domain.payment.service.PaymentService;
import org.example.hotelbooking.domain.reservation.entity.Reservation;
import org.example.hotelbooking.domain.reservation.repository.ReservationRepository;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 결제 시간이 지난 PENDING 예약을 정리한다. 결제되지 않은 예약은 재고 선점을 풀고,
 * 승인을 요청한 예약은 결제를 조회해 확정·해제하며, 확인하지 못하면 다음 주기에 다시 시도한다.
 * 승인을 요청한 예약은 만료 전에도 조회해, 결제가 확인되면 바로 확정한다.
 * 해제는 객실 락 안에서 수행되므로, 같은 시점의 결제 확정과 경합해도 재고가 어긋나지 않는다.
 * (서버를 여러 대로 늘릴 경우 중복 실행 방지를 위해 ShedLock 같은 분산 스케줄 락이 필요)
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PendingReservationExpiryScheduler {

    private final ReservationRepository reservationRepository;
    private final PaymentService paymentService;

    @Scheduled(fixedDelay = 60_000)
    public void releaseExpiredPendingReservations() {
        LocalDateTime now = LocalDateTime.now();
        List<Reservation> pending = reservationRepository.findPendingToSettle(now, now.minusMinutes(1));

        for (Reservation reservation : pending) {
            try {
                paymentService.settlePending(reservation, reservation.getExpiresAt().isBefore(now));
            } catch (Exception e) {
                // 한 건이 실패해도 나머지는 계속 처리하고, 다음 주기에 다시 시도된다
                log.warn("만료 예약 정리 실패 - reservationId: {}", reservation.getReservationId(), e);
            }
        }
    }
}
