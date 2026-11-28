package org.example.hotelbooking.domain.global;

import org.example.hotelbooking.global.config.GlobalExceptionHandler;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class GlobalExceptionHandlerTest {

    @RestController
    static class Failing {
        @GetMapping("/fail/{kind}")
        void fail(@PathVariable String kind) {
            switch (kind) {
                case "argument" -> throw new IllegalArgumentException("잘못된 값");
                case "state" -> throw new IllegalStateException("이미 처리됨");
                case "status" -> throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "잠시 후 다시");
                default -> throw new RuntimeException("ORA-00001 내부 정보");
            }
        }

        @GetMapping("/number/{id}")
        void number(@PathVariable Long id) {
        }
    }

    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new Failing())
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

    @DisplayName("예외를 상태 코드와 {message}로 바꾸고, 예상 못 한 오류의 내부 정보는 숨긴다")
    @ParameterizedTest(name = "{0} → {1}")
    @CsvSource({
            "/fail/argument, 400, 잘못된 값",
            "/fail/state, 409, 이미 처리됨",
            "/fail/status, 503, 잠시 후 다시",
            "/fail/unknown, 500, 일시적인 오류가 발생했습니다. 잠시 후 다시 시도해 주세요.",
            "/number/abc, 400, 요청을 처리할 수 없습니다."
    })
    void mapsExceptions(String path, int expectedStatus, String message) throws Exception {
        mvc.perform(get(path))
                .andExpect(status().is(expectedStatus))
                .andExpect(jsonPath("$.message").value(message));
    }
}
