package org.example.hotelbooking.domain.member;

import org.example.hotelbooking.domain.member.controller.MemberController;
import org.example.hotelbooking.domain.member.dto.AuthDto;
import org.example.hotelbooking.domain.member.service.MemberService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;

@ExtendWith(MockitoExtension.class)
class RefreshTokenResponseTest {

    @Mock MemberService memberService;
    @InjectMocks MemberController memberController;

    @Test
    @DisplayName("리프레시 토큰은 HttpOnly 쿠키로만 나가고 응답 본문에는 없다")
    void refreshTokenOnlyInHttpOnlyCookie() throws Exception {
        when(memberService.downgradeHost(any())).thenReturn(new AuthDto.TokenResponse("access-value", "refresh-value"));

        var response = MockMvcBuilders.standaloneSetup(memberController).build()
                .perform(patch("/api/v1/members/me/downgrade-host"))
                .andReturn().getResponse();

        assertThat(response.getContentAsString()).contains("access-value")
                .doesNotContain("refresh-value", "refreshToken");
        assertThat(response.getHeader(HttpHeaders.SET_COOKIE)).contains("refreshToken=refresh-value", "HttpOnly");
    }
}
