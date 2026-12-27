package com.shadowfit.integration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.HttpMethod;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.lang.reflect.Array;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/**
 * 관리자 API 가 <b>하나도 빠짐없이</b> 막혀 있는지 본다. 경로를 손으로 고르지 않고 스프링에 등록된 매핑에서 읽으므로,
 * 새 관리자 API 에 {@code @PreAuthorize} 를 빠뜨리면 시험을 따로 더하지 않아도 여기서 실패한다.
 *
 * <p>일반 회원 쪽은 HTTP 로 부르지 않고 컨트롤러 빈을 직접 부른다. HTTP 로는 두 가지를 못 본다.
 * <ul>
 *   <li>본문·파라미터가 없는 요청은 권한 검사 전에 400 으로 끝난다.</li>
 *   <li>{@code SecurityConfig} 가 {@code /admin/**} 를 경로로도 막으면, 애너테이션이 빠져도 응답은 403 이다.</li>
 * </ul>
 * 상태 코드와 오류 본문(403·A002)은 {@link AdminAuthorizationIntegrationTest} 가 본다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@DisplayName("관리자 API 전체가 막혀 있다")
class AdminApiCoverageTest {

    /** {@code /admin} 밖에 있는 관리자 기능. 경로로는 알아볼 수 없어 여기 적는다. */
    private static final List<String> OUTSIDE_ADMIN_PATH = List.of("POST /exercises/{exerciseId}/reference");

    @Autowired private MockMvc mockMvc;

    // 액추에이터도 같은 타입의 빈을 올리므로 이름으로 못박는다(CorsPreflightTest 와 같다).
    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping handlerMapping;

    @Test
    @WithMockUser(roles = "USER")
    @DisplayName("일반 회원으로 부르면 @PreAuthorize 가 전부 거절한다")
    void userRole_isDeniedByMethodSecurity() {
        List<String> open = new ArrayList<>();
        adminEndpoints().forEach((name, handler) -> {
            if (!isDenied(handler)) {
                open.add(name);
            }
        });

        assertThat(open).as("일반 회원에게 열려 있는 관리자 API — @PreAuthorize(\"hasRole('ADMIN')\") 를 붙인다").isEmpty();
    }

    @Test
    @DisplayName("로그인하지 않으면 전부 401 이다")
    void anonymous_isUnauthorized() throws Exception {
        List<String> open = new ArrayList<>();
        for (String name : adminEndpoints().keySet()) {
            String[] parts = name.split(" ", 2);
            String path = parts[1].replaceAll("\\{[^}]+}", "1");
            int status = mockMvc.perform(request(HttpMethod.valueOf(parts[0]), path)).andReturn().getResponse().getStatus();
            if (status != 401) {
                open.add(name + " → " + status);
            }
        }

        assertThat(open).as("로그인 없이 401 이 아닌 관리자 API").isEmpty();
    }

    @Test
    @DisplayName("/admin 밖의 관리자 기능은 위 목록에 적힌 것이 전부다")
    void adminOnlyEndpointsOutsideAdminPath_areListed() {
        List<String> found = allEndpoints().entrySet().stream()
                .filter(e -> !isAdminPath(e.getKey()) && requiresAdmin(e.getValue()))
                .map(Map.Entry::getKey)
                .toList();

        assertThat(found).as("/admin 밖에서 ADMIN 을 요구하는 API — 바뀌었으면 OUTSIDE_ADMIN_PATH 도 고친다")
                .containsExactlyInAnyOrderElementsOf(OUTSIDE_ADMIN_PATH);
    }

    private Map<String, HandlerMethod> adminEndpoints() {
        Map<String, HandlerMethod> all = allEndpoints();
        assertThat(all).as("OUTSIDE_ADMIN_PATH 에 적힌 API 가 없어졌다").containsKeys(OUTSIDE_ADMIN_PATH.toArray(new String[0]));

        Map<String, HandlerMethod> admin = new TreeMap<>(all);
        admin.keySet().removeIf(name -> !isAdminPath(name) && !OUTSIDE_ADMIN_PATH.contains(name));
        assertThat(admin).as("/admin API 를 하나도 못 읽었으면 이 시험은 아무것도 확인하지 못한 것이다")
                .hasSizeGreaterThan(OUTSIDE_ADMIN_PATH.size());
        return admin;
    }

    /** «GET /admin/members/{id}» → 처리하는 메서드. */
    private Map<String, HandlerMethod> allEndpoints() {
        Map<String, HandlerMethod> result = new TreeMap<>();
        handlerMapping.getHandlerMethods().forEach((info, handler) -> {
            var methods = info.getMethodsCondition().getMethods();
            for (String path : info.getPatternValues()) {
                if (methods.isEmpty()) {
                    result.put("GET " + path, handler); // 메서드를 안 적은 매핑은 전부 받는다 — 하나로 대표한다
                }
                methods.forEach(m -> result.put(m.name() + " " + path, handler));
            }
        });
        return result;
    }

    private static boolean isAdminPath(String name) {
        String path = name.substring(name.indexOf(' ') + 1);
        return path.equals("/admin") || path.startsWith("/admin/");
    }

    private static boolean requiresAdmin(HandlerMethod handler) {
        PreAuthorize rule = AnnotatedElementUtils.findMergedAnnotation(handler.getMethod(), PreAuthorize.class);
        if (rule == null) {
            rule = AnnotatedElementUtils.findMergedAnnotation(handler.getBeanType(), PreAuthorize.class);
        }
        return rule != null && rule.value().contains("ADMIN");
    }

    /** 권한 검사는 메서드 본문보다 먼저 돌므로 인자는 빈 값이면 된다. 거절되지 않으면 본문까지 갔다는 뜻이다. */
    private static boolean isDenied(HandlerMethod handler) {
        Method method = handler.getMethod();
        Object[] args = Arrays.stream(method.getParameterTypes()).map(AdminApiCoverageTest::emptyValue).toArray();
        try {
            method.setAccessible(true);
            method.invoke(handler.createWithResolvedBean().getBean(), args);
            return false;
        } catch (InvocationTargetException e) {
            return e.getCause() instanceof AccessDeniedException;
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Object emptyValue(Class<?> type) {
        return type.isPrimitive() ? Array.get(Array.newInstance(type, 1), 0) : null;
    }
}
