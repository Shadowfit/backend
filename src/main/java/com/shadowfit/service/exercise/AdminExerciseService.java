package com.shadowfit.service.exercise;

import com.shadowfit.service.admin.AdminChangeService;
import com.shadowfit.service.report.ReferenceDepth;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import com.shadowfit.dto.admin.AdminExerciseDetailDto;
import com.shadowfit.dto.admin.AdminExerciseListItemDto;
import com.shadowfit.dto.admin.AdminExerciseSearchCondition;
import com.shadowfit.dto.admin.AdminExerciseSortKey;
import com.shadowfit.dto.admin.AdminReferencePosesDto;
import com.shadowfit.dto.admin.AdminReferenceSummaryDto;
import com.shadowfit.dto.admin.ExerciseCreateDto;
import com.shadowfit.dto.admin.ExerciseThresholdResponseDto;
import com.shadowfit.dto.admin.ExerciseUpdateDto;
import com.shadowfit.dto.admin.ThresholdUpdateDto;
import com.shadowfit.dto.common.PageResponse;
import com.shadowfit.global.error.BusinessException;
import com.shadowfit.global.error.ErrorCode;
import com.shadowfit.model.exercise.Category;
import com.shadowfit.model.exercise.Exercise;
import com.shadowfit.model.exercise.ExerciseReference;
import com.shadowfit.repository.exercise.CategoryRepository;
import com.shadowfit.repository.exercise.ExerciseQueryRepository;
import com.shadowfit.repository.exercise.ExerciseReferenceRepository;
import com.shadowfit.repository.exercise.ExercisesRepository;
import com.shadowfit.repository.exercise.SessionRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Caching;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.StringUtils;

import java.util.function.Consumer;
import java.time.Clock;

@Slf4j
@Service
@RequiredArgsConstructor
public class AdminExerciseService {

    /** 페이지 크기 상한. 없으면 size=1000000 한 방으로 전체를 긁어갈 수 있다 (AdminMemberService 와 동일). */
    public static final int MAX_PAGE_SIZE = 100;
    public static final int DEFAULT_PAGE_SIZE = 20;

    private final ExercisesRepository exercisesRepository;
    private final ExerciseQueryRepository exerciseQueryRepository;
    private final SessionRepository sessionRepository;
    private final ExerciseReferenceRepository exerciseReferenceRepository;
    private final CategoryRepository categoryRepository;
    private final ObjectMapper objectMapper;
    private final AdminChangeService adminChangeService; // 판정에 영향을 주는 변경의 이력(#1474)
    private final Clock clock; // «지금» 의 기준 — ClockConfig 빈(#640)

    // ─── 조회 ──────────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public PageResponse<AdminExerciseListItemDto> searchExercises(
            AdminExerciseSearchCondition condition,
            AdminExerciseSortKey sortKey,
            boolean ascending,
            int page,
            int size
    ) {
        int safeSize = normalizeSize(size);
        int safePage = PageResponse.safePage(page, safeSize);
        return exerciseQueryRepository.searchForAdmin(condition, sortKey, ascending, safePage, safeSize);
    }

    /**
     * 운동 상세.
     *
     * <p>캐시된 {@code findByIdCached} 가 아니라 {@code findById} 를 쓴다. 관리자 상세는 방금
     * 수정한 값을 확인하는 자리라 최대 1시간 낡은 값을 보여주면 "저장이 안 됐다"로 읽힌다.
     */
    @Transactional(readOnly = true)
    public AdminExerciseDetailDto getExercise(Long exerciseId) {
        return AdminExerciseDetailDto.fromEntity(findOrThrow(exerciseId));
    }

    // ─── 등록 ──────────────────────────────────────────────────────────────────────

    /**
     * 운동 종목 등록.
     *
     * <p><b>{@code analysisSupported} 는 서버가 {@code false} 로 고정한다</b> — 엔티티 기본값을
     * 그대로 쓰고 DTO 에 받는 자리를 두지 않는다({@link ExerciseCreateDto} 주석). 판정 기준 한 쌍도
     * 같은 이유로 기본값(정석 80 / 위험 60)에서 시작한다.
     *
     * <p>캐시 무효화가 없는 것은 의도다 — 새 id 는 {@code exercises} 캐시에 있을 수 없다.
     */
    @Transactional
    public AdminExerciseDetailDto createExercise(ExerciseCreateDto dto) {
        validateJsonOrThrow(dto.targetJoints());
        rejectDuplicateCode(dto.code(), null);

        Category category = findCategoryOrThrow(dto.categoryId());

        Exercise exercise = Exercise.builder()
                .name(dto.name())
                .code(dto.code())
                .category(category)
                .description(dto.description())
                .preferredUrl(dto.preferredUrl())
                .targetJoints(dto.targetJoints())
                .build();

        // 생략되면 엔티티의 @Builder.Default(15)가 그대로 남는다. 빌더에 null 을 넘기면 기본값을
        // 덮어써 NOT NULL 위반이 되므로, 값이 있을 때만 설정한다.
        exercise.applyExpectedDuration(dto.expectedDurationMinutes());

        Exercise saved = flushOrCodeDuplication(() -> exercisesRepository.saveAndFlush(exercise), dto.code());
        log.info("운동 종목 등록: id={}, name={}, code={}, category={} (analysisSupported=false 고정)",
                saved.getId(), saved.getName(), saved.getCode(), category.getName());

        return AdminExerciseDetailDto.fromEntity(saved);
    }

    // ─── 수정 ──────────────────────────────────────────────────────────────────────

    /**
     * 운동 종목 수정 — 보낸 필드만 갱신한다({@link ExerciseUpdateDto} 주석).
     *
     * <p>{@code findByIdForUpdate}(캐시 미적용) 유지 — 캐시된 {@code findByIdCached} 는 detached 엔티티를
     * 반환해 아래 setter 가 dirty-checking 에 안 잡히고 <b>조용히 무시된다</b>.
     * {@code updateThresholds} 와 같은 이유이고, 같은 이유로 {@code @CacheEvict} 도 함께 건다.
     */
    @Transactional
    @CacheEvict(cacheNames = "exercises", key = "#exerciseId")
    public AdminExerciseDetailDto updateExercise(Long exerciseId, ExerciseUpdateDto dto) {
        // 빈 문자열은 «비우기» 라 JSON 검사 대상이 아니다. 안 보낸 것(null)은 그대로 둔다.
        if (dto.targetJoints() != null && !dto.targetJoints().isBlank()) {
            validateJsonOrThrow(dto.targetJoints());
        }

        Exercise exercise = findForUpdateOrThrow(exerciseId);

        // name·category 는 DB NOT NULL 이라 "안 보내는 것"은 허용하고 "보낸 값이 빈 것"만 막는다.
        // 이 검증은 엔티티가 아니라 서비스 몫이다(applyUpdate 의 null 체크와 성격이 다르다).
        if (dto.name() != null && !StringUtils.hasText(dto.name())) {
            throw new BusinessException(ErrorCode.INVALID_INPUT_VALUE);
        }

        // categoryId 가 안 왔으면(null) 카테고리를 안 바꾼다 — applyUpdate 의 null=유지 규약과
        // 같은 자리라, 여기서 조회를 건너뛴다(조회 자체가 categoryId 필수인 findCategoryOrThrow
        // 를 안 타야 "생략 = 유지"가 성립한다).
        Category category = dto.categoryId() == null ? null : findCategoryOrThrow(dto.categoryId());

        exercise.applyUpdate(dto.name(), category, dto.description(),
                dto.preferredUrl(), dto.targetJoints(), dto.expectedDurationMinutes());
        if (applyCodeChange(exercise, dto.code())) {
            // dirty-checking 은 커밋 때 flush 하는데, 그때 터지는 UNIQUE 위반은 이 메서드 밖이라 잡을 수 없다.
            // 코드가 바뀐 경우만 여기서 flush 해 경합을 W018 로 접는다.
            flushOrCodeDuplication(() -> { exercisesRepository.flush(); return exercise; }, dto.code());
        }

        log.info("운동 종목 수정: id={}, name={}", exerciseId, exercise.getName());
        return AdminExerciseDetailDto.fromEntity(exercise);
    }

    /**
     * 업로드된 기준 영상 경로를 행에 붙인다 — mp4 업로드 흐름의 <b>트랜잭션 구간</b>이다
     * ({@link ReferenceVideoService#upload} 가 앞뒤를 맡는다).
     *
     * <p>여기엔 파일 I/O 도 gRPC 도 없다. 커밋 뒤에 해야 할 일(AI 에 추출 요청, 이전 파일 삭제)은 호출자가
     * {@code afterCommit} 으로 넘기고, 이 메서드는 그것을 {@code TransactionSynchronization.afterCommit}
     * 에 건다 — {@code ExerciseAnalysisService.startAnalysis} 와 같은 패턴이다. 트랜잭션 안에서 발사하면
     * ① 커넥션을 쥔 채 네트워크를 기다리고 ② 롤백돼도 AI 는 이미 추출을 시작해 되돌아온 콜백이
     * 없는 경로로 정답지를 덮는다.
     *
     * <p>{@code findByIdForUpdate}(캐시 미적용)·{@code @CacheEvict} 는 {@link #updateExercise} 와 같은 이유다.
     *
     * @param afterCommit 커밋 <b>뒤에</b> 이전 경로(없으면 null)를 받아 실행된다. 롤백되면 안 불린다
     */
    @Transactional
    @CacheEvict(cacheNames = "exercises", key = "#exerciseId")
    public AdminExerciseDetailDto attachReferenceVideo(Long exerciseId, String relativePath,
                                                       Consumer<String> afterCommit) {
        Exercise exercise = findForUpdateOrThrow(exerciseId);
        rejectIfReferenceExists(exerciseId);
        String previous = exercise.attachReferenceVideo(relativePath);
        // 같은 트랜잭션에서 «추출 중» 으로 바꾼다 — 커밋 뒤 AI 의 역호출(PoseDataService.saveReferencePoses)이나
        // 접수 실패(ReferenceExtractionStatusService)가 READY/FAILED 로 닫는다. 롤백되면 상태도 같이 안 바뀐다.
        exercise.markReferenceExtracting();

        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                afterCommit.accept(previous);
            }
        });

        adminChangeService.record(exerciseId, exercise.getName(), "기준 영상", previous == null ? "없음" : "이전 영상", "새 영상");
        log.info("기준 영상 경로 갱신: exerciseId={}, {} -> {}", exerciseId, previous, relativePath);
        return AdminExerciseDetailDto.fromEntity(exercise);
    }

    /**
     * 싱크로율 판정 기준 한 쌍(정석 good · 위험 warn, V34)을 바꾼다. 신규 세션부터 적용된다 — 세션 시작 때
     * AnalyzeRequest 로 AI 에 실려 가고 앱 응답에도 같이 나간다(진행 중 세션의 AI 상태는 시작 때 값을 쓴다).
     *
     * <p>{@code findByIdForUpdate}(캐시 미적용) 유지 — 캐시된 {@code findByIdCached} 는 detached 엔티티를 반환해 아래 변경이
     * dirty-checking 에 안 잡히고 조용히 무시된다. {@code @CacheEvict} 는 세션 시작 경로({@code findByIdCached})가
     * 새 값을 바로 보게 하려는 것이다 — 없으면 최대 1시간 동안 옛 기준으로 채점된다.
     */
    @Transactional
    @CacheEvict(cacheNames = "exercises", key = "#exerciseId")
    public ExerciseThresholdResponseDto updateThresholds(Long exerciseId, ThresholdUpdateDto dto) {
        // 0 < warn < good ≤ 100. 두 값의 관계라 DTO 필드별 제약이 아니라 여기 한 곳에서 본다(ThresholdUpdateDto 주석).
        // good = 100 은 허용한다(«만점만 정석» 도 운영자가 고를 수 있는 선택이다).
        if (dto.warn().signum() <= 0
                || dto.warn().compareTo(dto.good()) >= 0
                || dto.good().compareTo(MAX_SYNC_THRESHOLD) > 0) {
            log.warn("판정 기준 거부 — 0 < warn < good ≤ 100 위반: exerciseId={}, good={}, warn={}",
                    exerciseId, dto.good(), dto.warn());
            throw new BusinessException(ErrorCode.INVALID_SYNC_THRESHOLDS);
        }

        Exercise exercise = exercisesRepository.findByIdForUpdate(exerciseId)
                .orElseThrow(() -> new BusinessException(ErrorCode.EXERCISE_NOT_FOUND));

        log.info("운동 {} 판정 기준 변경: good {} -> {}, warn {} -> {}", exerciseId,
                exercise.getSyncGoodThreshold(), dto.good(), exercise.getSyncWarnThreshold(), dto.warn());

        String before = thresholdsOf(exercise);
        exercise.updateThresholds(dto.good(), dto.warn());
        adminChangeService.record(exerciseId, exercise.getName(), "판정 기준(정석/위험)", before, thresholdsOf(exercise));

        return ExerciseThresholdResponseDto.fromEntity(exercise);
    }

    private static String thresholdsOf(Exercise e) {
        return e.getSyncGoodThreshold().stripTrailingZeros().toPlainString() + "/" + e.getSyncWarnThreshold().stripTrailingZeros().toPlainString();
    }

    private static final java.math.BigDecimal MAX_SYNC_THRESHOLD = new java.math.BigDecimal("100");

    // ─── 분석 활성화 ────────────────────────────────────────────────────────────────

    /**
     * AI 분석 활성화 여부 변경 — {@code exercises.analysis_supported}.
     *
     * <p>이 값이 {@code true} 가 되면 {@code SessionService.createSession} 의 W007 가드가 열려
     * <b>세션이 실제로 시작된다</b>. 그래서 등록·수정 DTO 에서 빼고 전용 경로로 분리했다
     * ({@link com.shadowfit.dto.admin.AnalysisSupportUpdateDto} 주석).
     *
     * <p><b>@CacheEvict 가 여기서는 선택이 아니다.</b> 이 플래그를 읽는 것이 바로
     * {@code SessionService.createSession} 의 {@code findByIdCached}
     * ({@code SessionService.java:107})다 — Caffeine {@code expireAfterWrite=1h} 라 evict 가
     * 없으면 <b>켜도 최대 1시간 동안 W007 로 계속 막히고, 꺼도 1시간 동안 계속 열린다.</b>
     * 뒤쪽이 특히 나쁘다.
     *
     * <h4>켤 때만 가드를 건다 — 필요조건 둘</h4>
     * <ol>
     *   <li>종목 코드({@code exercises.code})가 없으면 거부한다(W020). 코드는 ai-server 가 분석기를 고르는
     *       키라, 없으면 {@code StartAnalysis} 가 거절돼 세션마다 FAILED 가 된다(#147 ㄷ, {@code analyzer_registry.py}).</li>
     *   <li>기준 좌표({@code exercise_references})가 0건이면 거부한다(W012). 그것이 분석의 실제
     *       입력이고, 비어 있으면 ai-server 가 <b>경고만 하고 진행해</b> {@code sync_rate} 가 전부 0 이
     *       되기 때문이다({@code exercise_servicer.py} StartAnalysis 의 reference_angles 경고).</li>
     * </ol>
     * 끄는 방향은 안전하므로 가드가 없다.
     *
     * <h4>⚠️ 둘 다 필요조건이지 충분조건이 아니다</h4>
     * Spring 은 ai-server 에 «이 코드의 분석기가 있는가» 를 물을 RPC 가 없다(#147 ㄴ 미채택). 그래서 코드가
     * 있어도 분석기가 없으면 켜지고, 그 종목의 세션은 {@code StartAnalysis} 거절로 FAILED 가 된다 — 예전처럼
     * «스쿼트 기준으로 조용히 틀린 점수」 가 나오지는 않는다(그 하드코딩은 #147 로 제거됐다). 켜는 순간을
     * WARN 으로 남겨 «켰는데 세션이 계속 실패」 를 추적할 단서로 둔다.
     */
    @Transactional
    @CacheEvict(cacheNames = "exercises", key = "#exerciseId")
    public AdminExerciseDetailDto updateAnalysisSupport(Long exerciseId, boolean supported) {
        Exercise exercise = findForUpdateOrThrow(exerciseId);

        // 켤 때의 필요조건 둘 — 코드(어느 분석기인가)와 기준 좌표(무엇과 비교하나). 코드를 먼저 보는
        // 이유는 그것이 더 앞선 질문이라서다: 코드가 없으면 기준 좌표를 뽑을 분석기도 정해지지 않는다.
        if (supported && exercise.getCode() == null) {
            log.warn("분석 활성화 거부 — 종목 코드 없음: id={}, name={}", exerciseId, exercise.getName());
            throw new BusinessException(ErrorCode.EXERCISE_CODE_REQUIRED);
        }
        // 횟수만 세는 종목은 비교할 기준이 없다 — 좌표를 요구하면 영영 못 켠다.
        if (supported && !Boolean.TRUE.equals(exercise.getRepetitionOnly())
                && !exerciseReferenceRepository.existsByExerciseId(exerciseId)) {
            log.warn("분석 활성화 거부 — 기준 좌표 0건: id={}, name={}", exerciseId, exercise.getName());
            throw new BusinessException(ErrorCode.EXERCISE_ANALYSIS_ENABLE_BLOCKED);
        }

        boolean before = exercise.changeAnalysisSupport(supported);
        adminChangeService.record(exerciseId, exercise.getName(), "AI 분석", before ? "켬" : "끔", supported ? "켬" : "끔");

        if (supported && !before) {
            // 켜는 것만 WARN 이다. Spring 은 ai-server 에 이 코드의 분석기가 있는지 물을 수 없다 —
            // 없으면 StartAnalysis 가 거절돼 세션이 FAILED 로 닫힌다(#147 ㄷ, analyzer_registry.py).
            // «켰는데 세션이 계속 실패한다» 를 추적할 때 이 줄이 단서다.
            log.warn("분석 활성화: id={}, name={}, code={} — ai-server 에 이 코드의 분석기가 없으면 "
                    + "StartAnalysis 가 거절된다(analyzer_registry.py).",
                    exerciseId, exercise.getName(), exercise.getCode());
        } else {
            log.info("분석 활성화 여부 변경: id={}, name={}, {} -> {}",
                    exerciseId, exercise.getName(), before, supported);
        }

        return AdminExerciseDetailDto.fromEntity(exercise);
    }

    // ─── 삭제 ──────────────────────────────────────────────────────────────────────

    /**
     * 운동 종목 삭제 — <b>하드 삭제</b>. 세션 이력이 있으면 거부한다(W011).
     *
     * <p>딸린 데이터의 운명이 FK 정의에 따라 갈린다({@code V1__baseline.sql}):
     * <ul>
     *   <li>{@code exercise_references}(:83)·{@code exercise_feedback_templates}(:278) —
     *       {@code ON DELETE CASCADE} 라 <b>같이 지워진다</b>. 기준 좌표와 피드백 멘트는 종목에
     *       종속된 부속물이라 종목이 사라지면 의미가 없다</li>
     *   <li>{@code exercise_sessions}(:110) — CASCADE 가 <b>없다</b>. 회원의 운동 이력이라
     *       종목을 지운다고 없애도 되는 데이터가 아니다</li>
     * </ul>
     * 즉 "이력이 있으면 못 지운다"는 이 메서드가 새로 만든 규칙이 아니라 <b>스키마가 이미 내린
     * 결정</b>이고, 아래 가드는 그걸 500 대신 409 로 옮긴다.
     *
     * <p>⚠️ <b>검사와 삭제 사이 레이스가 남는다.</b> {@code exists} 가 false 를 준 직후 누군가
     * 그 종목으로 세션을 시작하면 DELETE 가 FK 제약에 걸린다. 그걸 막는 것이 아니라 <b>받아서
     * 같은 409 로 바꾼다</b> — 잠금으로 막으려면 종목 행을 잠근 채 세션 생성 경로 전체와
     * 직렬화해야 하는데, 그건 3행짜리 마스터 테이블 삭제가 살 비용이 아니다. 결과적으로
     * 사용자에게 보이는 답은 두 경로가 같다.
     *
     * <p>{@code DataIntegrityViolationException} 을 안 받으면 {@code GlobalExceptionHandler} 의
     * {@code Exception} 핸들러로 떨어져 <b>409 대신 500</b> 이 나간다 — 그 클래스의 버그가 이
     * 코드베이스에서 이미 세 번 있었다(403→500, 400→500, 404→500. 같은 파일 주석 참고).
     */
    @Transactional
    @CacheEvict(cacheNames = "exercises", key = "#exerciseId")
    public void deleteExercise(Long exerciseId) {
        Exercise exercise = findOrThrow(exerciseId);

        if (sessionRepository.existsByExerciseId(exerciseId)) {
            log.warn("운동 종목 삭제 거부 — 세션 이력 존재: id={}, name={}", exerciseId, exercise.getName());
            throw new BusinessException(ErrorCode.EXERCISE_DELETE_NOT_ALLOWED);
        }

        try {
            exercisesRepository.delete(exercise);
            // 제약 위반은 flush 시점에 터진다. 트랜잭션이 끝난 뒤 나면 이 try 를 빠져나간 뒤라
            // 여기서 잡을 수 없으므로 명시적으로 flush 해서 경계를 이 안으로 당긴다.
            exercisesRepository.flush();
        } catch (DataIntegrityViolationException e) {
            // 위 exists 검사와 여기 사이에 세션이 생긴 경우 (클래스 주석의 레이스).
            log.warn("운동 종목 삭제 실패 — 검사 후 참조가 생김: id={}", exerciseId, e);
            throw new BusinessException(ErrorCode.EXERCISE_DELETE_NOT_ALLOWED);
        }

        log.info("운동 종목 삭제: id={}, name={}", exerciseId, exercise.getName());
    }

    // ─── 공통 ──────────────────────────────────────────────────────────────────────

    // ─── 종목 코드 ──────────────────────────────────────────────────────────────────

    /**
     * 코드 중복 검사 — UNIQUE(uk_exercises_code) 가 어차피 막지만 500 대신 W018 로 이유를 준다
     * ({@code AdminCategoryService} 의 이름 중복과 같은 결). null 코드는 «분석기 없음» 이라 검사 대상이 아니다.
     *
     * <p>검사와 저장 사이의 레이스는 잠금으로 막지 않는다(삭제 경로의 판단과 같다) — 그때 UNIQUE 가 던지는
     * 위반은 {@link #flushOrCodeDuplication} 이 같은 W018 로 접는다. 사전 검사를 그래도 두는 이유는 정상 경로에서
     * INSERT 를 시도조차 안 하고 이유를 주기 위해서다.
     *
     * @param selfId 수정 중인 행의 id — 자기 코드를 다시 보내는 것은 중복이 아니다. 등록이면 null
     */
    private void rejectDuplicateCode(String code, Long selfId) {
        if (code == null) return;
        boolean taken = selfId == null
                ? exercisesRepository.existsByCode(code)
                : exercisesRepository.existsByCodeAndIdNot(code, selfId);
        if (taken) {
            log.warn("종목 코드 중복: code={}, selfId={}", code, selfId);
            throw new BusinessException(ErrorCode.EXERCISE_CODE_DUPLICATION);
        }
    }

    /**
     * 수정(PATCH) 의 코드 변경 — null 이면 «안 바꿈»({@link ExerciseUpdateDto} 규약), 같은 값이면 no-op.
     *
     * <p><b>분석이 켜진 종목은 거부한다(W019).</b> 코드는 ai-server 가 분석기를 고르는 키라, 켜진 채 바꾸면
     * 그 순간부터 시작되는 세션이 다른 분석기 기준으로 채점된다 — 그리고 «기준 좌표는 옛 종목 것» 인 상태다.
     * 끄고(세션 시작 차단) → 바꾸고 → 기준 영상을 다시 올려 → 켜는 순서를 강제한다.
     */
    private boolean applyCodeChange(Exercise exercise, String newCode) {
        if (newCode == null || newCode.equals(exercise.getCode())) return false;
        if (Boolean.TRUE.equals(exercise.getAnalysisSupported())) {
            log.warn("종목 코드 변경 거부 — 분석 활성 상태: id={}, {} -> {}", exercise.getId(), exercise.getCode(), newCode);
            throw new BusinessException(ErrorCode.EXERCISE_CODE_LOCKED);
        }
        rejectDuplicateCode(newCode, exercise.getId());
        log.info("종목 코드 변경: id={}, {} -> {}", exercise.getId(), exercise.getCode(), newCode);
        exercise.changeCode(newCode);
        return true;
    }

    /**
     * 저장/flush 를 실행하고, {@code uk_exercises_code} 위반만 W018 로 바꾼다 — 사전 검사와 INSERT 사이에 같은
     * 코드가 먼저 들어온 경합. 그 외 무결성 위반(FK·NOT NULL·JSON)은 클라 잘못이 아니라 서버 결함이 대부분이라
     * 그대로 던진다({@code MemberService.duplicationOf} 와 같은 규칙 — 이름을 확인한 제약만 4xx 로).
     *
     * <p>flush 를 여기서 하는 이유: 위반은 SQL 이 나갈 때 터지는데, 그 시점이 커밋이면 이 메서드 밖이라 잡을 수 없다.
     */
    private <T> T flushOrCodeDuplication(java.util.function.Supplier<T> action, String code) {
        try {
            return action.get();
        } catch (DataIntegrityViolationException e) {
            String constraint = (e.getCause() instanceof org.hibernate.exception.ConstraintViolationException cve)
                    ? cve.getConstraintName() : null;
            if (constraint != null && constraint.toLowerCase(java.util.Locale.ROOT).contains("uk_exercises_code")) {
                log.warn("종목 코드 경합 — 사전검사 후 선점됨: code={} (constraint={})", code, constraint);
                throw new BusinessException(ErrorCode.EXERCISE_CODE_DUPLICATION);
            }
            throw e;
        }
    }

    /**
     * 기준 좌표 직접 등록(3D 시범). 기준이 이미 있으면 거부한다(W024) — 채점의 잣대가 실수로 바뀌지 않게 한다.
     * 바꾸려면 {@link #deleteReferencePoses} 로 먼저 지운다. 영상 추출 경로도 같다.
     */
    @Transactional
    @Caching(evict = {
            @CacheEvict(cacheNames = "exerciseReferences", key = "#exerciseId"),
            // 등록 상태(READY)가 종목 행에 있다 — 캐시된 종목이 옛 상태를 들고 있지 않게
            @CacheEvict(cacheNames = "exercises", key = "#exerciseId")
    })
    public AdminReferenceSummaryDto replaceReferencePoses(Long exerciseId, AdminReferencePosesDto dto) {
        Exercise exercise = findForUpdateOrThrow(exerciseId);
        java.util.List<ExerciseReference> rows = new java.util.ArrayList<>(dto.frames().size());
        double previous = -1;
        for (AdminReferencePosesDto.Frame f : dto.frames()) {
            try {
                if (!objectMapper.readTree(f.jointCoordinates()).isArray()) {
                    throw new BusinessException(ErrorCode.INVALID_REFERENCE_POSES);
                }
            } catch (JacksonException e) {
                throw new BusinessException(ErrorCode.INVALID_REFERENCE_POSES);
            }
            if (f.timestampSec() < previous) {
                throw new BusinessException(ErrorCode.INVALID_REFERENCE_POSES);
            }
            previous = f.timestampSec();
            rows.add(ExerciseReference.builder()
                    .exercise(exercise)
                    .timestampSec(f.timestampSec())
                    .jointCoordinates(f.jointCoordinates())
                    .build());
        }
        rejectIfReferenceExists(exerciseId);
        exerciseReferenceRepository.saveAll(rows);
        // 직접 등록은 AI 를 거치지 않아 그 자리에서 끝난다 — 진행 중이던 영상 추출이 있었다면 이 등록이 최신이다.
        exercise.markReferenceReady();
        adminChangeService.record(exerciseId, exercise.getName(), "기준 동작", "이전 0장", "직접 등록 " + rows.size() + "장");
        log.info("운동 ID {} : 기준 좌표 {}개 직접 등록 (출처 {})", exerciseId, rows.size(), dto.source());
        return summarizeReference(rows, exercise);
    }

    /**
     * 기준 좌표 삭제. 분석이 켜진 종목은 거부한다(W025) — 기준이 비면 AI 가 세션을 거절하지 않고 싱크로율을 0으로 매긴다.
     * 종목 행을 잠그므로 «분석 켜기»({@link #updateAnalysisSupport})와 엇갈리지 않는다.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    @Caching(evict = {
            @CacheEvict(cacheNames = "exerciseReferences", key = "#exerciseId"),
            @CacheEvict(cacheNames = "exercises", key = "#exerciseId")
    })
    public void deleteReferencePoses(Long exerciseId) {
        Exercise exercise = findForUpdateOrThrow(exerciseId);
        if (Boolean.TRUE.equals(exercise.getAnalysisSupported())) {
            throw new BusinessException(ErrorCode.REFERENCE_DELETE_WHILE_SUPPORTED);
        }
        long removed = exerciseReferenceRepository.deleteByExerciseId(exerciseId);
        adminChangeService.record(exerciseId, exercise.getName(), "기준 동작", "이전 " + removed + "장", "삭제");
        log.info("운동 ID {} : 기준 좌표 {}개 삭제", exerciseId, removed);
    }

    /** 기준이 이미 있으면 거부한다(W024). 추출을 접수하기 전에 컨트롤러도 부른다. */
    public void rejectIfReferenceExists(Long exerciseId) {
        if (exerciseReferenceRepository.existsByExerciseId(exerciseId)) {
            throw new BusinessException(ErrorCode.REFERENCE_ALREADY_EXISTS);
        }
    }

    @Transactional(readOnly = true)
    public AdminReferenceSummaryDto referenceSummary(Long exerciseId) {
        Exercise exercise = findOrThrow(exerciseId);
        return summarizeReference(exerciseReferenceRepository.findUncachedByExerciseId(exerciseId), exercise);
    }

    /**
     * 추출 중(EXTRACTING) 이 이만큼 넘게 그대로면 조회 때 FAILED 로 보여준다 — AI 가 죽었거나 역호출이 유실된 것이다.
     * 저장값은 바꾸지 않는다(읽기 경로라서). 영상 추출은 보통 수십 초라 10분이면 «기다리면 된다» 가 아니다.
     */
    static final java.time.Duration REFERENCE_EXTRACTION_STALE_AFTER = java.time.Duration.ofMinutes(10);
    static final String REFERENCE_EXTRACTION_STALE_MESSAGE = "AI 응답이 10분 넘게 없어요. 영상을 다시 올려주세요.";

    /**
     * 기준 좌표 요약 — 프레임 수·출처·길이 + 기준 깊이(무릎·고관절 최솟값, 판정) + 가장 최근 등록 시도 결과.
     *
     * <p>출처는 마지막 프레임 JSON 의 {@code index=-1} 표식({@code source})으로 알아낸다 — 영상 추출분엔 그 값이 없다.
     * 깊이는 {@link ReferenceDepth}(AI 와 같은 각도 정의).
     */
    private AdminReferenceSummaryDto summarizeReference(java.util.List<ExerciseReference> rows, Exercise exercise) {
        long frameCount = rows == null ? 0 : rows.size();
        String source = null;
        Double duration = null;
        if (frameCount > 0) {
            double min = Double.MAX_VALUE, max = -Double.MAX_VALUE;
            for (ExerciseReference r : rows) {
                if (r.getTimestampSec() == null) continue;
                min = Math.min(min, r.getTimestampSec());
                max = Math.max(max, r.getTimestampSec());
            }
            duration = min <= max ? Math.round((max - min) * 1000) / 1000.0 : null;
            source = AdminReferenceSummaryDto.SOURCE_VIDEO;
            // H2(테스트)의 json 컬럼은 문자열을 JSON 문자열 리터럴로 돌려줄 수 있다 — readArray 가 한 번 더 풀어 배열로 읽는다.
            // 깨진 JSON 이면 출처를 모르는 것뿐 — 요약은 낸다.
            tools.jackson.databind.JsonNode root =
                    ReferenceDepth.readArray(rows.get(rows.size() - 1).getJointCoordinates(), objectMapper);
            if (root != null) {
                for (tools.jackson.databind.JsonNode item : root) {
                    if (item.path("index").asInt(0) == -1 && "mannequin-3d-joints".equals(item.path("source").asString(null))) {
                        source = AdminReferenceSummaryDto.SOURCE_MANNEQUIN;
                    }
                }
            }
        }
        ReferenceDepth.Result depth = ReferenceDepth.measure(rows, objectMapper);

        // 등록 상태 — NULL 은 «시도 없음»(NONE). EXTRACTING 이 오래되면 읽을 때만 FAILED 로 접는다.
        String status = AdminReferenceSummaryDto.EXTRACTION_NONE;
        String error = exercise.getReferenceExtractionError();
        java.time.LocalDateTime at = exercise.getReferenceExtractionAt();
        if (exercise.getReferenceExtractionStatus() != null) {
            status = exercise.getReferenceExtractionStatus().name();
            if (exercise.getReferenceExtractionStatus() == com.shadowfit.model.exercise.ReferenceExtractionStatus.EXTRACTING
                    && at != null
                    && at.isBefore(java.time.LocalDateTime.now(clock).minus(REFERENCE_EXTRACTION_STALE_AFTER))) {
                status = com.shadowfit.model.exercise.ReferenceExtractionStatus.FAILED.name();
                error = REFERENCE_EXTRACTION_STALE_MESSAGE;
            }
        }

        return new AdminReferenceSummaryDto(frameCount, source, duration,
                depth.minKneeDeg(), depth.minHipDeg(), ReferenceDepth.verdict(depth.minKneeDeg()),
                status, error, at);
    }

    /** 고치는 경로용 — 행을 잠근다. 이유는 {@link ExercisesRepository#findByIdForUpdate}. */
    private Exercise findForUpdateOrThrow(Long exerciseId) {
        return exercisesRepository.findByIdForUpdate(exerciseId)
                .orElseThrow(() -> new BusinessException(ErrorCode.EXERCISE_NOT_FOUND));
    }

    private Exercise findOrThrow(Long exerciseId) {
        return exercisesRepository.findById(exerciseId)
                .orElseThrow(() -> new BusinessException(ErrorCode.EXERCISE_NOT_FOUND));
    }

    private Category findCategoryOrThrow(Long categoryId) {
        return categoryRepository.findById(categoryId)
                .orElseThrow(() -> new BusinessException(ErrorCode.CATEGORY_NOT_FOUND));
    }

    /**
     * {@code target_joints} 는 MySQL {@code json} 컬럼이라 형식이 깨진 문자열은 DB 가 거부한다
     * (에러 3140). 그대로 두면 {@code DataIntegrityViolationException} → <b>500</b> 이 나가므로,
     * 저장 전에 걸러 400 으로 답한다.
     *
     * <p>null 은 통과시킨다 — 컬럼이 nullable 이고, PATCH 에서 null 은 "안 바꿈"이다.
     *
     * <p>Jackson 은 빈 글자를 오류로 보지 않고, JSON 하나를 읽으면 뒤에 남은 글자도 넘어간다. 둘 다 MySQL 은 거부하므로 따로 거른다.
     */
    private void validateJsonOrThrow(String json) {
        if (json == null) {
            return;
        }
        try {
            if (json.isBlank()) {
                throw new BusinessException(ErrorCode.INVALID_INPUT_VALUE);
            }
            objectMapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(json);
        } catch (JacksonException e) {
            log.warn("targetJoints 가 유효한 JSON 이 아님: {}", e.getOriginalMessage());
            throw new BusinessException(ErrorCode.INVALID_INPUT_VALUE);
        }
    }

    private int normalizeSize(int size) {
        if (size <= 0) {
            return DEFAULT_PAGE_SIZE;
        }
        return Math.min(size, MAX_PAGE_SIZE);
    }
}