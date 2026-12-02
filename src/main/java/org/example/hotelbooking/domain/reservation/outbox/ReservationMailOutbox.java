package org.example.hotelbooking.domain.reservation.outbox;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.example.hotelbooking.domain.member.service.MailService;
import org.example.hotelbooking.domain.member.service.MailService.ReservationConfirmation;
import org.example.hotelbooking.domain.reservation.entity.Reservation;
import org.example.hotelbooking.domain.reservation.repository.ReservationRepository;
import org.example.hotelbooking.domain.room.entity.Room;
import org.example.hotelbooking.global.alert.AdminAlertService;
import org.hibernate.Hibernate;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;

/**
 * 예약 확정 메일을 예약과 같은 트랜잭션에서 DB에 저장해 두고 보낸다. 보내지 못하면 간격을 늘려 다시 보내며,
 * 서버가 꺼져도 남아 있다. 메일 내용은 보낼 때 예약에서 다시 읽으므로 개인정보를 따로 저장하지 않는다.
 * 같은 메일을 여러 서버나 스레드가 동시에 처리해도 먼저 선점한 한 곳만 보낸다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReservationMailOutbox {

    static final int MAX_ATTEMPTS = 5;
    private static final int[] RETRY_DELAY_SECONDS = {60, 300, 1800, 7200};

    // 시각 컬럼은 시간대가 없는 TIMESTAMP다. DB 서버와 JDBC 세션의 시간대가 다르면 SYSTIMESTAMP와 비교할 때 어긋나므로
    // 저장과 비교 모두 UTC 기준(SYS_EXTRACT_UTC)으로 통일한다. (서버가 여러 대여도 같은 기준)
    // 보낼 차례가 된 PENDING이거나, 처리 중에 서버가 꺼져 10분 넘게 멈춘 SENDING
    private static final String DUE = "((STATUS = 'PENDING' AND NEXT_ATTEMPT_AT <= SYS_EXTRACT_UTC(SYSTIMESTAMP)) "
            + "OR (STATUS = 'SENDING' AND CLAIMED_AT < SYS_EXTRACT_UTC(SYSTIMESTAMP) - INTERVAL '10' MINUTE))";

    private final JdbcTemplate jdbc;
    private final ReservationRepository reservationRepository;
    private final MailService mailService;
    private final AdminAlertService adminAlertService;
    private final PlatformTransactionManager transactionManager;

    /**
     * 확정과 같은 트랜잭션 안에서 부른다. 테이블이 아직 없으면 false를 돌려주고, 호출한 쪽이 기존 방식으로 보낸다.
     */
    public boolean enqueue(Long reservationId) {
        try {
            jdbc.update("INSERT INTO RESERVATION_MAIL_OUTBOX (RESERVATION_ID, NEXT_ATTEMPT_AT) "
                    + "SELECT ?, SYS_EXTRACT_UTC(SYSTIMESTAMP) FROM DUAL WHERE NOT EXISTS "
                    + "(SELECT 1 FROM RESERVATION_MAIL_OUTBOX WHERE RESERVATION_ID = ?)", reservationId, reservationId);
            return true;
        } catch (DataAccessException e) {
            log.warn("메일 아웃박스에 저장하지 못해 기존 방식으로 보냅니다. docs/sql/004를 실행했는지 확인하세요: {}", e.getMessage());
            return false;
        }
    }

    /** 커밋 직후 바로 한 번 보낸다. 실패하면 processDue가 다시 보낸다. */
    @Async
    public void processLater(Long reservationId) {
        process(reservationId);
    }

    /** 보낼 차례가 된 메일을 처리한다. 주기적으로 부른다. */
    public void processDue() {
        List<Long> due;
        try {
            due = jdbc.queryForList("SELECT RESERVATION_ID FROM RESERVATION_MAIL_OUTBOX WHERE " + DUE
                    + " ORDER BY NEXT_ATTEMPT_AT FETCH FIRST 20 ROWS ONLY", Long.class);
        } catch (DataAccessException e) {
            log.debug("메일 아웃박스를 읽지 못했습니다 (테이블이 없을 수 있음): {}", e.getMessage());
            return;
        }
        due.forEach(this::process);
    }

    void process(Long reservationId) {
        int claimed = jdbc.update("UPDATE RESERVATION_MAIL_OUTBOX SET STATUS = 'SENDING', CLAIMED_AT = SYS_EXTRACT_UTC(SYSTIMESTAMP) "
                + "WHERE RESERVATION_ID = ? AND " + DUE, reservationId);
        if (claimed == 0) {
            return; // 다른 곳이 처리 중이거나 아직 보낼 차례가 아님
        }

        String error = null;
        try {
            if (mailService.sendConfirmationOnce(load(reservationId))) {
                jdbc.update("UPDATE RESERVATION_MAIL_OUTBOX SET STATUS = 'SENT', SENT_AT = SYS_EXTRACT_UTC(SYSTIMESTAMP), "
                        + "ATTEMPTS = ATTEMPTS + 1, LAST_ERROR = NULL WHERE RESERVATION_ID = ?", reservationId);
                return;
            }
            error = "메일 서버가 발송을 거절하거나 연결하지 못했습니다.";
        } catch (RuntimeException e) {
            error = e.toString();
        }
        recordFailure(reservationId, error);
    }

    private void recordFailure(Long reservationId, String error) {
        String message = error.length() > 500 ? error.substring(0, 500) : error;
        int attempts = jdbc.queryForObject("SELECT ATTEMPTS FROM RESERVATION_MAIL_OUTBOX WHERE RESERVATION_ID = ?",
                Integer.class, reservationId) + 1;
        if (attempts >= MAX_ATTEMPTS) {
            jdbc.update("UPDATE RESERVATION_MAIL_OUTBOX SET STATUS = 'FAILED', ATTEMPTS = ?, LAST_ERROR = ? "
                    + "WHERE RESERVATION_ID = ?", attempts, message, reservationId);
            adminAlertService.notifyOnce("mail:" + reservationId, "예약 확정 메일 발송 실패",
                    "예약 ID " + reservationId + "의 확정 메일을 " + attempts + "번 시도했지만 보내지 못했습니다. 마지막 오류: " + message);
            return;
        }
        jdbc.update("UPDATE RESERVATION_MAIL_OUTBOX SET STATUS = 'PENDING', ATTEMPTS = ?, LAST_ERROR = ?, "
                + "NEXT_ATTEMPT_AT = SYS_EXTRACT_UTC(SYSTIMESTAMP) + NUMTODSINTERVAL(?, 'SECOND') WHERE RESERVATION_ID = ?",
                attempts, message, RETRY_DELAY_SECONDS[attempts - 1], reservationId);
    }

    private ReservationConfirmation load(Long reservationId) {
        return new TransactionTemplate(transactionManager).execute(status -> {
            Reservation reservation = reservationRepository.findById(reservationId).orElseThrow();
            Room room = reservation.getRoom();
            var accommodation = room.getAccommodation();
            var member = reservation.getMember();
            Hibernate.initialize(accommodation);
            return new ReservationConfirmation(member.getEmail(), member.getName(), reservation.getReservationId(),
                    accommodation.getContentId(), accommodation.getTitle(), accommodation.getAddr(), accommodation.getTel(),
                    accommodation.getCheckinTime(), accommodation.getCheckoutTime(), room.getRoomTitle(),
                    reservation.getCheckInDate(), reservation.getCheckOutDate(), reservation.getTotalPrice());
        });
    }
}
