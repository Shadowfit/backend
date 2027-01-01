package com.shadowfit.model.exercise;

import com.shadowfit.model.member.Member;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.OptimisticLock;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;
import jakarta.persistence.Version;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Entity
@Table(name = "exercise_sessions")
@Getter
@NoArgsConstructor
@AllArgsConstructor
@Builder
// 무한 참조 방지(member·exercise) + 비밀값 유출 방지(sessionNonce, #187 d — 엔티티를 통째로
// 로깅하는 자리가 하나라도 생기면 로그를 읽는 사람이 그 세션의 소유자가 된다)
@ToString(exclude = {"member", "exercise", "sessionNonce"})
public class Session {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // 연관관계 설정 (N:1)
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "member_id", nullable = false)
    @OnDelete(action = OnDeleteAction.CASCADE) // 실 schema.sql의 ON DELETE CASCADE와 일치 — 회원 탈퇴 시 함께 정리
    private Member member;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "exercise_id", nullable = false)
    private Exercise exercise;

    @Column(length = 500)
    private String referenceSource;

    /**
     * 세션 시작 시각. <b>초 이하가 없다</b> — {@link #normalizeStartTime()} 이 저장 직전에 자른다.
     *
     * <p>이 값은 시작 시각이면서 동시에 <b>{@code pose_data} 의 멱등 앵커이자 파티션 키</b>다
     * (#188 · #392). {@code PoseDataService} 가 이 값을 그대로 {@code created_at} 에 넣고,
     * 리포트·재부착 조회는 <b>등호</b>로 그 값을 찾는다 — 즉 «메모리의 값» 과 «저장된 값» 이
     * 정확히 같아야 조회가 성립한다.
     */
    @Column(nullable = false)
    private LocalDateTime startTime;

    private LocalDateTime endTime;

    @Builder.Default
    private Integer totalReps = 0;

    @Column(precision = 5, scale = 2)
    private BigDecimal avgSyncRate;

    @Column(precision = 5, scale = 2)
    private BigDecimal maxSyncRate;

    @Column(precision = 5, scale = 2)
    private BigDecimal minSyncRate;

    @Column(precision = 7, scale = 2)
    private BigDecimal caloriesBurned;

    /**
     * 측정된 것이 없는 세션의 사유(V37). {@code null} 이면 «측정됨» 이거나 이 컬럼이 생기기 전·구버전 AI 가 완료시킨 세션이다.
     * 완료 전이 때 한 번만 채워진다 — {@link #recordMeasurementStatus}.
     */
    @Enumerated(EnumType.STRING)
    @Column(length = 30)
    private MeasurementStatus measurementStatus;

    /**
     * 프레임 입력 방식(V43) — 사진(SERVER) 또는 좌표(DEVICE, 온디바이스). {@code null} 은 «모름» 이다.
     * 완료 전이 때 한 번만 채워진다 — {@link #recordAnalysisSource}.
     */
    @Enumerated(EnumType.STRING)
    @Column(length = 10)
    private AnalysisSource analysisSource;

    /** 좌표 입력일 때 앱이 알린 관절 모델(V43, 예: blazepose_full). 그 밖은 {@code null}. */
    @Column(length = 30)
    private String poseModel;

    /** 횟수·자세를 판정한 규칙(V56, 예: r1-80-60). {@code null} 은 «모름» 이다 — {@link #recordJudgementRule}. */
    @Column(length = 40)
    private String judgementRule;

    /**
     * AI 완료 콜백 없이 pose_data 만으로 완료됐다(V40, 이슈 #799). 타임아웃 스케줄러의 리컨실리에이션 경로만 켠다 —
     * {@link #markCompletedWithoutAi}. 앱은 «AI 요약 없이 완료» 로 표시한다.
     */
    @Column(nullable = false)
    @Builder.Default
    private boolean completedWithoutAi = false;

    @Builder.Default
    private Integer difficultyLevel = 1;

    /**
     * 세트당 목표 횟수 — 세션 시작 때 body 값 또는 {@code RecommendationService} 공식으로 채워진다(V26,
     * lunge-and-set-backend.md §7). 세트 경계는 «rep 이 이 값에 닿는 순간» 하나뿐이라 프레임의 세트는
     * {@code ceil(rep_number / targetRepsPerSet)} 로 역산된다. NULL = 세트 도입 전 세션(세트 행 없음).
     * 세션 도중 바꾸지 않는다 — 바꾸면 이미 저장된 프레임의 세트가 흔들린다.
     */
    @Column(name = "target_reps_per_set")
    private Integer targetRepsPerSet;

    /** 목표 세트 수 — 사용자가 정한 값만(세트 «수» 는 공식이 없다). NULL = 열린 세트. */
    @Column(name = "target_sets")
    private Integer targetSets;

    @Enumerated(EnumType.STRING) // 숫자가 아닌 문자열 이름으로 저장
    @Builder.Default
    private Status status = Status.IN_PROGRESS;

    /**
     * 스쿼트 깊이 모드 FULL/HALF (2026-09-21). 종목 선택과 같은 화면에서 세션 시작 시 고른다.
     * 스쿼트가 아닌 세션에는 의미가 없지만 항상 채워진다(V29가 NOT NULL DEFAULT 'FULL') —
     * {@code SquatDepthAnalysisCalculator}가 스쿼트 세션에서만 이 값을 읽는다.
     */
    @Enumerated(EnumType.STRING)
    @Builder.Default
    @Column(nullable = false, length = 10)
    private SquatDepthMode squatDepthMode = SquatDepthMode.FULL;

    /**
     * 세션 소유권 검증용 비밀값 (#187 안 (d)). 생성은 {@code SessionNonceGenerator} 가 한다.
     *
     * <p>세 곳으로 흐른다 — ① 세션 생성·재부착·진행중조회 REST 응답으로 <b>그 클라에게만</b>,
     * ② {@code AnalyzeRequest}/{@code ReattachRequest} 로 AI 에게, 그리고 ③ 여기 DB 에.
     * AI 가 보관값과 {@code POST /pose} 동봉값을 대조한다. {@code session_id} 는 순차 정수라
     * 추측되지만 이 값은 안 된다는 것이 방어의 전부다.
     *
     * <p>{@code null} 이면 <b>이 기능 배포 전에 시작된 세션</b>이다(V8 이 컬럼을 NULL 허용으로
     * 만든 이유). 1단계는 그런 세션을 그대로 통과시킨다 — 값을 지어내면 클라도 AI 도 모르는
     * 값이라 검증을 켜는 순간 끊긴다.
     *
     * <p>🔴 로그에 찍지 말 것. 이 클래스의 {@code @ToString} 에서 이미 제외했다 — 대조 실패를
     * 기록할 때도 값이 아니라 «불일치» 라는 사실만 남긴다.
     */
    @Column(length = 64)
    private String sessionNonce;

    /**
     * 이 세션이 붙어 있는 AI 워커의 gRPC 엔드포인트({@code host:port}) — 세션 시작 때 한 번 정해 기록한다
     * ({@code docs/decisions/ai-sticky-routing.md} §5-2 ㄴ). 이후 Spring→AI 호출(재부착·중단)과 폰에 내려가는
     * {@code aiWorkerIndex} 는 {@code sessionId % N} 을 다시 계산하지 않고 이 값을 읽는다.
     *
     * <p>{@code null} 이면 <b>이 기록을 시작하기 전에 만든 세션</b>이다 — 읽는 쪽이 예전과 같은 해시로 되돌아간다.
     *
     * <p>{@link OptimisticLock#excluded()} — 이 컬럼만 바뀌는 갱신은 {@code @Version} 을 올리지 않는다.
     * 배정 갱신이 AI 완료 콜백·타임아웃 스케줄러가 기대는 낙관적 락을 «무관한 이유로» 깨면 그쪽 재시도율이
     * 오른다(ai-sticky-routing.md §10-6 ⑥-(c)). 값 자체는 세션 수명 동안 의미가 같아 락이 지킬 경쟁이 없다.
     */
    @Column(length = 128)
    @OptimisticLock(excluded = true)
    private String aiInstanceEndpoint;

    // 낙관적 락: FastAPI 완료 콜백과 스케줄러 타임아웃이 동시에 같은 세션을 갱신할 때 충돌 감지용.
    // Hibernate 가 관리하는 필드라 외부에서 쓰면 안 된다 — 이전에는 @Setter(AccessLevel.NONE) 으로
    // 이 필드만 막았지만, 지금은 클래스 전체에 setter 가 없어 그 방어가 기본값이 됐다.
    @Version
    @Column(nullable = false)
    @Builder.Default
    private Long version = 0L;

    @CreationTimestamp // INSERT 시 현재 시간 자동 입력
    @Column(nullable = false, updatable = false)
    private LocalDateTime createdAt;

    /**
     * 마지막으로 활동이 관측된 시각 — rep 이 완성돼 {@code SavePoseDataBatch} 가 들어올 때 갱신된다
     * ({@code PoseDataService.savePoseDataBatch}). {@code null} 이면 아직 rep 이 하나도 없다는 뜻.
     *
     * <p><b>왜 rep 단위인가</b> — Spring 은 개별 프레임을 받지 않는다. 프레임은 클라 → {@code ai-server}
     * 로만 흐르고, AI → Spring 방향 RPC 는 {@code SavePoseDataBatch}(rep 완성 시) ·
     * {@code ReportFeedbackBatch} · {@code CompleteAnalysis} 셋뿐이다. 이것이 Spring 이 얻을 수 있는
     * 가장 촘촘한 활동 신호이고, 더 촘촘하게 하려면 하트비트 RPC 를 새로 만들어야 한다.
     *
     * <p><b>왜 JPA 가 아니라 JdbcTemplate 로 쓰는가</b> — 이 필드를 엔티티로 갱신하면 {@code @Version}
     * 이 따라 올라간다. 그 낙관적 락은 AI 완료 콜백과 타임아웃 스케줄러의 경쟁을 조율하는 장치라,
     * 운동 중 내내 version 이 바뀌면 그 경쟁이 상시화된다. 그래서 쓰기는
     * {@code PoseDataService} 의 JdbcTemplate 경로에서 이 컬럼만 직접 갱신한다.
     */
    private LocalDateTime lastActiveAt;

    /**
     * 이 세션이 타임아웃으로 걷히는 시각.
     *
     * <p><b>앵커는 마지막 활동이다</b>(docs/decisions/session-liveness-vs-elapsed-time.md, ㄷ안).
     * 이전에는 {@code start_time + 예상 운동시간 + 버퍼} 였는데, 그 식에는 활동 항이 없어 세 가지가
     * 한꺼번에 틀렸다: 그만둔 세션을 45분간 붙들고(새 운동이 409로 막힌다), 45분 넘게 운동 중인
     * 세션을 프레임이 들어오는 중에 걷어가고, 그렇게 찍힌 {@code end_time} 이 주간 통계에 운동
     * 시간으로 합산됐다. 고정된 시간창은 필연적으로 양방향으로 틀린다 — 늘리면 방치가, 줄이면
     * 조기 종료가 심해진다.
     *
     * <p><b>활동이 없으면 기존 식으로 폴백한다.</b> rep 이 아직 하나도 없는 구간(자세 잡기·준비)이
     * 있고, 거기에 짧은 유휴 임계를 적용하면 시작하자마자 걷어가게 된다. 그래서 첫 rep 전까지는
     * 종전과 완전히 같은 기준을 쓰고, 첫 rep 이후부터 유휴 판정으로 넘어간다.
     *
     * <p>{@code SessionTimeoutScheduler}(걷어가는 쪽)와 재부착 허용 판정(이어붙일 수 있는지 보는 쪽)이
     * <b>같은 식</b>을 써야 한다. 값만 공유하고 식을 각자 쓰면 두 기준이 어긋나, "재부착은 성공했는데
     * 곧 스케줄러가 FAILED 로 바꾸는" 창이 생긴다. (이슈 #59 2단계, 2026-07-31 확정)
     *
     * <p>{@code exercise} 는 lazy 라 폴백 경로에서는 호출부가 JOIN FETCH 로 가져왔거나 트랜잭션
     * 안이어야 한다 — open-in-view: false.
     *
     * @param idleMinutes   마지막 활동 이후 이만큼 지나면 걷어간다
     * @param bufferMinutes 활동이 아직 없을 때 쓰는 기존 식의 버퍼
     */
    public LocalDateTime timeoutThreshold(int idleMinutes, int bufferMinutes) {
        return timeoutThreshold(lastActiveAt, startTime, exercise.getExpectedDurationMinutes(),
                idleMinutes, bufferMinutes);
    }

    /**
     * {@link #timeoutThreshold(int, int)} 의 순수 계산부 — 엔티티를 물지 않고도(예: #207 이 쓰는
     * 타임아웃 스윕 프로젝션) 같은 식을 쓸 수 있도록 정적으로 승격했다. 인스턴스 메서드는 이
     * 메서드에 위임할 뿐이라 <b>식의 소유는 여전히 이 클래스 하나</b>다(이슈 #59) — 갈리는 것은
     * 값을 담는 그릇(엔티티 vs 프로젝션)뿐이다.
     */
    public static LocalDateTime timeoutThreshold(LocalDateTime lastActiveAt, LocalDateTime startTime,
                                                  int expectedDurationMinutes, int idleMinutes, int bufferMinutes) {
        if (lastActiveAt != null) {
            return lastActiveAt.plusMinutes(idleMinutes);
        }
        return startTime.plusMinutes(expectedDurationMinutes).plusMinutes(bufferMinutes);
    }

    /**
     * 세션이 붙을 AI 워커 엔드포인트를 기록한다. 세션 시작 트랜잭션 안에서 한 번만 부른다 —
     * 세션 id 는 INSERT 뒤에야 알 수 있어 생성자(빌더) 시점에 못 넣는다. {@link #aiInstanceEndpoint} 참고.
     */
    public void assignAiInstance(String endpoint) {
        this.aiInstanceEndpoint = endpoint;
    }

    /** {@code now} 기준으로 이미 타임아웃 기준을 지났는지. 스케줄러가 아직 안 돌았어도 true 일 수 있다. */
    public boolean isTimedOutAt(LocalDateTime now, int idleMinutes, int bufferMinutes) {
        return isTimedOutAt(now, lastActiveAt, startTime, exercise.getExpectedDurationMinutes(),
                idleMinutes, bufferMinutes);
    }

    /** {@link #isTimedOutAt(LocalDateTime, int, int)} 의 정적 버전 — 위 {@code timeoutThreshold} 와 같은 이유. */
    public static boolean isTimedOutAt(LocalDateTime now, LocalDateTime lastActiveAt, LocalDateTime startTime,
                                       int expectedDurationMinutes, int idleMinutes, int bufferMinutes) {
        return now.isAfter(timeoutThreshold(lastActiveAt, startTime, expectedDurationMinutes, idleMinutes, bufferMinutes));
    }

    /**
     * 이 세션을 완료로 확정한다 — <b>"완료란 무엇인가" 의 정의는 여기 하나뿐이어야 한다.</b>
     *
     * <p>이전에는 이 전이가 호출자 쪽 setter 네 번으로 표현됐고, 그래서 두 번째 사본이 생겼을 때
     * 아무도 못 막았다(이슈 #174·#179 — 그 사본은 한 달간 낡은 채로 남아 있었다). 전이에 이름이
     * 있으면 사본을 만들려는 사람이 최소한 이 메서드를 지나가게 된다.
     *
     * <p><b>멱등</b>: 이미 COMPLETED 면 아무것도 바꾸지 않고 {@code false} 를 돌려준다. AI 가 응답
     * 유실로 같은 결과를 재전송해도 첫 완료 시각·기록이 보존된다.
     *
     * <p><b>왜 {@code void} 가 아닌가</b> — 호출자는 "내가 실제로 전이시켰는가" 를 알아야 한다.
     * 완료 지표·일일 통계 누적·리포트 선계산이 그 판정에 달려 있어서, 재전송에도 그것들이 또
     * 돌면 통계가 두 번 더해진다.
     *
     * @return 이번 호출이 실제로 전이시켰으면 {@code true}, 이미 완료였으면 {@code false}
     */
    public boolean complete(int totalReps, SyncStats sync, BigDecimal caloriesBurned, LocalDateTime at) {
        if (this.status == Status.COMPLETED) {
            return false;
        }
        this.status = Status.COMPLETED;
        this.endTime = at;
        this.totalReps = totalReps;
        this.avgSyncRate = sync.avg();
        this.maxSyncRate = sync.max();
        this.minSyncRate = sync.min();
        this.caloriesBurned = caloriesBurned;
        return true;
    }

    /** 완료된 세션의 싱크 통계를 다시 계산한 값으로 바꾼다 — 관리자 재계산({@code service.audit}, #1410)에서만 부른다. */
    public void correctSyncStats(SyncStats sync) {
        this.avgSyncRate = sync.avg();
        this.maxSyncRate = sync.max();
        this.minSyncRate = sync.min();
    }

    /**
     * 이 세션에서 <b>측정된 것이 하나라도 있는가</b> — 인정 반복이 있거나 점수가 매겨졌다(평균은 미인정 시도를 포함하므로 시도만 있어도 성립).
     * 카메라가 가려졌거나 사람이 안 잡혀 «0회 + 점수 없음» 으로 끝난 세션은 false 다.
     *
     * <p><b>이 규칙은 «출석» 의 정의에 들어간다</b>(사용자 결정 2026-11-22: 측정된 것이 없는 세션은 연속 기록·출석에서 제외).
     * 같은 규칙이 SessionRepository 의 출석 쿼리 8개에 {@code MEASURED_JPQL}(네이티브 하나는 SQL 로 직접)로 복제돼 있고(목표 진척·주간 요약 집계도 같은 규칙이다, 2026-12-25), 목록 응답의
     * {@code measured} 도 이것을 쓴다 — 한쪽만 바꾸면 «목록에는 측정 안 됨인데 출석은 됐다» 같은 어긋남이 생기므로
     * 바꿀 때는 셋을 같이 바꾸고 {@code AttendanceMeasuredRuleTest} 가 JPQL 과 이 메서드의 일치를 본다.
     */
    public boolean isMeasured() {
        return (totalReps != null && totalReps > 0) || avgSyncRate != null;
    }

    /**
     * 완료 통보가 알려 준 «측정 안 된 이유» 를 남긴다. {@code null} 은 «측정됨» 이다(지우는 것이 아니라 그 값이 정상이다).
     * {@link #complete} 가 전이시킨 호출에서만 부른다 — 멱등 재전송이 첫 완료의 기록을 덮어쓰지 않게 호출부(SessionCompletionTx)가 지킨다.
     */
    public void recordMeasurementStatus(MeasurementStatus status) {
        this.measurementStatus = status;
    }

    /** 관절 모델 이름으로 받는 모양 — 소문자·숫자·밑줄, 30자까지(컬럼 길이). 그 밖은 버린다(AI 가 검증한 값이지만 저장 전에 한 번 더). */
    private static final java.util.regex.Pattern POSE_MODEL_PATTERN = java.util.regex.Pattern.compile("[a-z0-9_]{1,30}");

    /**
     * 완료 통보가 알려 준 프레임 입력 방식과 관절 모델을 남긴다(V43). 관절 모델은 좌표 입력(DEVICE)일 때만, 이름 모양이 맞을 때만 남긴다.
     * {@link #complete} 가 전이시킨 호출에서만 부른다 — 멱등 재전송이 첫 완료의 기록을 덮어쓰지 않게 호출부(SessionCompletionTx)가 지킨다.
     */
    public void recordAnalysisSource(AnalysisSource source, String model) {
        this.analysisSource = source;
        this.poseModel = source == AnalysisSource.DEVICE && model != null && POSE_MODEL_PATTERN.matcher(model).matches()
                ? model : null;
    }

    private static final java.util.regex.Pattern JUDGEMENT_RULE_PATTERN = java.util.regex.Pattern.compile("[a-z0-9.]+-(\\d+(?:\\.\\d+)?)-\\d+(?:\\.\\d+)?");

    /**
     * 완료 통보가 알려 준 판정 규칙을 남긴다(V56). 모양이 안 맞거나 비어 있으면(구버전 AI) {@code null} 이다.
     * {@link #complete} 가 전이시킨 호출에서만 부른다 — {@link #recordAnalysisSource} 와 같은 이유다.
     */
    public void recordJudgementRule(String rule) {
        this.judgementRule = rule != null && rule.length() <= 40 && JUDGEMENT_RULE_PATTERN.matcher(rule).matches() ? rule : null;
    }

    /** 이 세션을 판정할 때 쓴 정석 기준. 규칙을 모르면 {@code null}. 종목의 기준은 나중에 바뀔 수 있어 이 값과 다를 수 있다. */
    public Double judgedSyncGood() {
        java.util.regex.Matcher m = JUDGEMENT_RULE_PATTERN.matcher(judgementRule == null ? "" : judgementRule);
        return m.matches() ? Double.valueOf(m.group(1)) : null;
    }

    /** pose_data 만으로 완료됐다고 남긴다(이슈 #799). {@link #complete} 가 전이시킨 호출에서만 부른다. */
    public void markCompletedWithoutAi() {
        this.completedWithoutAi = true;
    }

    /**
     * 사용자가 종료를 눌렀다 — <b>종료 시각만 찍고 {@code status} 는 건드리지 않는다.</b>
     *
     * <p>상태를 안 바꾸는 것이 계약이다. {@code COMPLETED} 로의 전이는 AI 완료 콜백 몫이라, 여기서
     * 같이 바꾸면 "사용자는 끝냈지만 분석은 진행 중" 인 구간이 표현 불가능해진다. 타임아웃
     * 스케줄러가 그 구간을 safety net 으로 걷어갈 수 있는 것도 status 가 IN_PROGRESS 로 남기
     * 때문이다. 메서드 이름에 status 가 안 들어가는 이유이기도 하다.
     *
     * @return 이번 호출이 실제로 종료 시각을 남겼으면 {@code true}, 이미 종료된 세션이면 {@code false}
     */
    public boolean markEnded(LocalDateTime at) {
        if (this.endTime != null) {
            return false;
        }
        this.endTime = at;
        return true;
    }

    /**
     * 타임아웃·전송 실패로 세션을 걷어낸다. <b>{@code IN_PROGRESS} 일 때만 성립한다</b> — 이미
     * 완료된 세션을 FAILED 로 덮으면 사용자가 실제로 운동한 기록이 사라진다. 이 가드가 낙관적
     * 락과 함께 "콜백 결과 우선" 정책을 이룬다.
     *
     * @return 이번 호출이 실제로 걷어냈으면 {@code true}, 이미 끝난 세션이면 {@code false}
     */
    public boolean fail(LocalDateTime at) {
        if (this.status != Status.IN_PROGRESS) {
            return false;
        }
        this.status = Status.FAILED;
        this.endTime = at;
        return true;
    }

    /**
     * 저장 직전에 {@code startTime} 의 초 이하를 버린다 (#446).
     *
     * <p><b>왜 엔티티가 하나</b>: 이 불변식을 지키던 곳이 {@code SessionService.createSession}
     * <b>한 곳뿐</b>이었다. 엔티티를 직접 짓는 경로는 전부 빠져나갔고, 실제로 테스트 픽스처
     * <b>24곳</b>이 나노초를 그대로 넣고 있었다. 호출자마다 기억하게 하는 방식은 이미 세 번
     * 실패했다 — #392 작업에서 같은 함정에 세 번 물렸고, 매번 증상이 «앵커가 안 맞는다» 가
     * 아니라 엉뚱한 단언(«집계가 0», «rep 수가 0», «max_sync_rate 가 틀리다»)으로 나타나
     * 원인까지 가는 데 시간이 들었다. 그래서 <b>지킬 수 있는 유일한 자리</b>로 옮긴다.
     *
     * <p><b>값을 바꾸는 것이 맞나</b>: 저장소가 이미 하고 있는 일이다. {@code start_time} 은
     * MySQL 에서 정밀도 0 이라({@code V1__baseline.sql}: {@code DATETIME}) 초 이하가
     * <b>버림이 아니라 반올림</b>으로 사라진다. 즉 안 자르면 «메모리의 값» 과 «저장된 값» 이
     * 애초에 다르고, 그 차이가 위 등호 조회를 조용히 0행으로 만든다. 여기서 자르는 것은
     * 정밀도를 <b>버리는</b> 게 아니라 <b>이미 버려지던 것을 명시</b>하는 일이다.
     *
     * <p>⚠️ {@code endTime}·{@code lastActiveAt} 은 <b>안 건드린다.</b> 같은 컬럼 정밀도지만
     * 등호로 조회되지 않아(부등호 비교뿐) 같은 함정이 없다. 그런 조회가 생기면 그때 같이 본다.
     *
     * <p>⚠️ H2(테스트)는 {@code timestamp(6)} 이라 나노초를 살려 둔다 — 이 훅이 없으면
     * <b>테스트에서만</b> 재현되는 종류의 실패가 된다. 프로덕션에서 안 난다고 안전한 게 아니다.
     */
    @PrePersist
    @PreUpdate
    void normalizeStartTime() {
        if (this.startTime != null) {
            this.startTime = this.startTime.withNano(0);
        }
    }
}
