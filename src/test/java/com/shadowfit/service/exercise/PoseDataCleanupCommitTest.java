package com.shadowfit.service.exercise;

import com.shadowfit.repository.exercise.PoseDataRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;

import java.util.List;

import static com.shadowfit.service.exercise.PoseDataCleanupService.CHUNK_ROWS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("탈퇴 좌표 삭제는 500행마다 따로 커밋한다 (#1361)")
class PoseDataCleanupCommitTest {

    private final PoseDataRepository repository = mock(PoseDataRepository.class);
    private final PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
    private final PoseDataCleanupService service = new PoseDataCleanupService(repository, txManager);

    @Test
    @DisplayName("한 세션이 500행을 넘으면 나눠 지우고, 빈자리를 잠그지 않는 격리 수준을 쓴다")
    void commitsPerChunk() {
        when(repository.deleteChunkBySessionId(1L, CHUNK_ROWS)).thenReturn(CHUNK_ROWS, CHUNK_ROWS, 0);
        when(repository.deleteChunkBySessionId(2L, CHUNK_ROWS)).thenReturn(3);

        service.cleanupBySessionIds(List.of(1L, 2L));

        ArgumentCaptor<TransactionDefinition> tx = ArgumentCaptor.forClass(TransactionDefinition.class);
        verify(txManager, times(4)).getTransaction(tx.capture());
        assertThat(tx.getAllValues()).allMatch(d -> d.getIsolationLevel() == TransactionDefinition.ISOLATION_READ_COMMITTED);
        verify(txManager, times(4)).commit(any());
    }

    @Test
    @DisplayName("중간에 실패하면 앞에서 지운 것은 남기고 예외를 올려 다시 시도하게 한다")
    void failureIsRaisedAfterEarlierCommits() {
        when(repository.deleteChunkBySessionId(2L, CHUNK_ROWS)).thenThrow(new IllegalStateException("db down"));

        assertThatThrownBy(() -> service.cleanupBySessionIds(List.of(1L, 2L, 3L))).isInstanceOf(IllegalStateException.class);

        verify(txManager, times(1)).commit(any());
        verify(txManager, times(1)).rollback(any());
        verify(repository, never()).deleteChunkBySessionId(3L, CHUNK_ROWS);
    }
}
