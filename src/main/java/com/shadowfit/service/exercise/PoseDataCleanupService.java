package com.shadowfit.service.exercise;

import com.shadowfit.repository.exercise.PoseDataRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;

/**
 * pose_data는 파티셔닝(TTL 만료 시 DROP PARTITION) 적용을 위해 FK(ON DELETE CASCADE)를
 * 제거했다 — MySQL/InnoDB가 FK 걸린 테이블의 파티셔닝을 지원하지 않기 때문
 * (docs/decisions/pose-data-partition-fk-tradeoff.md).
 *
 * 그래서 회원 탈퇴로 세션이 사라져도 pose_data는 더 이상 DB가 자동으로 지워주지 않는다.
 * 이 서비스가 그 대체다. 예전에는 탈퇴 커밋 직후 {@code @Async} 로 한 번 불렀고 실패해도 재시도가 없었다.
 * 지금은 <b>동기</b>이고, 아웃박스 이벤트({@code PURGE_MEMBER_DATA}, {@code MemberPurgeService})가 발행기에서 부른다 —
 * 실패하면 예외가 올라가 발행기가 재시도한다(개인정보보호법 제21조 "지체없이" 파기 요건 대응). 같은 id 로 두 번 불러도 안전하다.
 *
 * <p><b>{@value #CHUNK_ROWS}행마다 따로 커밋한다</b>(#1361). 한 번에 지우면 기록이 많은 회원이 탈퇴할 때 다른 회원의 좌표 저장이
 * 수십 초 늦어졌다. 중간에 실패하면 앞에서 지운 행은 그대로 지워져 있고, 재시도가 나머지를 지운다.
 * 측정: loadtest/results/member-purge-impact-2027-01-01
 */
@Slf4j
@Service
public class PoseDataCleanupService {

    /** 잰 값은 500 과 «세션 하나(1,800행)» 둘뿐이고, 500 이 저장을 덜 늦췄다. Claude 선택(사용자 미확정). */
    static final int CHUNK_ROWS = 500;

    private final PoseDataRepository poseDataRepository;
    private final TransactionTemplate perChunk;

    public PoseDataCleanupService(PoseDataRepository poseDataRepository, PlatformTransactionManager txManager) {
        this.poseDataRepository = poseDataRepository;
        this.perChunk = new TransactionTemplate(txManager);
        // 기본값(REPEATABLE READ)은 지운 행 옆의 빈자리까지 잠가, 바로 다음 번호로 시작한 세션의 저장을 기다리게 할 수 있다
        this.perChunk.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    /** 트랜잭션 밖에서 부른다 — 안에서 부르면 모두 그 트랜잭션에 묶여 나눈 뜻이 없어진다. */
    public void cleanupBySessionIds(List<Long> sessionIds) {
        if (sessionIds == null || sessionIds.isEmpty()) {
            return;
        }
        for (Long sessionId : sessionIds) {
            int deleted;
            do {
                deleted = perChunk.execute(tx -> poseDataRepository.deleteChunkBySessionId(sessionId, CHUNK_ROWS));
            } while (deleted == CHUNK_ROWS);
        }
        log.info("회원 탈퇴에 따른 pose_data 정리 완료 - 세션 {}개", sessionIds.size());
    }
}
