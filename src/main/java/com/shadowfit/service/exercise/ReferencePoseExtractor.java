package com.shadowfit.service.exercise;

import com.shadowfit.global.error.BusinessException;
import com.shadowfit.global.error.ErrorCode;
import com.shadowfit.global.observability.CorrelationIds;
import com.shadowfit.grpc.ExtractRequest;
import com.shadowfit.grpc.ExtractResponse;
import com.shadowfit.model.exercise.Exercise;
import com.shadowfit.repository.exercise.ExercisesRepository;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.StreamObserver;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.concurrent.TimeUnit;

/** 관리자가 올린 기준 영상에서 좌표를 뽑으라고 AI 에 요청한다. 운동 세션과는 무관하다. */
@Service
@RequiredArgsConstructor
@Slf4j
public class ReferencePoseExtractor {

    private final ExercisesRepository exercisesRepository;
    // 기준 좌표 추출 접수 실패를 종목 행에 남긴다(V34) — gRPC 콜백 스레드에서 부르므로 별도 빈(트랜잭션 프록시)이어야 한다.
    private final ReferenceExtractionStatusService referenceExtractionStatusService;
    private final AiWorkers aiWorkers;

    /**
     * 이 운동의 추출 요청이 갈 AI 채널의 서킷이 닫혀 있나(호출 가능한가).
     *
     * <p>mp4 업로드가 파일·DB 를 건드리기 <b>전에</b> 묻는다(2026-09-17 confirm ㄴ) — 서킷이 열려 있으면
     * {@link #extract} 가 조용히 스킵하므로, 미리 안 물으면 «저장은 됐는데 추출은 안 된»
     * 상태가 202 뒤에 숨는다. {@code tryAcquirePermission} 이 아니라 상태를 보는 이유는 HALF_OPEN 에서
     * 허가를 소비하면 실제 호출 없이 돌려줘야 해서다.
     */
    public boolean isAiReachable(long routingKey) {
        return aiWorkers.isReachable(routingKey);
    }

    /**
     * [STEP 1: 기준 데이터 등록]
     * 기준 영상에서 AI 가 스켈레톤 좌표를 추출하도록 요청한다 — 관리자용.
     *
     * <p>{@code videoSource} 는 proto 필드 이름이 {@code youtube_url} 이지만 <b>AI 컨테이너가 열 수 있는
     * 파일 경로</b>다. AI 가 http(s) 는 거부한다(유튜브 다운로드는 ToS 미결정,
     * {@code exercise_servicer.py ExtractReferenceData} · youtube-coordinate-harvest.md §4-2). 관리자 mp4
     * 업로드({@link ReferenceVideoService})가 공유 볼륨에 쓴 경로를 여기로 넘긴다.
     */
    public void extract(Long exerciseId, String videoSource) {

        // 캐시된 조회를 쓰지 않는 이유는 ReferenceVideoService.upload 와 같다.
        Exercise exercise = exercisesRepository.findById(exerciseId)
                .orElseThrow(() -> new BusinessException(ErrorCode.EXERCISE_NOT_FOUND));

        if (videoSource == null || videoSource.isEmpty()) {
            log.error("전달된 기준 영상 경로가 없습니다.");
            throw new BusinessException(ErrorCode.INVALID_INPUT_VALUE);
        }

        ExtractRequest request = ExtractRequest.newBuilder()
                .setExerciseId(exerciseId)
                .setYoutubeUrl(videoSource) // 필드 이름만 youtube_url — 의미는 컨테이너 안 파일 경로
                // 종목 코드(V25) — 기준 영상 분절에 어느 분석기를 쓸지. 코드 없는 종목은 빈 문자열(proto3 «없음»).
                .setExerciseCode(SessionTargets.codeOrEmpty(exercise))
                .build();

        log.info("FastAPI에게 기준 좌표 추출 요청 전송 - 운동 ID: {}", exerciseId);

        CircuitBreaker cb = aiWorkers.circuitBreaker(exerciseId);
        if (!cb.tryAcquirePermission()) {
            log.warn("AI 서버 서킷브레이커 OPEN — 기준 좌표 추출 요청 스킵 (운동 ID: {})", exerciseId);
            // 업로드는 서킷을 미리 묻지만(isAiReachable) 그 사이에 열릴 수 있다 — «추출 중» 으로 남겨 두면
            // 관리자는 10분 뒤에야 실패를 안다.
            recordExtractionFailure(exerciseId, "AI 서버가 응답하지 않아 추출을 요청하지 못했어요. 잠시 후 영상을 다시 올려주세요.");
            return;
        }
        long callStart = System.nanoTime();

        // preserving(): 아래 콜백들은 gRPC 이벤트 루프 스레드에서 실행돼 호출자 MDC가 없다.
        // 감싸지 않으면 정작 실패 로그(onError)에 correlation id 가 안 붙는다.
        //
        // 라우팅 키로 sessionId 가 아니라 exerciseId 를 쓴다 — 실수가 아니다. 이 호출은
        // 세션과 무관한 관리자용 배치 작업(기준 영상에서 좌표 추출)이라 AI 프로세스 상태
        // (검출기·세션 레지스트리)를 전혀 안 쓴다. 즉 스티키가 필요 없어 아무 채널이나
        // 골라도 되고, exerciseId 는 그저 «어느 채널이든 결정적으로 고르는» 용도다.
        aiWorkers.asyncStub(exerciseId).extractReferenceData(request, CorrelationIds.preserving(new StreamObserver<ExtractResponse>() {
            @Override
            public void onNext(ExtractResponse value) {
                // 응답은 «접수» 다 — 추출·저장은 AI 가 끝낸 뒤 역호출(saveReferencePoses)로 온다.
                // success=false 는 AI 가 시작조차 못 했다는 뜻(원격 URL·파일 없음)이라, 서킷엔 성공으로
                // 세되(상대는 멀쩡하다) 로그는 ERROR 로 남긴다. 이게 안 남으면 «202 받았는데 좌표가
                // 안 바뀜» 을 추적할 단서가 Spring 쪽엔 하나도 없다.
                cb.onSuccess(System.nanoTime() - callStart, TimeUnit.NANOSECONDS);
                if (value.getSuccess()) {
                    log.info("FastAPI 추출 접수 응답 수신 - 운동 ID: {}", value.getExerciseId());
                } else {
                    log.error("FastAPI 가 기준 좌표 추출을 거부 - 운동 ID: {}, source: {} "
                            + "(공유 볼륨 마운트·REFERENCE_VIDEO_AI_DIR 확인)", value.getExerciseId(), videoSource);
                    // 접수 거부는 역호출이 안 온다 — 여기서 닫지 않으면 관리자 화면이 «추출 중» 에 머문다(V34).
                    recordExtractionFailure(exerciseId, "AI 서버가 영상 파일을 찾지 못했어요 (공유 볼륨 확인).");
                }
            }
            @Override
            public void onError(Throwable t) {
                cb.onError(System.nanoTime() - callStart, TimeUnit.NANOSECONDS, t);
                log.error("좌표 추출 gRPC 통신 장애: {}", t.getMessage());
                recordExtractionFailure(exerciseId, "AI 서버와 통신하지 못했어요: " + shortReason(t));
            }
            @Override
            public void onCompleted() {
                log.info("좌표 추출 gRPC 요청 완료");
            }
        }));
    }

    /**
     * 기준 좌표 추출 접수 실패를 종목 행에 남긴다(V34). gRPC 콜백 스레드에서도 불리므로 <b>예외를 절대 밖으로 내보내지
     * 않는다</b> — 새면 gRPC 이벤트 루프가 그 예외를 삼키고 로그만 어지럽힌다. 기록에 실패해도 관리자 화면은 10분 뒤
     * «응답 없음» 으로 FAILED 를 보게 되므로(AdminExerciseService 의 stale 규칙) 경고로 충분하다.
     */
    private void recordExtractionFailure(Long exerciseId, String reason) {
        try {
            referenceExtractionStatusService.markFailed(exerciseId, reason);
        } catch (RuntimeException e) {
            log.warn("기준 좌표 등록 실패 기록 자체가 실패 - 운동 ID: {}, 사유: {} ({}: {})",
                    exerciseId, reason, e.getClass().getSimpleName(), e.getMessage());
        }
    }

    /** 관리자에게 보일 통신 실패 사유 — gRPC 상태 코드(+설명)만, 길면 자른다. */
    private static String shortReason(Throwable t) {
        String reason;
        if (t instanceof StatusRuntimeException e) {
            String desc = e.getStatus().getDescription();
            reason = e.getStatus().getCode().name() + (desc == null || desc.isBlank() ? "" : " — " + desc);
        } else {
            reason = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
        }
        return reason.length() > 200 ? reason.substring(0, 200) : reason;
    }
}
