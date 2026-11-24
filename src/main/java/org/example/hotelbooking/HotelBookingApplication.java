package org.example.hotelbooking;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.scheduling.annotation.EnableAsync; // 💡 추가
import org.springframework.scheduling.annotation.EnableScheduling;

@EnableCaching
@EnableAsync // 💡 이메일 비동기 발송 활성화
@EnableScheduling // 결제 대기(PENDING) 만료 정리
@SpringBootApplication
public class HotelBookingApplication {

    public static void main(String[] args) {
        SpringApplication.run(HotelBookingApplication.class, args);
    }

}