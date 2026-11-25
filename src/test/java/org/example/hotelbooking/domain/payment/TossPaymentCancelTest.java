package org.example.hotelbooking.domain.payment;

import org.example.hotelbooking.domain.payment.service.TossPaymentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class TossPaymentCancelTest {

    private final TossPaymentService service = new TossPaymentService();
    private MockRestServiceServer toss;

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(service, "tossSecretKey", "test_dummy");
        toss = MockRestServiceServer.createServer((RestTemplate) ReflectionTestUtils.getField(service, "restTemplate"));
    }

    @Test
    @DisplayName("이미 환불된 결제는 성공으로 처리한다 (DB 취소 재시도 가능)")
    void alreadyCanceledIsSuccess() {
        respond(HttpStatus.BAD_REQUEST, "{\"code\":\"ALREADY_CANCELED_PAYMENT\"}");

        assertThatCode(() -> service.cancelPayment("pay_key", "예약 취소")).doesNotThrowAnyException();
        toss.verify();
    }

    @Test
    @DisplayName("토스가 환불을 거절하면 예외를 던진다")
    void rejectedRefundThrows() {
        respond(HttpStatus.BAD_REQUEST, "{\"code\":\"NOT_CANCELABLE_PAYMENT\"}");

        assertThatThrownBy(() -> service.cancelPayment("pay_key", "예약 취소"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("부분 환불은 cancelAmount와 Idempotency-Key를 담아 요청한다")
    void partialRefundRequest() {
        toss.expect(requestTo("https://api.tosspayments.com/v1/payments/pay_key/cancel"))
                .andExpect(header("Idempotency-Key", "key-1"))
                .andExpect(jsonPath("$.cancelAmount").value(70000))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        service.cancelPayment("pay_key", "예약 취소", 70000, "key-1");
        toss.verify();
    }

    @Test
    @DisplayName("환불된 금액은 총 결제 금액에서 취소 가능 잔액을 뺀 값이다")
    void refundedAmount() {
        toss.expect(requestTo("https://api.tosspayments.com/v1/payments/pay_key"))
                .andRespond(withSuccess("{\"totalAmount\":100000,\"balanceAmount\":30000}", MediaType.APPLICATION_JSON));

        assertThat(service.getRefundedAmount("pay_key")).isEqualTo(70000);
    }

    private void respond(HttpStatus status, String body) {
        toss.expect(requestTo("https://api.tosspayments.com/v1/payments/pay_key/cancel"))
                .andRespond(withStatus(status).contentType(MediaType.APPLICATION_JSON).body(body));
    }
}
