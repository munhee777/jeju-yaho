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

    @org.junit.jupiter.api.Test
    @DisplayName("이름 컬럼(50바이트)보다 긴 닉네임은 글자가 깨지지 않게 자른다")
    void longNicknameIsTrimmed() throws Exception {
        String korean = "가".repeat(20);                 // 60바이트
        String emoji = "\uD83C\uDF4A".repeat(20);       // 80바이트 (4바이트 문자)

        assertThat(resolve(korean)).isEqualTo("가".repeat(16));
        assertThat(resolve(emoji)).isEqualTo("\uD83C\uDF4A".repeat(12));
    }

    private String resolve(String nickname) throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        return KakaoAuthService.resolveNickname(
                mapper.readTree(mapper.writeValueAsString(java.util.Map.of("properties", java.util.Map.of("nickname", nickname)))));
    }
}
