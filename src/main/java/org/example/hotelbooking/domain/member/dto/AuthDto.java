package org.example.hotelbooking.domain.member.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Getter;

public class AuthDto {

    @Getter
    public static class SignupRequest {
        private String email;
        private String password;
        private String name;
        private String businessNo; // 사업자번호 (일반 유저는 null)
    }

    @Getter
    public static class LoginRequest {
        private String email;
        private String password;
    }

    @Getter
    public static class TokenResponse {
        private String token; // Access Token
        @JsonIgnore // HttpOnly 쿠키로만 내려준다. 본문에 담으면 스크립트가 읽을 수 있다
        private String refreshToken;

        public TokenResponse(String token, String refreshToken) {
            this.token = token;
            this.refreshToken = refreshToken;
        }
    }

    // 기존 유저 숙소관리자 신청을 위한 사업자번호 get 추가
    @Getter
    public static class HostApplyRequest {
        private String businessNo;
    }
}