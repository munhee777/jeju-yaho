package org.example.hotelbooking;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableAsync; // 💡 추가
import org.springframework.scheduling.annotation.EnableScheduling;

import java.util.TimeZone;

@EnableAsync // 💡 이메일 비동기 발송 활성화
@EnableScheduling // 결제 대기(PENDING) 만료 정리
@SpringBootApplication
public class HotelBookingApplication {

    public static void main(String[] args) {
        // 예약·재고의 '오늘'은 한국 날짜다. 서버 시간대가 UTC면 0~9시에 하루 어긋난다
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Seoul"));
        SpringApplication.run(HotelBookingApplication.class, args);
    }

}