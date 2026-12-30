package com.shadowfit.global.rpc;

/** Spring ↔ AI 내부 호출의 결과 분류. 이름은 `X-Rpc-Status` 헤더에 그대로 실린다(ai-server {@code app/grpc/transport.py} 와 같은 표). */
public enum RpcStatus {
    INVALID_ARGUMENT(400),
    UNAUTHENTICATED(401),
    PERMISSION_DENIED(403),
    NOT_FOUND(404),
    ABORTED(409),
    FAILED_PRECONDITION(412),
    RESOURCE_EXHAUSTED(429),
    CANCELLED(499),
    INTERNAL(500),
    UNIMPLEMENTED(501),
    UNAVAILABLE(503),
    DEADLINE_EXCEEDED(504);

    private final int httpStatus;

    RpcStatus(int httpStatus) {
        this.httpStatus = httpStatus;
    }

    public int httpStatus() {
        return httpStatus;
    }
}
