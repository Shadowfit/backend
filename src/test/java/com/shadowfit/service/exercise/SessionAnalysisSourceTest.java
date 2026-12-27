package com.shadowfit.service.exercise;

import com.shadowfit.service.dispatch.OutboxPublisher;
import com.shadowfit.grpc.AnalysisSource;
import com.shadowfit.grpc.SessionCompleteRequest;
import com.shadowfit.model.exercise.Category;
import com.shadowfit.model.exercise.Exercise;
import com.shadowfit.model.exercise.Session;
import com.shadowfit.model.exercise.Status;
import com.shadowfit.model.member.Member;
import com.shadowfit.model.member.SelectedPersona;
import com.shadowfit.model.member.UserRole;
import com.shadowfit.repository.exercise.CategoryRepository;
import com.shadowfit.repository.exercise.ExercisesRepository;
import com.shadowfit.repository.exercise.SessionRepository;
import com.shadowfit.repository.member.MemberRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 완료 통보의 프레임 입력 방식·관절 모델 (V43, 2026-12-10, 온디바이스 설계 §6).
 *
 * <p>지키는 것: ① SERVER·DEVICE 가 저장된다 ② 모름·모르는 값은 null ③ 관절 모델은 DEVICE 일 때만, 이름 모양이 맞을 때만
 * ④ 멱등 재전송이 첫 기록을 안 덮는다 ⑤ 측정 안 된 세션에도 남긴다.
 */
@SpringBootTest
@Transactional
@DisplayName("세션 입력 방식(V43) 테스트")
class SessionAnalysisSourceTest {

    @Autowired private SessionCompletionTx sessionCompletionTx;
    @Autowired private SessionRepository sessionRepository;
    @Autowired private MemberRepository memberRepository;
    @Autowired private ExercisesRepository exercisesRepository;
    @Autowired private CategoryRepository categoryRepository;
    // 발행기가 테스트 도중 돌면 검증이 흔들린다 (SessionMeasurementStatusTest 와 같은 이유).
    @MockitoBean private OutboxPublisher outboxPublisher;

    private Member member;
    private Exercise exercise;

    @BeforeEach
    void setUp() {
        member = memberRepository.saveAndFlush(Member.builder()
                .email("analysis-source@test.com").username("u").password("dummy")
                .selectedPersona(SelectedPersona.BEGINNER).role(UserRole.USER).build());
        Category category = categoryRepository.save(Category.builder().name("LOWER").build());
        exercise = exercisesRepository.saveAndFlush(Exercise.builder()
                .name("스쿼트").category(category).expectedDurationMinutes(15)
                .analysisSupported(true).build());
    }

    private Session inProgress() {
        return sessionRepository.saveAndFlush(Session.builder()
                .member(member).exercise(exercise)
                .startTime(LocalDateTime.now().minusMinutes(5))
                .status(Status.IN_PROGRESS).build());
    }

    private Session complete(Session session, SessionCompleteRequest.Builder request) {
        sessionCompletionTx.applyComplete(
                AiCallbackMapper.toCompletion(request.setSessionId(session.getId()).build()));
        sessionRepository.flush();
        return sessionRepository.findById(session.getId()).orElseThrow();
    }

    @Test
    @DisplayName("DEVICE — 입력 방식과 관절 모델이 저장된다")
    void device_storesSourceAndModel() {
        Session done = complete(inProgress(), SessionCompleteRequest.newBuilder().setTotalReps(5)
                .setAnalysisSource(AnalysisSource.ANALYSIS_SOURCE_DEVICE).setPoseModel("blazepose_full"));

        assertThat(done.getAnalysisSource()).isEqualTo(com.shadowfit.model.exercise.AnalysisSource.DEVICE);
        assertThat(done.getPoseModel()).isEqualTo("blazepose_full");
    }

    @Test
    @DisplayName("SERVER — 입력 방식만 남고, 관절 모델은 보내도 남기지 않는다(서버 모델은 AI 가 아는 값이다)")
    void server_storesSourceOnly() {
        Session done = complete(inProgress(), SessionCompleteRequest.newBuilder().setTotalReps(5)
                .setAnalysisSource(AnalysisSource.ANALYSIS_SOURCE_SERVER).setPoseModel("blazepose_full"));

        assertThat(done.getAnalysisSource()).isEqualTo(com.shadowfit.model.exercise.AnalysisSource.SERVER);
        assertThat(done.getPoseModel()).isNull();
    }

    @Test
    @DisplayName("이 필드를 모르는 구버전 AI(기본값 0)·모르는 값은 null — 어느 쪽으로도 잘못 넣지 않는다")
    void unknown_isNull() {
        Session old = complete(inProgress(), SessionCompleteRequest.newBuilder().setTotalReps(5));
        assertThat(old.getAnalysisSource()).isNull();
        assertThat(old.getPoseModel()).isNull();

        Session future = complete(inProgress(), SessionCompleteRequest.newBuilder().setTotalReps(5)
                .setAnalysisSourceValue(99).setPoseModel("blazepose_full"));
        assertThat(future.getAnalysisSource()).isNull();
        assertThat(future.getPoseModel()).isNull();
    }

    @Test
    @DisplayName("관절 모델 이름 모양이 이상하면 버린다 — 입력 방식은 남긴다")
    void malformedModel_isDropped() {
        Session done = complete(inProgress(), SessionCompleteRequest.newBuilder().setTotalReps(5)
                .setAnalysisSource(AnalysisSource.ANALYSIS_SOURCE_DEVICE).setPoseModel("<script>"));

        assertThat(done.getAnalysisSource()).isEqualTo(com.shadowfit.model.exercise.AnalysisSource.DEVICE);
        assertThat(done.getPoseModel()).isNull();
    }

    @Test
    @DisplayName("측정 안 된 세션(0회)에도 남긴다 — 어느 입력에서 측정이 안 됐는지도 지표다")
    void unmeasuredSession_stillRecordsSource() {
        Session done = complete(inProgress(), SessionCompleteRequest.newBuilder().setTotalReps(0)
                .setMeasurementStatus(com.shadowfit.grpc.MeasurementStatus.MEASUREMENT_NO_POSE)
                .setAnalysisSource(AnalysisSource.ANALYSIS_SOURCE_DEVICE).setPoseModel("blazepose_lite"));

        assertThat(done.getMeasurementStatus()).isNotNull();
        assertThat(done.getAnalysisSource()).isEqualTo(com.shadowfit.model.exercise.AnalysisSource.DEVICE);
        assertThat(done.getPoseModel()).isEqualTo("blazepose_lite");
    }

    @Test
    @DisplayName("판정 규칙(V56) — 온 값이 저장되고, 안 보내는 구버전 AI·이상한 모양은 null 이다")
    void judgementRule_isStoredOrNull() {
        assertThat(complete(inProgress(), SessionCompleteRequest.newBuilder().setTotalReps(5).setJudgementRule("r1-82.5-60"))
                .getJudgementRule()).isEqualTo("r1-82.5-60");
        assertThat(complete(inProgress(), SessionCompleteRequest.newBuilder().setTotalReps(5)).getJudgementRule()).isNull();
        for (String bad : new String[]{"r1,80", "<script>", "r1", "r1-80", "r".repeat(40) + "-80-60"}) {
            assertThat(complete(inProgress(), SessionCompleteRequest.newBuilder().setTotalReps(5).setJudgementRule(bad))
                    .getJudgementRule()).as(bad).isNull();
        }
    }

    @Test
    @DisplayName("멱등 재전송이 첫 완료의 기록을 덮어쓰지 않는다")
    void retransmission_doesNotOverwrite() {
        Session session = inProgress();
        complete(session, SessionCompleteRequest.newBuilder().setTotalReps(5)
                .setAnalysisSource(AnalysisSource.ANALYSIS_SOURCE_DEVICE).setPoseModel("blazepose_full").setJudgementRule("r1-80-60"));

        Session again = complete(session, SessionCompleteRequest.newBuilder().setTotalReps(5)
                .setAnalysisSource(AnalysisSource.ANALYSIS_SOURCE_SERVER).setJudgementRule("r2-80-60"));

        assertThat(again.getJudgementRule()).isEqualTo("r1-80-60");
        assertThat(again.getAnalysisSource()).isEqualTo(com.shadowfit.model.exercise.AnalysisSource.DEVICE);
        assertThat(again.getPoseModel()).isEqualTo("blazepose_full");
    }
}
