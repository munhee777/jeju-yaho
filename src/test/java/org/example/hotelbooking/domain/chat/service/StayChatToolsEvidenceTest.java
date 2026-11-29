package org.example.hotelbooking.domain.chat.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class StayChatToolsEvidenceTest {

    @Test
    @DisplayName("주소에도 일치하는 낱말이 있으면 근거는 소개글의 문장을 우선한다")
    void prefersOverviewSentence() {
        String overview = "가".repeat(200) + "발코니에서 먼바다가 보인다." + "나".repeat(200);
        String all = "제주시 애월해안로 1 / " + overview;

        assertThat(StayChatTools.evidence(overview, all, List.of("해안", "바다"))).contains("먼바다가 보인다");
    }

    @Test
    @DisplayName("소개글에 일치가 없으면 주소 등 일치한 곳을, 일치 자체가 없으면 소개글 앞부분을 보낸다")
    void fallsBack() {
        assertThat(StayChatTools.evidence(null, "제주시 애월해안로 1", List.of("해안"))).contains("애월해안로");
        assertThat(StayChatTools.evidence("조용한 숙소", "조용한 숙소", List.of())).isEqualTo("조용한 숙소");
    }
}
