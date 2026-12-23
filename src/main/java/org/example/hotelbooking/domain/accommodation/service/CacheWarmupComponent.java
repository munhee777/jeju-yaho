package org.example.hotelbooking.domain.accommodation.service;

import lombok.RequiredArgsConstructor;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class CacheWarmupComponent {

    private final StayService stayService;

    @EventListener(ApplicationReadyEvent.class)
    public void warmUp() {
        // 첫 화면의 숙소 목록(조건 없음)을 Redis에 미리 적재한다
        stayService.getStays(null, null, null, null, null, null);
    }
}