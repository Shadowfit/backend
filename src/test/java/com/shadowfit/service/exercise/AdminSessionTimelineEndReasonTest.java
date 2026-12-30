package com.shadowfit.service.exercise;

import com.shadowfit.dto.admin.AdminSessionTimelineDto.EndReason;
import com.shadowfit.model.exercise.Session;
import com.shadowfit.model.exercise.Status;
import com.shadowfit.model.outbox.OutboxEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("운동 시간표의 종료 이유 — 남은 기록으로 말할 수 있는 것만 말한다 (#1508)")
class AdminSessionTimelineEndReasonTest {

    private static final LocalDateTime START = LocalDateTime.of(2026, 12, 30, 10, 0);
    private static final LocalDateTime END = START.plusMinutes(12);

    @Test
    void reasons() {
        assertThat(reason(session(Status.IN_PROGRESS, null, null), null, true)).isEqualTo(EndReason.NOT_ENDED);
        assertThat(reason(session(Status.IN_PROGRESS, END, null), null, true)).as("눌렀고 결과를 기다린다").isEqualTo(EndReason.USER);
        assertThat(reason(session(Status.COMPLETED, END, END), stop("ab12", END), true)).isEqualTo(EndReason.USER);
        assertThat(reason(session(Status.COMPLETED, END, END), stop("timeout-sweep-1", END), true))
                .as("시간 초과 뒤 늦은 결과로 완료돼도 끝난 이유는 시간 초과다").isEqualTo(EndReason.TIMEOUT);
        assertThat(reason(session(Status.FAILED, START, null), stop("ab12", START), true)).as("시작 실패").isEqualTo(EndReason.SERVER_ERROR);
        assertThat(reason(session(Status.FAILED, END, null), stop("ab12", END.minusMinutes(5)), true))
                .as("눌렀는데 결과가 끝내 안 왔다").isEqualTo(EndReason.USER);
        assertThat(reason(session(Status.FAILED, START, null), null, true)).as("AI 서버가 막혀 시작도 못 했다").isEqualTo(EndReason.SERVER_ERROR);
        assertThat(reason(session(Status.FAILED, END, null), null, false)).as("통보가 지워진 옛 운동").isEqualTo(EndReason.UNKNOWN);
        assertThat(reason(session(Status.COMPLETED, END, END), null, true)).isEqualTo(EndReason.UNKNOWN);
    }

    private static EndReason reason(Session s, OutboxEvent stop, boolean kept) {
        return AdminSessionTimelineService.endReason(s, stop, kept);
    }

    private static Session session(Status status, LocalDateTime end, LocalDateTime lastActive) {
        return Session.builder().startTime(START).endTime(end).lastActiveAt(lastActive).status(status).build();
    }

    private static OutboxEvent stop(String cid, LocalDateTime at) {
        return OutboxEvent.builder().correlationId(cid).createdAt(at).build();
    }
}
