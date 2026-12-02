package org.example.hotelbooking.domain.reservation.outbox;

import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 보내지 못했거나 서버가 꺼져 멈춘 확정 메일을 주기적으로 다시 보낸다. 여러 서버가 돌아도 한 곳만 선점해 보낸다. */
@Component
@RequiredArgsConstructor
public class ReservationMailOutboxScheduler {

    private final ReservationMailOutbox outbox;

    @Scheduled(fixedDelay = 30_000)
    public void resendDueMails() {
        outbox.processDue();
    }
}
