package org.example.hotelbooking.global.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import java.util.Map;

/**
 * API 컨트롤러의 에러를 {"message": "..."} 형식으로 내려준다.
 * 범위를 @RestController로 한정한다: 정적 파일 404까지 처리하면 SpaErrorController(React 화면 전달)를 타지 못한다.
 */
@Slf4j
@RestControllerAdvice(annotations = RestController.class)
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Object> badRequest(IllegalArgumentException e) {
        log.warn("잘못된 요청: {}", e.getMessage());
        return body(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Object> conflict(IllegalStateException e) {
        log.warn("처리할 수 없는 상태: {}", e.getMessage());
        return body(HttpStatus.CONFLICT, e.getMessage());
    }

    // 권한 오류는 시큐리티 필터에 넘긴다: 비로그인(만료 토큰 포함)은 401, 권한 부족은 403
    @ExceptionHandler(AccessDeniedException.class)
    public void accessDenied(AccessDeniedException e) {
        throw e;
    }

    // 예상하지 못한 오류는 내부 정보를 숨기고 로그에만 남긴다
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Object> unexpected(Exception e) {
        log.error("처리되지 않은 오류", e);
        return body(HttpStatus.INTERNAL_SERVER_ERROR, "일시적인 오류가 발생했습니다. 잠시 후 다시 시도해 주세요.");
    }

    // ResponseStatusException과 스프링 MVC 표준 예외(404, 405, 잘못된 파라미터 등)
    @Override
    protected ResponseEntity<Object> handleExceptionInternal(
            Exception ex, Object ignored, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        String message = ex instanceof ResponseStatusException rse && rse.getReason() != null
                ? rse.getReason()
                : "요청을 처리할 수 없습니다.";
        return ResponseEntity.status(status).headers(headers).body(Map.of("message", message));
    }

    private ResponseEntity<Object> body(HttpStatus status, String message) {
        return ResponseEntity.status(status)
                .body(Map.of("message", message != null ? message : "요청을 처리할 수 없습니다."));
    }
}
