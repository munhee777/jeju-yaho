package org.example.hotelbooking.global.security;

import org.springframework.http.ResponseCookie;

import java.time.Duration;

/** refresh token을 새로 발급하는 모든 응답은 이 쿠키를 함께 내려야 재발급이 유지된다. */
public final class RefreshTokenCookie {

    private RefreshTokenCookie() {
    }

    public static String of(String refreshToken) {
        return ResponseCookie.from("refreshToken", refreshToken)
                .httpOnly(true)
                .secure(false) // HTTPS 적용 시 true로 변경
                .path("/")
                .maxAge(Duration.ofDays(7))
                .sameSite("Lax")
                .build()
                .toString();
    }
}
