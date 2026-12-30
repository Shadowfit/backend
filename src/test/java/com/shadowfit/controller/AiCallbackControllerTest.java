package com.shadowfit.controller;

import com.shadowfit.global.observability.CallCancellation;
import com.shadowfit.global.observability.CorrelationIds;
import com.shadowfit.global.rpc.RpcException;
import com.shadowfit.global.rpc.RpcStatus;
import com.shadowfit.grpc.PoseDataBatchRequest;
import com.shadowfit.grpc.PoseDataResponse;
import com.shadowfit.service.exercise.AiCallbackService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** {@code /internal/ai/*} 의 바깥 껍데기 — 인증, 상태 코드 싣기, 시한·cid 전달. 저장 로직은 AiCallbackServiceTest 가 본다. */
@SpringBootTest(properties = "scheduling.enabled=false")
@AutoConfigureMockMvc
class AiCallbackControllerTest {

    private static final String PATH = "/internal/ai/pose-batch";
    private static final String TOKEN = "Bearer test-internal-token";
    private static final byte[] BODY = PoseDataBatchRequest.newBuilder().setSessionId(5).build().toByteArray();

    @Autowired MockMvc mockMvc;
    @MockitoBean AiCallbackService service;
    @Autowired com.shadowfit.global.security.jwt.JwtUtil jwtUtil;

    private ResultActions call(String authorization, byte[] body) throws Exception {
        var request = post(PATH).content(body).contentType("application/x-protobuf").header("X-Request-Id", "cid-42");
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        MvcResult result = mockMvc.perform(request).andReturn();
        return result.getRequest().isAsyncStarted()
                ? mockMvc.perform(asyncDispatch(result))
                : mockMvc.perform(request);
    }

    @Test
    @DisplayName("토큰이 맞으면 처리하고 protobuf 로 답한다 — 처리 스레드에도 cid 가 있다")
    void ok() throws Exception {
        AtomicReference<String> cid = new AtomicReference<>();
        AtomicReference<String> thread = new AtomicReference<>();
        when(service.savePoseDataBatch(any())).thenAnswer(i -> {
            cid.set(CorrelationIds.current());
            thread.set(Thread.currentThread().getName());
            return PoseDataResponse.newBuilder().setSuccess(true).setSessionId(5).build();
        });

        byte[] body = call(TOKEN, BODY).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();

        assertThat(PoseDataResponse.parseFrom(body).getSessionId()).isEqualTo(5);
        assertThat(cid.get()).isEqualTo("cid-42");
        assertThat(thread.get()).startsWith("ai-callback-");
    }

    @Test
    @DisplayName("토큰이 없거나 틀리면 401 이고 처리하지 않는다")
    void unauthorized() throws Exception {
        mockMvc.perform(post(PATH).content(BODY)).andExpect(status().isUnauthorized());
        mockMvc.perform(post(PATH).content(BODY).header("Authorization", "Bearer wrong"))
                .andExpect(status().isUnauthorized());
        String memberToken = jwtUtil.createAccessToken(com.shadowfit.dto.login.CustomUserInfoDto.builder()
                .email("internal@test.com").role(com.shadowfit.model.member.UserRole.ADMIN).build());
        mockMvc.perform(post(PATH).content(BODY).header("Authorization", "Bearer " + memberToken))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(service);
    }

    @Test
    @DisplayName("실패는 HTTP 상태와 X-Rpc-Status 로 나간다")
    void failureCarriesStatus() throws Exception {
        when(service.savePoseDataBatch(any())).thenThrow(new RpcException(RpcStatus.ABORTED, "LOCK_CONFLICT"));

        call(TOKEN, BODY).andExpect(status().isConflict()).andExpect(header().string("X-Rpc-Status", "ABORTED"));
    }

    @Test
    @DisplayName("읽을 수 없는 본문은 INVALID_ARGUMENT")
    void unreadableBody() throws Exception {
        mockMvc.perform(post(PATH).content(new byte[]{(byte) 0xff, (byte) 0xff}).header("Authorization", TOKEN))
                .andExpect(status().isBadRequest())
                .andExpect(header().string("X-Rpc-Status", "INVALID_ARGUMENT"));
        verifyNoInteractions(service);
    }

    @Test
    @DisplayName("호출자가 준 시한이 처리 스레드에 걸린다")
    void deadline() throws Exception {
        AtomicReference<Boolean> abandoned = new AtomicReference<>();
        when(service.savePoseDataBatch(any())).thenAnswer(i -> {
            abandoned.set(CallCancellation.isAbandoned());
            return PoseDataResponse.getDefaultInstance();
        });

        MvcResult result = mockMvc.perform(post(PATH).content(BODY)
                .header("Authorization", TOKEN).header("X-Rpc-Deadline-Ms", "0")).andReturn();
        mockMvc.perform(asyncDispatch(result)).andExpect(status().isOk());

        assertThat(abandoned.get()).isTrue();
    }
}
