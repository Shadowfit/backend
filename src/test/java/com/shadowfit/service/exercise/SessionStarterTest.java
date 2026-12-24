package com.shadowfit.service.exercise;

import com.shadowfit.dto.exercises.VideoRequestDto;
import com.shadowfit.service.exercise.ExerciseAnalysisService.StartedSession;
import com.shadowfit.global.error.BusinessException;
import com.shadowfit.global.error.ErrorCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;

import java.sql.SQLException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("세션 시작 재시도 — 교착만, 정해진 횟수까지")
class SessionStarterTest {

    private final ExerciseAnalysisService analysis = mock(ExerciseAnalysisService.class);
    private final SessionStarter starter = new SessionStarter(analysis);
    private final VideoRequestDto dto = VideoRequestDto.builder().exerciseId(1L).build();
    private final StartedSession started = new StartedSession(7L, "n", null, 0, 10, null, 80.0, 60.0);

    @Test
    @DisplayName("교착이 두 번 나도 세 번째에 성공하면 그 결과를 돌려준다")
    void retriesDeadlock() {
        when(analysis.startAnalysis(dto, 1L)).thenThrow(lockFailure(1213)).thenThrow(lockFailure(1213)).thenReturn(started);

        assertThat(starter.start(dto, 1L)).isSameAs(started);
    }

    @Test
    @DisplayName("교착이 계속되면 정해진 횟수 뒤에 그대로 던진다")
    void givesUp() {
        when(analysis.startAnalysis(dto, 1L)).thenThrow(lockFailure(1213));

        assertThatThrownBy(() -> starter.start(dto, 1L)).isInstanceOf(CannotAcquireLockException.class);
        verify(analysis, times(SessionStarter.MAX_RETRIES + 1)).startAnalysis(dto, 1L);
    }

    @Test
    @DisplayName("잠금 대기 시간 초과와 업무 오류는 다시 시도하지 않는다")
    void doesNotRetryOthers() {
        when(analysis.startAnalysis(dto, 1L)).thenThrow(lockFailure(1205));
        when(analysis.startAnalysis(dto, 2L)).thenThrow(new BusinessException(ErrorCode.SESSION_ALREADY_IN_PROGRESS));

        assertThatThrownBy(() -> starter.start(dto, 1L)).isInstanceOf(CannotAcquireLockException.class);
        assertThatThrownBy(() -> starter.start(dto, 2L)).isInstanceOf(BusinessException.class);
        verify(analysis, times(1)).startAnalysis(dto, 1L);
        verify(analysis, times(1)).startAnalysis(dto, 2L);
    }

    private static CannotAcquireLockException lockFailure(int mysqlCode) {
        return new CannotAcquireLockException("lock", new SQLException("lock", "40001", mysqlCode));
    }
}
