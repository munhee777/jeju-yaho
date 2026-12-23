package org.example.hotelbooking.domain.reservation.repository;

import org.example.hotelbooking.domain.reservation.entity.Reservation;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface ReservationRepository extends JpaRepository<Reservation, Long> {
    // 💡 일반 유저가 본인의 예약 내역을 최신순으로 조회할 때 사용
    @Query("SELECT r FROM Reservation r " +
            "JOIN FETCH r.room rm " +
            "JOIN FETCH rm.accommodation a " +
            "WHERE r.member.memberId = :memberId " +
            // 결제 전 선점은 숨기고, 승인을 요청한 PENDING과 환불할 건은 보여준다
            "AND (r.status IN ('COMPLETED', 'CANCELED', 'REFUND_REQUIRED') " +
            "     OR (r.status = 'PENDING' AND r.paymentKey IS NOT NULL)) " +
            "ORDER BY r.createdAt DESC")
    List<Reservation> findByMember_MemberIdOrderByCreatedAtDesc(@Param("memberId") Long memberId);

    // 💡 호스트가 본인 소유의 숙소에 접수된 모든 예약 내역을 조회할 때 사용 (JPQL 사용)
    @Query("SELECT r FROM Reservation r " +
            "JOIN FETCH r.member m " +
            "JOIN FETCH r.room rm " +
            "JOIN FETCH rm.accommodation a " +
            "WHERE a.host.memberId = :hostId " +
            "AND r.status IN ('COMPLETED', 'CANCELED') " +
            "ORDER BY r.createdAt DESC")
    List<Reservation> findReservationsByHostId(@Param("hostId") Long hostId);

    // 객실·숙소를 지우면 예약도 함께 지워지므로(ON DELETE CASCADE) 먼저 확인한다: 결제 중, 환불할 건, 체크아웃 전
    @Query("SELECT COUNT(r) > 0 FROM Reservation r WHERE r.room.roomId IN :roomIds " +
            "AND (r.status IN ('PENDING', 'REFUND_REQUIRED') OR (r.status = 'COMPLETED' AND r.checkOutDate > :today))")
    boolean existsUnfinished(@Param("roomIds") List<Long> roomIds, @Param("today") LocalDate today);

    // 💡 결제 승인 시 서버가 발급한 주문번호로 예약 조회
    Optional<Reservation> findByOrderId(String orderId);

    // 💡 환불을 다시 시도할 예약
    List<Reservation> findByStatus(String status);

    // 💡 스케줄러가 정리할 PENDING 예약: 결제 시간이 지났거나, 승인을 요청한 채 requestedBefore 전에 만들어진 것
    @Query("SELECT r FROM Reservation r WHERE r.status = 'PENDING' " +
            "AND (r.expiresAt < :now OR (r.paymentKey IS NOT NULL AND r.createdAt < :requestedBefore))")
    List<Reservation> findPendingToSettle(@Param("now") LocalDateTime now,
                                          @Param("requestedBefore") LocalDateTime requestedBefore);
}
