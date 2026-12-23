package org.example.hotelbooking;

import org.example.hotelbooking.domain.accommodation.repository.AccommodationRepository;
import org.example.hotelbooking.domain.member.entity.Member;
import org.example.hotelbooking.domain.member.repository.MemberRepository;
import org.example.hotelbooking.domain.member.repository.RoleRepository;
import org.example.hotelbooking.domain.member.service.MailService;
import org.example.hotelbooking.domain.payment.dto.PaymentConfirmRequest;
import org.example.hotelbooking.domain.payment.service.PaymentService;
import org.example.hotelbooking.domain.payment.service.TossPaymentService;
import org.example.hotelbooking.domain.reservation.facade.ReservationLockFacade;
import org.example.hotelbooking.domain.reservation.scheduler.PendingReservationExpiryScheduler;
import org.example.hotelbooking.domain.reservation.service.ReservationService;
import org.example.hotelbooking.domain.room.entity.Room;
import org.example.hotelbooking.domain.room.entity.RoomInventory;
import org.example.hotelbooking.domain.room.repository.RoomInventoryRepository;
import org.example.hotelbooking.domain.room.repository.RoomRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import jakarta.servlet.Filter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

/**
 * 승인 결과를 모르거나 승인 API가 오류를 준 경우에도, 결제 상태와 예약·재고가 어긋나지 않는지 확인한다.
 * 토스 서버의 HTTP 응답만 가짜이고 나머지는 실제 코드다.
 */
class PaymentUncertainResultTest extends IntegrationTestSupport {

    private static final LocalDate CHECK_IN = LocalDate.now().plusYears(1);
    private static final String PAYMENT_KEY = "test-payment-key";
    private static final String CONFIRM_URL = "https://api.tosspayments.com/v1/payments/confirm";
    private static final String LOOKUP_URL = "https://api.tosspayments.com/v1/payments/" + PAYMENT_KEY;

    @Autowired PaymentService paymentService;
    @Autowired TossPaymentService tossPaymentService;
    @Autowired ReservationService reservationService;
    @Autowired ReservationLockFacade lockFacade;
    @Autowired PendingReservationExpiryScheduler scheduler;
    @Autowired RoomRepository roomRepository;
    @Autowired RoomInventoryRepository inventoryRepository;
    @Autowired AccommodationRepository accommodationRepository;
    @Autowired MemberRepository memberRepository;
    @Autowired RoleRepository roleRepository;
    @Autowired JdbcTemplate jdbc;
    @Autowired RedissonClient redisson;
    @Autowired PlatformTransactionManager transactionManager;
    @MockitoBean MailService mailService;
    @Autowired ReservationService reservations;
    @Autowired WebApplicationContext context;
    private final AtomicInteger refunds = new AtomicInteger();

    private Long roomId;
    private Member member;
    private String orderId;
    private MockRestServiceServer toss;

    @BeforeEach
    void createPendingOrder() {
        String contentId = jdbc.queryForObject("SELECT MIN(CONTENT_ID) FROM ACCOMMODATION", String.class);
        Room room = roomRepository.save(Room.builder()
                .accommodation(accommodationRepository.findById(contentId).orElseThrow())
                .roomTitle("결제 테스트 객실")
                .pricePerNight(10_000)
                .build());
        roomId = room.getRoomId();
        inventoryRepository.save(RoomInventory.builder().room(room).inventoryDate(CHECK_IN).availableCount(5).build());
        member = memberRepository.save(Member.builder()
                .email("payment-" + UUID.randomUUID() + "@example.test")
                .password("not-used")
                .name("결제테스트")
                .role(roleRepository.findByRoleName("ROLE_USER").orElseThrow())
                .status("ACTIVE")
                .build());
        orderId = reservationService.reservePending(member.getMemberId(), roomId, CHECK_IN, CHECK_IN.plusDays(1)).orderId();
        toss = MockRestServiceServer
                .bindTo((RestTemplate) ReflectionTestUtils.getField(tossPaymentService, "restTemplate"))
                .ignoreExpectOrder(true).build();
    }

    @AfterEach
    void deleteTestData() {
        jdbc.update("DELETE FROM RESERVATION WHERE ROOM_ID = ?", roomId);
        jdbc.update("DELETE FROM ROOM_INVENTORY WHERE ROOM_ID = ?", roomId);
        jdbc.update("DELETE FROM ROOM WHERE ROOM_ID = ?", roomId);
        jdbc.update("DELETE FROM MEMBER WHERE MEMBER_ID = ?", member.getMemberId());
    }

    @Test
    @DisplayName("승인 응답을 못 받았지만 결제된 주문은 만료 때 해제하지 않고 확정한다")
    void approvedButResponseLost() {
        confirmReturns(HttpStatus.INTERNAL_SERVER_ERROR, "UNKNOWN_PAYMENT_ERROR");
        lookupFails();
        confirmOrder();
        assertState("PENDING", 4);

        toss.reset();
        lookupReturns("DONE", orderId, 10_000);
        expireAndRunScheduler();

        assertState("COMPLETED", 4);
    }

    @Test
    @DisplayName("이미 처리된 결제라는 400 응답은, 조회해 승인됐으면 예약을 확정한다")
    void alreadyProcessed() {
        confirmReturns(HttpStatus.BAD_REQUEST, "ALREADY_PROCESSED_PAYMENT");
        lookupReturns("DONE", orderId, 10_000);

        assertThat(confirmOrder()).as("호출 결과").isNull();

        assertState("COMPLETED", 4);
    }

    @Test
    @DisplayName("처리 중이라는 400 응답에는 재고를 풀지 않는다")
    void alreadyProcessing() {
        confirmReturns(HttpStatus.BAD_REQUEST, "ALREADY_PROCESSING_REQUEST");
        lookupReturns("IN_PROGRESS", orderId, 10_000);

        assertStatus(confirmOrder(), HttpStatus.BAD_GATEWAY);

        assertState("PENDING", 4);
    }

    @Test
    @DisplayName("결제 실패가 조회로 확인되면 바로 재고를 돌려준다")
    void rejected() {
        confirmReturns(HttpStatus.FORBIDDEN, "REJECT_CARD_COMPANY");
        lookupReturns("ABORTED", orderId, 10_000);

        assertStatus(confirmOrder(), HttpStatus.BAD_REQUEST);

        assertState("EXPIRED", 5);
    }

    @Test
    @DisplayName("토스에 없는 결제면 바로 재고를 돌려준다")
    void paymentNotFound() {
        confirmReturns(HttpStatus.NOT_FOUND, "NOT_FOUND_PAYMENT_SESSION");
        lookup(HttpStatus.NOT_FOUND, "{\"code\":\"NOT_FOUND_PAYMENT\"}");

        assertStatus(confirmOrder(), HttpStatus.BAD_REQUEST);

        assertState("EXPIRED", 5);
    }

    @Test
    @DisplayName("만료 때 결제 상태를 조회하지 못하면 해제를 미룬다")
    void lookupUnavailableAtExpiry() {
        confirmReturns(HttpStatus.INTERNAL_SERVER_ERROR, "UNKNOWN_PAYMENT_ERROR");
        lookupFails();
        confirmOrder();

        expireAndRunScheduler();

        assertState("PENDING", 4);
    }

    @Test
    @DisplayName("다른 주문의 결제 키로는 예약이 확정되지 않는다")
    void paymentOfAnotherOrder() {
        confirmReturns(HttpStatus.BAD_REQUEST, "ALREADY_PROCESSED_PAYMENT");
        lookupReturns("DONE", "ORDER_other", 10_000);

        assertThat(confirmOrder()).isNotNull();
        expireAndRunScheduler();

        assertThat(status()).isNotEqualTo("COMPLETED");
    }

    @Test
    @DisplayName("승인을 요청한 적 없는 주문은 토스 조회 없이 해제한다")
    void neverRequested() {
        expireAndRunScheduler();

        assertState("EXPIRED", 5);
        toss.verify(); // 기대한 호출이 없으므로, 호출이 있었다면 해제 전에 실패했다
    }

    @Test
    @DisplayName("결과를 모르는 주문에 다른 결제 키로 승인을 요청하면 거절한다")
    void differentPaymentKey() {
        confirmReturns(HttpStatus.INTERNAL_SERVER_ERROR, "UNKNOWN_PAYMENT_ERROR");
        lookupFails();
        confirmOrder();

        assertStatus(catchThrowable(() -> paymentService.confirm(member.getEmail(), request("another-key"))),
                HttpStatus.CONFLICT);

        assertState("PENDING", 4);
        assertThat(jdbc.queryForObject("SELECT PAYMENT_KEY FROM RESERVATION WHERE ROOM_ID = ?", String.class, roomId))
                .isEqualTo(PAYMENT_KEY);
    }

    @Test
    @DisplayName("같은 결제로 확정이 두 번 실행돼도 실패하지 않는다 (실패하면 자동 환불된다)")
    void confirmTwice() {
        lockFacade.confirmWithLock(roomId, orderId, PAYMENT_KEY);

        assertThat(catchThrowable(() -> lockFacade.confirmWithLock(roomId, orderId, PAYMENT_KEY))).isNull();

        assertState("COMPLETED", 4);
    }

    @Test
    @DisplayName("형식에 맞지 않는 결제 키는 저장하기 전에 거절한다 (조회할 수 없는 키가 재고를 계속 잡지 못하게)")
    void malformedPaymentKey() {
        for (String key : new String[]{"{x}", "orders/other", "a?b=1", "", null, "a".repeat(201)}) {
            assertStatus(catchThrowable(() -> paymentService.confirm(member.getEmail(), request(key))),
                    HttpStatus.BAD_REQUEST);
        }

        expireAndRunScheduler();

        assertState("EXPIRED", 5);
    }

    @Test
    @DisplayName("승인 뒤 객실 락을 얻지 못해 확정이 늦어지면, 환불하지 않고 스케줄러가 확정한다")
    void lockBusyAfterApproval() throws Exception {
        confirmSucceeds();
        countRefunds();
        lookupReturns("DONE", orderId, 10_000);

        Throwable error = whileRoomLocked(() -> {}, this::confirmOrder);

        assertThat(refunds).as("환불 호출 수").hasValue(0);
        assertStatus(error, HttpStatus.BAD_GATEWAY);
        assertState("PENDING", 4);

        ageOrder();
        scheduler.releaseExpiredPendingReservations();
        assertState("COMPLETED", 4);
    }

    @Test
    @DisplayName("락을 기다리는 동안 다른 요청이 확정했으면, 환불하지 않고 성공으로 응답한다")
    void confirmedByAnotherRequestWhileWaiting() throws Exception {
        confirmSucceeds();
        countRefunds();

        Throwable error = whileRoomLocked(() -> reservationService.confirmPending(orderId, PAYMENT_KEY), this::confirmOrder);

        assertThat(refunds).as("환불 호출 수").hasValue(0);
        assertThat(error).as("호출 결과").isNull();
        assertState("COMPLETED", 4);
    }

    @Test
    @DisplayName("승인하는 사이에 선점이 해제돼 확정할 수 없으면 환불한다")
    void releasedDuringApproval() {
        toss.expect(ExpectedCount.once(), requestTo(CONFIRM_URL)).andRespond(request -> {
            reservationService.releasePending(reservationId(), PAYMENT_KEY);
            return withSuccess("{}", MediaType.APPLICATION_JSON).createResponse(request);
        });
        countRefunds();

        assertStatus(confirmOrder(), HttpStatus.CONFLICT);

        assertThat(refunds).as("환불 호출 수").hasValue(1);
        assertState("EXPIRED", 5);
    }

    @Test
    @DisplayName("저장이 취소되면 확정 메일을 보내지 않고, 저장된 뒤에만 보낸다")
    void mailOnlyAfterCommit() {
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);

        transaction.executeWithoutResult(tx -> {
            reservationService.confirmPending(orderId, PAYMENT_KEY);
            tx.setRollbackOnly();
        });
        assertThat(sentMails()).as("롤백 뒤 메일 수").isZero();

        reservationService.confirmPending(orderId, PAYMENT_KEY);
        verify(mailService, timeout(5_000)).sendConfirmationOnce(any()); // 커밋 뒤 아웃박스에서 보낸다
        assertThat(sentMails()).as("커밋 뒤 메일 수").isEqualTo(1);
    }

    @Test
    @DisplayName("승인을 요청한 주문은 만료를 기다리지 않고 결제를 확인한다")
    void settledBeforeExpiry() {
        confirmReturns(HttpStatus.INTERNAL_SERVER_ERROR, "UNKNOWN_PAYMENT_ERROR");
        lookupFails();
        confirmOrder();
        toss.reset();
        lookupReturns("DONE", orderId, 10_000);

        ageOrder();
        scheduler.releaseExpiredPendingReservations();

        assertState("COMPLETED", 4);
    }

    @Test
    @DisplayName("승인을 요청하지 않은 주문은 만료 전에는 해제하지 않는다")
    void unpaidOrderKeptUntilExpiry() {
        ageOrder();

        scheduler.releaseExpiredPendingReservations();

        assertState("PENDING", 4);
    }

    @Test
    @DisplayName("만료 전 조회에서 결제가 없다고 나와도 해제하지 않는다 (승인 요청이 처리 중일 수 있다)")
    void notPaidIsNotReleasedBeforeExpiry() {
        confirmReturns(HttpStatus.INTERNAL_SERVER_ERROR, "UNKNOWN_PAYMENT_ERROR");
        lookupFails();
        confirmOrder();
        toss.reset();
        lookup(HttpStatus.NOT_FOUND, "{\"code\":\"NOT_FOUND_PAYMENT\"}");
        ageOrder();

        scheduler.releaseExpiredPendingReservations();

        assertState("PENDING", 4);
    }

    @Test
    @DisplayName("자동 환불이 실패하면 환불 필요 상태로 남기고, 스케줄러가 성공할 때까지 다시 시도한다")
    void failedRefundIsRetried() {
        releaseWhileApproving();
        refundReturns(HttpStatus.INTERNAL_SERVER_ERROR);

        assertStatus(confirmOrder(), HttpStatus.INTERNAL_SERVER_ERROR);
        assertState("REFUND_REQUIRED", 5);

        scheduler.releaseExpiredPendingReservations(); // 아직 토스가 실패
        assertState("REFUND_REQUIRED", 5);
        assertThat(adminAlerts()).as("같은 건의 알림은 한 번").isEqualTo(1);

        toss.reset();
        refundReturns(HttpStatus.OK);
        scheduler.releaseExpiredPendingReservations();

        assertState("EXPIRED", 5);
        assertThat(refunds.get()).as("환불 시도 수").isEqualTo(3);
    }

    @Test
    @DisplayName("만료가 지났는데도 결제를 확인하지 못하면 관리자에게 한 번 알린다")
    void stuckPaymentAlertsAdminOnce() {
        confirmReturns(HttpStatus.INTERNAL_SERVER_ERROR, "UNKNOWN_PAYMENT_ERROR");
        lookupFails();
        confirmOrder();

        expireAndRunScheduler();
        scheduler.releaseExpiredPendingReservations();

        assertState("PENDING", 4);
        assertThat(adminAlerts()).isEqualTo(1);
    }

    @Test
    @DisplayName("결제 확인 중이거나 환불이 필요한 예약은 내 예약 목록에 보이고, 결제 전 선점은 보이지 않는다")
    void pendingPaymentIsVisibleToGuest() {
        assertThat(reservations.getMyReservations(member.getEmail())).isEmpty();

        confirmReturns(HttpStatus.INTERNAL_SERVER_ERROR, "UNKNOWN_PAYMENT_ERROR");
        lookupFails();
        confirmOrder();

        assertThat(reservations.getMyReservations(member.getEmail()))
                .extracting(r -> r.getStatus()).containsExactly("PENDING");
    }

    @Test
    @DisplayName("결제 웹훅을 받으면 결제를 조회해 바로 확정한다")
    void webhookSettlesPayment() throws Exception {
        confirmReturns(HttpStatus.INTERNAL_SERVER_ERROR, "UNKNOWN_PAYMENT_ERROR");
        lookupFails();
        confirmOrder();
        toss.reset();
        lookupReturns("DONE", orderId, 10_000);

        assertThat(webhook("DONE")).isEqualTo(200);

        assertState("COMPLETED", 4);
    }

    @Test
    @DisplayName("웹훅 본문이 결제 완료라고 해도, 조회 결과가 아니면 확정하지 않는다")
    void webhookBodyIsNotTrusted() throws Exception {
        confirmReturns(HttpStatus.INTERNAL_SERVER_ERROR, "UNKNOWN_PAYMENT_ERROR");
        lookupFails();
        confirmOrder();
        toss.reset();
        lookupReturns("IN_PROGRESS", orderId, 10_000);

        assertThat(webhook("DONE")).isEqualTo(200);

        assertState("PENDING", 4);
    }

    @Test
    @DisplayName("다른 서버가 예약을 정리하는 중이면 스케줄러는 건너뛴다")
    void schedulerRunsOnOneServerAtATime() throws Exception {
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(1);
        CompletableFuture<Void> otherServer = CompletableFuture.runAsync(() -> {
            RLock lock = redisson.getLock("scheduler:pending-reservations");
            lock.lock();
            try {
                locked.countDown();
                done.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            } finally {
                lock.unlock();
            }
        });
        assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
        try {
            expireAndRunScheduler();
            assertState("PENDING", 4);
        } finally {
            done.countDown();
            otherServer.get(10, TimeUnit.SECONDS);
        }

        scheduler.releaseExpiredPendingReservations();
        assertState("EXPIRED", 5);
    }

    private void releaseWhileApproving() {
        toss.expect(ExpectedCount.once(), requestTo(CONFIRM_URL)).andRespond(request -> {
            reservationService.releasePending(reservationId(), PAYMENT_KEY);
            return withSuccess("{}", MediaType.APPLICATION_JSON).createResponse(request);
        });
    }

    private void refundReturns(HttpStatus status) {
        toss.expect(ExpectedCount.manyTimes(), requestTo(LOOKUP_URL + "/cancel")).andRespond(request -> {
            refunds.incrementAndGet();
            return withStatus(status).contentType(MediaType.APPLICATION_JSON).body("{}").createResponse(request);
        });
    }

    private long adminAlerts() {
        return mockingDetails(mailService).getInvocations().stream()
                .filter(i -> i.getMethod().getName().equals("sendAdminAlert")).count();
    }

    /** 토스 서버처럼 로그인 없이 보안 필터를 거쳐 호출한다 */
    private int webhook(String claimedStatus) throws Exception {
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", Filter.class)).build();
        return mvc.perform(post("/api/v1/payments/webhook").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"eventType\":\"PAYMENT_STATUS_CHANGED\",\"createdAt\":\"2027-01-01T00:00:00\","
                                + "\"data\":{\"orderId\":\"" + orderId + "\",\"status\":\"" + claimedStatus + "\"}}"))
                .andReturn().getResponse().getStatus();
    }

    /** 다른 스레드가 객실 락을 쥔 채 action을 실행하는 동안 call을 실행한다 (call은 락 대기 시간을 넘긴다) */
    private Throwable whileRoomLocked(Runnable action, Supplier<Throwable> call) throws Exception {
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(1);
        CompletableFuture<Void> holder = CompletableFuture.runAsync(() -> {
            RLock lock = redisson.getLock("room_lock:" + roomId);
            lock.lock();
            try {
                locked.countDown();
                Thread.sleep(1_000);
                action.run();
                done.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            } finally {
                lock.unlock();
            }
        });
        assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
        try {
            return call.get();
        } finally {
            done.countDown();
            holder.get(10, TimeUnit.SECONDS);
        }
    }

    private void confirmSucceeds() {
        toss.expect(ExpectedCount.once(), requestTo(CONFIRM_URL))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
    }

    private void countRefunds() {
        toss.expect(ExpectedCount.between(0, 5), requestTo(LOOKUP_URL + "/cancel")).andRespond(request -> {
            refunds.incrementAndGet();
            return withSuccess("{}", MediaType.APPLICATION_JSON).createResponse(request);
        });
    }

    /** 만료 전이지만 만든 지 조금 지난 주문 */
    private void ageOrder() {
        jdbc.update("UPDATE RESERVATION SET CREATED_AT = ? WHERE ROOM_ID = ?",
                Timestamp.valueOf(LocalDateTime.now().minusMinutes(2)), roomId);
    }

    private Long reservationId() {
        return jdbc.queryForObject("SELECT RESERVATION_ID FROM RESERVATION WHERE ROOM_ID = ?", Long.class, roomId);
    }

    private long sentMails() {
        return mockingDetails(mailService).getInvocations().stream()
                .filter(i -> i.getMethod().getName().equals("sendConfirmationOnce")).count();
    }

    private Throwable confirmOrder() {
        return catchThrowable(() -> paymentService.confirm(member.getEmail(), request(PAYMENT_KEY)));
    }

    private PaymentConfirmRequest request(String paymentKey) {
        PaymentConfirmRequest request = new PaymentConfirmRequest();
        ReflectionTestUtils.setField(request, "paymentKey", paymentKey);
        ReflectionTestUtils.setField(request, "orderId", orderId);
        ReflectionTestUtils.setField(request, "amount", 10_000);
        return request;
    }

    private void confirmReturns(HttpStatus status, String code) {
        toss.expect(ExpectedCount.manyTimes(), requestTo(CONFIRM_URL)).andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(status).contentType(MediaType.APPLICATION_JSON).body("{\"code\":\"" + code + "\"}"));
    }

    private void lookupReturns(String status, String paidOrderId, int amount) {
        lookup(HttpStatus.OK, "{\"status\":\"%s\",\"orderId\":\"%s\",\"totalAmount\":%d,\"balanceAmount\":%d}"
                .formatted(status, paidOrderId, amount, amount));
    }

    private void lookupFails() {
        lookup(HttpStatus.INTERNAL_SERVER_ERROR, "{\"code\":\"FAILED_INTERNAL_SYSTEM_PROCESSING\"}");
    }

    private void lookup(HttpStatus status, String body) {
        toss.expect(ExpectedCount.manyTimes(), requestTo(LOOKUP_URL)).andExpect(method(HttpMethod.GET))
                .andRespond(withStatus(status).contentType(MediaType.APPLICATION_JSON).body(body));
    }

    private void expireAndRunScheduler() {
        jdbc.update("UPDATE RESERVATION SET EXPIRES_AT = SYSTIMESTAMP - INTERVAL '2' DAY WHERE ROOM_ID = ? AND STATUS = 'PENDING'", roomId);
        scheduler.releaseExpiredPendingReservations();
    }

    private String status() {
        return jdbc.queryForObject("SELECT STATUS FROM RESERVATION WHERE ROOM_ID = ?", String.class, roomId);
    }

    private void assertState(String status, int remaining) {
        assertThat(status()).as("예약 상태").isEqualTo(status);
        assertThat(jdbc.queryForObject("SELECT AVAILABLE_COUNT FROM ROOM_INVENTORY WHERE ROOM_ID = ?", Integer.class, roomId))
                .as("남은 재고").isEqualTo(remaining);
    }

    private static void assertStatus(Throwable error, HttpStatus expected) {
        assertThat(error).isInstanceOfSatisfying(ResponseStatusException.class,
                e -> assertThat(e.getStatusCode()).isEqualTo(expected));
    }
}
