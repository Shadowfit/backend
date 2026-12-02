package com.shadowfit.service.admin;

import com.shadowfit.dto.admin.AdminOutboxFailedDto;
import com.shadowfit.dto.common.PageResponse;
import com.shadowfit.global.error.BusinessException;
import com.shadowfit.global.error.ErrorCode;
import com.shadowfit.model.outbox.OutboxEvent;
import com.shadowfit.model.outbox.OutboxEventType;
import com.shadowfit.model.outbox.OutboxStatus;
import com.shadowfit.repository.outbox.OutboxEventRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 실패한 아웃박스 — 관리자 목록·재전송 (문서 38 D2). */
@SpringBootTest
@DisplayName("관리자 아웃박스 — FAILED 목록과 재전송(D2)")
class AdminOutboxServiceTest {

    @Autowired private AdminOutboxService service;
    @Autowired private OutboxEventRepository repo;

    @BeforeEach
    void clean() {
        repo.deleteAll();
    }

    private OutboxEvent failed(OutboxEventType type, String lastError) {
        OutboxEvent e = OutboxEvent.builder()
                .aggregateType(OutboxEvent.AGGREGATE_TYPE_SESSION).aggregateId(42L).eventType(type)
                .payload("{\"sessionId\":42}").status(OutboxStatus.FAILED).retryCount(5).lastError(lastError).build();
        return repo.saveAndFlush(e);
    }

    @Test
    @DisplayName("FAILED 만, 최근 것부터, 실패 원인과 재전송 가능 여부를 싣는다")
    void listsFailedNewestFirst() {
        OutboxEvent a = failed(OutboxEventType.STOP_ANALYSIS, "StatusRuntimeException: UNAVAILABLE");
        OutboxEvent b = failed(OutboxEventType.GENERATE_WEEKLY_REPORT, "dispatch → RETRY");
        repo.saveAndFlush(OutboxEvent.stopAnalysis(7L, null)); // PENDING — 목록에 안 나온다

        PageResponse<AdminOutboxFailedDto> page = service.listFailed(null, 0, 20);

        assertThat(page.content()).extracting(AdminOutboxFailedDto::id).containsExactly(b.getId(), a.getId());
        AdminOutboxFailedDto stop = page.content().get(1);
        assertThat(stop.lastError()).isEqualTo("StatusRuntimeException: UNAVAILABLE");
        assertThat(stop.requeueable()).isTrue();
        assertThat(page.content().get(0).requeueable()).as("주간 리포트는 이미 템플릿으로 대체돼 다시 보내지 않는다").isFalse();

        assertThat(service.listFailed(OutboxEventType.STOP_ANALYSIS, 0, 20).content())
                .extracting(AdminOutboxFailedDto::id).containsExactly(a.getId());
    }

    @Test
    @DisplayName("다시 보내면 PENDING·재시도 0 으로 되돌리고, 누가 언제 했는지 남긴다 — 실패 원인은 지우지 않는다")
    void requeueResetsAndAudits() {
        OutboxEvent e = failed(OutboxEventType.STOP_ANALYSIS, "원인");

        service.requeue(e.getId(), "admin@shadowfit.test");

        OutboxEvent after = repo.findById(e.getId()).orElseThrow();
        assertThat(after.getStatus()).isEqualTo(OutboxStatus.PENDING);
        assertThat(after.getRetryCount()).isZero();
        assertThat(after.getNextRetryAt()).isNull();
        assertThat(after.getRequeueCount()).isEqualTo(1);
        assertThat(after.getLastRequeuedBy()).isEqualTo("admin@shadowfit.test");
        assertThat(after.getLastRequeuedAt()).isNotNull();
        assertThat(after.getLastError()).isEqualTo("원인");
    }

    @Test
    @DisplayName("FAILED 가 아니거나(이미 다시 보냄) 대상이 아닌 종류면 409, 없으면 404")
    void rejections() {
        OutboxEvent e = failed(OutboxEventType.STOP_ANALYSIS, null);
        service.requeue(e.getId(), "a@x");

        assertThatThrownBy(() -> service.requeue(e.getId(), "a@x"))
                .isInstanceOf(BusinessException.class)
                .extracting(t -> ((BusinessException) t).getErrorCode()).isEqualTo(ErrorCode.OUTBOX_NOT_REQUEUEABLE);

        OutboxEvent weekly = failed(OutboxEventType.GENERATE_WEEKLY_REPORT, null);
        assertThatThrownBy(() -> service.requeue(weekly.getId(), "a@x"))
                .extracting(t -> ((BusinessException) t).getErrorCode()).isEqualTo(ErrorCode.OUTBOX_NOT_REQUEUEABLE);
        assertThat(repo.findById(weekly.getId()).orElseThrow().getStatus()).isEqualTo(OutboxStatus.FAILED);

        assertThatThrownBy(() -> service.requeue(999_999L, "a@x"))
                .extracting(t -> ((BusinessException) t).getErrorCode()).isEqualTo(ErrorCode.OUTBOX_EVENT_NOT_FOUND);
    }

    @Test
    @DisplayName("두 관리자가 동시에 눌러도 한 번만 반영된다")
    void concurrentRequeueAppliesOnce() throws Exception {
        OutboxEvent e = failed(OutboxEventType.STOP_ANALYSIS, null);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Callable<Boolean> press = () -> {
                try {
                    service.requeue(e.getId(), "a@x");
                    return true;
                } catch (BusinessException ex) {
                    return false;
                }
            };
            List<Future<Boolean>> results = pool.invokeAll(List.of(press, press));
            long ok = results.stream().filter(f -> {
                try {
                    return f.get();
                } catch (Exception ex) {
                    throw new RuntimeException(ex);
                }
            }).count();
            assertThat(ok).isEqualTo(1);
            assertThat(repo.findById(e.getId()).orElseThrow().getRequeueCount()).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }
}
