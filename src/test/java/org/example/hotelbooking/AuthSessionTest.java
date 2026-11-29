package org.example.hotelbooking;

import org.example.hotelbooking.domain.member.entity.Member;
import org.example.hotelbooking.domain.member.repository.MemberRepository;
import org.example.hotelbooking.domain.member.repository.RoleRepository;
import org.example.hotelbooking.domain.member.service.MemberService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 로그인 세션을 실제 HTTP로 확인한다. 리프레시 토큰이 폐기되면 예전 쿠키로는 재발급되지 않아야 한다.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "spring.jpa.show-sql=false")
class AuthSessionTest extends IntegrationTestSupport {

    @LocalServerPort int port;
    @Autowired MemberRepository members;
    @Autowired RoleRepository roles;
    @Autowired PasswordEncoder encoder;
    @Autowired MemberService memberService;
    @Autowired StringRedisTemplate redis;

    private final HttpClient http = HttpClient.newHttpClient();
    private final String password = UUID.randomUUID().toString();
    private String email;
    private String accessToken;
    private String cookie;

    @BeforeEach
    void login() throws Exception {
        email = "session-" + UUID.randomUUID() + "@example.test";
        members.save(Member.builder().email(email).password(encoder.encode(password)).name("세션테스트")
                .role(roles.findByRoleName("ROLE_USER").orElseThrow()).status("ACTIVE").build());
        var response = send("POST", "/api/v1/auth/login",
                "{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}", null, null);
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).doesNotContain("refreshToken");
        cookie = setCookie(response).split(";")[0];
        accessToken = response.body().split("\"token\":\"")[1].split("\"")[0];
        assertThat(refresh().statusCode()).isEqualTo(200);
    }

    @Test
    @DisplayName("액세스 토큰은 30분 뒤에 만료된다")
    void accessTokenExpiresIn30Minutes() {
        String claims = new String(Base64.getUrlDecoder().decode(accessToken.split("\\.")[1]), StandardCharsets.UTF_8);
        assertThat(claim(claims, "exp") - claim(claims, "iat")).isEqualTo(30 * 60);
    }

    @Test
    @DisplayName("로그아웃하면 쿠키를 지우고, 예전 쿠키로는 재발급되지 않는다")
    void logoutRevokesRefreshToken() throws Exception {
        var response = send("POST", "/api/v1/auth/logout", "", cookie, null);

        assertThat(response.statusCode()).isEqualTo(204);
        assertThat(setCookie(response)).startsWith("refreshToken=;").contains("Max-Age=0", "HttpOnly");
        assertThat(refresh().statusCode()).isNotEqualTo(200);
    }

    @Test
    @DisplayName("탈퇴하면 리프레시 토큰이 폐기된다")
    void withdrawRevokesRefreshToken() throws Exception {
        var response = send("DELETE", "/api/v1/members/me", "", null, accessToken);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(setCookie(response)).contains("Max-Age=0");
        assertThat(refresh().statusCode()).isNotEqualTo(200);
    }

    @Test
    @DisplayName("비밀번호를 재설정하면 기존 로그인의 리프레시 토큰이 폐기된다")
    void passwordResetRevokesRefreshToken() throws Exception {
        redis.opsForValue().set("PWD_RESET_VERIFIED:" + email, "TRUE");

        memberService.resetPassword(email, UUID.randomUUID().toString());

        assertThat(refresh().statusCode()).isNotEqualTo(200);
    }

    private HttpResponse<String> refresh() throws Exception {
        return send("POST", "/api/v1/auth/refresh", "", cookie, null);
    }

    private HttpResponse<String> send(String method, String path, String body, String cookie, String token) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofString(body));
        if (cookie != null) request.header("Cookie", cookie);
        if (token != null) request.header("Authorization", "Bearer " + token);
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String setCookie(HttpResponse<?> response) {
        return response.headers().firstValue("set-cookie").orElse("");
    }

    private static long claim(String claims, String name) {
        var matcher = Pattern.compile("\"" + name + "\":(\\d+)").matcher(claims);
        assertThat(matcher.find()).isTrue();
        return Long.parseLong(matcher.group(1));
    }
}
