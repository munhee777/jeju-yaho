package org.example.hotelbooking;

import org.example.hotelbooking.domain.accommodation.repository.AccommodationRepository;
import org.example.hotelbooking.domain.member.entity.Member;
import org.example.hotelbooking.domain.member.repository.MemberRepository;
import org.example.hotelbooking.domain.member.repository.RoleRepository;
import org.example.hotelbooking.domain.member.service.MailService;
import org.example.hotelbooking.domain.reservation.outbox.ReservationMailOutbox;
import org.example.hotelbooking.domain.reservation.service.ReservationService;
import org.example.hotelbooking.domain.room.entity.Room;
import org.example.hotelbooking.domain.room.entity.RoomInventory;
import org.example.hotelbooking.domain.room.repository.RoomInventoryRepository;
import org.example.hotelbooking.domain.room.repository.RoomRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** 예약 확정 메일을 예약과 같은 트랜잭션에서 저장해 두고, 실패하거나 서버가 꺼져도 다시 보내는지 확인한다. */
class ReservationMailOutboxTest extends IntegrationTestSupport {

    private static final LocalDate CHECK_IN = LocalDate.now().plusYears(1);
    private static final String PAYMENT_KEY = "outbox-test-key";

    @Autowired ReservationService reservationService;
    @Autowired ReservationMailOutbox outbox;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired RoomRepository roomRepository;
    @Autowired RoomInventoryRepository inventoryRepository;
    @Autowired AccommodationRepository accommodationRepository;
    @Autowired MemberRepository memberRepository;
    @Autowired RoleRepository roleRepository;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean MailService mailService;

    private Long roomId;
    private Member member;
    private String orderId;

    @BeforeEach
    void createPendingOrder() {
        String contentId = jdbc.queryForObject("SELECT MIN(CONTENT_ID) FROM ACCOMMODATION", String.class);
        Room room = roomRepository.save(Room.builder()
                .accommodation(accommodationRepository.findById(contentId).orElseThrow())
                .roomTitle("메일 아웃박스 테스트 객실").pricePerNight(10_000).build());
        roomId = room.getRoomId();
        inventoryRepository.save(RoomInventory.builder().room(room).inventoryDate(CHECK_IN).availableCount(5).build());
        member = memberRepository.save(Member.builder()
                .email("outbox-" + UUID.randomUUID() + "@example.test").password("not-used").name("아웃박스테스트")
                .role(roleRepository.findByRoleName("ROLE_USER").orElseThrow()).status("ACTIVE").build());
        orderId = reservationService.reservePending(member.getMemberId(), roomId, CHECK_IN, CHECK_IN.plusDays(1)).orderId();
    }

    @AfterEach
    void deleteTestData() {
        jdbc.update("DELETE FROM RESERVATION WHERE ROOM_ID = ?", roomId);
        jdbc.update("DELETE FROM ROOM_INVENTORY WHERE ROOM_ID = ?", roomId);
        jdbc.update("DELETE FROM ROOM WHERE ROOM_ID = ?", roomId);
        jdbc.update("DELETE FROM MEMBER WHERE MEMBER_ID = ?", member.getMemberId());
    }

    @Test
    @DisplayName("확정이 저장될 때만 메일 요청이 함께 저장된다")
    void savedWithConfirmation() {
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        transaction.executeWithoutResult(tx -> {
            reservationService.confirmPending(orderId, PAYMENT_KEY);
            tx.setRollbackOnly();
        });
        assertThat(outboxRows()).as("롤백 뒤 메일 요청").isZero();

        when(mailService.sendConfirmationOnce(any())).thenReturn(false);
        reservationService.confirmPending(orderId, PAYMENT_KEY);
        awaitFirstAttempt();

        assertThat(outboxRows()).as("커밋 뒤 메일 요청").isEqualTo(1);
    }

    @Test
    @DisplayName("확정되면 바로 메일을 보내고 발송 완료로 기록한다")
    void sentRightAfterCommit() {
        when(mailService.sendConfirmationOnce(any())).thenReturn(true);

        reservationService.confirmPending(orderId, PAYMENT_KEY);

        awaitFirstAttempt();
        assertThat(status()).isEqualTo("SENT");
    }

    @Test
    @DisplayName("보내지 못하면 나중에 다시 보낸다. 다음 시도 시각 전에는 보내지 않는다")
    void retriedLater() {
        when(mailService.sendConfirmationOnce(any())).thenReturn(false, true);
        reservationService.confirmPending(orderId, PAYMENT_KEY);
        awaitFirstAttempt();
        assertThat(attempts()).isEqualTo(1);

        outbox.processDue(); // 아직 다음 시도 시각 전
        verify(mailService, times(1)).sendConfirmationOnce(any());

        makeDue();
        outbox.processDue();

        assertThat(status()).isEqualTo("SENT");
        assertThat(attempts()).isEqualTo(2);
        verify(mailService, times(2)).sendConfirmationOnce(any());
    }

    @Test
    @DisplayName("5번 모두 실패하면 실패로 기록하고 관리자에게 한 번 알린다")
    void failsAfterFiveAttempts() {
        when(mailService.sendConfirmationOnce(any())).thenReturn(false);
        reservationService.confirmPending(orderId, PAYMENT_KEY);
        awaitFirstAttempt();

        for (int i = 0; i < 6; i++) {
            makeDue();
            outbox.processDue();
        }

        assertThat(status()).isEqualTo("FAILED");
        assertThat(attempts()).isEqualTo(5);
        verify(mailService, times(5)).sendConfirmationOnce(any());
        verify(mailService, times(1)).sendAdminAlert(any(), any());
    }

    @Test
    @DisplayName("같은 메일을 두 곳에서 동시에 처리해도 한 번만 보낸다")
    void claimedByOneWorker() throws Exception {
        reservationService.confirmPending(orderId, PAYMENT_KEY);
        awaitFirstAttempt();
        jdbc.update("UPDATE RESERVATION_MAIL_OUTBOX SET STATUS = 'PENDING', ATTEMPTS = 0, NEXT_ATTEMPT_AT = SYS_EXTRACT_UTC(SYSTIMESTAMP) - INTERVAL '1' MINUTE, SENT_AT = NULL");
        clearInvocations(mailService);
        AtomicInteger sent = new AtomicInteger();
        when(mailService.sendConfirmationOnce(any())).thenAnswer(invocation -> {
            sent.incrementAndGet();
            Thread.sleep(500);
            return true;
        });

        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<?> a = pool.submit(() -> { start.await(); outbox.processDue(); return null; });
            Future<?> b = pool.submit(() -> { start.await(); outbox.processDue(); return null; });
            start.countDown();
            a.get(30, TimeUnit.SECONDS);
            b.get(30, TimeUnit.SECONDS);
        }

        assertThat(sent).hasValue(1);
        assertThat(status()).isEqualTo("SENT");
    }

    @Test
    @DisplayName("처리 중에 서버가 꺼져 멈춘 메일은 시간이 지나면 다시 보낸다")
    void abandonedClaimIsRetaken() {
        reservationService.confirmPending(orderId, PAYMENT_KEY);
        awaitFirstAttempt();
        jdbc.update("UPDATE RESERVATION_MAIL_OUTBOX SET STATUS = 'SENDING', CLAIMED_AT = SYS_EXTRACT_UTC(SYSTIMESTAMP) - INTERVAL '30' MINUTE");
        clearInvocations(mailService);
        when(mailService.sendConfirmationOnce(any())).thenReturn(true);

        outbox.processDue();

        assertThat(status()).isEqualTo("SENT");
    }

    @Test
    @DisplayName("아웃박스 테이블이 아직 없어도 확정은 성공하고, 기존 방식으로 메일을 보낸다")
    void fallsBackWhenTableIsMissing() {
        jdbc.execute("ALTER TABLE RESERVATION_MAIL_OUTBOX RENAME TO RESERVATION_MAIL_OUTBOX_OFF");
        try {
            reservationService.confirmPending(orderId, PAYMENT_KEY);

            verify(mailService, timeout(5_000)).sendReservationConfirmation(
                    any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any());
            assertThat(jdbc.queryForObject("SELECT STATUS FROM RESERVATION WHERE ROOM_ID = ?", String.class, roomId))
                    .isEqualTo("COMPLETED");
        } finally {
            jdbc.execute("ALTER TABLE RESERVATION_MAIL_OUTBOX_OFF RENAME TO RESERVATION_MAIL_OUTBOX");
        }
    }

    private int outboxRows() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM RESERVATION_MAIL_OUTBOX o JOIN RESERVATION r ON r.RESERVATION_ID = o.RESERVATION_ID WHERE r.ROOM_ID = ?", Integer.class, roomId);
    }

    private String status() {
        return jdbc.queryForObject("SELECT o.STATUS FROM RESERVATION_MAIL_OUTBOX o JOIN RESERVATION r ON r.RESERVATION_ID = o.RESERVATION_ID WHERE r.ROOM_ID = ?", String.class, roomId);
    }

    private int attempts() {
        return jdbc.queryForObject("SELECT o.ATTEMPTS FROM RESERVATION_MAIL_OUTBOX o JOIN RESERVATION r ON r.RESERVATION_ID = o.RESERVATION_ID WHERE r.ROOM_ID = ?", Integer.class, roomId);
    }

    private void makeDue() {
        jdbc.update("UPDATE RESERVATION_MAIL_OUTBOX SET NEXT_ATTEMPT_AT = SYS_EXTRACT_UTC(SYSTIMESTAMP) - INTERVAL '1' MINUTE WHERE STATUS = 'PENDING'");
    }

    /** 확정 직후 비동기로 한 번 시도한다. 그 시도가 끝난 뒤(보낸 결과가 기록된 뒤)에 상태를 다룬다 */
    private void awaitFirstAttempt() {
        verify(mailService, timeout(5_000).atLeastOnce()).sendConfirmationOnce(any());
        long deadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < deadline && "SENDING".equals(status())) {
            try { Thread.sleep(50); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
    }
}
