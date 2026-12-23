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
        var refreshed = refresh();
        assertThat(refreshed.statusCode()).isEqualTo(200);
        refreshed.headers().firstValue("set-cookie").ifPresent(value -> {
            previousCookie = cookie;
            cookie = value.split(";")[0]; // 브라우저처럼 새 쿠키로 바꾼다
        });
    }

    private String previousCookie;

    @Test
    @DisplayName("재발급할 때 리프레시 토큰을 바꾸고, 동시에 온 직전 토큰은 잠시 받아 준다")
    void refreshRotatesToken() throws Exception {
        assertThat(previousCookie).as("재발급 때 새 쿠키").isNotNull().isNotEqualTo(cookie);

        var sameTimeTab = send("POST", "/api/v1/auth/refresh", "", previousCookie, null);

        assertThat(sameTimeTab.statusCode()).isEqualTo(200);
        assertThat(sameTimeTab.headers().firstValue("set-cookie")).as("새 쿠키를 덮어쓰지 않는다").isEmpty();
        assertThat(refresh().statusCode()).isEqualTo(200);
    }

    @Test
    @DisplayName("유예 시간이 지난 예전 토큰이 다시 쓰이면 그 로그인 전체를 폐기한다")
    void reusedOldTokenRevokesSession() throws Exception {
        assertThat(previousCookie).isNotNull();
        redis.delete("RT_PREV:" + email); // 유예 시간이 지난 상황

        assertThat(send("POST", "/api/v1/auth/refresh", "", previousCookie, null).statusCode()).isNotEqualTo(200);
        assertThat(refresh().statusCode()).isNotEqualTo(200);
    }

    @Test
    @DisplayName("다시 로그인한 뒤 예전 로그인의 토큰이 와도 새 로그인은 유지된다")
    void oldLoginCannotRevokeNewLogin() throws Exception {
        String oldLogin = cookie;
        var relogin = send("POST", "/api/v1/auth/login",
                "{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}", null, null);
        cookie = setCookie(relogin).split(";")[0];

        assertThat(send("POST", "/api/v1/auth/refresh", "", oldLogin, null).statusCode()).isNotEqualTo(200);
        assertThat(send("POST", "/api/v1/auth/refresh", "", previousCookie, null).statusCode()).isNotEqualTo(200);
        assertThat(refresh().statusCode()).isEqualTo(200);
    }

    @Test
    @DisplayName("로그아웃하면 직전 토큰도 유예 없이 거절한다")
    void logoutRevokesPreviousToken() throws Exception {
        send("POST", "/api/v1/auth/logout", "", cookie, null);

        assertThat(send("POST", "/api/v1/auth/refresh", "", previousCookie == null ? cookie : previousCookie, null)
                .statusCode()).isNotEqualTo(200);
    }

    @Test
    @DisplayName("내부 프록시가 전달한 접속 IP로 로그인 시도를 구분한다")
    void clientAddressForwardedByLocalProxy() throws Exception {
        String wrong = "{\"email\":\"" + email + "\",\"password\":\"wrong\"}";
        String right = "{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}";
        for (int i = 0; i < 5; i++) loginFrom("203.0.113.5", wrong);

        assertThat(loginFrom("203.0.113.5", right).statusCode()).isNotEqualTo(200);
        assertThat(loginFrom("203.0.113.9", right).statusCode()).isEqualTo(200);
    }

    @Test
    @DisplayName("HTTPS로 접속했을 때만 리프레시 쿠키에 Secure를 붙인다")
    void refreshCookieIsSecureOnlyOverHttps() throws Exception {
        String right = "{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}";

        String overHttp = loginFrom("203.0.113.20", right).headers().firstValue("set-cookie").orElseThrow();
        String overHttps = loginFromProxy("203.0.113.21", "https", right).headers().firstValue("set-cookie").orElseThrow();

        assertThat(overHttp).doesNotContain("Secure");
        assertThat(overHttps).contains("Secure", "HttpOnly");
    }

    private HttpResponse<String> loginFromProxy(String clientIp, String protocol, String body) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/auth/login"))
                .header("Content-Type", "application/json").header("X-Forwarded-For", clientIp)
                .header("X-Forwarded-Proto", protocol)
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> loginFrom(String clientIp, String body) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/auth/login"))
                .header("Content-Type", "application/json").header("X-Forwarded-For", clientIp)
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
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
        redis.opsForValue().set("PWD_RESET_VERIFIED:" + email, "123456");

        memberService.resetPassword(email, "123456", UUID.randomUUID().toString());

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
