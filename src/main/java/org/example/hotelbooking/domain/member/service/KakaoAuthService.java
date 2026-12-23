package org.example.hotelbooking.domain.member.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.example.hotelbooking.domain.member.dto.AuthDto;
import org.example.hotelbooking.domain.member.entity.Member;
import org.example.hotelbooking.domain.member.entity.Role;
import org.example.hotelbooking.domain.member.repository.MemberRepository;
import org.example.hotelbooking.domain.member.repository.RoleRepository;
import org.example.hotelbooking.global.security.JwtTokenProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Service
@RequiredArgsConstructor
public class KakaoAuthService {

    @Value("${kakao.client.id}")
    private String clientId;

    // 카카오 콘솔에서 클라이언트 시크릿을 '사용함'으로 둔 경우에만 설정 (미설정이면 보내지 않음)
    @Value("${kakao.client.secret:}")
    private String clientSecret;

    @Value("${kakao.redirect.uri}")
    private String redirectUri;

    private final MemberRepository memberRepository;
    private final RoleRepository roleRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenProvider jwtTokenProvider;
    private final StringRedisTemplate redisTemplate;

    private static final RestTemplate KAKAO = new RestTemplate(requestFactory());

    // DB 커넥션을 쥔 채 호출하므로, 카카오가 응답하지 않을 때 커넥션이 묶여 있지 않게 한다
    private static SimpleClientHttpRequestFactory requestFactory() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        factory.setReadTimeout(Duration.ofSeconds(5));
        return factory;
    }

    private static final String DEFAULT_NICKNAME = "카카오 사용자";
    private static final int NAME_MAX_BYTES = 50; // MEMBER.NAME VARCHAR2(50 BYTE)

    // needsNickname: 처음 가입했거나 아직 기본 이름인 회원 → 프론트에서 닉네임 설정 화면으로 안내
    public record LoginResult(AuthDto.TokenResponse tokens, boolean needsNickname) {}

    @Transactional
    public LoginResult kakaoLogin(String code) {
        // 1. 카카오 서버로 인가 코드를 보내서 '액세스 토큰'을 받아옵니다.
        String accessToken = getAccessToken(code);

        // 2. 받아온 액세스 토큰으로 카카오 유저 정보(고유번호, 닉네임)를 가져옵니다.
        JsonNode userInfo = getUserInfo(accessToken);
        String kakaoId = userInfo.get("id").asText();
        String nickname = resolveNickname(userInfo);

        // 3. 이메일을 못 받으므로, 카카오 고유번호를 이용해 가짜 이메일을 생성합니다.
        String dummyEmail = "kakao_" + kakaoId + "@hotel.com";

        // 4. DB에 이미 있는 유저인지 확인하고, 없으면 자동 회원가입 시킵니다.
        Optional<Member> existing = memberRepository.findByEmail(dummyEmail);
        Member member = existing.orElseGet(() -> {
            Role userRole = roleRepository.findByRoleName("ROLE_USER")
                    .orElseThrow(() -> new IllegalArgumentException("기본 권한이 없습니다."));

            // 비밀번호는 랜덤 UUID로 생성해서 암호화 (어차피 카카오 로그인은 비밀번호를 안 씁니다)
            Member newMember = Member.builder()
                    .email(dummyEmail)
                    .password(passwordEncoder.encode(UUID.randomUUID().toString()))
                    .name(nickname)
                    .role(userRole)
                    .status("ACTIVE")
                    .build();
            return memberRepository.save(newMember);
        });

        // 토큰 2개 생성 및 Redis 저장
        String newAccessToken = jwtTokenProvider.createToken(member.getEmail(), member.getRole().getRoleName(), member.getName());
        String newRefreshToken = jwtTokenProvider.createRefreshToken(member.getEmail());
        redisTemplate.opsForValue().set("RT:" + member.getEmail(), newRefreshToken, 7, TimeUnit.DAYS);

        boolean needsNickname = existing.isEmpty() || DEFAULT_NICKNAME.equals(member.getName());
        return new LoginResult(new AuthDto.TokenResponse(newAccessToken, newRefreshToken), needsNickname);
    }

    // 닉네임은 동의항목 설정/사용자 동의 여부에 따라 응답에서 빠질 수 있다.
    // kakao_account.profile.nickname(현재 권장 위치) → properties.nickname(이전 위치) → 기본 이름 순으로 사용
    static String resolveNickname(JsonNode userInfo) {
        String nickname = userInfo.path("kakao_account").path("profile").path("nickname").asText("");
        if (nickname.isBlank()) {
            nickname = userInfo.path("properties").path("nickname").asText("");
        }
        return nickname.isBlank() ? DEFAULT_NICKNAME : fitToColumn(nickname);
    }

    // 이름 컬럼 크기(바이트)를 넘는 긴 닉네임은 글자 단위로 잘라 가입 오류를 막는다
    private static String fitToColumn(String name) {
        while (name.getBytes(StandardCharsets.UTF_8).length > NAME_MAX_BYTES) {
            name = name.substring(0, name.offsetByCodePoints(name.length(), -1));
        }
        return name;
    }

    // --- 카카오 API 통신 메서드 ---

    private String getAccessToken(String code) {
        HttpHeaders headers = new HttpHeaders();
        headers.add("Content-type", "application/x-www-form-urlencoded;charset=utf-8");

        MultiValueMap<String, String> params = new LinkedMultiValueMap<>();
        params.add("grant_type", "authorization_code");
        params.add("client_id", clientId);
        if (!clientSecret.isBlank()) {
            params.add("client_secret", clientSecret.trim());
        }
        params.add("redirect_uri", redirectUri);
        params.add("code", code);

        HttpEntity<MultiValueMap<String, String>> request = new HttpEntity<>(params, headers);
        ResponseEntity<String> response = KAKAO.postForEntity("https://kauth.kakao.com/oauth/token", request, String.class);

        try {
            ObjectMapper mapper = new ObjectMapper();
            JsonNode node = mapper.readTree(response.getBody());
            return node.get("access_token").asText();
        } catch (Exception e) {
            throw new RuntimeException("카카오 토큰 발급 중 오류가 발생했습니다.", e);
        }
    }

    private JsonNode getUserInfo(String accessToken) {
        HttpHeaders headers = new HttpHeaders();
        headers.add("Authorization", "Bearer " + accessToken);
        headers.add("Content-type", "application/x-www-form-urlencoded;charset=utf-8");

        HttpEntity<MultiValueMap<String, String>> request = new HttpEntity<>(headers);
        ResponseEntity<String> response = KAKAO.exchange("https://kapi.kakao.com/v2/user/me", HttpMethod.GET, request, String.class);

        try {
            ObjectMapper mapper = new ObjectMapper();
            return mapper.readTree(response.getBody());
        } catch (Exception e) {
            throw new RuntimeException("카카오 유저 정보 조회 중 오류가 발생했습니다.", e);
        }
    }
}