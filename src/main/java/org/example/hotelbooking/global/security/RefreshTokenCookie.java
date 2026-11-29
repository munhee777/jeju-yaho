package org.example.hotelbooking.global.security;

import org.springframework.http.ResponseCookie;

import java.time.Duration;

/** refresh token을 새로 발급하는 모든 응답은 이 쿠키를 함께 내려야 재발급이 유지된다. */
public final class RefreshTokenCookie {

    private RefreshTokenCookie() {
    }

    public static String of(String refreshToken) {
        return build(refreshToken, Duration.ofDays(7));
    }

    /** 브라우저의 쿠키를 지운다. (로그아웃 · 탈퇴) */
    public static String expired() {
        return build("", Duration.ZERO);
    }

    private static String build(String value, Duration maxAge) {
        return ResponseCookie.from("refreshToken", value)
                .httpOnly(true)
                .secure(false) // HTTPS 적용 시 true로 변경
                .path("/")
                .maxAge(maxAge)
                .sameSite("Lax")
                .build()
                .toString();
    }
}
