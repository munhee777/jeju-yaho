package org.example.hotelbooking.domain.accommodation;

import jakarta.persistence.EntityManager;
import org.example.hotelbooking.domain.accommodation.repository.AccommodationRepository;
import org.example.hotelbooking.domain.accommodation.service.StayService;
import org.example.hotelbooking.domain.member.repository.MemberRepository;
import org.example.hotelbooking.domain.member.service.MailService;
import org.example.hotelbooking.domain.reservation.outbox.ReservationMailOutbox;
import org.example.hotelbooking.domain.reservation.entity.Reservation;
import org.example.hotelbooking.domain.reservation.repository.ReservationRepository;
import org.example.hotelbooking.domain.reservation.service.ReservationService;
import org.example.hotelbooking.domain.review.repository.ReviewRepository;
import org.example.hotelbooking.domain.room.entity.Room;
import org.example.hotelbooking.domain.room.repository.RoomImageRepository;
import org.example.hotelbooking.domain.room.repository.RoomInventoryRepository;
import org.example.hotelbooking.domain.room.repository.RoomRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

// 재고가 바뀐 뒤 숙소 목록이 캐시의 옛 재고를 돌려주지 않는지 확인 (DB·Redis 없이 캐시 프록시만 검증)
@SpringJUnitConfig(StayListCacheEvictTest.Config.class)
class StayListCacheEvictTest {

    @Configuration
    @EnableCaching
    @Import({StayService.class, ReservationService.class})
    static class Config {
        @Bean
        CacheManager cacheManager() {
            return new ConcurrentMapCacheManager();
        }
    }

    @MockitoBean AccommodationRepository accommodationRepository;
    @MockitoBean RoomRepository roomRepository;
    @MockitoBean RoomImageRepository roomImageRepository;
    @MockitoBean RoomInventoryRepository roomInventoryRepository;
    @MockitoBean ReservationRepository reservationRepository;
    @MockitoBean MemberRepository memberRepository;
    @MockitoBean ReviewRepository reviewRepository;
    @MockitoBean MailService mailService;
    @MockitoBean ReservationMailOutbox mailOutbox;
    @MockitoBean EntityManager entityManager;

    @Autowired StayService stayService;
    @Autowired ReservationService reservationService;

    @Test
    @DisplayName("예약 선점이 풀려 재고가 돌아오면 다음 목록 조회는 DB에서 다시 읽는다")
    void releasePendingEvictsStayList() {
        Reservation reservation = mock(Reservation.class);
        Room room = mock(Room.class);
        when(reservation.getStatus()).thenReturn(Reservation.PENDING);
        when(reservation.getRoom()).thenReturn(room);
        when(reservationRepository.findById(1L)).thenReturn(Optional.of(reservation));

        stayService.getStays(null, null, null, null, null, null);
        stayService.getStays(null, null, null, null, null, null);
        verify(accommodationRepository, times(1)).searchStays(any(), any(), any(), any(), any(), any(), any());

        reservationService.releasePending(1L, null);

        stayService.getStays(null, null, null, null, null, null);
        verify(accommodationRepository, times(2)).searchStays(any(), any(), any(), any(), any(), any(), any());
    }
}
