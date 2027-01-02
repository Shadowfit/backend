package com.shadowfit.global.error;

import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(OutputCaptureExtension.class)
@DisplayName("GlobalExceptionHandler — 상대가 연결을 끊은 경우")
class GlobalExceptionHandlerDisconnectTest {

    private final MockMvc mockMvc = MockMvcBuilders.standaloneSetup(new FailingController())
            .setControllerAdvice(new GlobalExceptionHandler()).build();

    @Test
    @DisplayName("SSE 상대가 끊으면 ERROR 도, 오류 본문을 쓰려다 난 실패도 남기지 않는다")
    void disconnectedClient_isNotLoggedAsServerError(CapturedOutput output) throws Exception {
        mockMvc.perform(get("/disconnected")).andExpect(content().string(""));

        assertThat(output).doesNotContain("Unhandled exception").doesNotContain("Failure in @ExceptionHandler");
    }

    @Test
    @DisplayName("끊김이 아닌 입출력 실패는 그대로 ERROR 로 남고 500 이다")
    void otherIoFailure_isStillLoggedAsServerError(CapturedOutput output) throws Exception {
        mockMvc.perform(get("/broken")).andExpect(status().isInternalServerError());

        assertThat(output).contains("ERROR").contains("Unhandled exception");
    }

    @RestController
    static class FailingController {

        @GetMapping("/disconnected")
        void disconnected(HttpServletResponse response) throws IOException {
            response.setContentType(MediaType.TEXT_EVENT_STREAM_VALUE);
            throw new AsyncRequestNotUsableException("disconnected client", new IOException("Broken pipe"));
        }

        @GetMapping("/broken")
        void broken() throws IOException {
            throw new IOException("disk failure");
        }
    }
}
