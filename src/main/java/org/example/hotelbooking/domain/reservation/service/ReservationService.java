package org.example.hotelbooking.domain.reservation.service;

import lombok.RequiredArgsConstructor;
import org.example.hotelbooking.domain.accommodation.entity.Accommodation;
import org.example.hotelbooking.domain.member.entity.Member;
import org.example.hotelbooking.domain.member.repository.MemberRepository;
import org.example.hotelbooking.domain.member.service.MailService;
import org.example.hotelbooking.domain.reservation.dto.ReservationDto;
import org.example.hotelbooking.domain.reservation.entity.Reservation;
import org.example.hotelbooking.domain.reservation.policy.RefundPolicy;
import org.example.hotelbooking.domain.reservation.repository.ReservationRepository;
import org.example.hotelbooking.domain.review.repository.ReviewRepository;
import org.example.hotelbooking.domain.room.entity.Room;
import org.example.hotelbooking.domain.room.entity.RoomInventory;
import org.example.hotelbooking.domain.room.repository.RoomInventoryRepository;
import org.example.hotelbooking.domain.room.repository.RoomRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class ReservationService {

    private final ReservationRepository reservationRepository;
    private final RoomInventoryRepository roomInventoryRepository;
    private final MemberRepository memberRepository;
    private final RoomRepository roomRepository;
    private final ReviewRepository reviewRepository;
    private final MailService mailService;

    // 결제 대기(PENDING) 상태로 재고를 잡아두는 시간
    private static final Duration PENDING_HOLD = Duration.ofMinutes(15);

    // 💡 결제 금액은 클라이언트 값을 믿지 않고 서버에서 객실 1박 가격 × 숙박 일수로 계산
    @Transactional(readOnly = true)
    public int calculateTotalPrice(Long roomId, LocalDate checkIn, LocalDate checkOut) {
        if (checkIn == null || checkOut == null || !checkOut.isAfter(checkIn)) {
            throw new IllegalArgumentException("체크아웃 날짜는 체크인 날짜 이후여야 합니다.");
        }
        Room room = roomRepository.findById(roomId)
                .orElseThrow(() -> new IllegalArgumentException("존재하지 않는 객실입니다."));
        long days = ChronoUnit.DAYS.between(checkIn, checkOut);
        return Math.toIntExact(room.getPricePerNight() * days);
    }

    // 결제 승인 단계에서 검증에 필요한 주문 정보 (트랜잭션 밖에서도 안전하게 쓰도록 값만 복사)
    public record OrderSnapshot(Long reservationId, Long roomId, Long memberId,
                                String status, Integer totalPrice, LocalDateTime expiresAt) {}

    // 💡 1단계: 결제 전에 재고를 먼저 선점하고 PENDING 예약을 만든다. (메일은 확정 시점에 발송)
    @Transactional
    public ReservationDto.PrepareResponse reservePending(Long memberId, Long roomId, LocalDate checkIn, LocalDate checkOut) {
        int totalPrice = calculateTotalPrice(roomId, checkIn, checkOut);

        // 체크인 ~ 체크아웃 전날(-1일)까지의 재고 조회
        List<RoomInventory> inventories = roomInventoryRepository
                .findInventoriesForReservation(roomId, checkIn, checkOut.minusDays(1));

        // 요청한 숙박 일수와 DB에 세팅된 재고 일수가 일치하는지 검증
        long days = ChronoUnit.DAYS.between(checkIn, checkOut);
        if (inventories.size() != days) {
            throw new IllegalArgumentException("예약할 수 없는 날짜가 포함되어 있습니다.");
        }

        // 재고 차감 (Dirty Checking으로 자동 UPDATE 쿼리 발생)
        for (RoomInventory inventory : inventories) {
            inventory.decreaseCount(1);
        }

        Member member = memberRepository.findById(memberId)
                .orElseThrow(() -> new IllegalArgumentException("존재하지 않는 회원입니다."));
        Room room = roomRepository.findById(roomId)
                .orElseThrow(() -> new IllegalArgumentException("존재하지 않는 객실입니다."));

        // 토스 orderId 규칙: 6~64자의 영문 대소문자, 숫자, -, _
        String orderId = "ORDER_" + UUID.randomUUID().toString().replace("-", "");

        reservationRepository.save(Reservation.builder()
                .member(member)
                .room(room)
                .checkInDate(checkIn)
                .checkOutDate(checkOut)
                .totalPrice(totalPrice)
                .status(Reservation.PENDING)
                .orderId(orderId)
                .expiresAt(LocalDateTime.now().plus(PENDING_HOLD))
                .build());

        return new ReservationDto.PrepareResponse(orderId, totalPrice);
    }

    // 결제 승인 검증용: 주문번호로 예약 정보 조회
    @Transactional(readOnly = true)
    public Optional<OrderSnapshot> findOrder(String orderId) {
        return reservationRepository.findByOrderId(orderId)
                .map(r -> new OrderSnapshot(
                        r.getReservationId(),
                        r.getRoom().getRoomId(),
                        r.getMember().getMemberId(),
                        r.getStatus(),
                        r.getTotalPrice(),
                        r.getExpiresAt()));
    }

    // 💡 2단계: 토스 결제 승인이 끝난 PENDING 예약을 확정하고 안내 메일을 보낸다.
    @Transactional
    public void confirmPending(String orderId, String paymentKey) {
        Reservation reservation = reservationRepository.findByOrderId(orderId)
                .orElseThrow(() -> new IllegalArgumentException("존재하지 않는 주문입니다."));

        // PENDING이 아니면(스케줄러가 이미 해제 등) IllegalStateException
        reservation.confirm(paymentKey);

        Member member = reservation.getMember();
        Room room = reservation.getRoom();
        Accommodation accom = room.getAccommodation();
        mailService.sendReservationConfirmation(
                member.getEmail(),
                member.getName(),
                reservation.getReservationId(),
                accom.getContentId(),
                accom.getTitle(),
                accom.getAddr(),
                accom.getTel(),
                accom.getCheckinTime(),
                accom.getCheckoutTime(),
                room.getRoomTitle(),
                reservation.getCheckInDate(),
                reservation.getCheckOutDate(),
                reservation.getTotalPrice()
        );
    }

    // 💡 결제 시간 초과 / 결제 거절된 PENDING 예약의 선점을 풀고 재고를 되돌린다.
    @Transactional
    public void releasePending(Long reservationId) {
        Reservation reservation = reservationRepository.findById(reservationId)
                .orElseThrow(() -> new IllegalArgumentException("존재하지 않는 예약입니다."));

        // 락 대기 중에 결제가 확정됐거나 이미 해제된 경우: 건드리지 않는다.
        if (!Reservation.PENDING.equals(reservation.getStatus())) {
            return;
        }
        reservation.expire();
        restoreInventory(reservation);
    }

    // 환불 전 사전 검증 결과: 결제 키(미저장 예약은 null)와 환불 정책에 따른 환불액
    public record CancelTarget(String paymentKey, int totalPrice, int refundRate, int refundAmount) {}

    @Transactional(readOnly = true)
    public CancelTarget getCancelTarget(Long reservationId, Long requesterMemberId) {
        Reservation reservation = findCancelable(reservationId, requesterMemberId);

        // 본인 예약을 취소하면 게스트 기준, 남의 예약을 숙소 관리자가 취소하면 전액 환불
        boolean cancelledByHost = !reservation.getMember().getMemberId().equals(requesterMemberId);
        int rate = RefundPolicy.refundRate(cancelledByHost, reservation.getCreatedAt(), LocalDateTime.now(),
                today(), reservation.getCheckInDate());

        return new CancelTarget(reservation.getPaymentKey(), reservation.getTotalPrice(), rate,
                RefundPolicy.refundAmount(reservation.getTotalPrice(), rate));
    }

    private static LocalDate today() {
        return LocalDate.now(ZoneId.of("Asia/Seoul")); // 서버 시간대(UTC 등)와 무관하게 한국 날짜 기준
    }

    @Transactional
    public void cancelReservation(Long reservationId, Long requesterMemberId) {
        // 1~2. 예약 조회 및 취소 가능 여부 검증 (락 안에서 다시 검증)
        Reservation reservation = findCancelable(reservationId, requesterMemberId);

        // 3. 예약 상태 취소로 변경 (Dirty Checking)
        reservation.cancel();

        // 4. 재고 복구
        restoreInventory(reservation);
    }

    private Reservation findCancelable(Long reservationId, Long requesterMemberId) {
        Reservation reservation = reservationRepository.findById(reservationId)
                .orElseThrow(() -> new IllegalArgumentException("존재하지 않는 예약입니다."));

        Long guestMemberId = reservation.getMember().getMemberId();
        Member host = reservation.getRoom().getAccommodation().getHost();
        Long hostMemberId = (host != null) ? host.getMemberId() : null;

        boolean isGuest = guestMemberId.equals(requesterMemberId);
        boolean isHostOwner = hostMemberId != null && hostMemberId.equals(requesterMemberId);

        // 예약자 본인 또는 해당 숙소의 관리자만 취소 가능
        if (!isGuest && !isHostOwner) {
            throw new IllegalArgumentException("예약자 본인 또는 해당 숙소의 관리자만 예약을 취소할 수 있습니다.");
        }
        if (!Reservation.COMPLETED.equals(reservation.getStatus())) {
            throw new IllegalStateException(Reservation.CANCELED.equals(reservation.getStatus())
                    ? "이미 취소된 예약입니다." : "결제가 완료된 예약만 취소할 수 있습니다.");
        }
        if (!reservation.getCheckOutDate().isAfter(today())) {
            throw new IllegalStateException("이용이 끝난 예약은 취소할 수 없습니다.");
        }
        // 게스트는 체크인 당일까지만 취소 가능 (투숙 시작 후에는 불가, 숙소 관리자는 가능)
        if (isGuest && today().isAfter(reservation.getCheckInDate())) {
            throw new IllegalStateException("체크인 날짜가 지난 예약은 취소할 수 없습니다. 숙소에 문의해 주세요.");
        }
        return reservation;
    }

    private void restoreInventory(Reservation reservation) {
        List<RoomInventory> inventories = roomInventoryRepository.findInventoriesForReservation(
                reservation.getRoom().getRoomId(),
                reservation.getCheckInDate(),
                reservation.getCheckOutDate().minusDays(1)
        );

        for (RoomInventory inventory : inventories) {
            inventory.increaseCount(1);
        }
    }

    // 내 예약 목록 조회
    @Transactional(readOnly = true)
    public List<ReservationDto.MyReservationResponse> getMyReservations(String email) {
        Member member = memberRepository.findByEmail(email)
                .orElseThrow(() -> new IllegalArgumentException("사용자를 찾을 수 없습니다."));

        List<Reservation> reservations = reservationRepository
                .findByMember_MemberIdOrderByCreatedAtDesc(member.getMemberId());

        return reservations.stream()
                .map(r -> {
                    boolean hasReview = reviewRepository.existsByReservation_ReservationId(r.getReservationId());
                    return ReservationDto.MyReservationResponse.of(r, hasReview);
                })
                .toList();
    }

    // 💡 숙소 관리자(호스트)용 내 숙소에 접수된 예약 목록 조회
    @Transactional(readOnly = true)
    public List<ReservationDto.HostReservationResponse> getHostReservations(String email) {
        Member host = memberRepository.findByEmail(email)
                .orElseThrow(() -> new IllegalArgumentException("사용자를 찾을 수 없습니다."));

        List<Reservation> reservations = reservationRepository
                .findReservationsByHostId(host.getMemberId());

        return reservations.stream()
                .map(ReservationDto.HostReservationResponse::from)
                .toList();
    }
}