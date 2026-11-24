package org.example.hotelbooking.domain.payment.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.example.hotelbooking.domain.member.entity.Member;
import org.example.hotelbooking.domain.member.repository.MemberRepository;
import org.example.hotelbooking.domain.payment.dto.PaymentConfirmRequest;
import org.example.hotelbooking.domain.payment.dto.PaymentPrepareRequest;
import org.example.hotelbooking.domain.reservation.dto.ReservationDto;
import org.example.hotelbooking.domain.reservation.entity.Reservation;
import org.example.hotelbooking.domain.reservation.facade.ReservationLockFacade;
import org.example.hotelbooking.domain.reservation.service.ReservationService;
import org.example.hotelbooking.domain.reservation.service.ReservationService.OrderSnapshot;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;

/**
 * 결제 흐름 오케스트레이션.
 *
 *  1) prepare : 재고 선점 + PENDING 예약 + 서버 발급 orderId/금액 반환 (결제 전)
 *  2) confirm : 주문 검증(소유자/상태/만료/금액) → 토스 승인 → 예약 확정(COMPLETED)
 *
 * 돈이 나가기 전에 재고가 이미 확보돼 있으므로 "결제 후 매진"이 구조적으로 발생하지 않는다.
 * 남는 예외 경로(승인 직후 만료 등)만 환불 보상 처리한다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PaymentService {

    private final TossPaymentService tossPaymentService;
    private final ReservationService reservationService;
    private final ReservationLockFacade reservationLockFacade;
    private final MemberRepository memberRepository;

    public ReservationDto.PrepareResponse prepare(String email, PaymentPrepareRequest request) {
        Member member = findMember(email);
        return reservationLockFacade.reservePendingWithLock(
                member.getMemberId(), request.getRoomId(), request.getCheckInDate(), request.getCheckOutDate());
    }

    public void confirm(String email, PaymentConfirmRequest request) {
        Member member = findMember(email);

        OrderSnapshot order = reservationService.findOrder(request.getOrderId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "존재하지 않는 주문입니다."));

        if (!order.memberId().equals(member.getMemberId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "본인의 주문만 결제할 수 있습니다.");
        }
        if (Reservation.COMPLETED.equals(order.status())) {
            return; // 새로고침 등으로 승인 요청이 중복된 경우: 이미 확정된 주문이므로 성공 처리
        }
        if (!Reservation.PENDING.equals(order.status())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 만료되었거나 취소된 주문입니다. 다시 예약해 주세요.");
        }
        if (order.expiresAt() != null && LocalDateTime.now().isAfter(order.expiresAt())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "결제 가능 시간이 지났습니다. 다시 예약해 주세요.");
        }
        // 금액은 서버가 prepare 때 계산해 저장한 값과 대조 (클라이언트 값 불신)
        if (!order.totalPrice().equals(request.getAmount())) {
            log.warn("결제 금액 불일치 - orderId: {}, 요청: {}, 주문: {}",
                    request.getOrderId(), request.getAmount(), order.totalPrice());
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "결제 금액이 올바르지 않습니다.");
        }

        // 토스 승인 (돈이 빠져나감)
        try {
            tossPaymentService.confirmPayment(request.getPaymentKey(), request.getOrderId(), request.getAmount());
        } catch (PaymentRejectedException e) {
            // 결제가 일어나지 않았음이 확실 → 선점한 재고를 바로 돌려준다
            releaseQuietly(order);
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        } catch (RuntimeException e) {
            // 타임아웃 등 승인 여부가 불확실 → 재고는 PENDING으로 두고 만료 스케줄러에 맡긴다
            log.error("토스 승인 결과 불확실 - 수동 확인 필요. orderId: {}", request.getOrderId(), e);
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    "결제 승인 결과를 확인하지 못했습니다. 잠시 후 내 예약 내역을 확인해 주세요.");
        }

        // 예약 확정. 승인 직후 만료 스케줄러가 먼저 해제했다면 실패하므로 환불 보상
        try {
            reservationLockFacade.confirmWithLock(order.roomId(), request.getOrderId());
        } catch (Exception e) {
            log.error("결제 승인 후 예약 확정 실패 - 자동 환불 진행. orderId: {}", request.getOrderId(), e);
            tossPaymentService.cancelPayment(request.getPaymentKey(), "예약 확정 실패로 인한 자동 환불");
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "예약 확정에 실패하여 결제가 자동 환불 처리되었습니다. 다시 시도해 주세요.");
        }
    }

    private void releaseQuietly(OrderSnapshot order) {
        try {
            reservationLockFacade.releasePendingWithLock(order.roomId(), order.reservationId());
        } catch (Exception e) {
            log.warn("PENDING 선점 해제 실패 - 만료 스케줄러가 정리합니다. reservationId: {}", order.reservationId(), e);
        }
    }

    private Member findMember(String email) {
        return memberRepository.findByEmail(email)
                .orElseThrow(() -> new IllegalArgumentException("사용자 정보를 찾을 수 없습니다."));
    }
}
