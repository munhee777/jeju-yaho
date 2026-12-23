package org.example.hotelbooking;

import org.example.hotelbooking.domain.member.entity.Member;
import org.example.hotelbooking.domain.member.repository.MemberRepository;
import org.example.hotelbooking.domain.member.repository.RoleRepository;
import org.example.hotelbooking.domain.member.service.MemberService;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mockingDetails;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** 로그인 시도 제한: 동시에 보내도 5번까지만 비밀번호를 확인하고, 다른 접속 위치의 실패가 본인을 막지 않는다. */
class LoginAttemptLimitTest extends IntegrationTestSupport {

    @Autowired WebApplicationContext context;
    @Autowired MemberRepository members;
    @Autowired RoleRepository roles;
    @MockitoSpyBean PasswordEncoder encoder;
    @Autowired StringRedisTemplate redis;
    @Autowired MemberService memberService;

    private final String password = UUID.randomUUID().toString();
    private String email;
    private MockMvc mvc;

    @BeforeEach
    void createMember() {
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
        email = "limit-" + UUID.randomUUID() + "@example.test";
        members.save(Member.builder().email(email).password(encoder.encode(password)).name("로그인제한테스트")
                .role(roles.findByRoleName("ROLE_USER").orElseThrow()).status("ACTIVE").build());
    }

    @Test
    @DisplayName("틀린 비밀번호를 동시에 20번 보내도 5번만 비밀번호를 확인한다")
    void concurrentAttemptsAreLimited() throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(20)) {
            List<Future<String>> results = new ArrayList<>();
            for (int i = 0; i < 20; i++) {
                results.add(pool.submit(() -> {
                    start.await();
                    return login("10.0.0.1", "wrong");
                }));
            }
            start.countDown();
            for (Future<String> result : results) result.get(30, TimeUnit.SECONDS);
        }

        long checked = mockingDetails(encoder).getInvocations().stream()
                .filter(i -> i.getMethod().getName().equals("matches")).count();
        assertThat(checked).as("비밀번호를 확인한 횟수").isEqualTo(5);
        assertThat(login("10.0.0.1", password)).as("제한 중에는 맞는 비밀번호도 거절").contains("30분간");
    }

    @Test
    @DisplayName("다른 IP에서 5번 틀려도 본인은 로그인할 수 있다")
    void failuresFromAnotherAddressDoNotLockOwner() throws Exception {
        for (int i = 0; i < 5; i++) login("10.0.0.66", "wrong");
        assertThat(login("10.0.0.66", password)).contains("30분간");

        assertThat(login("10.0.0.7", password)).contains("\"token\"");
    }

    @Test
    @DisplayName("로그인에 성공하면 실패 횟수를 다시 센다")
    void successResetsCount() throws Exception {
        for (int i = 0; i < 4; i++) login("10.0.0.2", "wrong");
        assertThat(login("10.0.0.2", password)).contains("\"token\"");

        assertThat(login("10.0.0.2", "wrong")).contains("(1/5)");
    }

    @Test
    @DisplayName("IP를 바꿔 가며 틀려도 계정당 20번까지만 비밀번호를 확인한다")
    void rotatingAddressesAreLimited() throws Exception {
        for (int i = 1; i <= 30; i++) login("10.1.0." + i, "wrong");

        long checked = mockingDetails(encoder).getInvocations().stream()
                .filter(i -> i.getMethod().getName().equals("matches")).count();
        assertThat(checked).as("비밀번호를 확인한 횟수").isEqualTo(20);
    }

    @Test
    @DisplayName("계정이 공격받아도 전에 로그인한 IP의 본인은 로그인할 수 있고, 처음 보는 IP는 막힌다")
    void ownerAtKnownAddressIsNotLockedOut() throws Exception {
        assertThat(login("10.2.0.7", password)).contains("\"token\"");
        for (int i = 1; i <= 25; i++) login("10.2.1." + i, "wrong");

        assertThat(login("10.2.0.7", password)).contains("\"token\"");
        assertThat(login("10.2.0.8", password)).contains("비밀번호를 재설정");
    }

    @Test
    @DisplayName("비밀번호를 재설정하면 계정 전체 제한이 풀린다")
    void passwordResetClearsAccountLimit() throws Exception {
        for (int i = 1; i <= 25; i++) login("10.3.0." + i, "wrong");
        String newPassword = UUID.randomUUID().toString();
        redis.opsForValue().set("PWD_RESET_VERIFIED:" + email, "123456");

        memberService.resetPassword(email, "123456", newPassword);

        assertThat(login("10.3.9.9", newPassword)).contains("\"token\"");
    }

    private String login(String ip, String attempt) throws Exception {
        return mvc.perform(post("/api/v1/auth/login")
                        .with(request -> {
                            request.setRemoteAddr(ip);
                            return request;
                        })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"" + attempt + "\"}"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }
}
