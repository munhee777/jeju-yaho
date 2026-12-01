package org.example.hotelbooking;

import org.example.hotelbooking.domain.accommodation.service.StayService;
import org.example.hotelbooking.domain.chat.service.StayChatTools;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.CacheManager;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 목록 응답은 화면에 필요한 만큼의 소개글만 담고, 챗봇은 소개글 뒤쪽 문장까지 계속 찾을 수 있어야 한다.
 */
class StayListOverviewTest extends IntegrationTestSupport {

    // 목록 미리보기(110자) 뒤에 챗봇이 찾아야 할 문장이 있다
    private static final String OVERVIEW = "조용한 마을에 있는 숙소다. ".repeat(20) + "객실에서 바다 풍경을 볼 수 있다.";

    @Autowired StayService stayService;
    @Autowired StayChatTools chatTools;
    @Autowired CacheManager cacheManager;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    void writeLongOverview() {
        jdbc.update("UPDATE ACCOMMODATION SET OVERVIEW = ? WHERE CONTENT_ID = 'TEST-1'", OVERVIEW);
        cacheManager.getCache("stayListCache").clear();
    }

    @AfterEach
    void restore() {
        jdbc.update("UPDATE ACCOMMODATION SET OVERVIEW = NULL WHERE CONTENT_ID = 'TEST-1'");
        cacheManager.getCache("stayListCache").clear();
    }

    @Test
    @DisplayName("목록에는 소개글 앞 110자만 담긴다 (캐시에서 읽을 때도)")
    void listCarriesPreviewOnly() {
        for (int read = 0; read < 2; read++) { // 첫 번째는 DB, 두 번째는 캐시
            assertThat(stayService.getStays(null, null, null, null, null, null))
                    .filteredOn(stay -> stay.getContentId().equals("TEST-1"))
                    .singleElement()
                    .satisfies(stay -> assertThat(stay.getOverview()).isEqualTo(OVERVIEW.substring(0, 110)));
        }
    }

    @Test
    @DisplayName("챗봇은 미리보기 뒤쪽에 있는 문장도 찾아 근거로 쓴다")
    void chatSearchReadsWholeOverview() {
        stayService.getStays(null, null, null, null, null, null); // 줄인 목록이 캐시에 있어도 영향이 없어야 한다

        var result = chatTools.searchStays(null, null, List.of("바다"), null, null, null);

        assertThat(result.stays())
                .filteredOn(stay -> stay.contentId().equals("TEST-1"))
                .singleElement()
                .satisfies(stay -> {
                    assertThat(stay.matchedKeywords()).contains("바다");
                    assertThat(stay.evidence()).contains("객실에서 바다 풍경");
                });
    }
}
