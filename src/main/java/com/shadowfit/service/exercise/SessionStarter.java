package com.shadowfit.service.exercise;

import com.shadowfit.dto.exercises.VideoRequestDto;
import com.shadowfit.service.exercise.ExerciseAnalysisService.StartedSession;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Component;

import java.sql.SQLException;

/**
 * 세션 시작을 교착(MySQL 1213)에 한해 다시 시도한다.
 *
 * <p><b>무엇이 났나 (2026-12-25, 전체 스택 검사의 {@code POST /exercises/sessions} 500).</b> 같은 회원의 직전 세션이 끝나는 순간에
 * 새로 시작하면 두 트랜잭션이 잠그는 순서가 반대다.
 * <ul>
 *   <li>직전 세션을 FAILED 로 바꾸는 UPDATE: 세션 인덱스(member_id, status) → 회원 행(외래키 확인)</li>
 *   <li>새 시작: 회원 행({@code FOR UPDATE}) → 같은 세션 인덱스(활성 세션 확인)</li>
 * </ul>
 *
 * <p><b>왜 별도 빈인가.</b> 교착은 트랜잭션을 통째로 되돌리므로 {@code startAnalysis} 의 {@code @Transactional} 바깥에서 다시 불러야 한다.
 * 이 클래스에 {@code @Transactional} 을 붙이거나 다른 트랜잭션 안에서 부르면 재시도가 듣지 않는다.
 * AI 호출은 커밋 뒤에 나가므로 되돌려진 시도가 AI 에 닿는 일은 없다.
 *
 * <p>⚠️ Claude 선택(사용자 미확정, 2026-12-25): 최대 2번, 간격 없이 다시 시도한다. 부딪히는 상대가 같은 회원의 직전 세션 하나라
 * 교착이 풀리면 상대는 곧 커밋하고, 다음 시도는 회원 행에서 그 커밋을 기다린다. 서로 다른 회원끼리의 교착은 격리 수준으로 따로 막았다(#1238).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SessionStarter {

    static final int MAX_RETRIES = 2;
    private static final int MYSQL_DEADLOCK = 1213;

    private final ExerciseAnalysisService analysisService;

    public StartedSession start(VideoRequestDto dto, Long memberId) {
        for (int retry = 0; ; retry++) {
            try {
                return analysisService.startAnalysis(dto, memberId);
            } catch (PessimisticLockingFailureException e) {
                if (retry >= MAX_RETRIES || !isDeadlock(e)) {
                    throw e;
                }
                log.warn("세션 시작이 교착으로 되돌려져 다시 시도한다 ({}/{})", retry + 1, MAX_RETRIES);
            }
        }
    }

    /** 잠금 대기 시간 초과(1205)도 같은 Spring 예외로 온다. 이미 오래 기다린 요청이라 다시 시도하지 않는다. */
    private static boolean isDeadlock(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof SQLException sql && sql.getErrorCode() == MYSQL_DEADLOCK) {
                return true;
            }
        }
        return false;
    }
}
