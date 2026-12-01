package org.example.hotelbooking.domain.payment.controller;

import lombok.RequiredArgsConstructor;
import org.example.hotelbooking.domain.payment.dto.PaymentConfirmRequest;
import org.example.hotelbooking.domain.payment.dto.PaymentPrepareRequest;
import org.example.hotelbooking.domain.payment.service.PaymentService;
import org.example.hotelbooking.domain.payment.service.TossPaymentService;
import org.example.hotelbooking.domain.reservation.dto.ReservationDto;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/v1/payments")
@RequiredArgsConstructor
public class PaymentController {

    private final TossPaymentService tossPaymentService;
    private final PaymentService paymentService;

    @GetMapping("/client-key")
    public ResponseEntity<Map<String, String>> getClientKey() {
        return ResponseEntity.ok(Map.of("clientKey", tossPaymentService.getTossClientKey()));
    }

    // 토스 결제 상태 웹훅 (개발자센터에 이 주소를 등록한다). 로그인 없이 호출된다
    @PostMapping("/webhook")
    public ResponseEntity<Void> webhook(@RequestBody Map<String, Object> event) {
        if (event.get("data") instanceof Map<?, ?> data && data.get("orderId") instanceof String orderId) {
            paymentService.settleNotified(orderId);
        }
        return ResponseEntity.ok().build();
    }

    // 결제창을 열기 전에 호출: 재고 선점 + 서버가 발급한 orderId / 결제 금액 반환
    @PostMapping("/prepare")
    public ResponseEntity<?> prepare(
            @RequestBody PaymentPrepareRequest request,
            @AuthenticationPrincipal String email
    ) {
        ReservationDto.PrepareResponse response = paymentService.prepare(email, request);
        return ResponseEntity.ok(response);
    }

    // 토스 successUrl 도착 후 호출: 주문 검증 → 토스 승인 → 예약 확정
    @PostMapping("/confirm")
    public ResponseEntity<String> confirmPayment(
            @RequestBody PaymentConfirmRequest request,
            @AuthenticationPrincipal String email
    ) {
        paymentService.confirm(email, request);
        return ResponseEntity.ok("결제 및 예약이 성공적으로 완료되었습니다.");
    }
}
