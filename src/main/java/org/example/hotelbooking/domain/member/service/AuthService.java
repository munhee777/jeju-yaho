package org.example.hotelbooking.domain.member.service;

import lombok.RequiredArgsConstructor;
import org.example.hotelbooking.domain.member.dto.AuthDto;
import org.example.hotelbooking.domain.member.entity.Member;
import org.example.hotelbooking.domain.member.entity.Role;
import org.example.hotelbooking.domain.member.repository.MemberRepository;
import org.example.hotelbooking.domain.member.repository.RoleRepository;
import org.example.hotelbooking.global.security.JwtTokenProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.concurrent.TimeUnit;

@Service
@RequiredArgsConstructor
public class AuthService {

    private final MemberRepository memberRepository;
    private final RoleRepository roleRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenProvider jwtTokenProvider;
    private final StringRedisTemplate redisTemplate;

    @Transactional
    public void signup(AuthDto.SignupRequest request) {
        if (memberRepository.existsByEmail(request.getEmail())) {
            throw new IllegalArgumentException("이미 가입된 이메일입니다.");
        }

        // 💡 1. 사업자등록번호 유무에 따라 부여할 권한 결정 (호스트 체크 시 ROLE_HOST, 일반 시 ROLE_USER)
        boolean isHost = request.getBusinessNo() != null && !request.getBusinessNo().trim().isEmpty();
        String targetRoleName = isHost ? "ROLE_HOST" : "ROLE_USER";

        Role assignedRole = roleRepository.findByRoleName(targetRoleName)
                .orElseThrow(() -> new IllegalArgumentException("시스템 에러: " + targetRoleName + " 권한이 존재하지 않습니다."));

        // 💡 2. 동적으로 결정된 assignedRole 세팅 및 Member 엔티티 조립
        Member member = Member.builder()
                .email(request.getEmail())
                .password(passwordEncoder.encode(request.getPassword())) // BCrypt 암호화!
                .name(request.getName())
                .businessNo(isHost ? request.getBusinessNo().trim() : null)
                .role(assignedRole) // ✅ 호스트 가입 시 ROLE_HOST (ROLE_ID: 2) 할당
                .status("ACTIVE")
                .build();

        // 3. DB에 저장
        memberRepository.save(member);
    }

    // 💡 로그인 시 Access + Refresh Token 모두 발급 및 Redis 저장
    @Transactional(readOnly = true)
    public AuthDto.TokenResponse login(AuthDto.LoginRequest request, String clientIp) {
        // 💡 1. 시도 횟수는 이메일+IP별로 센다. 이메일로만 세면 남이 일부러 틀려 본인 계정을 잠글 수 있다
        String failKey = "LOGIN_FAIL:" + request.getEmail() + ":" + clientIp;
        // 비밀번호를 확인하기 전에 원자적으로 늘린다. 읽고 나서 저장하면 동시에 온 요청이 모두 제한을 통과한다
        long attempt = redisTemplate.opsForValue().increment(failKey);

        // 💡 2. 5회를 넘으면 즉시 차단 (차단된 요청은 제한 시간을 늘리지 않는다)
        if (attempt > 5) {
            throw new IllegalArgumentException("비밀번호 5회 오류로 30분간 로그인이 제한됩니다.");
        }

        redisTemplate.expire(failKey, 30, TimeUnit.MINUTES);

        // 💡 3. 없는 이메일과 틀린 비밀번호는 같은 메시지·같은 횟수 제한 (가입 여부 노출 방지)
        Member member = memberRepository.findByEmail(request.getEmail()).orElse(null);
        if (member == null || !passwordEncoder.matches(request.getPassword(), member.getPassword())) {
            if (attempt >= 5) {
                throw new IllegalArgumentException("비밀번호 5회 오류로 30분간 로그인이 제한됩니다.");
            }
            throw new IllegalArgumentException("이메일 또는 비밀번호가 일치하지 않습니다. (" + attempt + "/5)");
        }

        // 💡 4. 비밀번호가 맞으면 시도 횟수 초기화
        redisTemplate.delete(failKey);

        // 탈퇴 여부는 비밀번호가 맞은 본인에게만 알려준다
        if ("WITHDRAWN".equals(member.getStatus())) {
            throw new IllegalArgumentException("이미 탈퇴 처리된 계정입니다.");
        }

        // 5. 토큰 2개 발급
        String accessToken = jwtTokenProvider.createToken(member.getEmail(), member.getRole().getRoleName(), member.getName());
        String refreshToken = jwtTokenProvider.createRefreshToken(member.getEmail());

        // Redis에 Refresh Token 저장
        redisTemplate.opsForValue().set("RT:" + member.getEmail(), refreshToken, 7, TimeUnit.DAYS);

        return new AuthDto.TokenResponse(accessToken, refreshToken);
    }

    @Transactional(readOnly = true)
    public AuthDto.TokenResponse reissueToken(String refreshToken) {
        // 1. 넘어온 RT 유효성 검증
        if (!jwtTokenProvider.validateToken(refreshToken)) {
            throw new IllegalArgumentException("Refresh Token이 만료되었거나 유효하지 않습니다.");
        }

        // 2. 토큰에서 이메일 추출
        String email = jwtTokenProvider.getUserEmail(refreshToken);

        // 3. Redis에 저장된 진짜 RT와 비교
        String savedToken = redisTemplate.opsForValue().get("RT:" + email);
        if (savedToken == null || !savedToken.equals(refreshToken)) {
            throw new IllegalArgumentException("변조되거나 로그아웃된 Refresh Token입니다.");
        }

        // 4. 문제없다면 새 Access Token 생성 후 반환 (RT는 기존 것 그대로 재사용)
        Member member = memberRepository.findByEmail(email).orElseThrow();
        String newAccessToken = jwtTokenProvider.createToken(email, member.getRole().getRoleName(), member.getName());

        return new AuthDto.TokenResponse(newAccessToken, refreshToken);
    }
    // 로그아웃: 저장된 토큰과 같을 때만 폐기한다 (이미 다시 로그인해 교체된 예전 쿠키로는 지우지 않음)
    public void logout(String refreshToken) {
        if (refreshToken == null || refreshToken.isBlank() || !jwtTokenProvider.validateToken(refreshToken)) {
            return;
        }
        String key = "RT:" + jwtTokenProvider.getUserEmail(refreshToken);
        if (refreshToken.equals(redisTemplate.opsForValue().get(key))) {
            redisTemplate.delete(key);
        }
    }

    // 유저에서 숙소관리자 신청 후 숙소관리자(ROLE_HOST) 권한 부여 로직
    @Transactional
    public AuthDto.TokenResponse upgradeToHost(String email, String businessNo) {
        Member member = memberRepository.findByEmail(email).orElseThrow();
        Role hostRole = roleRepository.findByRoleName("ROLE_HOST").orElseThrow();
        member.updateToHost(businessNo, hostRole);

        // 호스트 전환 시에도 두 토큰 모두 갱신
        String accessToken = jwtTokenProvider.createToken(member.getEmail(), hostRole.getRoleName(), member.getName());
        String refreshToken = jwtTokenProvider.createRefreshToken(member.getEmail());
        redisTemplate.opsForValue().set("RT:" + member.getEmail(), refreshToken, 7, TimeUnit.DAYS);

        return new AuthDto.TokenResponse(accessToken, refreshToken);
    }
}