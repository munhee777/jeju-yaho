package org.example.hotelbooking;

import org.example.hotelbooking.domain.accommodation.repository.AccommodationRepository;
import org.example.hotelbooking.domain.accommodation.service.StayService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.CacheManager;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** 캐시가 비워진 직후 요청이 몰려도 같은 목록은 DB에서 한 번만 읽어야 한다. 커넥션 풀은 예약 트랜잭션과 함께 쓴다. */
class StayListStampedeTest extends IntegrationTestSupport {

    @Autowired StayService stayService;
    @Autowired CacheManager cacheManager;
    @MockitoSpyBean AccommodationRepository accommodationRepository;

    @Test
    @DisplayName("빈 캐시에 동시 요청 20건이 와도 목록 조회 쿼리는 한 번만 실행된다")
    void emptyCacheLoadsOnce() throws Exception {
        cacheManager.getCache("stayListCache").clear();
        clearInvocations(accommodationRepository); // 앱 시작 때의 캐시 웜업 호출은 제외
        var realMethod = Mockito.mockingDetails(accommodationRepository).getMockCreationSettings().getDefaultAnswer();
        doAnswer(invocation -> {
            Thread.sleep(300); // 조회가 느린 동안 다른 요청이 들어오는 상황
            return realMethod.answer(invocation);
        }).when(accommodationRepository).searchStays(any(), any(), any(), any(), any(), any(), any());

        ExecutorService pool = Executors.newFixedThreadPool(20);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> requests = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            requests.add(pool.submit(() -> {
                start.await();
                return stayService.getStays(null, null, "몰림 확인", null, null, null);
            }));
        }
        start.countDown();
        for (Future<?> request : requests) {
            request.get(30, TimeUnit.SECONDS);
        }
        pool.shutdown();

        verify(accommodationRepository, times(1)).searchStays(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("한 검색의 느린 조회가 다른 검색을 기다리게 하지 않는다")
    void slowLoadDoesNotBlockOtherKeys() throws Exception {
        cacheManager.getCache("stayListCache").clear();
        CountDownLatch slowStarted = new CountDownLatch(1);
        CountDownLatch releaseSlow = new CountDownLatch(1);
        var realMethod = Mockito.mockingDetails(accommodationRepository).getMockCreationSettings().getDefaultAnswer();
        doAnswer(invocation -> {
            if ("느린 검색".equals(invocation.getArgument(2))) {
                slowStarted.countDown();
                releaseSlow.await(30, TimeUnit.SECONDS);
            }
            return realMethod.answer(invocation);
        }).when(accommodationRepository).searchStays(any(), any(), any(), any(), any(), any(), any());

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> slow = pool.submit(() -> stayService.getStays(null, null, "느린 검색", null, null, null));
            org.assertj.core.api.Assertions.assertThat(slowStarted.await(10, TimeUnit.SECONDS)).isTrue();

            pool.submit(() -> stayService.getStays(null, null, "다른 검색", null, null, null)).get(5, TimeUnit.SECONDS);

            releaseSlow.countDown();
            slow.get(10, TimeUnit.SECONDS);
        } finally {
            releaseSlow.countDown();
            pool.shutdown();
        }
    }
}
