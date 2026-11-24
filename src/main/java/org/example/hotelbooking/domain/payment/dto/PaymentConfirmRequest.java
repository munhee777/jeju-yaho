package org.example.hotelbooking.domain.payment.dto;

import lombok.Getter;
import lombok.NoArgsConstructor;

// 객실·날짜·금액 정보는 prepare 단계에서 서버에 저장된 주문(orderId) 기준으로 조회한다.
@Getter
@NoArgsConstructor
public class PaymentConfirmRequest {
    private String paymentKey;
    private String orderId;
    private Integer amount;
}
