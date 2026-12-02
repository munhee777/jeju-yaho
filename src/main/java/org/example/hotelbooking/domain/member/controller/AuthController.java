package org.example.hotelbooking.domain.member.controller;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.example.hotelbooking.global.security.RefreshTokenCookie;
import org.example.hotelbooking.domain.member.dto.AuthDto;
import org.example.hotelbooking.domain.member.service.AuthService;
import org.example.hotelbooking.domain.member.service.KakaoAuthService;
import org.springframework.beans.factory.annotation.Value; // 💡 이거 꼭 필요합니다!
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import java.util.Map;
import java.net.URI;

@Slf4j
@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;
    private final KakaoAuthService kakaoAuthService;

    // 💡 application.properties의 app.domain 값을 가져오되, 없으면 5173 사용
    @Value("${app.domain:http://localhost:5173}")
    private String appDomain;

    @PostMapping("/signup")
    public ResponseEntity<String> signup(@RequestBody AuthDto.SignupRequest request) {
        authService.signup(request);
        return ResponseEntity.ok("회원가입이 완료되었습니다.");
    }

    @PostMapping("/login")
    public ResponseEntity<AuthDto.TokenResponse> login(@RequestBody AuthDto.LoginRequest request,
                                                       HttpServletRequest servletRequest, HttpServletResponse response) {
        // X-Forwarded-For는 누구나 꾸며 보낼 수 있어 직접 읽지 않는다. 프록시 뒤에 두면 server.forward-headers-strategy 설정이 필요하다
        AuthDto.TokenResponse tokenResponse = authService.login(request, servletRequest.getRemoteAddr());

        response.addHeader(HttpHeaders.SET_COOKIE, RefreshTokenCookie.of(tokenResponse.getRefreshToken(), servletRequest.isSecure()));

        return ResponseEntity.ok(tokenResponse);
    }

    // 💡 수정한 부분: 하드코딩 대신 appDomain을 사용하여 동적으로 리다이렉트!
    @GetMapping("/kakao/callback")
    public ResponseEntity<Void> kakaoCallback(@RequestParam String code, HttpServletRequest servletRequest) {
        HttpHeaders headers = new HttpHeaders();
        try {
            KakaoAuthService.LoginResult result = kakaoAuthService.kakaoLogin(code);
            AuthDto.TokenResponse tokens = result.tokens();

            // 토큰은 주소에 싣지 않는다(방문 기록·서버 로그에 남음). 프론트가 이 쿠키로 액세스 토큰을 발급받는다
            headers.add(HttpHeaders.SET_COOKIE, RefreshTokenCookie.of(tokens.getRefreshToken(), servletRequest.isSecure()));
            String nicknameParam = result.needsNickname() ? "&setNickname=true" : "";
            headers.setLocation(URI.create(appDomain + "/oauth/callback?login=success" + nicknameParam));
        } catch (Exception e) {
            // 브라우저가 직접 여는 주소라 JSON 대신 프론트로 돌려보낸다 (login=success가 없으면 실패 안내 후 로그인 화면)
            log.error("카카오 로그인 실패", e);
            headers.setLocation(URI.create(appDomain + "/oauth/callback"));
        }
        return new ResponseEntity<>(headers, HttpStatus.FOUND);
    }

    // 💡 Refresh Token은 이제 Request Body가 아닌 쿠키에서 읽어옵니다.
    @PostMapping("/refresh")
    public ResponseEntity<AuthDto.TokenResponse> refresh(
            @CookieValue(value = "refreshToken", required = false) String refreshToken, HttpServletRequest servletRequest) {

        if (refreshToken == null || refreshToken.isBlank()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        AuthDto.TokenResponse newTokens = authService.reissueToken(refreshToken);
        ResponseEntity.BodyBuilder response = ResponseEntity.ok();
        if (newTokens.getRefreshToken() != null) {
            response.header(HttpHeaders.SET_COOKIE, RefreshTokenCookie.of(newTokens.getRefreshToken(), servletRequest.isSecure()));
        }
        return response.body(newTokens);
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(@CookieValue(value = "refreshToken", required = false) String refreshToken,
                                       HttpServletRequest servletRequest) {
        authService.logout(refreshToken);
        return ResponseEntity.noContent()
                .header(HttpHeaders.SET_COOKIE, RefreshTokenCookie.expired(servletRequest.isSecure()))
                .build();
    }

    @PostMapping("/apply-host")
    public ResponseEntity<AuthDto.TokenResponse> applyHost(
            @RequestBody AuthDto.HostApplyRequest request,
            @AuthenticationPrincipal String email,
            HttpServletRequest servletRequest
    ) {
        if (email == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        // 💡 AuthService가 이미 2개가 담긴 TokenResponse를 주니까 그대로 받아서 넘깁니다!
        AuthDto.TokenResponse tokens = authService.upgradeToHost(email, request.getBusinessNo());
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, RefreshTokenCookie.of(tokens.getRefreshToken(), servletRequest.isSecure()))
                .body(tokens);
    }
}