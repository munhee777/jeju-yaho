package org.example.hotelbooking.domain.reservation.controller;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.example.hotelbooking.domain.payment.service.PaymentService;
import org.example.hotelbooking.domain.reservation.dto.ReservationDto;
import org.example.hotelbooking.domain.reservation.service.ReservationService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@Slf4j
@RestController
@RequestMapping("/api/v1/reservations")
@RequiredArgsConstructor
public class ReservationController {

    private final PaymentService paymentService;
    private final ReservationService reservationService;

    // 내 예약 내역 목록 조회 API
    @GetMapping("/my")
    public ResponseEntity<List<ReservationDto.MyReservationResponse>> getMyReservations(
            @AuthenticationPrincipal String email
    ) {
        return ResponseEntity.ok(reservationService.getMyReservations(email));
    }
    // 숙소 관리자(호스트): 내 숙소에 접수된 예약 내역 목록 조회 API
    @GetMapping("/host")
    public ResponseEntity<List<ReservationDto.HostReservationResponse>> getHostReservations(
            @AuthenticationPrincipal String email
    ) {
        return ResponseEntity.ok(reservationService.getHostReservations(email));
    }

    // 취소 전 예상 환불액 조회
    @GetMapping("/{reservationId}/refund-quote")
    public ResponseEntity<?> getRefundQuote(
            @PathVariable Long reservationId,
            @AuthenticationPrincipal String email
    ) {
        return ResponseEntity.ok(paymentService.refundQuote(email, reservationId));
    }

    // 예약 취소 API (토스 환불 후 취소)
    @PatchMapping("/{reservationId}/cancel")
    public ResponseEntity<String> cancelReservation(
            @PathVariable Long reservationId,
            @AuthenticationPrincipal String email
    ) {
        log.info("예약 취소 요청 수신 - ReservationId: {}", reservationId);
        return ResponseEntity.ok(paymentService.cancel(email, reservationId));
    }
}
