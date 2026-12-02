package org.example.hotelbooking.domain.member;

import org.example.hotelbooking.domain.member.controller.AuthController;
import org.example.hotelbooking.domain.member.dto.AuthDto;
import org.example.hotelbooking.domain.member.service.AuthService;
import org.example.hotelbooking.domain.member.service.KakaoAuthService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class KakaoRedirectTest {

    @Mock AuthService authService;
    @Mock KakaoAuthService kakaoAuthService;
    @InjectMocks AuthController authController;

    @Test
    @DisplayName("카카오 로그인 후 이동하는 주소에는 토큰이 없고, 리프레시 토큰은 HttpOnly 쿠키로 간다")
    void redirectUrlHasNoToken() {
        when(kakaoAuthService.kakaoLogin("code")).thenReturn(
                new KakaoAuthService.LoginResult(new AuthDto.TokenResponse("access-value", "refresh-value"), true));

        var headers = authController.kakaoCallback("code", new MockHttpServletRequest()).getHeaders();

        assertThat(headers.getLocation()).asString()
                .contains("/oauth/callback?login=success", "setNickname=true")
                .doesNotContain("access-value", "refresh-value", "token");
        assertThat(headers.getFirst(HttpHeaders.SET_COOKIE)).contains("refreshToken=refresh-value", "HttpOnly");
    }
}
