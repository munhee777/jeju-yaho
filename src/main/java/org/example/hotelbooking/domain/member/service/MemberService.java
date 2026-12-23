package org.example.hotelbooking.domain.member.service;

import lombok.RequiredArgsConstructor;
import org.example.hotelbooking.domain.accommodation.entity.Accommodation;
import org.example.hotelbooking.domain.accommodation.repository.AccommodationRepository;
import org.example.hotelbooking.domain.member.dto.AuthDto;
import org.example.hotelbooking.domain.member.dto.MemberDto;
import org.example.hotelbooking.domain.member.entity.Member;
import org.example.hotelbooking.domain.member.entity.Role;
import org.example.hotelbooking.domain.member.repository.MemberRepository;
import org.example.hotelbooking.domain.member.repository.RoleRepository;
import org.example.hotelbooking.domain.reservation.entity.Reservation;
import org.example.hotelbooking.domain.reservation.repository.ReservationRepository;
import org.example.hotelbooking.global.security.JwtTokenProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.TimeUnit;

@Service
@RequiredArgsConstructor
public class MemberService {

    private final MemberRepository memberRepository;
    private final RoleRepository roleRepository;
    private final AccommodationRepository accommodationRepository;
    private final ReservationRepository reservationRepository;
    private final MailService mailService;
    private final StringRedisTemplate redisTemplate;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenProvider jwtTokenProvider;

    private static final int RESET_ATTEMPT_LIMIT = 5;
    private static final int RESET_SEND_LIMIT = 5;

    public void sendPasswordResetCode(String email) {
        // 💡 [신규 추가] 1. 이메일 발송 1분 쿨타임(속도 제한) 검증
        String limitKey = "PWD_RESET_LIMIT:" + email;
        if (Boolean.TRUE.equals(redisTemplate.hasKey(limitKey))) {
            throw new IllegalArgumentException("요청이 너무 많습니다. 1분 후에 다시 시도해 주세요.");
        }

        // 2. 기존 로직: 이메일로 회원 정보 조회
        org.example.hotelbooking.domain.member.entity.Member member = memberRepository.findByEmail(email)
                .orElseThrow(() -> new IllegalArgumentException("가입되지 않은 이메일입니다."));

        // 3. 기존 로직: 소셜 가입자 판별
        if (email.startsWith("kakao_") && email.endsWith("@hotel.com")) {
            throw new IllegalArgumentException("카카오 소셜 로그인으로 가입된 계정입니다. 카카오 로그인을 이용해 주세요.");
        }

        // 새 코드를 받으면 시도 횟수가 초기화되므로 발송도 1시간에 5번으로 제한한다. 만료를 연장하지 않아야 남이 본인을 계속 막지 못한다
        String sendKey = "PWD_RESET_SEND:" + email;
        redisTemplate.opsForValue().setIfAbsent(sendKey, "0", 1, TimeUnit.HOURS);
        if (redisTemplate.opsForValue().increment(sendKey) > RESET_SEND_LIMIT) {
            throw new IllegalArgumentException("인증 코드를 너무 많이 요청했습니다. 1시간 후에 다시 시도해 주세요.");
        }

        // 4. 인증 코드 생성 및 Redis 저장 (기존 3분)
        String code = String.valueOf(new SecureRandom().nextInt(100_000, 1_000_000));
        String redisKey = "PWD_RESET:" + email;
        redisTemplate.opsForValue().set(redisKey, code, 3, java.util.concurrent.TimeUnit.MINUTES);
        redisTemplate.delete("PWD_RESET_FAIL:" + email);

        // 💡 [신규 추가] 5. 성공적으로 처리되었으므로 1분(60초) 동안 재요청을 막는 Lock 설정
        redisTemplate.opsForValue().set(limitKey, "LOCKED", 1, java.util.concurrent.TimeUnit.MINUTES);

        // 6. 이메일 발송
        mailService.sendAuthCode(email, code);
    }
    // 💡 2번 API: 인증 코드만 검증하고 합격 티켓 부여
    public void verifyResetCode(String email, String inputCode) {
        String redisKey = "PWD_RESET:" + email;
        checkResetCode(email, redisKey, inputCode);

        // 인증 성공 시, 기존 인증 코드는 삭제
        redisTemplate.delete(redisKey);

        // "이메일 인증 완료" 상태를 Redis에 10분간 저장 (합격 티켓). 코드를 담아, 변경할 때 인증한 본인인지 다시 확인한다
        redisTemplate.opsForValue().set("PWD_RESET_VERIFIED:" + email, inputCode, 10, java.util.concurrent.TimeUnit.MINUTES);
    }

    // 6자리 코드는 횟수 제한이 없으면 대입으로 맞힐 수 있다. 확인하기 전에 세야 동시에 온 요청도 제한된다
    private void checkResetCode(String email, String codeKey, String inputCode) {
        String failKey = "PWD_RESET_FAIL:" + email;
        long attempt = redisTemplate.opsForValue().increment(failKey);
        redisTemplate.expire(failKey, 10, TimeUnit.MINUTES);
        String savedCode = redisTemplate.opsForValue().get(codeKey);
        if (attempt > RESET_ATTEMPT_LIMIT || savedCode == null || !savedCode.equals(inputCode)) {
            throw new IllegalArgumentException("인증 코드가 일치하지 않거나 만료되었습니다. 5회 이상 틀렸다면 코드를 다시 받아 주세요.");
        }
        redisTemplate.delete(failKey);
    }

    // 💡 3번 API: 합격 티켓 확인 후 실제 비밀번호 변경
    @org.springframework.transaction.annotation.Transactional
    public void resetPassword(String email, String code, String newPassword) {
        String verifiedKey = "PWD_RESET_VERIFIED:" + email;
        if (newPassword == null || newPassword.isBlank()) {
            throw new IllegalArgumentException("새 비밀번호를 입력해 주세요.");
        }

        // 1. 합격 티켓이 없거나 인증한 코드와 다르면 에러
        checkResetCode(email, verifiedKey, code);

        // 2. 회원 조회 및 비밀번호 변경
        org.example.hotelbooking.domain.member.entity.Member member = memberRepository.findByEmail(email)
                .orElseThrow(() -> new IllegalArgumentException("가입되지 않은 이메일입니다."));

        // 💡 실무 주의: Spring Security를 쓰고 계시다면 passwordEncoder.encode(newPassword)로 암호화해야 합니다!
        member.updatePassword(passwordEncoder.encode(newPassword));

        // 3. 비밀번호 변경이 끝났으므로 합격 티켓 삭제 (재사용 방지)
        redisTemplate.delete(verifiedKey);
        // 4. 기존 로그인은 더 이상 재발급받지 못하게 한다
        redisTemplate.delete("RT:" + email);
        // 5. 계정 전체 로그인 제한도 풀어, 공격받던 본인이 새 비밀번호로 바로 들어올 수 있게 한다
        redisTemplate.delete(AuthService.ACCOUNT_FAIL_KEY + email);
    }

    // 💡 1. 내 정보 조회
    @Transactional(readOnly = true)
    public MemberDto.Response getMyProfile(String email) {
        Member member = memberRepository.findByEmail(email)
                .orElseThrow(() -> new IllegalArgumentException("사용자를 찾을 수 없습니다."));

        boolean isSocial = email.startsWith("kakao_") && email.endsWith("@hotel.com");

        return MemberDto.Response.builder()
                .email(member.getEmail())
                .name(member.getName())
                .role(member.getRole().getRoleName())
                .businessNo(member.getBusinessNo())
                .isSocial(isSocial)
                .build();
    }

    // 💡 2. 회원정보 수정 (이름, 비밀번호)
    @Transactional
    public AuthDto.TokenResponse updateProfile(String email, MemberDto.UpdateRequest request) {
        Member member = memberRepository.findByEmail(email)
                .orElseThrow(() -> new IllegalArgumentException("사용자를 찾을 수 없습니다."));

        // 이름 변경
        if (request.getName() != null && !request.getName().isBlank()) {
            member.updateInfo(request.getName().trim());
        }

        // 비밀번호 변경 (입력된 경우에만 검증 후 변경)
        if (request.getNewPassword() != null && !request.getNewPassword().isBlank()) {
            boolean isSocial = email.startsWith("kakao_") && email.endsWith("@hotel.com");
            if (isSocial) {
                throw new IllegalArgumentException("소셜 로그인 회원은 비밀번호를 변경할 수 없습니다.");
            }

            if (request.getCurrentPassword() == null || !passwordEncoder.matches(request.getCurrentPassword(), member.getPassword())) {
                throw new IllegalArgumentException("현재 비밀번호가 일치하지 않습니다.");
            }

            member.updatePassword(passwordEncoder.encode(request.getNewPassword()));
        }

        // 변경된 닉네임이 반영된 새 JWT 토큰 발급
        // 💡 변경된 닉네임이 반영된 새 JWT 액세스/리프레시 토큰 발급 및 Redis 저장
        String newAccessToken = jwtTokenProvider.createToken(member.getEmail(), member.getRole().getRoleName(), member.getName());
        String newRefreshToken = jwtTokenProvider.createRefreshToken(member.getEmail());

        redisTemplate.opsForValue().set("RT:" + member.getEmail(), newRefreshToken, 7, TimeUnit.DAYS);

        return new AuthDto.TokenResponse(newAccessToken, newRefreshToken);
    }

    // 💡 3. 숙소 관리자 탈퇴 (보유 숙소 또는 진행 예정 예약이 있으면 차단!)
    @Transactional
    public AuthDto.TokenResponse downgradeHost(String email) {
        Member member = memberRepository.findByEmail(email)
                .orElseThrow(() -> new IllegalArgumentException("사용자를 찾을 수 없습니다."));

        if (!"ROLE_HOST".equals(member.getRole().getRoleName())) {
            throw new IllegalArgumentException("숙소 관리자 권한을 가진 회원만 신청할 수 있습니다.");
        }

        // [검증 1] 내 숙소에 투숙 예정/진행 중인 예약이 남아있는지 확인
        LocalDate today = LocalDate.now();
        List<Reservation> hostReservations = reservationRepository.findReservationsByHostId(member.getMemberId());
        boolean hasUpcomingReservation = hostReservations.stream()
                .anyMatch(r -> !"CANCELED".equals(r.getStatus()) && r.getCheckOutDate().isAfter(today));

        if (hasUpcomingReservation) {
            throw new IllegalStateException("현재 투숙 예정이거나 진행 중인 예약이 존재하여 숙소 관리자 자격을 해지할 수 없습니다.");
        }

        // [검증 2] 등록된 숙소가 존재하는지 확인
        List<Accommodation> myAccommodations = accommodationRepository.findByHost_Email(email);
        if (!myAccommodations.isEmpty()) {
            throw new IllegalStateException(
                    "등록된 숙소(" + myAccommodations.size() + "곳)가 존재하여 숙소 관리자 자격을 해지할 수 없습니다. 더이상 서비스하지 않는 경우 숙소 삭제 후 해지 바랍니다."
            );
        }

        Role userRole = roleRepository.findByRoleName("ROLE_USER")
                .orElseThrow(() -> new IllegalArgumentException("ROLE_USER 권한이 존재하지 않습니다."));

        member.downgradeToUser(userRole);

        String newAccessToken = jwtTokenProvider.createToken(member.getEmail(), userRole.getRoleName(), member.getName());
        String newRefreshToken = jwtTokenProvider.createRefreshToken(member.getEmail());

        redisTemplate.opsForValue().set("RT:" + member.getEmail(), newRefreshToken, 7, TimeUnit.DAYS);

        return new AuthDto.TokenResponse(newAccessToken, newRefreshToken);
    }

    // 💡 4. 회원 탈퇴 (status -> WITHDRAWN, 이름/이메일 Unknown 처리)
    @Transactional
    public void withdrawMember(String email) {
        Member member = memberRepository.findByEmail(email)
                .orElseThrow(() -> new IllegalArgumentException("사용자를 찾을 수 없습니다."));

        LocalDate today = LocalDate.now();

        // [검증 1] 일반 유저(게스트)로서 체크아웃 전인 진행 예정 예약이 있는지 확인
        List<Reservation> myGuestReservations = reservationRepository
                .findByMember_MemberIdOrderByCreatedAtDesc(member.getMemberId());
        boolean hasUpcomingGuestRes = myGuestReservations.stream()
                .anyMatch(r -> !"CANCELED".equals(r.getStatus()) && r.getCheckOutDate().isAfter(today));

        if (hasUpcomingGuestRes) {
            throw new IllegalStateException("이용 예정이거나 투숙 중인 예약이 존재하여 탈퇴할 수 없습니다. 예약을 먼저 취소해 주세요.");
        }

        // [검증 2] 호스트(ROLE_HOST)인 경우 보유 숙소나 호스트 예약이 남아있는지 확인
        if ("ROLE_HOST".equals(member.getRole().getRoleName())) {
            List<Reservation> hostReservations = reservationRepository.findReservationsByHostId(member.getMemberId());
            boolean hasUpcomingHostRes = hostReservations.stream()
                    .anyMatch(r -> !"CANCELED".equals(r.getStatus()) && r.getCheckOutDate().isAfter(today));

            List<Accommodation> myAccommodations = accommodationRepository.findByHost_Email(email);

            if (hasUpcomingHostRes || !myAccommodations.isEmpty()) {
                throw new IllegalStateException("보유 중인 숙소 또는 진행 예정인 예약이 존재하여 탈퇴할 수 없습니다. 숙소 삭제 후 다시 시도해 주세요.");
            }
        }

        Role userRole = roleRepository.findByRoleName("ROLE_USER").orElse(member.getRole());

        // 상태 WITHDRAWN 변경 및 이메일/이름 Unknown 처리 (기존 예약·리뷰 FK는 깨지지 않고 유지됨!)
        member.withdraw(userRole);
        redisTemplate.delete("RT:" + email); // 탈퇴하면 이메일이 바뀌므로 원래 이메일로 폐기
    }
}