package org.example.hotelbooking.domain.reservation.scheduler;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.example.hotelbooking.domain.reservation.entity.Reservation;
import org.example.hotelbooking.domain.reservation.facade.ReservationLockFacade;
import org.example.hotelbooking.domain.reservation.repository.ReservationRepository;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 결제를 끝내지 않고 이탈한 PENDING 예약의 재고 선점을 풀어준다.
 * 해제는 객실 락 안에서 수행되므로, 같은 시점의 결제 확정과 경합해도 재고가 어긋나지 않는다.
 * (서버를 여러 대로 늘릴 경우 중복 실행 방지를 위해 ShedLock 같은 분산 스케줄 락이 필요)
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PendingReservationExpiryScheduler {

    private final ReservationRepository reservationRepository;
    private final ReservationLockFacade reservationLockFacade;

    @Scheduled(fixedDelay = 60_000)
    public void releaseExpiredPendingReservations() {
        List<Reservation> expired = reservationRepository
                .findByStatusAndExpiresAtBefore(Reservation.PENDING, LocalDateTime.now());

        for (Reservation reservation : expired) {
            try {
                reservationLockFacade.releasePendingWithLock(
                        reservation.getRoom().getRoomId(), reservation.getReservationId());
                log.info("결제 시간 초과로 선점 해제 - reservationId: {}", reservation.getReservationId());
            } catch (Exception e) {
                // 한 건이 실패해도 나머지는 계속 처리하고, 다음 주기에 다시 시도된다
                log.warn("선점 해제 실패 - reservationId: {}", reservation.getReservationId(), e);
            }
        }
    }
}
