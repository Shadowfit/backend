package com.shadowfit.support;

import java.util.function.Supplier;

/** 콜백 처리의 결과(값 또는 예외)를 받아 검증한다. */
public interface RpcReply<T> {
    void onNext(T value);

    void onError(Throwable t);

    void onCompleted();

    static <T> void deliver(Supplier<T> call, RpcReply<T> reply) {
        T value;
        try {
            value = call.get();
        } catch (RuntimeException e) {
            reply.onError(e);
            return;
        }
        reply.onNext(value);
        reply.onCompleted();
    }
}
