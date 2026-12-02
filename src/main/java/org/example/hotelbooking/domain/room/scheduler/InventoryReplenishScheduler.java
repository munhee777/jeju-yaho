package org.example.hotelbooking.domain.room.scheduler;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.example.hotelbooking.domain.room.service.RoomService;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 매일 자정(한국 시간)과 서버 시작 때 빠진 재고를 채운다. (시작 때는 꺼져 있던 동안 빠진 날짜를 메운다)
 * 서버가 여러 대여도 한 번에 한 대만 실행한다. 다른 서버가 실행 중이면 건너뛴다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class InventoryReplenishScheduler {

    private final RoomService roomService;
    private final RedissonClient redissonClient;

    @EventListener(ApplicationReadyEvent.class)
    @Scheduled(cron = "0 0 0 * * *", zone = "Asia/Seoul")
    public void replenish() {
        RLock lock = redissonClient.getLock("scheduler:inventory-replenish");
        boolean locked;
        try {
            locked = lock.tryLock();
        } catch (RuntimeException e) {
            // Redis 문제로 서버 시작이 막히면 안 된다. 락 없이 실행해도 유니크 인덱스가 중복을 막는다
            log.warn("재고 생성 락을 확인하지 못해 락 없이 실행합니다.", e);
            roomService.replenishInventory();
            return;
        }
        if (!locked) {
            return;
        }
        try {
            roomService.replenishInventory();
        } finally {
            lock.unlock();
        }
    }
}
