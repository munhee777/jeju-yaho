package org.example.hotelbooking.domain.member.service;

import lombok.RequiredArgsConstructor;
import org.example.hotelbooking.domain.member.dto.AuthDto;
import org.example.hotelbooking.domain.member.entity.Member;
import org.example.hotelbooking.domain.member.entity.Role;
import org.example.hotelbooking.domain.member.repository.MemberRepository;
import org.example.hotelbooking.domain.member.repository.RoleRepository;
import org.example.hotelbooking.global.security.JwtTokenProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

@Service
@RequiredArgsConstructor
public class AuthService {

    private final MemberRepository memberRepository;
    private final RoleRepository roleRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenProvider jwtTokenProvider;
    private final StringRedisTemplate redisTemplate;

    static final String ACCOUNT_FAIL_KEY = "LOGIN_FAIL_ACCOUNT:";
    private static final int ACCOUNT_ATTEMPT_LIMIT = 20;

    // 재발급: 지금 토큰이면 새 토큰으로 바꾸고, 방금 바뀐 직전 토큰이면(여러 탭의 동시 재발급) 받아만 준다
    private static final RedisScript<String> ROTATE = RedisScript.of("""
            local current = redis.call('get', KEYS[1])
            if current == ARGV[1] then
              redis.call('set', KEYS[1], ARGV[2], 'PX', ARGV[3])
              redis.call('set', KEYS[2], ARGV[1], 'EX', 30)
              return 'ROTATED'
            end
            if current and redis.call('get', KEYS[2]) == ARGV[1] then return 'PREVIOUS' end
            return 'INVALID'
            """, String.class);

    @Transactional
    public void signup(AuthDto.SignupRequest request) {
        if (isBlank(request.getEmail()) || isBlank(request.getPassword()) || isBlank(request.getName())) {
            throw new IllegalArgumentException("이메일, 비밀번호, 이름을 모두 입력해 주세요.");
        }
        // 카카오 회원에게 붙이는 이메일이다. 남이 먼저 가입하면 그 카카오 회원이 남의 계정으로 로그인된다
        if (request.getEmail().startsWith("kakao_") && request.getEmail().endsWith("@hotel.com")) {
            throw new IllegalArgumentException("사용할 수 없는 이메일입니다.");
        }
        if (memberRepository.existsByEmail(request.getEmail())) {
            throw new IllegalArgumentException("이미 가입된 이메일입니다.");
        }

        // 💡 1. 사업자등록번호 유무에 따라 부여할 권한 결정 (호스트 체크 시 ROLE_HOST, 일반 시 ROLE_USER)
        boolean isHost = request.getBusinessNo() != null && !request.getBusinessNo().trim().isEmpty();
        if (isHost) {
            requireUnusedBusinessNo(request.getBusinessNo().trim());
        }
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

        // IP를 바꿔 가며 시도하는 것은 계정 전체 횟수로 막는다. 전에 로그인한 IP는 제외해, 공격받는 중에도 본인은 들어올 수 있다
        String accountKey = ACCOUNT_FAIL_KEY + request.getEmail();
        String trustedKey = "LOGIN_TRUSTED:" + request.getEmail();
        redisTemplate.opsForValue().setIfAbsent(accountKey, "0", Duration.ofMinutes(30)); // 첫 실패부터 30분, 늘어나지 않는다
        if (redisTemplate.opsForValue().increment(accountKey) > ACCOUNT_ATTEMPT_LIMIT
                && !Boolean.TRUE.equals(redisTemplate.opsForSet().isMember(trustedKey, clientIp))) {
            throw new IllegalArgumentException("로그인 시도가 많아 제한되었습니다. 30분 뒤에 다시 시도하거나 비밀번호를 재설정해 주세요.");
        }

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
        redisTemplate.opsForValue().decrement(accountKey); // 계정 횟수에는 실패만 남긴다
        redisTemplate.opsForSet().add(trustedKey, clientIp);
        redisTemplate.expire(trustedKey, 30, TimeUnit.DAYS);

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

        // 3. Redis에 저장된 RT와 비교하면서 새 RT로 교체 (만료 시각은 그대로라 로그인 유지 기간은 늘지 않는다)
        String key = "RT:" + email;
        String rotated = jwtTokenProvider.rotateRefreshToken(refreshToken);
        long remaining = Math.max(1, jwtTokenProvider.getExpiration(refreshToken).getTime() - System.currentTimeMillis());
        String result = redisTemplate.execute(ROTATE, List.of(key, "RT_PREV:" + email),
                refreshToken, rotated, String.valueOf(remaining));

        // 같은 로그인에서 나온 토큰인지는 sid로 구분한다
        String savedToken = redisTemplate.opsForValue().get(key);
        String sid = jwtTokenProvider.getSessionId(refreshToken);
        boolean sameLogin = savedToken != null && sid != null && sid.equals(jwtTokenProvider.getSessionId(savedToken));

        if (!"ROTATED".equals(result) && !("PREVIOUS".equals(result) && sameLogin)) {
            // 이미 교체된 토큰이 다시 쓰였다면 누군가 복사해 간 것일 수 있어 그 로그인을 폐기한다.
            // 다시 로그인하기 전의 토큰이면 새 로그인은 건드리지 않는다
            if (sameLogin && !savedToken.equals(refreshToken)) {
                redisTemplate.delete(key);
            }
            throw new IllegalArgumentException("변조되거나 로그아웃된 Refresh Token입니다.");
        }

        // 4. 새 Access Token 반환. 직전 토큰으로 온 요청에는 쿠키를 다시 내리지 않는다
        Member member = memberRepository.findByEmail(email).orElseThrow();
        String newAccessToken = jwtTokenProvider.createToken(email, member.getRole().getRoleName(), member.getName());

        return new AuthDto.TokenResponse(newAccessToken, "ROTATED".equals(result) ? rotated : null);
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
        if (!"ROLE_USER".equals(member.getRole().getRoleName())) {
            throw new IllegalArgumentException("일반 회원만 숙소 관리자로 신청할 수 있습니다.");
        }
        if (isBlank(businessNo)) {
            throw new IllegalArgumentException("사업자등록번호를 입력해 주세요.");
        }
        requireUnusedBusinessNo(businessNo.trim());
        Role hostRole = roleRepository.findByRoleName("ROLE_HOST").orElseThrow();
        member.updateToHost(businessNo.trim(), hostRole);

        // 호스트 전환 시에도 두 토큰 모두 갱신
        String accessToken = jwtTokenProvider.createToken(member.getEmail(), hostRole.getRoleName(), member.getName());
        String refreshToken = jwtTokenProvider.createRefreshToken(member.getEmail());
        redisTemplate.opsForValue().set("RT:" + member.getEmail(), refreshToken, 7, TimeUnit.DAYS);

        return new AuthDto.TokenResponse(accessToken, refreshToken);
    }

    private void requireUnusedBusinessNo(String businessNo) {
        if (memberRepository.existsByBusinessNo(businessNo)) {
            throw new IllegalArgumentException("이미 등록된 사업자등록번호입니다.");
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
