package org.example.hotelbooking.global.alert;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.example.hotelbooking.domain.member.service.MailService;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;

/** 사람이 확인해야 하는 문제를 관리자 메일로 알린다. 같은 건은 하루에 한 번만 보낸다. */
@Slf4j
@Service
@RequiredArgsConstructor
public class AdminAlertService {

    private final StringRedisTemplate redisTemplate;
    private final MailService mailService;

    public void notifyOnce(String key, String subject, String body) {
        log.error("[관리자 확인 필요] {} - {}", subject, body);
        try {
            if (Boolean.TRUE.equals(redisTemplate.opsForValue().setIfAbsent("ADMIN_ALERT:" + key, "1", Duration.ofDays(1)))) {
                mailService.sendAdminAlert(subject, body);
            }
        } catch (RuntimeException e) {
            log.error("관리자 알림 실패 - {}", key, e); // 알림 실패가 결제 처리를 중단시키면 안 된다
        }
    }
}
