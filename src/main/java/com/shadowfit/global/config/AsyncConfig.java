package com.shadowfit.global.config;

import com.shadowfit.global.observability.CorrelationIds;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.task.ThreadPoolTaskExecutorBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.TaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.ThreadPoolExecutor;

/**
 * {@code @Async} 스레드 경계에서 MDC(correlation id)를 잃지 않도록 TaskDecorator를 심는다.
 *
 * <p>MDC는 ThreadLocal이라 {@code @Async}로 워커 스레드에 넘어가는 순간 그냥 사라진다. 이 프로젝트의
 * {@code @Async} 지점은 {@code AnalysisRequestSender.send}(AI 분석 요청)와
 * {@code PoseDataCleanupService}(회원 탈퇴 후처리) — 둘 다 실패 시 추적이 가장 필요한 자리다.
 *
 * <p>#582 — Boot가 자동 구성하는 {@code applicationTaskExecutor}는 {@code @Lazy} 빈이라, 컨텍스트
 * 리프레시 시점 Micrometer 스냅샷에서 빠지고 이후 {@code @Async} 호출로 깨어나도 다시 관찰 대상에
 * 안 들어간다. 그래서 {@code ThreadPoolTaskExecutorCustomizer}(자동구성 빈에 얹는 방식) 대신, Boot가
 * 제공하는 {@link ThreadPoolTaskExecutorBuilder}(= {@code spring.task.execution.*} 설정을 그대로
 * 반영)로 같은 이름의 빈을 여기서 직접(non-lazy) 정의한다 — 풀 설정·기본값은 그대로 유지된다.
 *
 * <p>참고: {@code SchedulerConfig.taskScheduler}는 직접 {@code new}로 만드는 빈이라 이 TaskDecorator가
 * 적용되지 않는다. 스케줄러는 애초에 물려받을 요청 id가 없어 각 tick이 스스로 cid를 발급한다
 * ({@code CorrelationIds.startTask}).
 *
 * <p><b>큐 상한과 넘칠 때(문서 38 D6, 2026-12-02 결정).</b> 풀 크기·큐 상한은 {@code spring.task.execution.pool.*}
 * (application.yml)가 정하고, 큐가 차면 {@link ThreadPoolExecutor.CallerRunsPolicy} — 작업을 제출한 스레드가 직접 돈다.
 * 거절(Abort)이면 운동 시작이 «분석 요청이 안 나간 세션» 으로 남고, 버리기(Discard)면 조용히 같은 일이 난다.
 * CallerRuns 는 유실이 없고, 제출한 쪽(운동 시작 요청)이 느려지는 것이 곧 역압이다.
 * 그 일이 얼마나 자주 나는지 {@value #CALLER_RUNS_METRIC} 카운터로 센다 — 0 이 아니면 풀이나 AI 쪽이 모자란 것이다.
 */
@Slf4j
@Configuration
public class AsyncConfig {

    public static final String MAIL_EXECUTOR = "mailTaskExecutor";
    static final String CALLER_RUNS_METRIC = "shadowfit.async.caller_runs";

    @Bean(name = "applicationTaskExecutor")
    public TaskExecutor applicationTaskExecutor(ThreadPoolTaskExecutorBuilder builder, MeterRegistry meterRegistry) {
        ThreadPoolTaskExecutor executor = builder.taskDecorator(CorrelationIds::wrap).build();
        executor.setRejectedExecutionHandler(countingCallerRuns(
                Counter.builder(CALLER_RUNS_METRIC)
                        .description("@Async 큐가 차서 제출한 스레드가 직접 실행한 횟수(문서 38 D6)")
                        .tag("name", "applicationTaskExecutor")
                        .register(meterRegistry)));
        return executor;
    }

    /**
     * 메일 전용 풀(#1479). 메일 서버가 답하지 않으면 한 통이 제한 시간(10초)까지 스레드를 붙잡는데, 위 풀을 같이 쓰면
     * 8통만으로 운동 시작의 분석 요청이 그만큼 늦어진다.
     *
     * <p>Claude 선택(사용자 미확정): 스레드 2개·대기 100통. 넘치면 버리고 기록한다 — 요청 스레드가 대신 보내면 응답 시간으로
     * 가입 여부가 드러난다({@code PasswordResetMailer}). 사용자는 «다시 받기» 로 이어 간다.
     */
    @Bean(name = MAIL_EXECUTOR)
    public TaskExecutor mailTaskExecutor(ThreadPoolTaskExecutorBuilder builder) {
        ThreadPoolTaskExecutor executor = builder.corePoolSize(2).maxPoolSize(2).queueCapacity(100)
                .threadNamePrefix("mail-").taskDecorator(CorrelationIds::wrap).build();
        executor.setRejectedExecutionHandler((task, pool) -> log.error("메일 대기열이 가득 차 한 통을 버렸다"));
        return executor;
    }

    /** CallerRuns 에 횟수 세기를 얹는다. 풀이 이미 닫혔으면(종료 중) CallerRuns 와 같이 버린다 — 그때 세지 않는다. */
    static RejectedExecutionHandler countingCallerRuns(Counter counter) {
        ThreadPoolExecutor.CallerRunsPolicy callerRuns = new ThreadPoolExecutor.CallerRunsPolicy();
        return (task, pool) -> {
            if (!pool.isShutdown()) {
                counter.increment();
            }
            callerRuns.rejectedExecution(task, pool);
        };
    }
}
