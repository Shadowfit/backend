package com.shadowfit.service.exercise;

import com.shadowfit.dto.admin.AdminSessionDeliveryDto;
import com.shadowfit.dto.admin.AdminSessionDeliveryDto.LostRep;
import com.shadowfit.dto.exercises.session.EndSessionRequestDto;
import com.shadowfit.grpc.DeliveryCounts;
import com.shadowfit.grpc.PoseDataBatchRequest;
import com.shadowfit.grpc.PoseDataRequest;
import com.shadowfit.grpc.SessionCompleteRequest;
import com.shadowfit.model.exercise.Category;
import com.shadowfit.model.exercise.DeliveryResult;
import com.shadowfit.model.exercise.DeliveryStage;
import com.shadowfit.model.exercise.Exercise;
import com.shadowfit.model.exercise.Session;
import com.shadowfit.model.exercise.SessionDelivery;
import com.shadowfit.model.exercise.Status;
import com.shadowfit.model.member.Member;
import com.shadowfit.model.member.SelectedPersona;
import com.shadowfit.model.member.UserRole;
import com.shadowfit.repository.exercise.CategoryRepository;
import com.shadowfit.repository.exercise.ExercisesRepository;
import com.shadowfit.repository.exercise.SessionDeliveryRepository;
import com.shadowfit.repository.exercise.SessionRepository;
import com.shadowfit.repository.member.MemberRepository;
import com.shadowfit.service.dispatch.OutboxPublisher;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/** 구간마다 하나씩 일부러 잃게 하고, 그 구간으로 잡히는지 본다(#1454). */
@SpringBootTest
@Transactional
@DisplayName("세션의 단계별 전달 수 비교")
class SessionDeliveryIntegrationTest {

    @Autowired private ExerciseGrpcService grpcService;
    @Autowired private SessionService sessionService;
    @Autowired private SessionDeliveryService sessionDeliveryService;
    @Autowired private SessionDeliveryRepository deliveryRepository;
    @Autowired private SessionRepository sessionRepository;
    @Autowired private MemberRepository memberRepository;
    @Autowired private ExercisesRepository exercisesRepository;
    @Autowired private CategoryRepository categoryRepository;
    @MockitoBean private OutboxPublisher outboxPublisher;

    private Member member;
    private Session session;

    @BeforeEach
    void setUp() {
        member = memberRepository.saveAndFlush(Member.builder()
                .email("delivery@test.com").username("delivery").password("dummy")
                .selectedPersona(SelectedPersona.BEGINNER).role(UserRole.USER).build());
        Category category = categoryRepository.save(Category.builder().name("LOWER").build());
        Exercise exercise = exercisesRepository.saveAndFlush(Exercise.builder()
                .name("스쿼트").category(category).expectedDurationMinutes(15).analysisSupported(true).build());
        session = sessionRepository.saveAndFlush(Session.builder()
                .member(member).exercise(exercise).startTime(LocalDateTime.now().minusMinutes(10))
                .status(Status.IN_PROGRESS).build());
    }

    private void saveReps(int... reps) {
        for (int rep : reps) {
            grpcService.savePoseDataBatch(PoseDataBatchRequest.newBuilder().setSessionId(session.getId())
                    .addPoseData(PoseDataRequest.newBuilder().setRepNumber(rep).setTimestampSec(rep)
                            .setSyncRate(80).setJointCoordinates("[]").setSmoothedKneeAngle(90)).build(), mock(StreamObserver.class));
        }
    }

    private void end(EndSessionRequestDto counts) {
        sessionService.endSession(session.getId(), member.getId(), counts);
    }

    private SessionDelivery complete(int totalReps, DeliveryCounts counts) {
        SessionCompleteRequest.Builder request = SessionCompleteRequest.newBuilder()
                .setSessionId(session.getId()).setTotalReps(totalReps);
        if (counts != null) {
            request.setDelivery(counts);
        }
        grpcService.completeAnalysis(request.build(), mock(StreamObserver.class));
        return deliveryRepository.findById(session.getId()).orElseThrow();
    }

    private static DeliveryCounts.Builder ai(int framesReceived) {
        return DeliveryCounts.newBuilder().setFramesReceived(framesReceived).setFramesJudged(framesReceived - 10)
                .setFramesWhole(true).setFirstRepNumber(1);
    }

    @Test
    @DisplayName("정상 — 일부러 버린 프레임과 끝낼 때 보내던 묶음은 잃은 것으로 보지 않는다")
    void nothingLost() {
        saveReps(1, 2, 3);
        end(new EndSessionRequestDto(300, 4, 5));

        SessionDelivery d = complete(3, ai(291).build());

        assertThat(d.getResult()).isEqualTo(DeliveryResult.OK);
        assertThat(d.getFramesLost()).isZero();
        assertThat(d.getRepsLostToBackend()).isZero();
        assertThat(d.getRepsLostToDb()).isZero();
        assertThat(d.getLostReps()).isNull();
    }

    @Test
    @DisplayName("휴대폰→AI — 앱이 만든 수보다 AI 가 덜 받았다")
    void lostBeforeAi() {
        saveReps(1, 2);
        end(new EndSessionRequestDto(300, 4, 0));

        SessionDelivery d = complete(2, ai(266).build());

        assertThat(d.getResult()).isEqualTo(DeliveryResult.LOST);
        assertThat(d.getFramesLost()).isEqualTo(30);
        assertThat(d.getRepsLostToBackend()).isZero();
        assertThat(d.getRepsLostToDb()).isZero();
    }

    @Test
    @DisplayName("AI→백엔드와 백엔드→DB — 답을 못 받은 2회와, 답은 왔는데 저장 안 된 4회를 각각 찾는다. 뒤늦게 저장된 5회는 잃은 것이 아니다")
    void lostAfterAi() {
        saveReps(1, 3, 5);
        end(new EndSessionRequestDto(300, 0, 0));

        SessionDelivery d = complete(5, ai(300).addRepsNoAnswer(2).addRepsNoAnswer(5).build());

        assertThat(d.getResult()).isEqualTo(DeliveryResult.LOST);
        assertThat(d.getFramesLost()).isZero();
        assertThat(d.getRepsLostToBackend()).isEqualTo(1);
        assertThat(d.getRepsLostToDb()).isEqualTo(1);

        AdminSessionDeliveryDto summary = sessionDeliveryService.summary(7);
        assertThat(summary.recent()).filteredOn(s -> s.sessionId().equals(session.getId())).singleElement()
                .satisfies(s -> assertThat(s.lostReps()).containsExactly(
                        new LostRep(2, DeliveryStage.AI_TO_BACKEND), new LostRep(4, DeliveryStage.BACKEND_TO_DB)));
        assertThat(summary.aiToBackend()).isEqualTo(1);
        assertThat(summary.backendToDb()).isEqualTo(1);
        assertThat(summary.phoneToAi()).isZero();
    }

    @Test
    @DisplayName("옛 앱·옛 AI·이어한 세션은 «모름» — 이어하기 전에 빠진 회차는 구간을 모른다고 적는다")
    void unknown() {
        saveReps(1, 2);
        end(null);
        assertThat(complete(2, null).getResult()).isEqualTo(DeliveryResult.UNKNOWN);

        session = sessionRepository.saveAndFlush(Session.builder().member(member).exercise(session.getExercise())
                .startTime(LocalDateTime.now().minusMinutes(5)).status(Status.IN_PROGRESS).build());
        saveReps(1, 3);
        end(new EndSessionRequestDto(300, 0, 0));
        SessionDelivery reattached = complete(3, ai(10).setFramesWhole(false).setFirstRepNumber(3).build());
        assertThat(reattached.getFramesLost()).isNull();
        assertThat(reattached.getLostReps()).isEqualTo("2:UNKNOWN");
        assertThat(reattached.getResult()).isEqualTo(DeliveryResult.LOST);
    }

    @Test
    @DisplayName("말이 안 되는 숫자는 버리고 종료는 그대로 된다")
    void brokenCounts() {
        for (EndSessionRequestDto broken : List.of(new EndSessionRequestDto(-1, 0, 0),
                new EndSessionRequestDto(10, 20, 0), new EndSessionRequestDto(10, null, 0))) {
            assertThat(broken.usable()).isFalse();
        }
        end(new EndSessionRequestDto(10, 20, 0));
        assertThat(sessionRepository.findById(session.getId()).orElseThrow().getEndTime()).isNotNull();
        assertThat(deliveryRepository.findById(session.getId())).isEmpty();
    }
}
