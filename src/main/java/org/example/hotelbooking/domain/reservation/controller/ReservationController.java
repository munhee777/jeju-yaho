package org.example.hotelbooking.domain.reservation.controller;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.example.hotelbooking.domain.member.entity.Member;
import org.example.hotelbooking.domain.member.repository.MemberRepository;
import org.example.hotelbooking.domain.reservation.dto.ReservationDto;
import org.example.hotelbooking.domain.reservation.facade.ReservationLockFacade;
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

    private final ReservationLockFacade reservationLockFacade;
    private final MemberRepository memberRepository;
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

    // 예약 취소 API
    @PatchMapping("/{reservationId}/cancel")
    public ResponseEntity<String> cancelReservation(
            @PathVariable Long reservationId,
            @AuthenticationPrincipal String email
    ) {
        Member member = memberRepository.findByEmail(email)
                .orElseThrow(() -> new IllegalArgumentException("존재하지 않는 회원입니다."));

        log.info("예약 취소 요청 수신 - ReservationId: {}, MemberId: {}", reservationId, member.getMemberId());
        reservationLockFacade.cancelReservationWithLock(reservationId, member.getMemberId());

        return ResponseEntity.ok("예약이 성공적으로 취소되었습니다.");
    }
}