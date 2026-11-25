package org.example.hotelbooking.domain.reservation.dto;

import lombok.Builder;
import lombok.Getter;
import org.example.hotelbooking.domain.accommodation.entity.Accommodation;
import org.example.hotelbooking.domain.member.entity.Member;
import org.example.hotelbooking.domain.reservation.entity.Reservation;
import org.example.hotelbooking.domain.room.entity.Room;

import java.time.LocalDate;
import java.time.LocalDateTime;

public class ReservationDto {

    // 결제창을 열기 전에 서버가 발급하는 주문 정보 (금액은 서버 계산값)
    public record PrepareResponse(String orderId, Integer amount) {}

    // 취소 전 안내용 예상 환불액 (refundable=false면 결제 정보가 없어 자동 환불 불가)
    public record RefundQuote(int totalPrice, int refundRate, int refundAmount, boolean refundable) {}

    @Getter
    @Builder
    public static class MyReservationResponse {
        private Long reservationId;
        private String status;           // COMPLETED, CANCELED
        private LocalDate checkInDate;
        private LocalDate checkOutDate;
        private Integer totalPrice;
        private LocalDateTime createdAt;

        // 숙소 정보
        private String contentId;
        private String stayTitle;
        private String lodgingType;
        private String addr;
        private String tel;
        private String firstImage;
        private String checkinTime;
        private String checkoutTime;

        // 객실 정보
        private Long roomId;
        private String roomTitle;
        private String roomBaseCount;
        private String roomMaxCount;

        // 리뷰 작성 여부
        private boolean hasReview;

        public static MyReservationResponse of(Reservation r, boolean hasReview) {
            Room room = r.getRoom();
            Accommodation accom = room.getAccommodation();

            return MyReservationResponse.builder()
                    .reservationId(r.getReservationId())
                    .status(r.getStatus())
                    .checkInDate(r.getCheckInDate())
                    .checkOutDate(r.getCheckOutDate())
                    .totalPrice(r.getTotalPrice())
                    .createdAt(r.getCreatedAt())
                    .contentId(accom.getContentId())
                    .stayTitle(accom.getTitle())
                    .lodgingType(accom.getLodgingType())
                    .addr(accom.getAddr())
                    .tel(accom.getTel())
                    .firstImage(accom.getFirstImage() != null ? accom.getFirstImage() : accom.getFirstImage2())
                    .checkinTime(accom.getCheckinTime())
                    .checkoutTime(accom.getCheckoutTime())
                    .roomId(room.getRoomId())
                    .roomTitle(room.getRoomTitle())
                    .roomBaseCount(room.getRoomBaseCount())
                    .roomMaxCount(room.getRoomMaxCount())
                    .hasReview(hasReview)
                    .build();
        }
    }

    // 💡 [신규 추가] 숙소 관리자(호스트)용 예약 관리 조회 응답 DTO
    @Getter
    @Builder
    public static class HostReservationResponse {
        private Long reservationId;
        private String status;           // COMPLETED, CANCELED
        private LocalDate checkInDate;
        private LocalDate checkOutDate;
        private Integer totalPrice;
        private LocalDateTime createdAt;

        // 예약자(게스트) 정보
        private Long guestId;
        private String guestName;
        private String guestEmail;

        // 숙소 및 객실 정보
        private String contentId;
        private String stayTitle;
        private String firstImage;
        private Long roomId;
        private String roomTitle;
        private String roomBaseCount;
        private String roomMaxCount;

        public static HostReservationResponse from(Reservation r) {
            Member guest = r.getMember();
            Room room = r.getRoom();
            Accommodation accom = room.getAccommodation();

            return HostReservationResponse.builder()
                    .reservationId(r.getReservationId())
                    .status(r.getStatus())
                    .checkInDate(r.getCheckInDate())
                    .checkOutDate(r.getCheckOutDate())
                    .totalPrice(r.getTotalPrice())
                    .createdAt(r.getCreatedAt())
                    .guestId(guest.getMemberId())
                    .guestName(guest.getName())
                    .guestEmail(guest.getEmail())
                    .contentId(accom.getContentId())
                    .stayTitle(accom.getTitle())
                    .firstImage(accom.getFirstImage() != null ? accom.getFirstImage() : accom.getFirstImage2())
                    .roomId(room.getRoomId())
                    .roomTitle(room.getRoomTitle())
                    .roomBaseCount(room.getRoomBaseCount())
                    .roomMaxCount(room.getRoomMaxCount())
                    .build();
        }
    }
}