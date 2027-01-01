package com.shadowfit.global.config;

import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerInterceptor;
import io.grpc.Status;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

@Component
public class InternalAuthInterceptor implements ServerInterceptor {
    @Value("${internal.api.token}")
    private String internalToken;

    @Override
    public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(
            ServerCall<ReqT, RespT> call, // 현재 들어온 호출 정보
            Metadata headers,              // 4. 요청에 담긴 '헤더'(신분증이 들어있는 주머니)
            io.grpc.ServerCallHandler<ReqT, RespT> nextt) { // 5. 다음 단계로 보내주는 '안내자' (현재 nextt로 되어있음)

        // 6. 헤더에서 "Authorization"이라는 이름표를 찾겠다는 기준을 만듭니다.
        Metadata.Key<String> authKey = Metadata.Key.of("Authorization", Metadata.ASCII_STRING_MARSHALLER);

        // 7. 실제로 헤더 주머니에서 그 이름표를 꺼내서 값을 확인합니다. (예: Bearer mytoken123)
        String authHeader = headers.get(authKey);

        // 8. [검문 실시] 토큰이 없거나, 우리가 가진 비밀번호와 다르면?
        if (!matches(authHeader, internalToken)) {
            // 9. "너 누구야!" 하고 연결을 즉시 끊어버립니다. (UNAUTHENTICATED)
            call.close(Status.UNAUTHENTICATED.withDescription("유효하지 않은 토큰"), new Metadata());

            // 빈 리스너를 돌려주어 뒷단 로직이 실행되지 않게 막습니다.
            return new ServerCall.Listener<ReqT>() {};
        }

        // 10. [통과] 신분증이 확실하면, 안내자(nextt)에게 "다음 로직(Service)으로 보내줘"라고 시킵니다.
        return nextt.startCall(call, headers);
    }

    /**
     * 헤더가 {@code "Bearer " + token} 과 같은가.
     *
     * <p>🔴 {@code String.equals} 를 쓰지 않는다. equals 는 처음 다른 글자에서 바로 끝나서, 응답 시간
     * 차이로 토큰을 앞에서부터 한 글자씩 맞혀 볼 여지가 생긴다(타이밍 공격). {@link MessageDigest#isEqual}
     * 은 길이가 같으면 끝까지 비교한다. 길이가 다르면 바로 false 지만 그때 새는 것은 «길이» 뿐이다.
     *
     * <p>토큰이 비어 있으면 통과시키지 않는다 — 그대로 두면 헤더 {@code "Bearer "} 하나로 열린다.
     */
    static boolean matches(String authHeader, String token) {
        if (authHeader == null || token == null || token.isEmpty()) {
            return false;
        }
        byte[] expected = ("Bearer " + token).getBytes(StandardCharsets.UTF_8);
        byte[] actual = authHeader.getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(expected, actual);
    }

}
