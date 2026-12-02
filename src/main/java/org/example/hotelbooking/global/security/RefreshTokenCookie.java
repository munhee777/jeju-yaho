package org.example.hotelbooking.global.security;

import org.springframework.http.ResponseCookie;

import java.time.Duration;

/** refresh token을 새로 발급하는 모든 응답은 이 쿠키를 함께 내려야 재발급이 유지된다. */
public final class RefreshTokenCookie {

    private RefreshTokenCookie() {
    }

    /** @param secure HTTPS로 접속했는지(request.isSecure()). HTTP에서 Secure 쿠키를 내리면 브라우저가 저장하지 않는다 */
    public static String of(String refreshToken, boolean secure) {
        return build(refreshToken, Duration.ofDays(7), secure);
    }

    /** 브라우저의 쿠키를 지운다. (로그아웃 · 탈퇴) */
    public static String expired(boolean secure) {
        return build("", Duration.ZERO, secure);
    }

    private static String build(String value, Duration maxAge, boolean secure) {
        return ResponseCookie.from("refreshToken", value)
                .httpOnly(true)
                .secure(secure)
                .path("/")
                .maxAge(maxAge)
                .sameSite("Lax")
                .build()
                .toString();
    }
}
