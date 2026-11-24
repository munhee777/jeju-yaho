package org.example.hotelbooking.domain.payment.service;

/** 토스가 4xx로 결제 승인을 명확히 거절한 경우 (결제가 일어나지 않았음이 확실한 경우) */
public class PaymentRejectedException extends RuntimeException {
    public PaymentRejectedException(String message) {
        super(message);
    }
}
