package org.example.hotelbooking.domain.member.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

class KakaoNicknameTest {

    @DisplayName("닉네임이 어느 위치에 오든, 없어도 로그인할 이름을 만든다")
    @ParameterizedTest(name = "{0} → {1}")
    @CsvSource(delimiter = '|', value = {
            "{\"id\":1,\"kakao_account\":{\"profile\":{\"nickname\":\"새위치\"}},\"properties\":{\"nickname\":\"옛위치\"}} | 새위치",
            "{\"id\":1,\"properties\":{\"nickname\":\"옛위치\"}} | 옛위치",
            "{\"id\":1} | 카카오 사용자",
            "{\"id\":1,\"kakao_account\":{\"profile_nickname_needs_agreement\":true}} | 카카오 사용자",
            "{\"id\":1,\"properties\":{\"nickname\":null}} | 카카오 사용자"
    })
    void resolveNickname(String json, String expected) throws Exception {
        String actual = KakaoAuthService.resolveNickname(new ObjectMapper().readTree(json));

        assertThat(actual).isEqualTo(expected);
    }
}
