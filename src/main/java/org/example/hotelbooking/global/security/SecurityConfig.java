package org.example.hotelbooking.global.security;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.Customizer;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity // @PreAuthorize 활성화
@RequiredArgsConstructor
public class SecurityConfig {

    private final JwtTokenProvider jwtTokenProvider;

    @Value("${app.domain:http://localhost:5173}")
    private String appDomain;

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
                // React 통신을 위한 CORS 설정
                .cors(Customizer.withDefaults())

                // REST API이므로 CSRF 보호 비활성화
                .csrf(csrf -> csrf.disable())

                // JWT를 사용하므로 서버 세션을 사용하지 않음
                .sessionManagement(session ->
                        session.sessionCreationPolicy(SessionCreationPolicy.STATELESS)
                )

                // 비로그인/만료 토큰은 401 (프론트가 401을 받으면 토큰을 재발급), 권한 부족은 403
                .exceptionHandling(handling ->
                        handling.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))

                // API 및 정적 리소스 접근 권한 설정
                .authorizeHttpRequests(auth -> auth
                        // 로그인 / 회원가입
                        .requestMatchers("/api/v1/auth/**").permitAll()

                        // 숙소 조회 (GET만 허용, 등록/수정/삭제는 인증 + @PreAuthorize로 보호)
                        .requestMatchers(HttpMethod.GET, "/api/v1/accommodations/**").permitAll()

                        // 숙소 조회 API
                        .requestMatchers("/api/v1/stays/**").permitAll()

                        // 관광지 조회 api
                        .requestMatchers("/api/v1/tours/**").permitAll()

                        // 비밀번호 찾기 위한 허용 설정
                        .requestMatchers("/api/v1/members/password/**").permitAll()

                        // 토스페이먼츠 클라이언트 키 조회 허용
                        .requestMatchers("/api/v1/payments/client-key").permitAll()

                        // 토스 웹훅 (본문을 믿지 않고 결제를 직접 조회한다)
                        .requestMatchers(HttpMethod.POST, "/api/v1/payments/webhook").permitAll()

                        // 숙소 리뷰 조회 허용
                        .requestMatchers(org.springframework.http.HttpMethod.GET, "/api/v1/reviews/stays/**").permitAll()

                        // 그 외 API는 JWT 인증 필요
                        .requestMatchers("/api/**").authenticated()

                        // API가 아닌 요청은 React 화면과 정적 파일 (컨트롤러는 모두 /api 아래에 둘 것)
                        .anyRequest().permitAll()
                )

                // JWT 인증 필터 등록
                .addFilterBefore(
                        new JwtAuthenticationFilter(jwtTokenProvider),
                        UsernamePasswordAuthenticationFilter.class
                );

        return http.build();
    }

    // 비밀번호 암호화
    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    // CORS 설정
    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration configuration = new CorsConfiguration();

        // 로컬 개발 환경(Vite) + 서비스 주소(app.domain) 허용
        configuration.setAllowedOrigins(
                Stream.of("http://localhost:5173", appDomain).distinct().toList()
        );

        configuration.setAllowedMethods(
                Arrays.asList(
                        "GET",
                        "POST",
                        "PUT",
                        "DELETE",
                        "OPTIONS",
                        "PATCH"
                )
        );

        configuration.setAllowedHeaders(List.of("*"));
        configuration.setAllowCredentials(true);
        configuration.setMaxAge(3600L);

        UrlBasedCorsConfigurationSource source =
                new UrlBasedCorsConfigurationSource();

        source.registerCorsConfiguration("/**", configuration);

        return source;
    }
}