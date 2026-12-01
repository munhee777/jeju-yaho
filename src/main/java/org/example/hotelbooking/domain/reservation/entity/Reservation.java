package org.example.hotelbooking.domain.reservation.entity;

import org.example.hotelbooking.domain.member.entity.Member;
import org.example.hotelbooking.domain.room.entity.Room;
import jakarta.persistence.*;
import lombok.*;
import java.time.LocalDate;
import java.time.LocalDateTime;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "RESERVATION")
public class Reservation {

    // 결제 전 재고만 선점한 상태 / 결제 승인 완료 / 취소 / 결제 시간 초과로 자동 해제
    public static final String PENDING = "PENDING";
    public static final String COMPLETED = "COMPLETED";
    public static final String CANCELED = "CANCELED";
    public static final String EXPIRED = "EXPIRED";
    // 승인된 결제인데 예약을 확정할 수 없어 환불해야 하는 상태. 환불에 성공하면 EXPIRED가 된다
    public static final String REFUND_REQUIRED = "REFUND_REQUIRED";

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "RESERVATION_ID")
    private Long reservationId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "MEMBER_ID", nullable = false)
    private Member member;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "ROOM_ID", nullable = false)
    private Room room;

    @Column(name = "CHECK_IN_DATE", nullable = false)
    private LocalDate checkInDate;

    @Column(name = "CHECK_OUT_DATE", nullable = false)
    private LocalDate checkOutDate;

    @Column(name = "TOTAL_PRICE", nullable = false)
    private Integer totalPrice;

    @Column(length = 20)
    private String status;

    // 토스 결제 주문번호 (서버가 발급, 결제 승인 시 이 값으로 예약을 찾아 금액을 대조)
    @Column(name = "ORDER_ID", unique = true, length = 64)
    private String orderId;

    // PENDING 상태의 선점 만료 시각 (이 시각이 지나면 스케줄러가 재고를 반환)
    @Column(name = "EXPIRES_AT")
    private LocalDateTime expiresAt;

    @Column(name = "CREATED_AT", updatable = false)
    private LocalDateTime createdAt;

    // 토스 결제 키 (승인 요청 전에 저장, 결제 확인과 예약 취소 시 환불에 사용. 이 컬럼 도입 전 예약은 NULL)
    @Column(name = "PAYMENT_KEY", length = 200)
    private String paymentKey;

    @PrePersist
    protected void onCreate() {
        this.createdAt = LocalDateTime.now();
        if (this.status == null) this.status = COMPLETED;
    }
    // 빌더 추가
    @Builder
    public Reservation(Member member, Room room, LocalDate checkInDate, LocalDate checkOutDate, Integer totalPrice, String status,
                       String orderId, LocalDateTime expiresAt) {
        this.member = member;
        this.room = room;
        this.checkInDate = checkInDate;
        this.checkOutDate = checkOutDate;
        this.totalPrice = totalPrice;
        this.status = status;
        this.orderId = orderId;
        this.expiresAt = expiresAt;
    }

    // 승인을 요청하기 전에 결제 키를 남긴다. 결과를 모른 채 끝나도 이 키로 토스에 결제 여부를 확인한다
    public void requestPayment(String paymentKey) {
        if (!PENDING.equals(this.status)) {
            throw new IllegalStateException("이미 만료되었거나 처리된 주문입니다.");
        }
        // 키를 바꿀 수 있으면, 결과를 모르는 결제의 키를 덮어써 확인할 방법이 사라진다
        if (this.paymentKey != null && !this.paymentKey.equals(paymentKey)) {
            throw new IllegalStateException("이미 다른 결제가 진행 중인 주문입니다. 다시 예약해 주세요.");
        }
        this.paymentKey = paymentKey;
    }

    // 결제 승인 완료 → 예약 확정 (PENDING 상태에서만 가능)
    public void confirm(String paymentKey) {
        if (!PENDING.equals(this.status)) {
            throw new IllegalStateException("결제 대기 중인 예약만 확정할 수 있습니다. status=" + this.status);
        }
        this.status = COMPLETED;
        this.expiresAt = null;
        this.paymentKey = paymentKey;
    }

    // 결제 시간 초과 / 결제 거절로 선점 해제 (PENDING 상태에서만 가능)
    public void expire() {
        if (!PENDING.equals(this.status)) {
            throw new IllegalStateException("결제 대기 중인 예약만 해제할 수 있습니다. status=" + this.status);
        }
        this.status = EXPIRED;
    }

    // 선점이 해제된 예약의 승인된 결제: 환불에 성공할 때까지 남겨 둔다 (프로세스가 중단돼도 다시 시도할 수 있게)
    public void requireRefund() {
        if (!EXPIRED.equals(this.status) && !REFUND_REQUIRED.equals(this.status)) {
            throw new IllegalStateException("해제된 예약만 환불 대상이 됩니다. status=" + this.status);
        }
        this.status = REFUND_REQUIRED;
    }

    public void refunded() {
        if (REFUND_REQUIRED.equals(this.status)) {
            this.status = EXPIRED;
        }
    }

    // 💡 예약 취소 로직
    public void cancel() {
        if (CANCELED.equals(this.status)) {
            throw new IllegalStateException("이미 취소된 예약입니다.");
        }
        // PENDING/EXPIRED는 취소 대상이 아님 (EXPIRED는 이미 재고를 반환했으므로 다시 반환하면 안 됨)
        if (!COMPLETED.equals(this.status)) {
            throw new IllegalStateException("결제가 완료된 예약만 취소할 수 있습니다.");
        }
        this.status = CANCELED;
    }
}