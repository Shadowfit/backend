package com.shadowfit.global.rpc;

public final class RpcHeaders {
    public static final String CONTENT_TYPE = "application/x-protobuf";
    public static final String STATUS = "X-Rpc-Status";
    /** 호출자가 기다리는 시간(ms). */
    public static final String DEADLINE_MS = "X-Rpc-Deadline-Ms";
    /** ai-nginx 가 워커를 고르는 값. 프레임 경로와 같은 헤더다. */
    public static final String AI_WORKER = "X-AI-Worker";

    private RpcHeaders() {
    }
}
