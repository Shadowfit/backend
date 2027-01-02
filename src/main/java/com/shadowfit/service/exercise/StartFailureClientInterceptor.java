package com.shadowfit.service.exercise;

import io.grpc.CallOptions;
import io.grpc.Channel;
import io.grpc.ClientCall;
import io.grpc.ClientInterceptor;
import io.grpc.ForwardingClientCall;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.Status;
import lombok.extern.slf4j.Slf4j;

/**
 * 호출을 «시작하다가» 난 예외를 평범한 gRPC 실패로 바꾼다 (#1548).
 *
 * <p><b>왜</b> — gRPC 실패는 보통 {@code onError}(비동기)나 {@code StatusRuntimeException}(블로킹)으로 온다. 그런데 채널이
 * 30분(기본값) 동안 안 쓰여 대기 상태로 들어가는 순간과 새 호출이 겹치면, grpc-java(1.86.0)가
 * {@code IllegalStateException("Resolution is pending")} 을 그 자리에서 던진다. 호출부는 이 모양을 처리하지 않아
 * StartAnalysis 가 로그 한 줄만 남기고 사라졌고, 서킷 허가도 돌아오지 않았다. 재현·빈도는
 * {@code loadtest/results/year-in-a-day-2027-01-02/README.md} §2.
 *
 * <p><b>무엇을</b> — 시작이 실패한 호출은 아직 아무것도 보내지 않았다. 그래서 같은 채널에 한 번 더 건다. 이때는 채널이
 * 대기에서 깨어난다. 또 실패하면 {@code UNAVAILABLE} 로 닫아 호출부의 기존 실패 처리로 보낸다.
 *
 * <p>스텁의 인터셉터 중 <b>채널에 가장 가까운 자리</b>에 둔다. 바깥 인터셉터가 헤더를 한 번만 붙이게 하려는 것이다.
 */
@Slf4j
class StartFailureClientInterceptor implements ClientInterceptor {

    @Override
    public <ReqT, RespT> ClientCall<ReqT, RespT> interceptCall(MethodDescriptor<ReqT, RespT> method,
                                                               CallOptions callOptions,
                                                               Channel next) {
        return new ForwardingClientCall<>() {
            private ClientCall<ReqT, RespT> call = next.newCall(method, callOptions);

            @Override
            protected ClientCall<ReqT, RespT> delegate() {
                return call;
            }

            @Override
            public void start(Listener<RespT> listener, Metadata headers) {
                try {
                    call.start(listener, headers);
                    return;
                } catch (RuntimeException e) {
                    log.warn("gRPC 호출을 시작하지 못해 다시 건다 - {}: {}", method.getBareMethodName(), e.toString());
                }
                try {
                    call = next.newCall(method, callOptions);
                    call.start(listener, headers);
                } catch (RuntimeException e) {
                    // 스텁은 이 뒤에도 request·sendMessage·halfClose 를 부른다. 시작 못 한 호출은 그때 또 예외를 던진다.
                    call = new ClosedCall<>();
                    listener.onClose(Status.UNAVAILABLE.withDescription("호출을 시작하지 못했다: " + e.getMessage()).withCause(e),
                            new Metadata());
                }
            }
        };
    }

    /** 이미 끝난 호출 — 무엇을 불러도 아무 일도 하지 않는다. */
    private static final class ClosedCall<ReqT, RespT> extends ClientCall<ReqT, RespT> {
        @Override
        public void start(Listener<RespT> listener, Metadata headers) {
        }

        @Override
        public void request(int numMessages) {
        }

        @Override
        public void cancel(String message, Throwable cause) {
        }

        @Override
        public void halfClose() {
        }

        @Override
        public void sendMessage(ReqT message) {
        }
    }
}
