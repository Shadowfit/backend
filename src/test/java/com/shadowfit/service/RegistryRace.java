package com.shadowfit.service;

import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** 두 작업을 같은 순간에 시작시킨다. 경합은 확률이라 부르는 쪽이 여러 번 되풀이한다. */
public final class RegistryRace implements AutoCloseable {

    private final ExecutorService pool = Executors.newFixedThreadPool(2);
    private final CyclicBarrier start = new CyclicBarrier(2);

    public void run(Runnable a, Runnable b) throws Exception {
        Future<?> first = pool.submit(() -> startTogether(a));
        Future<?> second = pool.submit(() -> startTogether(b));
        first.get(10, TimeUnit.SECONDS);
        second.get(10, TimeUnit.SECONDS);
    }

    private Void startTogether(Runnable action) throws Exception {
        start.await(10, TimeUnit.SECONDS);
        action.run();
        return null;
    }

    @Override
    public void close() {
        pool.shutdownNow();
    }
}
