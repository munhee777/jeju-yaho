package org.example.hotelbooking.domain.member.controller; // 패키지 경로는 본인 프로젝트에 맞게 수정하세요.

import lombok.RequiredArgsConstructor;
import org.example.hotelbooking.domain.member.dto.AuthDto;
import org.example.hotelbooking.domain.member.dto.MemberDto;
import org.example.hotelbooking.domain.member.service.MemberService;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/v1/members")
@RequiredArgsConstructor
public class MemberController {

    private final MemberService memberService;

    // 💡 1. 이메일 인증 코드 발송 API
    @PostMapping("/password/code")
    public ResponseEntity<String> sendResetCode(@RequestBody Map<String, String> request) {
        String email = request.get("email");

        // 💡 try-catch 블록을 추가하여 예외 발생 시 프론트엔드로 400 에러와 메시지를 전달
        try {
            memberService.sendPasswordResetCode(email);
            return ResponseEntity.ok("이메일로 인증 코드가 발송되었습니다.");
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(e.getMessage());
        }
    }
    // 💡 2. 인증 코드 검증 API (프론트엔드에서 코드 입력 후 확인 버튼 누를 때)
    @PostMapping("/password/verify")
    public ResponseEntity<String> verifyResetCode(@RequestBody Map<String, String> request) {
        String email = request.get("email");
        String code = request.get("code");

        memberService.verifyResetCode(email, code);

        return ResponseEntity.ok("이메일 인증이 완료되었습니다. 비밀번호 변경 화면으로 이동합니다.");
    }

    // 💡 3. 새 비밀번호 재설정 API (프론트엔드에서 새 비밀번호 입력 후 완료 버튼 누를 때)
    @PostMapping("/password/reset")
    public ResponseEntity<String> resetPassword(@RequestBody Map<String, String> request) {
        String email = request.get("email");
        String newPassword = request.get("newPassword");

        memberService.resetPassword(email, newPassword);

        return ResponseEntity.ok("비밀번호가 성공적으로 변경되었습니다.");
    }

    // 💡 내 정보 조회
    @GetMapping("/me")
    public ResponseEntity<MemberDto.Response> getMyProfile(@AuthenticationPrincipal String email) {
        return ResponseEntity.ok(memberService.getMyProfile(email));
    }

    // 💡 회원정보 수정
    @PutMapping("/me")
    public ResponseEntity<AuthDto.TokenResponse> updateProfile(
            @AuthenticationPrincipal String email,
            // 💡 1. 서비스 코드와 동일하게 ProfileRequest로 맞춰줍니다.
            // (만약 MemberDto 안에 있는 클래스라면 MemberDto.ProfileRequest 로 적어주세요)
            @RequestBody MemberDto.UpdateRequest request
    ) {
        // 💡 2. String 1개가 아니라, 서비스가 주는 토큰 2개 꾸러미를 그대로 받습니다.
        AuthDto.TokenResponse tokens = memberService.updateProfile(email, request);

        // 서비스가 새 refresh token을 Redis에 저장하므로 HttpOnly 쿠키도 함께 갱신해야 재발급이 유지된다
        ResponseCookie cookie = ResponseCookie.from("refreshToken", tokens.getRefreshToken())
                .httpOnly(true)
                .secure(false) // HTTPS 적용 시 true로 변경
                .path("/")
                .maxAge(7 * 24 * 60 * 60)
                .sameSite("Lax")
                .build();

        // 💡 3. 새로 포장할 필요 없이 꾸러미(tokens)를 바로 응답으로 넘겨줍니다!
        return ResponseEntity.ok().header(HttpHeaders.SET_COOKIE, cookie.toString()).body(tokens);
    }

    // 💡 숙소 관리자 탈퇴 (보유 숙소/예약 존재 시 400 에러와 사유 메시지 반환)
    @PatchMapping("/me/downgrade-host")
    public ResponseEntity<?> downgradeHost(@AuthenticationPrincipal String email) {
        try {
            // 💡 여기도 String 하나만 받던 것을 TokenResponse 꾸러미로 받도록 수정!
            AuthDto.TokenResponse tokens = memberService.downgradeHost(email);
            return ResponseEntity.ok(tokens);
        } catch (IllegalStateException | IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
        }
    }

    // 💡 회원 탈퇴 API
    @DeleteMapping("/me")
    public ResponseEntity<?> withdrawMember(@AuthenticationPrincipal String email) {
        try {
            memberService.withdrawMember(email);
            return ResponseEntity.ok(Map.of("message", "회원 탈퇴가 완료되었습니다. 그동안 이용해 주셔서 감사합니다."));
        } catch (IllegalStateException | IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
        }
    }
}