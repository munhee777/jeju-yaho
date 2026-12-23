package org.example.hotelbooking;

import com.zaxxer.hikari.HikariDataSource;
import org.example.hotelbooking.domain.member.entity.Member;
import org.example.hotelbooking.domain.member.repository.MemberRepository;
import org.example.hotelbooking.domain.member.repository.RoleRepository;
import org.example.hotelbooking.domain.member.service.MailService;
import org.example.hotelbooking.domain.payment.service.TossPaymentService;
import org.example.hotelbooking.domain.reservation.service.ReservationService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.context.WebApplicationContext;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.sql.Date;
import java.time.LocalDate;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/** 화면을 거치지 않고 API를 직접 불러도 남의 데이터·돈·계정이 상하지 않는지 확인한다. */
class HostAndGuestGuardTest extends IntegrationTestSupport {

    private static final LocalDate TODAY = LocalDate.now();

    @Autowired WebApplicationContext context;
    @Autowired JdbcTemplate jdbc;
    @Autowired StringRedisTemplate redis;
    @Autowired MemberRepository members;
    @Autowired RoleRepository roles;
    @Autowired TossPaymentService tossPaymentService;
    @Autowired DataSource dataSource;
    @Autowired ReservationService reservationService;
    @Autowired PlatformTransactionManager transactionManager;
    @MockitoBean MailService mailService;

    private final String tag = UUID.randomUUID().toString().substring(0, 8);
    private final String stayId = "GUARD-" + tag;
    private final String hostEmail = "host-" + tag + "@example.test";
    private final String guestEmail = "guest-" + tag + "@example.test";
    private MockMvc mvc;
    private Long guestId;
    private Long roomId;

    private record Result(int status, String body) {}

    @BeforeEach
    void createStay() {
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
        Long hostId = member(hostEmail, "ROLE_HOST");
        guestId = member(guestEmail, "ROLE_USER");
        jdbc.update("INSERT INTO ACCOMMODATION (CONTENT_ID, TITLE, LODGING_TYPE, ADDR, APPROVAL_STATUS, MEMBER_ID) "
                + "VALUES (?, '원래 숙소', 'AC01', '제주시', 'APPROVED', ?)", stayId, hostId);
        jdbc.update("INSERT INTO ROOM (CONTENT_ID, ROOM_TITLE, ROOM_MAX_COUNT, PRICE_PER_NIGHT) VALUES (?, '객실', '4', 10000)", stayId);
        roomId = jdbc.queryForObject("SELECT ROOM_ID FROM ROOM WHERE CONTENT_ID = ?", Long.class, stayId);
        for (int day = -3; day < 5; day++) {
            jdbc.update("INSERT INTO ROOM_INVENTORY (ROOM_ID, INVENTORY_DATE, AVAILABLE_COUNT) VALUES (?, ?, 5)",
                    roomId, Date.valueOf(TODAY.plusDays(day)));
        }
    }

    @AfterEach
    void deleteTestData() {
        SecurityContextHolder.clearContext();
        jdbc.update("DELETE FROM RESERVATION WHERE ROOM_ID IN (SELECT ROOM_ID FROM ROOM WHERE CONTENT_ID = ?)", stayId);
        jdbc.update("DELETE FROM ROOM_INVENTORY WHERE ROOM_ID IN (SELECT ROOM_ID FROM ROOM WHERE CONTENT_ID = ?)", stayId);
        jdbc.update("DELETE FROM ACCOMMODATION WHERE CONTENT_ID = ? "
                + "OR MEMBER_ID IN (SELECT MEMBER_ID FROM MEMBER WHERE EMAIL LIKE ?)", stayId, "%" + tag + "%");
        jdbc.update("DELETE FROM MEMBER WHERE EMAIL LIKE ?", "%" + tag + "%");
    }

    @Test
    @DisplayName("숙소를 등록할 때 남의 숙소 번호를 보내도 그 숙소를 덮어쓰지 않는다")
    void registerDoesNotOverwriteExistingStay() throws Exception {
        String attacker = "attacker-" + tag + "@example.test";
        member(attacker, "ROLE_HOST");
        login(attacker, "ROLE_HOST");

        Result result = call(HttpMethod.POST, "/api/v1/accommodations",
                "{\"contentId\":\"" + stayId + "\",\"title\":\"가로챈 숙소\"}");

        assertThat(result.status()).isEqualTo(200);
        assertThat(result.body()).isNotEqualTo(stayId);
        assertThat(jdbc.queryForObject("SELECT TITLE FROM ACCOMMODATION WHERE CONTENT_ID = ?", String.class, stayId))
                .isEqualTo("원래 숙소");
    }

    @ParameterizedTest(name = "{0}, 오늘부터 {1}일 뒤 체크아웃 → {2}")
    @CsvSource({"COMPLETED,2,409", "PENDING,2,409", "REFUND_REQUIRED,2,409", "REFUND_REQUIRED,0,409", "COMPLETED,0,200", "CANCELED,2,200"})
    @DisplayName("끝나지 않은 예약이나 환불할 결제가 있으면 객실도 숙소도 지울 수 없다")
    void unfinishedReservationBlocksDeletion(String status, int checkOut, int expected) throws Exception {
        reservation(status, checkOut);
        login(hostEmail, "ROLE_HOST");

        Result room = call(HttpMethod.DELETE, "/api/v1/accommodations/rooms/" + roomId, "");
        if (expected == 409) {
            Result stay = call(HttpMethod.DELETE, "/api/v1/accommodations/" + stayId, "");
            assertThat(stay.status()).as(stay.body()).isEqualTo(409);
            assertThat(count("RESERVATION", "ROOM_ID = " + roomId)).isEqualTo(1);
            assertThat(count("ROOM_INVENTORY", "ROOM_ID = " + roomId)).as("롤백된 재고").isEqualTo(8);
        }
        assertThat(room.status()).as(room.body()).isEqualTo(expected);
    }

    @Test
    @DisplayName("예약이 저장되는 중에 객실을 지우면, 예약이 끝나기를 기다렸다가 삭제를 거절한다")
    void deletionWaitsForReservationInProgress() throws Exception {
        CompletableFuture<Result> deletion = new TransactionTemplate(transactionManager).execute(tx -> {
            reservationService.reservePending(guestId, roomId, TODAY.plusDays(1), TODAY.plusDays(2));
            CompletableFuture<Result> running = CompletableFuture.supplyAsync(() -> {
                login(hostEmail, "ROLE_HOST");
                try {
                    return call(HttpMethod.DELETE, "/api/v1/accommodations/rooms/" + roomId, "");
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                } finally {
                    SecurityContextHolder.clearContext();
                }
            });
            assertThat(catchThrowable(() -> running.get(2, TimeUnit.SECONDS)))
                    .as("예약 커밋 전에는 삭제가 끝나지 않는다").isInstanceOf(TimeoutException.class);
            return running;
        });

        assertThat(deletion.get(20, TimeUnit.SECONDS).status()).isEqualTo(409);
        assertThat(count("RESERVATION", "ROOM_ID = " + roomId)).isEqualTo(1);
    }

    @Test
    @DisplayName("지난 예약만 있는 숙소는 지울 수 있다")
    void stayWithPastReservationIsDeleted() throws Exception {
        reservation("COMPLETED", 0);
        login(hostEmail, "ROLE_HOST");

        Result result = call(HttpMethod.DELETE, "/api/v1/accommodations/" + stayId, "");

        assertThat(result.status()).as(result.body()).isEqualTo(200);
        assertThat(count("ACCOMMODATION", "CONTENT_ID = '" + stayId + "'")).isZero();
    }

    @Test
    @DisplayName("승인되지 않은 숙소는 예약할 수 없고 상세 화면에도 나오지 않는다")
    void unapprovedStayIsHidden() throws Exception {
        jdbc.update("UPDATE ACCOMMODATION SET APPROVAL_STATUS = 'PENDING' WHERE CONTENT_ID = ?", stayId);
        login(guestEmail, "ROLE_USER");

        assertThat(prepare(1).status()).isEqualTo(400);
        assertThat(call(HttpMethod.GET, "/api/v1/stays/" + stayId, "").status()).isEqualTo(400);
    }

    @Test
    @DisplayName("지난 날짜로는 예약할 수 없고 오늘은 예약할 수 있다")
    void pastCheckInIsRejected() throws Exception {
        login(guestEmail, "ROLE_USER");

        assertThat(prepare(-2).status()).isEqualTo(400);
        assertThat(prepare(0).status()).isEqualTo(200);
    }

    @Test
    @DisplayName("인원이 맞는 객실이 매진이면, 작은 객실이 비어 있어도 검색에 나오지 않는다")
    void searchChecksGuestsAndStockOnTheSameRoom() throws Exception {
        String search = "/api/v1/stays?guests=4&checkIn=" + TODAY.plusDays(1) + "&checkOut=" + TODAY.plusDays(2);
        jdbc.update("UPDATE ROOM_INVENTORY SET AVAILABLE_COUNT = 0 WHERE ROOM_ID = ?", roomId);
        jdbc.update("INSERT INTO ROOM (CONTENT_ID, ROOM_TITLE, ROOM_MAX_COUNT, PRICE_PER_NIGHT) VALUES (?, '작은 객실', '2', 10000)", stayId);
        jdbc.update("INSERT INTO ROOM_INVENTORY (ROOM_ID, INVENTORY_DATE, AVAILABLE_COUNT) "
                + "SELECT ROOM_ID, ?, 5 FROM ROOM WHERE CONTENT_ID = ? AND ROOM_MAX_COUNT = '2'", Date.valueOf(TODAY.plusDays(1)), stayId);

        assertThat(call(HttpMethod.GET, search, "").body()).doesNotContain(stayId);
    }

    @ParameterizedTest
    @CsvSource({"많이,10000", "'',10000", "4,0", "4,-1000", "4,"})
    @DisplayName("인원이 숫자가 아니거나 요금이 0원 이하인 객실은 저장하지 않는다")
    void invalidRoomIsRejected(String maxCount, Integer price) throws Exception {
        login(hostEmail, "ROLE_HOST");
        String body = "{\"roomTitle\":\"새 객실\",\"roomMaxCount\":\"" + maxCount + "\",\"pricePerNight\":" + price + "}";

        assertThat(call(HttpMethod.POST, "/api/v1/accommodations/" + stayId + "/rooms", body).status()).isEqualTo(400);
        assertThat(call(HttpMethod.PUT, "/api/v1/accommodations/rooms/" + roomId, body).status()).isEqualTo(400);
        assertThat(call(HttpMethod.GET, "/api/v1/stays?guests=2", "").status()).as("인원 검색").isEqualTo(200);
    }

    @Test
    @DisplayName("비밀번호 재설정 코드는 5번 틀리면 맞는 코드도 쓸 수 없다")
    void resetCodeCannotBeGuessed() throws Exception {
        String code = requestResetCode();
        for (int i = 0; i < 5; i++) {
            assertThat(verifyCode("wrong").status()).isEqualTo(400);
        }
        assertThat(verifyCode(code).status()).isEqualTo(400);
    }

    @Test
    @DisplayName("재설정 코드는 1시간에 5번까지만 보내, 다시 받기를 반복해 시도 횟수를 늘릴 수 없다")
    void resetCodeResendIsLimited() throws Exception {
        String body = "{\"email\":\"" + guestEmail + "\"}";
        for (int i = 0; i < 5; i++) {
            assertThat(call(HttpMethod.POST, "/api/v1/members/password/code", body).status()).isEqualTo(200);
            redis.delete("PWD_RESET_LIMIT:" + guestEmail); // 1분이 지난 상황
        }
        assertThat(call(HttpMethod.POST, "/api/v1/members/password/code", body).status()).isEqualTo(400);
        verify(mailService, times(5)).sendAuthCode(eq(guestEmail), anyString());
        assertThat(redis.getExpire("PWD_RESET_SEND:" + guestEmail)).isBetween(1L, 3600L);
    }

    @Test
    @DisplayName("본인이 인증을 마쳐도 코드를 모르는 사람은 비밀번호를 바꿀 수 없다")
    void resetRequiresCode() throws Exception {
        String code = requestResetCode();
        assertThat(verifyCode(code).status()).isEqualTo(200);

        assertThat(call(HttpMethod.POST, "/api/v1/members/password/reset",
                "{\"email\":\"" + guestEmail + "\",\"newPassword\":\"hacked-1234\"}").status()).isEqualTo(400);
        assertThat(call(HttpMethod.POST, "/api/v1/members/password/reset",
                "{\"email\":\"" + guestEmail + "\",\"code\":\"" + code + "\",\"newPassword\":\"new-1234\"}").status()).isEqualTo(200);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"email\":\"kakao_TAG@hotel.com\",\"password\":\"pw-1234\",\"name\":\"선점\"}",
            "{\"email\":\" \",\"password\":\"pw-1234\",\"name\":\"이름\"}",
            "{\"email\":\"a-TAG@example.test\",\"password\":\"\",\"name\":\"이름\"}",
            "{\"email\":\"a-TAG@example.test\",\"password\":\"pw-1234\"}"})
    @DisplayName("카카오 회원용 이메일이나 빈 값으로는 가입할 수 없다")
    void invalidSignupIsRejected(String body) throws Exception {
        assertThat(call(HttpMethod.POST, "/api/v1/auth/signup", body.replace("TAG", tag)).status()).isEqualTo(400);
    }

    @Test
    @DisplayName("숙소 관리자 전환은 일반 회원이 쓰지 않은 사업자번호로만 할 수 있다")
    void hostUpgradeIsValidated() throws Exception {
        jdbc.update("UPDATE MEMBER SET BUSINESS_NO = ? WHERE EMAIL = ?", tag, hostEmail);
        String admin = "admin-" + tag + "@example.test";
        member(admin, "ROLE_ADMIN");

        login(guestEmail, "ROLE_USER");
        assertThat(upgrade(" ").status()).as("빈 번호").isEqualTo(400);
        assertThat(upgrade(tag).status()).as("이미 쓰인 번호").isEqualTo(400);
        login(admin, "ROLE_ADMIN");
        assertThat(upgrade("A" + tag).status()).as("관리자").isEqualTo(400);
    }

    @ParameterizedTest(name = "별점 {0}, 내용 {1}, {2}일 뒤 체크아웃 → {3}")
    @CsvSource({"6,좋아요,0,400", "0,좋아요,0,400", "5,' ',0,400", "5,좋아요,2,400", "5,좋아요,0,200"})
    @DisplayName("리뷰는 이용을 마친 뒤 별점 1~5와 내용이 있어야 쓸 수 있다")
    void reviewIsValidated(int rating, String content, int checkOut, int expected) throws Exception {
        reservation("COMPLETED", checkOut);
        Long id = jdbc.queryForObject("SELECT RESERVATION_ID FROM RESERVATION WHERE ROOM_ID = ?", Long.class, roomId);
        login(guestEmail, "ROLE_USER");

        Result result = call(HttpMethod.POST, "/api/v1/reviews",
                "{\"reservationId\":" + id + ",\"rating\":" + rating + ",\"content\":\"" + content + "\"}");

        assertThat(result.status()).as(result.body()).isEqualTo(expected);
    }

    @Test
    @DisplayName("토스 응답을 기다리는 동안 DB 커넥션을 쥐지 않는다")
    void connectionIsFreeWhileWaitingForToss() throws Exception {
        AtomicInteger active = new AtomicInteger(-1);
        var pool = dataSource.unwrap(HikariDataSource.class).getHikariPoolMXBean();
        MockRestServiceServer toss = toss();
        toss.expect(requestTo("https://api.tosspayments.com/v1/payments/confirm")).andRespond(request -> {
            active.set(pool.getActiveConnections());
            return withSuccess("{}", MediaType.APPLICATION_JSON).createResponse(request);
        });
        login(guestEmail, "ROLE_USER");

        Result result = confirm();

        assertThat(result.status()).as(result.body()).isEqualTo(200);
        assertThat(active).as("승인 요청 중 사용 중인 커넥션").hasValue(0);
    }

    @Test
    @DisplayName("결제가 거절되면 토스 응답 원문이 아닌 안내 문구만 보여준다")
    void rejectionShowsMessageOnly() throws Exception {
        MockRestServiceServer toss = toss();
        toss.expect(requestTo("https://api.tosspayments.com/v1/payments/confirm")).andRespond(
                withStatus(HttpStatus.FORBIDDEN).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"code\":\"REJECT_CARD_PAYMENT\",\"message\":\"한도초과입니다.\"}"));
        toss.expect(requestTo("https://api.tosspayments.com/v1/payments/guard-key")).andRespond(
                withStatus(HttpStatus.NOT_FOUND).body("{\"code\":\"NOT_FOUND_PAYMENT\"}"));
        login(guestEmail, "ROLE_USER");

        Result result = confirm();

        assertThat(result.status()).isEqualTo(400);
        assertThat(result.body()).contains("한도초과입니다.").doesNotContain("REJECT_CARD_PAYMENT");
    }

    private MockRestServiceServer toss() {
        return MockRestServiceServer
                .bindTo((RestTemplate) ReflectionTestUtils.getField(tossPaymentService, "restTemplate")).build();
    }

    private Result confirm() throws Exception {
        String orderId = prepare(1).body().split("\"orderId\":\"")[1].split("\"")[0];
        return call(HttpMethod.POST, "/api/v1/payments/confirm",
                "{\"paymentKey\":\"guard-key\",\"orderId\":\"" + orderId + "\",\"amount\":10000}");
    }

    private Result prepare(int checkIn) throws Exception {
        return call(HttpMethod.POST, "/api/v1/payments/prepare", "{\"roomId\":" + roomId + ",\"checkInDate\":\""
                + TODAY.plusDays(checkIn) + "\",\"checkOutDate\":\"" + TODAY.plusDays(checkIn + 1) + "\"}");
    }

    private Result upgrade(String businessNo) throws Exception {
        return call(HttpMethod.POST, "/api/v1/auth/apply-host", "{\"businessNo\":\"" + businessNo + "\"}");
    }

    private String requestResetCode() throws Exception {
        assertThat(call(HttpMethod.POST, "/api/v1/members/password/code", "{\"email\":\"" + guestEmail + "\"}").status())
                .isEqualTo(200);
        ArgumentCaptor<String> code = ArgumentCaptor.forClass(String.class);
        verify(mailService).sendAuthCode(eq(guestEmail), code.capture());
        return code.getValue();
    }

    private Result verifyCode(String code) throws Exception {
        return call(HttpMethod.POST, "/api/v1/members/password/verify",
                "{\"email\":\"" + guestEmail + "\",\"code\":\"" + code + "\"}");
    }

    private void reservation(String status, int checkOut) {
        jdbc.update("INSERT INTO RESERVATION (MEMBER_ID, ROOM_ID, CHECK_IN_DATE, CHECK_OUT_DATE, TOTAL_PRICE, STATUS, CREATED_AT) "
                        + "VALUES (?, ?, ?, ?, 10000, ?, SYSTIMESTAMP)", guestId, roomId,
                Date.valueOf(TODAY.plusDays(checkOut - 1)), Date.valueOf(TODAY.plusDays(checkOut)), status);
    }

    private int count(String table, String where) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE " + where, Integer.class);
    }

    private Long member(String email, String role) {
        return members.save(Member.builder().email(email).password("not-used").name("검수테스트")
                .role(roles.findByRoleName(role).orElseThrow()).status("ACTIVE").build()).getMemberId();
    }

    private void login(String email, String role) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                email, null, AuthorityUtils.createAuthorityList(role)));
    }

    private Result call(HttpMethod method, String path, String body) throws Exception {
        var response = mvc.perform(request(method, path).contentType(MediaType.APPLICATION_JSON).content(body))
                .andReturn().getResponse();
        return new Result(response.getStatus(), response.getContentAsString(StandardCharsets.UTF_8));
    }
}
