package com.shadowfit.global.rpc;

/** 내부 호출의 실패. 보내는 쪽에서는 상대가 돌려준 결과, 받는 쪽에서는 돌려줄 결과다. */
public class RpcException extends RuntimeException {

    private final transient RpcStatus status;
    private final String description;

    public RpcException(RpcStatus status, String description) {
        super(status.name() + ": " + description);
        this.status = status;
        this.description = description;
    }

    public RpcException(RpcStatus status, String description, Throwable cause) {
        super(status.name() + ": " + description, cause);
        this.status = status;
        this.description = description;
    }

    public RpcStatus status() {
        return status;
    }

    public String description() {
        return description;
    }
}
