package org.example.hotelbooking.domain.member.service;

import org.example.hotelbooking.domain.member.dto.AuthDto;
import org.example.hotelbooking.domain.member.entity.Member;
import org.example.hotelbooking.domain.member.repository.MemberRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class LoginFailureTest {

    @Mock MemberRepository memberRepository;
    @Mock PasswordEncoder passwordEncoder;
    @Mock StringRedisTemplate redisTemplate;
    @Mock ValueOperations<String, String> values;
    @InjectMocks AuthService authService;

    @Test
    @DisplayName("없는 이메일, 틀린 비밀번호, 탈퇴 계정의 틀린 비밀번호는 같은 메시지를 낸다")
    void sameMessageForEveryFailure() {
        when(redisTemplate.opsForValue()).thenReturn(values);
        when(values.increment(anyString())).thenReturn(1L);
        Member withdrawn = mock(Member.class);
        lenient().when(withdrawn.getStatus()).thenReturn("WITHDRAWN");
        when(withdrawn.getPassword()).thenReturn("hash");
        when(memberRepository.findByEmail("none@test")).thenReturn(Optional.empty());
        when(memberRepository.findByEmail("left@test")).thenReturn(Optional.of(withdrawn));

        for (String email : new String[]{"none@test", "left@test"}) {
            AuthDto.LoginRequest request = mock(AuthDto.LoginRequest.class);
            when(request.getEmail()).thenReturn(email);
            lenient().when(request.getPassword()).thenReturn("wrong");

            assertThatThrownBy(() -> authService.login(request, "127.0.0.1"))
                    .hasMessage("이메일 또는 비밀번호가 일치하지 않습니다. (1/5)");
        }
    }
}
