package org.example.hotelbooking.domain.accommodation.controller;

import lombok.RequiredArgsConstructor;
import org.example.hotelbooking.domain.accommodation.dto.AccommodationDto;
import org.example.hotelbooking.domain.accommodation.service.AccommodationService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/accommodations")
@RequiredArgsConstructor
public class AccommodationController {

    private final AccommodationService accommodationService;

    @Value("${kakao.map.key:}")
    private String kakaoMapKey;

    @Value("${openweather.api.key:${VITE_OPENWEATHER_API_KEY:}}")
    private String openWeatherApiKey;

    // 방문할 때마다 부르면 날씨 API의 호출 한도를 넘을 수 있어 10분 동안 같은 결과를 쓴다
    private record Weather(String body, Instant expiresAt) {}
    private volatile Weather weather;

    // 카카오 지도 JavaScript 키 조회 API
    @GetMapping("/map-key")
    public ResponseEntity<Map<String, String>> getKakaoMapKey() {
        return ResponseEntity.ok(Map.of("mapKey", kakaoMapKey));
    }

    // OpenWeatherMap API 키 조회 API
    @GetMapping("/weather")
    public ResponseEntity<String> getJejuWeather() {
        Weather cached = weather;
        if (cached != null && Instant.now().isBefore(cached.expiresAt())) {
            return ResponseEntity.ok(cached.body());
        }

        // 1. 백엔드에서 직접 OpenWeather API 주소를 조합 (키를 여기에만 숨김)
        String url = "https://api.openweathermap.org/data/2.5/weather?q=Jeju&units=metric&lang=kr&appid=" + openWeatherApiKey;

        // 2. RestTemplate으로 백엔드가 대신 날씨 서버에 요청을 보냄. 응답이 없을 때 요청 스레드가 묶이지 않게 한다
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(3));
        factory.setReadTimeout(Duration.ofSeconds(3));
        RestTemplate restTemplate = new RestTemplate(factory);
        ResponseEntity<String> response = restTemplate.getForEntity(url, String.class);

        // 3. 받아온 순수 날씨 결과 데이터(JSON)만 프론트엔드로 반환
        weather = new Weather(response.getBody(), Instant.now().plus(Duration.ofMinutes(10)));
        return ResponseEntity.ok(response.getBody());
    }

    // 💡 승인된 숙소 보유 여부 확인 API
    @GetMapping("/has-approved")
    public ResponseEntity<Boolean> checkApprovedAccommodation(@AuthenticationPrincipal String email) {
        if (email == null) {
            return ResponseEntity.ok(false);
        }
        boolean hasApproved = accommodationService.hasApprovedAccommodation(email);
        return ResponseEntity.ok(hasApproved);
    }

    // 💡 1. 숙소 신규 등록 API
    @PreAuthorize("hasRole('HOST')")
    @PostMapping
    public ResponseEntity<?> register(
            @RequestBody AccommodationDto.RegisterRequest request,
            @AuthenticationPrincipal String email
    ) {
        if (email == null || "anonymousUser".equals(email)) {
            return ResponseEntity.status(401).body(Map.of("message", "로그인이 만료되었거나 유효하지 않습니다. 다시 로그인해 주세요."));
        }
        String contentId = accommodationService.register(email, request);
        return ResponseEntity.ok(contentId);
    }

    // 💡 2. 호스트 내 숙소 상세 목록 조회 API (DB 전체 컬럼 반환)
    @PreAuthorize("hasRole('HOST')")
    @GetMapping("/my")
    public ResponseEntity<List<AccommodationDto.HostDetailResponse>> getMyAccommodations(
            @AuthenticationPrincipal String email
    ) {
        return ResponseEntity.ok(accommodationService.getMyAccommodations(email));
    }

    // 💡 3. [신규 추가] 호스트 내 숙소 정보 수정 API
    @PreAuthorize("hasRole('HOST')")
    @PutMapping("/{contentId}")
    public ResponseEntity<String> updateMyAccommodation(
            @PathVariable String contentId,
            @RequestBody AccommodationDto.UpdateRequest request,
            @AuthenticationPrincipal String email
    ) {
        accommodationService.updateMyAccommodation(email, contentId, request);
        return ResponseEntity.ok("숙소 정보가 성공적으로 수정되었습니다.");
    }

    // 💡 4. [신규 추가] 호스트 내 숙소 삭제 API (진행 중 예약 없을 때만 허용)
    @PreAuthorize("hasRole('HOST')")
    @DeleteMapping("/{contentId}")
    public ResponseEntity<?> deleteMyAccommodation(
            @PathVariable String contentId,
            @AuthenticationPrincipal String email
    ) {
        accommodationService.deleteMyAccommodation(email, contentId);
        return ResponseEntity.ok(Map.of("message", "숙소가 정상적으로 삭제되었습니다."));
    }


}