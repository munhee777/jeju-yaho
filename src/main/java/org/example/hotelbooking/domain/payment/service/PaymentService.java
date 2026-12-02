package org.example.hotelbooking.domain.payment.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.example.hotelbooking.domain.member.entity.Member;
import org.example.hotelbooking.domain.member.repository.MemberRepository;
import org.example.hotelbooking.domain.payment.dto.PaymentConfirmRequest;
import org.example.hotelbooking.domain.payment.dto.PaymentPrepareRequest;
import org.example.hotelbooking.domain.payment.service.TossPaymentService.TossPayment;
import org.example.hotelbooking.domain.reservation.dto.ReservationDto;
import org.example.hotelbooking.domain.reservation.entity.Reservation;
import org.example.hotelbooking.domain.reservation.facade.ReservationLockFacade;
import org.example.hotelbooking.domain.reservation.service.ReservationService;
import org.example.hotelbooking.domain.reservation.service.ReservationService.CancelTarget;
import org.example.hotelbooking.domain.reservation.service.ReservationService.OrderSnapshot;
import org.example.hotelbooking.global.alert.AdminAlertService;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 결제 흐름 오케스트레이션.
 *
 *  1) prepare : 재고 선점 + PENDING 예약 + 서버 발급 orderId/금액 반환 (결제 전)
 *  2) confirm : 주문 검증(소유자/상태/만료/금액) → 결제 키 저장 → 토스 승인 → 예약 확정(COMPLETED)
 *
 * 돈이 나가기 전에 재고가 이미 확보돼 있으므로 "결제 후 매진"이 구조적으로 발생하지 않는다.
 * 승인한 결제는 선점이 해제돼 확정할 수 없는 경우에만 환불한다.
 * 승인 API가 실패해도 결제가 안 됐다고 단정하지 않는다. 결제를 조회해 확인된 경우에만 재고를 풀고,
 * 확인하지 못하면 PENDING으로 두고 만료 스케줄러가 다시 확인한다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PaymentService {

    // 토스 결제 키는 최대 200자
    private static final Pattern PAYMENT_KEY_FORMAT = Pattern.compile("[A-Za-z0-9_-]{1,200}");

    private final TossPaymentService tossPaymentService;
    private final ReservationService reservationService;
    private final ReservationLockFacade reservationLockFacade;
    private final MemberRepository memberRepository;
    private final AdminAlertService adminAlertService;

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

        // 저장한 키는 결제 조회 주소에 들어간다. 조회할 수 없는 키가 저장되면 재고를 계속 잡게 된다
        if (request.getPaymentKey() == null || !PAYMENT_KEY_FORMAT.matcher(request.getPaymentKey()).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "결제 정보가 올바르지 않습니다.");
        }
        try {
            reservationService.markPaymentRequested(request.getOrderId(), request.getPaymentKey());
        } catch (IllegalStateException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, e.getMessage());
        }

        // 토스 승인 (돈이 빠져나감)
        try {
            tossPaymentService.confirmPayment(request.getPaymentKey(), request.getOrderId(), request.getAmount());
        } catch (RuntimeException e) {
            // "이미 처리된 결제", "처리 중"도 4xx라서, 오류 종류와 무관하게 실제 결제 상태를 조회한다
            PaymentState state = checkPayment(request.getOrderId(), request.getPaymentKey(), request.getAmount());
            if (state == PaymentState.NOT_PAID) {
                releaseQuietly(order, request.getPaymentKey());
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e instanceof PaymentRejectedException
                        ? e.getMessage() : "결제가 완료되지 않았습니다. 다시 예약해 주세요.");
            }
            if (state == PaymentState.UNKNOWN) {
                log.error("토스 승인 결과 불확실 - 만료 때 다시 확인. orderId: {}", request.getOrderId(), e);
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                        "결제 승인 결과를 확인하지 못했습니다. 잠시 후 내 예약 내역을 확인해 주세요.");
            }
        }

        try {
            reservationLockFacade.confirmWithLock(order.roomId(), request.getOrderId(), request.getPaymentKey());
        } catch (Exception e) {
            compensateUnconfirmed(request, e);
        }
    }

    /**
     * 결제 승인 뒤 확정에 실패했을 때. 락 대기 초과나 DB 오류는 확정할 수 없다는 뜻이 아니고, 다른 요청이 확정했을 수도 있다.
     * 선점이 해제돼 확정할 수 없는 경우에만 환불한다. 그 밖에는 PENDING으로 두면 스케줄러가 결제를 조회해 확정한다.
     * 이미 확정돼 있으면 정상 반환한다.
     */
    private void compensateUnconfirmed(PaymentConfirmRequest request, Exception cause) {
        String status = null;
        try {
            status = reservationService.findSettledStatus(request.getOrderId());
        } catch (RuntimeException e) {
            log.error("예약 상태 확인 실패 - orderId: {}", request.getOrderId(), e);
        }
        if (Reservation.COMPLETED.equals(status)) {
            return;
        }
        if (Reservation.CANCELED.equals(status)) { // 확정 뒤 취소됨: 환불은 취소 절차가 정책에 따라 처리한다
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 취소된 예약입니다.");
        }
        if (!Reservation.EXPIRED.equals(status) && !Reservation.REFUND_REQUIRED.equals(status)) {
            log.error("결제 승인 후 예약 확정 지연 - 스케줄러가 다시 확정. orderId: {}", request.getOrderId(), cause);
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    "결제는 승인됐지만 예약 확정이 지연되고 있습니다. 다시 결제하지 말고 잠시 후 내 예약 내역을 확인해 주세요.");
        }
        log.error("결제 승인 후 예약 확정 불가 - 자동 환불 진행. orderId: {}", request.getOrderId(), cause);
        // 환불 전에 기록해 두면, 환불에 실패하거나 서버가 중단돼도 스케줄러가 다시 시도한다
        try {
            reservationService.markRefundRequired(request.getOrderId());
        } catch (RuntimeException e) {
            log.error("환불 대상 기록 실패 - orderId: {}", request.getOrderId(), e);
        }
        if (refundAndRecord(request.getOrderId(), request.getPaymentKey())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "예약 확정에 실패하여 결제가 자동 환불 처리되었습니다. 다시 시도해 주세요.");
        }
        throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                "예약을 확정하지 못했고 자동 환불이 아직 끝나지 않았습니다. 환불은 자동으로 다시 시도합니다.");
    }

    /** 환불 필요 상태로 남은 예약의 환불을 다시 시도한다. */
    public void retryRefund(Reservation reservation) {
        refundAndRecord(reservation.getOrderId(), reservation.getPaymentKey());
    }

    private boolean refundAndRecord(String orderId, String paymentKey) {
        if (!refundQuietly(paymentKey, "예약 확정 실패로 인한 자동 환불")) {
            adminAlertService.notifyOnce("refund:" + orderId, "자동 환불 실패",
                    "주문 " + orderId + "의 환불에 실패했습니다. 자동으로 다시 시도합니다.");
            return false;
        }
        try {
            reservationService.markRefunded(orderId);
        } catch (RuntimeException e) {
            log.error("환불 완료 기록 실패 - 다음 재시도에서 이미 환불된 결제로 확인됩니다. orderId: {}", orderId, e);
        }
        return true;
    }

    /**
     * 토스 웹훅. 본문은 누구나 꾸며 보낼 수 있어 어떤 주문인지만 사용하고, 결제 상태는 직접 조회한다.
     */
    public void settleNotified(String orderId) {
        reservationService.findAwaitingPayment(orderId)
                .ifPresent(reservation -> settlePending(reservation, false));
    }

    /**
     * PENDING 예약 정리: 결제됐으면 확정하고, 결제 시간이 지났는데 결제되지 않았으면 해제한다. 알 수 없으면 다음 주기로 미룬다.
     * 만료 전에는 해제하지 않는다. 승인 요청이 아직 처리 중일 수 있다.
     */
    public boolean settlePending(Reservation reservation, boolean expired) {
        Long roomId = reservation.getRoom().getRoomId();
        String paymentKey = reservation.getPaymentKey();
        PaymentState state = paymentKey == null ? PaymentState.NOT_PAID // 승인을 요청한 적이 없으면 돈이 나갈 수 없다
                : checkPayment(reservation.getOrderId(), paymentKey, reservation.getTotalPrice());

        switch (state) {
            case PAID -> {
                reservationLockFacade.confirmWithLock(roomId, reservation.getOrderId(), paymentKey);
                log.info("결제가 확인돼 예약 확정 - reservationId: {}", reservation.getReservationId());
                return true;
            }
            case NOT_PAID -> {
                if (!expired) {
                    return false;
                }
                reservationLockFacade.releasePendingWithLock(roomId, reservation.getReservationId(), paymentKey);
                log.info("결제 시간 초과로 선점 해제 - reservationId: {}", reservation.getReservationId());
                return true;
            }
            default -> log.warn("결제 상태를 확인하지 못해 해제 보류 - reservationId: {}", reservation.getReservationId());
        }
        return false;
    }

    private enum PaymentState { PAID, NOT_PAID, UNKNOWN }

    private PaymentState checkPayment(String orderId, String paymentKey, int amount) {
        try {
            Optional<TossPayment> found = tossPaymentService.findPayment(paymentKey);
            if (found.isEmpty()) {
                return PaymentState.NOT_PAID;
            }
            TossPayment payment = found.get();
            // 결제 키는 브라우저가 보낸 값이다. 다른 주문의 결제로는 이 예약을 확정하지 않는다
            if (!orderId.equals(payment.orderId())) {
                log.warn("다른 주문의 결제 키 - orderId: {}, 결제의 orderId: {}", orderId, payment.orderId());
                return PaymentState.NOT_PAID;
            }
            if ("DONE".equals(payment.status()) && payment.totalAmount() == amount) {
                return PaymentState.PAID;
            }
            if (Set.of("ABORTED", "EXPIRED", "CANCELED").contains(payment.status())) {
                return PaymentState.NOT_PAID;
            }
            log.warn("결제 상태 미확정 - orderId: {}, status: {}, 결제액: {}", orderId, payment.status(), payment.totalAmount());
        } catch (RuntimeException e) {
            log.error("토스 결제 조회 실패 - orderId: {}", orderId, e);
        }
        return PaymentState.UNKNOWN;
    }

    /** 취소 전에 화면에 보여줄 예상 환불액 */
    public ReservationDto.RefundQuote refundQuote(String email, Long reservationId) {
        CancelTarget target = findCancelTarget(findMember(email), reservationId);
        return new ReservationDto.RefundQuote(target.totalPrice(), target.refundRate(),
                target.refundAmount(), target.paymentKey() != null);
    }

    /**
     * 예약 취소: 검증/환불액 계산 → 토스 환불 → DB 취소 + 재고 반환.
     * 환불을 먼저 하므로 "취소됐는데 환불은 안 된" 상태가 생기지 않는다.
     * 환불 후 DB 취소가 실패하면 예약은 COMPLETED로 남는데, 다시 취소하면
     * 이미 환불된 금액을 조회해 확인하고 DB 취소만 이어서 완료한다(이중 환불 방지).
     */
    public String cancel(String email, Long reservationId) {
        Member member = findMember(email);
        CancelTarget target = findCancelTarget(member, reservationId);

        boolean hasPayment = target.paymentKey() != null;
        int refunded = hasPayment ? refundOnce(reservationId, target) : 0;

        try {
            reservationLockFacade.cancelReservationWithLock(reservationId, member.getMemberId());
        } catch (IllegalStateException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, e.getMessage()); // 동시에 먼저 취소된 경우 등
        } catch (RuntimeException e) {
            log.error("예약 취소 DB 처리 실패 - 환불액: {}, reservationId: {}", refunded, reservationId, e);
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                    "예약 취소를 완료하지 못했습니다. 다시 한 번 취소해 주세요.");
        }

        if (!hasPayment) {
            log.warn("결제 키가 없는 예약 취소 (자동 환불 불가) - reservationId: {}", reservationId);
            return "예약이 취소되었습니다. 결제 정보가 없어 자동 환불은 진행되지 않았습니다.";
        }
        return String.format("예약이 취소되었습니다. 환불 금액: %,d원 (결제 금액 %,d원)", refunded, target.totalPrice());
    }

    private CancelTarget findCancelTarget(Member member, Long reservationId) {
        try {
            return reservationService.getCancelTarget(reservationId, member.getMemberId());
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        } catch (IllegalStateException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, e.getMessage());
        }
    }

    /** @return 이 예약에 대해 환불된 금액. 이미 환불돼 있으면 다시 요청하지 않는다. */
    private int refundOnce(Long reservationId, CancelTarget target) {
        try {
            int alreadyRefunded = tossPaymentService.getRefundedAmount(target.paymentKey());
            if (alreadyRefunded > 0) {
                log.warn("이미 환불된 결제 - 추가 환불 없이 취소 진행. reservationId: {}, 환불액: {}",
                        reservationId, alreadyRefunded);
                return alreadyRefunded;
            }
            Integer partialAmount = target.refundAmount() < target.totalPrice() ? target.refundAmount() : null;
            // 키에 날짜를 넣어, 실패 응답이 재사용되더라도 다음 날에는 새 요청이 되도록 한다
            String idempotencyKey = "reservation-cancel-" + reservationId + "-" + target.refundAmount()
                    + "-" + LocalDate.now();
            tossPaymentService.cancelPayment(target.paymentKey(), "예약 취소", partialAmount, idempotencyKey);
            return target.refundAmount();
        } catch (RuntimeException e) {
            log.error("환불 실패로 예약 취소 중단 - reservationId: {}", reservationId, e);
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    "환불 처리를 확인하지 못해 예약을 취소하지 않았습니다. 잠시 후 다시 시도해 주세요.");
        }
    }

    private boolean refundQuietly(String paymentKey, String reason) {
        try {
            tossPaymentService.cancelPayment(paymentKey, reason);
            return true;
        } catch (RuntimeException e) {
            log.error("❌ 자동 환불 실패 - 환불 필요 상태로 두고 스케줄러가 다시 시도합니다. paymentKey: {}", paymentKey, e);
            return false;
        }
    }

    private void releaseQuietly(OrderSnapshot order, String checkedPaymentKey) {
        try {
            reservationLockFacade.releasePendingWithLock(order.roomId(), order.reservationId(), checkedPaymentKey);
        } catch (Exception e) {
            log.warn("PENDING 선점 해제 실패 - 만료 스케줄러가 정리합니다. reservationId: {}", order.reservationId(), e);
        }
    }

    private Member findMember(String email) {
        return memberRepository.findByEmail(email)
                .orElseThrow(() -> new IllegalArgumentException("사용자 정보를 찾을 수 없습니다."));
    }
}
