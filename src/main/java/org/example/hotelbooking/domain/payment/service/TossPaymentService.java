package org.example.hotelbooking.domain.payment.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestTemplate;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

@Slf4j
@Service
@RequiredArgsConstructor
public class TossPaymentService {

    private final RestTemplate restTemplate = new RestTemplate(requestFactory());

    // 제한이 없으면 응답이 오지 않는 승인 요청이 끝없이 대기한다. 시간 초과 뒤의 실제 결과는 결제 조회로 확인한다
    private static SimpleClientHttpRequestFactory requestFactory() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(10));
        factory.setReadTimeout(Duration.ofSeconds(60));
        return factory;
    }

    @Value("${toss.secret.key}")
    private String tossSecretKey;

    @Value("${toss.client.key:}")
    private String tossClientKey;

    public String getTossClientKey() {
        return tossClientKey;
    }

    // 1. 결제 최종 승인 API 호출
    public void confirmPayment(String paymentKey, String orderId, Integer amount) {
        String url = "https://api.tosspayments.com/v1/payments/confirm";

        Map<String, Object> params = new HashMap<>();
        params.put("paymentKey", paymentKey);
        params.put("orderId", orderId);
        params.put("amount", amount);

        HttpEntity<Map<String, Object>> request = new HttpEntity<>(params, getHeaders());

        try {
            restTemplate.postForEntity(url, request, String.class);
            log.info("✅ 토스 결제 승인 완료 - OrderId: {}", orderId);

        } catch (HttpStatusCodeException e) {
            // 💡 추가된 부분: 토스 서버가 거절한 "진짜 이유(JSON)"를 콘솔에 출력합니다!
            log.error("❌ 토스 결제 승인 거절됨: {}", e.getResponseBodyAsString());
            // 4xx = 결제가 일어나지 않았음이 확실한 거절 / 5xx = 승인 여부 불확실
            if (e.getStatusCode().is4xxClientError()) {
                throw new PaymentRejectedException(rejectionMessage(e));
            }
            throw new RuntimeException("토스 서버 오류: " + e.getResponseBodyAsString());

        } catch (Exception e) {
            log.error("❌ 토스 결제 승인 실패 (통신 오류): {}", e.getMessage());
            throw new RuntimeException("결제 승인 중 통신 오류가 발생했습니다.");
        }
    }

    // 사용자에게는 토스 응답 원문이 아니라 안내 문구만 보여준다
    private static String rejectionMessage(HttpStatusCodeException e) {
        try {
            if (e.getResponseBodyAs(Map.class).get("message") instanceof String message) {
                return "결제가 거절되었습니다. " + message;
            }
        } catch (RuntimeException ignored) {
            // JSON이 아닌 응답
        }
        return "결제가 거절되었습니다.";
    }

    // 2. 전액 환불
    public void cancelPayment(String paymentKey, String cancelReason) {
        cancelPayment(paymentKey, cancelReason, null, null);
    }

    /**
     * 결제 취소(환불) API 호출. 환불이 확인되지 않으면 예외를 던진다.
     *
     * @param cancelAmount   부분 환불 금액 (null이면 전액)
     * @param idempotencyKey 같은 요청이 동시에/반복해서 들어와도 한 번만 처리되도록 하는 키 (null이면 미사용)
     */
    public void cancelPayment(String paymentKey, String cancelReason, Integer cancelAmount, String idempotencyKey) {
        String url = "https://api.tosspayments.com/v1/payments/" + paymentKey + "/cancel";

        Map<String, Object> params = new HashMap<>();
        params.put("cancelReason", cancelReason);
        if (cancelAmount != null) {
            params.put("cancelAmount", cancelAmount);
        }

        HttpHeaders headers = getHeaders();
        if (idempotencyKey != null) {
            headers.set("Idempotency-Key", idempotencyKey);
        }
        HttpEntity<Map<String, Object>> request = new HttpEntity<>(params, headers);

        try {
            restTemplate.postForEntity(url, request, String.class);
            log.info("🔄 토스 결제 취소(환불) 완료 - PaymentKey: {}, 사유: {}", paymentKey, cancelReason);
        } catch (HttpStatusCodeException e) {
            // 이미 환불된 결제는 성공으로 처리 (환불 후 DB 취소가 실패했을 때 재시도할 수 있도록)
            if (e.getResponseBodyAsString().contains("ALREADY_CANCELED_PAYMENT")) {
                log.info("이미 환불된 결제 - PaymentKey: {}", paymentKey);
                return;
            }
            log.error("❌ 토스 결제 취소 실패: {}", e.getResponseBodyAsString());
            throw new IllegalStateException("토스 결제 취소 실패", e);
        }
    }

    public record TossPayment(String status, String orderId, int totalAmount) {}

    /** @return 토스에 없는 결제면 빈 값. 조회하지 못해 결제 여부를 알 수 없으면 예외를 던진다. */
    public Optional<TossPayment> findPayment(String paymentKey) {
        Map<?, ?> payment;
        try {
            payment = lookup(paymentKey);
        } catch (HttpStatusCodeException e) {
            // 다른 404(NOT_FOUND 등)는 결제가 없다는 확인으로 보지 않는다
            if (e.getStatusCode() == HttpStatus.NOT_FOUND
                    && e.getResponseBodyAsString().contains("\"NOT_FOUND_PAYMENT\"")) {
                return Optional.empty();
            }
            throw e;
        }
        if (payment == null || !(payment.get("status") instanceof String status)
                || !(payment.get("orderId") instanceof String orderId)
                || !(payment.get("totalAmount") instanceof Number total)) {
            throw new IllegalStateException("토스 결제 조회 응답이 올바르지 않습니다.");
        }
        return Optional.of(new TossPayment(status, orderId, total.intValue()));
    }

    private Map<?, ?> lookup(String paymentKey) {
        String url = "https://api.tosspayments.com/v1/payments/" + paymentKey;
        return restTemplate
                .exchange(url, HttpMethod.GET, new HttpEntity<>(getHeaders()), Map.class)
                .getBody();
    }

    // 3. 결제 조회: 지금까지 환불된 금액 (총 결제 금액 - 취소 가능 잔액)
    public int getRefundedAmount(String paymentKey) {
        Map<?, ?> payment = lookup(paymentKey);
        if (payment == null || !(payment.get("totalAmount") instanceof Number total)
                || !(payment.get("balanceAmount") instanceof Number balance)) {
            throw new IllegalStateException("토스 결제 조회 응답이 올바르지 않습니다.");
        }
        return total.intValue() - balance.intValue();
    }

    // 토스페이먼츠 Basic Auth 헤더 생성 (시크릿키 뒤에 콜론(:)을 붙여서 Base64 인코딩)
    private HttpHeaders getHeaders() {
        HttpHeaders headers = new HttpHeaders();
        String encodedAuth = Base64.getEncoder().encodeToString((tossSecretKey + ":").getBytes(StandardCharsets.UTF_8));
        headers.setBasicAuth(encodedAuth);
        headers.setContentType(MediaType.APPLICATION_JSON);
        return headers;
    }
}