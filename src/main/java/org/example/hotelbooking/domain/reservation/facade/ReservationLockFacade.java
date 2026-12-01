package org.example.hotelbooking.domain.reservation.facade;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.example.hotelbooking.domain.reservation.dto.ReservationDto;
import org.example.hotelbooking.domain.reservation.repository.ReservationRepository;
import org.example.hotelbooking.domain.reservation.service.ReservationService;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * 객실 단위 분산 락(Redisson)을 잡은 상태에서 재고를 변경하는 서비스 로직을 실행한다.
 * 락 안에서 트랜잭션이 커밋까지 끝나도록, 락은 항상 @Transactional 서비스 바깥에서 잡는다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ReservationLockFacade {

    private final RedissonClient redissonClient;
    private final ReservationService reservationService;
    private final ReservationRepository reservationRepository;

    // 💡 결제 전: 재고를 선점하고 PENDING 예약 + 주문번호 발급
    public ReservationDto.PrepareResponse reservePendingWithLock(Long memberId, Long roomId, LocalDate checkIn, LocalDate checkOut) {
        return executeWithLock(roomId, "예약",
                () -> reservationService.reservePending(memberId, roomId, checkIn, checkOut));
    }

    // 💡 결제 승인 후: PENDING → COMPLETED
    public void confirmWithLock(Long roomId, String orderId, String paymentKey) {
        executeWithLock(roomId, "예약 확정", () -> {
            reservationService.confirmPending(orderId, paymentKey);
            return null;
        });
    }

    // 💡 결제 거절 / 시간 초과: PENDING 선점 해제 + 재고 반환
    public void releasePendingWithLock(Long roomId, Long reservationId, String checkedPaymentKey) {
        executeWithLock(roomId, "선점 해제", () -> {
            reservationService.releasePending(reservationId, checkedPaymentKey);
            return null;
        });
    }

    public void cancelReservationWithLock(Long reservationId, Long memberId) {
        // 락을 걸 roomId를 알아내기 위해 예약 정보 먼저 조회
        Long roomId = reservationRepository.findById(reservationId)
                .orElseThrow(() -> new IllegalArgumentException("존재하지 않는 예약입니다."))
                .getRoom().getRoomId();

        executeWithLock(roomId, "취소", () -> {
            reservationService.cancelReservation(reservationId, memberId);
            return null;
        });
    }

    private <T> T executeWithLock(Long roomId, String action, Supplier<T> task) {
        // 객실 고유 ID를 기반으로 락 키 생성 (해당 객실에 대해서만 줄을 세움)
        RLock lock = redissonClient.getLock("room_lock:" + roomId);

        boolean locked = false;
        try {
            // 최대 5초 대기. 유지 시간(leaseTime)은 지정하지 않는다:
            // Redisson watchdog이 작업이 끝날 때까지 락을 자동 연장하고, 서버가 죽으면 약 30초 후 만료된다.
            locked = lock.tryLock(5, TimeUnit.SECONDS);
            if (!locked) {
                log.warn("{} 락 획득 실패 - roomId: {}", action, roomId);
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "현재 처리량이 많아 지연되고 있습니다. 잠시 후 다시 시도해주세요.");
            }
            return task.get();

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.error("{} 락 대기 중 인터럽트 발생", action, e);
            throw new RuntimeException(action + " 처리 중 시스템 오류가 발생했습니다.");
        } finally {
            // 로직이 끝나면 반드시 락 반납
            if (locked) {
                unlockQuietly(lock, roomId, action);
            }
        }
    }

    // 이 시점에는 DB 커밋이 끝났으므로, 해제 오류가 결과를 실패로 바꾸면 안 된다 (결제 확정이면 자동 환불까지 실행된다).
    // unlock()은 실패해도 watchdog 연장을 멈추므로 남은 락은 만료된다. 보유 여부를 먼저 조회하면 그 호출이 실패할 때 unlock을 건너뛴다.
    private void unlockQuietly(RLock lock, Long roomId, String action) {
        try {
            lock.unlock();
        } catch (RuntimeException e) {
            log.warn("{} 락 해제 실패 - 만료되면 풀립니다. roomId: {}", action, roomId, e);
        }
    }
}
