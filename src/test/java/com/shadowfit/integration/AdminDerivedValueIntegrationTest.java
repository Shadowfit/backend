package com.shadowfit.integration;

import com.shadowfit.dto.login.CustomUserInfoDto;
import com.shadowfit.global.security.jwt.JwtUtil;
import com.shadowfit.model.member.Member;
import com.shadowfit.model.member.SelectedPersona;
import com.shadowfit.model.member.UserRole;
import com.shadowfit.repository.member.MemberRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collections;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 합계값 대조 API 의 권한과 입력 범위 (#1410). 실제 대조·수정은 {@code DerivedValueAuditRaceTest} 가 실 MySQL 에서 본다. */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@TestPropertySource(properties = {"scheduling.enabled=false"})
@DisplayName("관리자 합계값 대조 API (#1410)")
class AdminDerivedValueIntegrationTest {

    private static final String PATH = "/admin/derived-values";

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private MemberRepository memberRepository;

    @Test
    @DisplayName("일반 회원은 보기도 고치기도 403")
    void adminOnly() throws Exception {
        String user = token(UserRole.USER);
        send(get(PATH + "/sessions"), null, user).andExpect(status().isForbidden());
        send(get(PATH + "/daily-logs?from=2026-12-01&to=2026-12-02"), null, user).andExpect(status().isForbidden());
        send(post(PATH + "/sessions/recalculate"), "{\"sessionIds\":[1]}", user).andExpect(status().isForbidden());
        send(post(PATH + "/daily-logs/recalculate"), "{\"days\":[{\"memberId\":1,\"logDate\":\"2026-12-01\"}]}", user).andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("빈 목록·100개 초과·너무 긴 기간은 400, 없는 세션은 그대로 둔 것으로 센다")
    void limits() throws Exception {
        String admin = token(UserRole.ADMIN);
        send(get(PATH + "/sessions"), null, admin).andExpect(status().isOk()).andExpect(jsonPath("$.diffs").isArray())
                .andExpect(jsonPath("$.rawSince").isString()); // 날짜는 배열이 아니라 yyyy-MM-dd 로 — 화면이 그대로 보여 준다
        send(post(PATH + "/sessions/recalculate"), "{\"sessionIds\":[]}", admin).andExpect(status().isBadRequest());
        send(post(PATH + "/sessions/recalculate"), "{\"sessionIds\":" + Collections.nCopies(101, 1) + "}", admin).andExpect(status().isBadRequest());
        send(post(PATH + "/daily-logs/recalculate"), "{\"days\":[{\"memberId\":1}]}", admin).andExpect(status().isBadRequest());
        send(get(PATH + "/daily-logs?from=2026-01-01&to=2026-12-31"), null, admin).andExpect(status().isBadRequest());
        send(get(PATH + "/daily-logs?from=2026-12-02&to=2026-12-01"), null, admin).andExpect(status().isBadRequest());
        send(post(PATH + "/sessions/recalculate"), "{\"sessionIds\":[-1]}", admin).andExpect(status().isOk())
                .andExpect(jsonPath("$.changed").value(0)).andExpect(jsonPath("$.unchanged").value(1));
    }

    private ResultActions send(MockHttpServletRequestBuilder request, String body, String token) throws Exception {
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return mockMvc.perform(request.header("Authorization", "Bearer " + token));
    }

    private String token(UserRole role) {
        String name = "derived-" + role.name().toLowerCase();
        Member m = memberRepository.saveAndFlush(Member.builder().email(name + "@example.test").username(name).password("x")
                .selectedPersona(SelectedPersona.BEGINNER).role(role).build());
        return jwtUtil.createAccessToken(CustomUserInfoDto.builder().email(m.getEmail()).role(m.getRole()).build());
    }
}
