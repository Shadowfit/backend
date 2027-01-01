package com.shadowfit.service.recordquestion;

import com.shadowfit.dto.recordquestion.RecordAnswerDto;
import com.shadowfit.global.error.BusinessException;
import com.shadowfit.global.error.ErrorCode;
import com.shadowfit.global.security.ratelimit.FixedWindowCounter;
import com.shadowfit.service.llm.LlmBudgetExceededException;
import com.shadowfit.service.llm.LlmGateway;
import com.shadowfit.service.llm.LlmRejectedException;
import com.shadowfit.service.llm.LlmTransportException;
import com.shadowfit.service.recordquestion.RecordQuestionPrompt.Choice;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 내 기록에 묻기 (#1684, docs/decisions/record-question.md). 기본은 꺼짐 — 질문이 LLM 회사로 나가기 때문에, 켜기 전에
 * 처리방침과 #1513 의 결정이 먼저다.
 *
 * <p>회원 번호는 로그인 정보에서만 온다. 모델의 답에서는 도구와 기간 이름만 읽는다. 질문 글은 저장하지도 로그에 적지도 않는다.
 */
@Slf4j
@Service
public class RecordQuestionService {

    private static final String USE_CASE = "record-question";

    private final LlmGateway llm;
    private final RecordAnswers answers;
    private final Clock clock;
    private final boolean switchedOn;
    private final int perMemberDaily;
    /** 서버 메모리에 센다 — 재시작하면 처음부터다. 서비스 전체 상한은 DB 에 있다(LlmBudget). */
    private final FixedWindowCounter asked = new FixedWindowCounter((int) Duration.ofDays(1).toSeconds(), 100_000);

    public RecordQuestionService(LlmGateway llm, RecordAnswers answers, Clock clock,
                                 @Value("${record-question.enabled:false}") boolean switchedOn,
                                 /* Claude 선택(사용자 미확정) */
                                 @Value("${record-question.per-member-daily:10}") int perMemberDaily) {
        this.llm = llm;
        this.answers = answers;
        this.clock = clock;
        this.switchedOn = switchedOn;
        this.perMemberDaily = perMemberDaily;
    }

    public boolean isEnabled() {
        return switchedOn && llm.isEnabled();
    }

    public RecordAnswerDto ask(Long memberId, String question) {
        if (!isEnabled()) {
            throw new BusinessException(ErrorCode.RECORD_QUESTION_UNAVAILABLE);
        }
        if (RecordQuestionPrompt.mentionsHealth(question)) {
            return refuse(QuestionTool.HEALTH);
        }
        if (!asked.tryAcquire(String.valueOf(memberId), perMemberDaily)) {
            throw new BusinessException(ErrorCode.RECORD_QUESTION_LIMIT_EXCEEDED);
        }
        Choice choice = choose(question);
        if (choice.tool().refusal != null) {
            return refuse(choice.tool());
        }
        return new RecordAnswerDto(true, answers.answer(memberId, choice.tool(), choice.period(), LocalDate.now(clock)));
    }

    private Choice choose(String question) {
        try {
            return RecordQuestionPrompt.parse(llm.generate(USE_CASE, RecordQuestionPrompt.request(question)).text())
                    .orElseThrow(() -> new LlmRejectedException("정해진 도구·기간이 아닌 답"));
        } catch (LlmTransportException | LlmRejectedException | LlmBudgetExceededException e) {
            // 예외 글에는 업체가 돌려준 본문이 들어갈 수 있어 종류만 남긴다.
            log.warn("기록 질문에 답하지 못함 — {}", e.getClass().getSimpleName());
            throw new BusinessException(ErrorCode.RECORD_QUESTION_UNAVAILABLE);
        }
    }

    private static RecordAnswerDto refuse(QuestionTool reason) {
        return new RecordAnswerDto(false, reason.refusal);
    }
}
