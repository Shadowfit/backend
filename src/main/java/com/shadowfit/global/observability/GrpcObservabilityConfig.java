package com.shadowfit.global.observability;

import io.grpc.ClientInterceptor;
import io.grpc.ServerInterceptor;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.grpc.client.GlobalClientInterceptor;
import org.springframework.grpc.server.GlobalServerInterceptor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;

/**
 * correlation id 전파용 gRPC 인터셉터를 <b>전역</b>으로 등록한다.
 *
 * <p>서비스별 {@code @GrpcService(interceptors = ...)}에 나열하지 않고 전역으로 두는 이유:
 * (1) 새 gRPC 서비스가 생겨도 자동 적용되고, (2) 최고 우선순위로 인증 인터셉터
 * ({@code InternalAuthInterceptor})보다 먼저 돌아 <b>인증 거부된 호출의 로그에도</b> cid가 남는다.
 */
@Configuration
public class GrpcObservabilityConfig {

    @Bean
    @GlobalServerInterceptor
    @Order(Ordered.HIGHEST_PRECEDENCE)
    public ServerInterceptor grpcCorrelationServerInterceptor() {
        return new GrpcCorrelationServerInterceptor();
    }

    @Bean
    @GlobalClientInterceptor
    @Order(Ordered.HIGHEST_PRECEDENCE)
    public ClientInterceptor grpcCorrelationClientInterceptor() {
        return new GrpcCorrelationClientInterceptor();
    }

    /**
     * [#598] in-flight 호출 수 관측용. 인증 인터셉터보다 먼저 돌아야 인증 거부분도 잡힌다는 점은
     * {@link #grpcCorrelationServerInterceptor()}와 같은 이유라 같은 우선순위에 둔다.
     */
    @Bean
    @GlobalServerInterceptor
    @Order(Ordered.HIGHEST_PRECEDENCE)
    public ServerInterceptor grpcInflightCallInterceptor(MeterRegistry registry) {
        return new GrpcInflightCallInterceptor(registry);
    }
}
