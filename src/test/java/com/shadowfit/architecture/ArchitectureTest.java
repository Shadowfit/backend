package com.shadowfit.architecture;

import com.querydsl.core.types.dsl.EntityPathBase;
import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Set;
import java.util.TreeSet;

import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * 패키지 의존 방향 — 새 위반만 막는다.
 *
 * <p>이미 있던 위반은 각 테스트에 목록으로 적어 두었다. 목록과 정확히 같아야 통과하므로 새 위반이 생겨도, 기존 위반을
 * 고치고 목록에서 안 지워도 실패한다. 새 위반은 목록에 더하지 말고 의존을 없애는 것이 먼저다.
 */
@DisplayName("의존 방향 — 기존 위반 목록과 정확히 같은가")
class ArchitectureTest {

    private static final String ROOT = "com.shadowfit.";

    private static JavaClasses classes;

    @BeforeAll
    static void load() {
        classes = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("com.shadowfit")
                // QueryDSL 이 엔티티에서 만든 Q 클래스 — 엔티티의 위반이 한 번 더 나올 뿐이다
                .that(DescribedPredicate.not(JavaClass.Predicates.assignableTo(EntityPathBase.class)));
        // 못 읽으면 위반도 0건이라 조용히 통과한다
        assertThat(classes.size()).isGreaterThan(300);
    }

    @Test
    @DisplayName("엔티티(model)는 바깥 계층을 모른다")
    void model() {
        assertThat(violations("model", "dto", "repository", "service", "controller")).isEmpty();
    }

    @Test
    @DisplayName("응답·요청(dto)은 서비스와 저장소를 모른다")
    void dto() {
        assertThat(violations("dto", "repository", "service", "controller")).isEmpty();
    }

    /** 조회 결과를 DTO 로 바로 받는 쿼리가 있어 repository → dto 는 막지 않는다. */
    @Test
    @DisplayName("저장소(repository)는 서비스와 컨트롤러를 모른다")
    void repository() {
        assertThat(violations("repository", "service", "controller")).isEmpty();
    }

    @Test
    @DisplayName("서비스(service)와 공통(global)은 컨트롤러를 모른다")
    void nobodyKnowsControllers() {
        assertThat(violations("service", "controller")).isEmpty();
        assertThat(violations("global", "controller")).isEmpty();
    }

    @Test
    @DisplayName("컨트롤러(controller)는 저장소를 직접 부르지 않는다")
    void controller() {
        assertThat(violations("controller", "repository")).isEmpty();
    }

    /** proto 가 바뀌어도 저장·완료 로직은 안 바뀌게 한다 — AI 와 직접 통신하는 클래스만 gRPC 생성 타입을 쓴다. */
    @Test
    @DisplayName("gRPC 생성 타입은 통신 클래스만 안다")
    void grpcTypes() {
        Set<String> users = new TreeSet<>();
        for (JavaClass c : classes) {
            if (!in(c, "grpc") && c.getDirectDependenciesFromSelf().stream()
                    .anyMatch(d -> in(d.getTargetClass().getBaseComponentType(), "grpc"))) {
                users.add(name(c));
            }
        }
        assertThat(users).containsExactlyInAnyOrder(
                "service.exercise.AiCallbackMapper",
                "service.exercise.AiChannelPool",
                "service.exercise.AiWorkers",
                "service.exercise.AnalysisRequestSender",
                "service.exercise.AnalysisStopService",
                "service.exercise.ExerciseGrpcService",
                "service.exercise.ReattachRequestBuilder",
                "service.exercise.ReferencePoseExtractor",
                "service.exercise.SessionReattachService");
    }

    /** {@code service.report.llm} 은 report 로 묶어 본다. 상수만 가져다 쓰는 것은 컴파일 때 값으로 바뀌어 잡지 못한다. */
    @Test
    @DisplayName("service 아래 패키지 사이에 순환이 없다")
    void servicePackages() {
        slices().matching(ROOT + "service.(*)..").should().beFreeOfCycles().check(classes);
    }

    /**
     * 다른 기능의 표는 그 기능의 서비스를 거쳐 읽고 쓴다(docs/decisions/feature-boundaries.md, #1408). 목록은 지금 있는 위반이다.
     * {@code outbox} 는 여러 기능이 자기 트랜잭션 안에서 이벤트를 적재하는 공용 표라 뺀다. 한 저장소의 쿼리가 다른 기능의 표를
     * 조인하거나 {@code EntityManager} 로 직접 읽는 것은 잡지 못한다.
     */
    @Test
    @DisplayName("서비스는 다른 기능의 저장소를 직접 부르지 않는다")
    void featureBoundaries() {
        Set<String> found = new TreeSet<>();
        for (JavaClass c : classes) {
            if (!in(c, "service")) {
                continue;
            }
            c.getDirectDependenciesFromSelf().stream()
                    .map(d -> d.getTargetClass().getBaseComponentType())
                    .filter(t -> in(t, "repository") && !feature(t).equals(feature(c)) && !feature(t).equals("outbox"))
                    .forEach(t -> found.add(name(c).substring("service.".length()) + " -> " + name(t).substring("repository.".length())));
        }
        assertThat(found).containsExactlyInAnyOrder(
                "Analysis.PatternAnalysisService -> exercise.SessionRepository",
                "Analysis.PatternAnalysisService -> exercise.SyncRateAverage",
                "admin.AdminInsightService -> group.GroupRepository",
                "admin.AdminInsightService -> member.MemberRepository",
                "admin.AdminStatsService -> exercise.SessionRepository",
                "admin.AdminStatsService -> member.MemberRepository",
                "appevent.AppEventService -> member.MemberRepository",
                "audit.DerivedValueAuditService -> exercise.SessionRepository",
                "audit.DerivedValueFixTx -> exercise.SessionRepository",
                "audit.DerivedValueFixTx -> exercise.SessionSetRepository",
                "audit.DerivedValueFixTx -> member.MemberRepository",
                "audit.SessionValueCheck -> exercise.PoseDataRepository",
                "audit.SessionValueCheck -> exercise.RejectedAttemptRepository",
                "audit.SessionValueCheck -> exercise.SessionDeliveryRepository",
                "audit.SessionValueCheck -> exercise.SessionSetRepository",
                "exercise.AdminSessionTimelineService -> report.ReportRepository",
                "exercise.AdminSessionTimelineService -> verdict.VerdictReportRepository",
                "exercise.ExerciseAnalysisService -> member.MemberRepository",
                "exercise.SessionActivityQueryService -> report.DailyLogRepository",
                "exercise.SessionCompletionTx -> group.GroupMemberRepository",
                "exercise.SessionService -> member.MemberRepository",
                "goal.GoalService -> exercise.SessionRepository",
                "goal.GoalService -> member.MemberRepository",
                "group.GroupEventService -> member.MemberRepository",
                "group.GroupFeedFanoutTx -> exercise.SessionRepository",
                "group.GroupFeedService -> member.MemberRepository",
                "group.GroupFeedService -> moderation.ContentReportRepository",
                "group.GroupInvitationService -> member.MemberRepository",
                "group.GroupService -> member.MemberRepository",
                "group.GroupShareService -> exercise.SessionRepository",
                "group.GroupShareService -> member.MemberRepository",
                "inquiry.InquiryService -> member.MemberRepository",
                "member.MemberService -> exercise.SessionRepository",
                "member.MemberService -> notification.PushTokenRepository",
                "member.PasswordResetService -> notification.PushTokenRepository",
                "member.UsageConsentWithdrawalService -> appevent.AppEventRepository",
                "moderation.AdminModerationService -> member.MemberRepository",
                "moderation.AdminModerationService -> member.RefreshTokenRepository",
                "moderation.AdminModerationService -> notification.PushTokenRepository",
                "moderation.ContentReportService -> member.MemberRepository",
                "notification.NotificationService -> group.GroupMemberRepository",
                "notification.NotificationService -> member.MemberRepository",
                "notification.PushTokenStore -> member.MemberRepository",
                "recommendation.RecommendationService -> exercise.SessionRepository",
                "recommendation.RecommendationService -> member.MemberRepository",
                "recordquestion.RecordAnswers -> report.WeeklySummaryQueryRepository",
                "report.DailyLogService -> member.MemberRepository",
                "report.ReportService -> exercise.PoseDataRepository",
                "report.ReportService -> exercise.RejectedAttemptRepository",
                "report.ReportService -> exercise.SessionRepository",
                "report.ReportService -> exercise.SessionSetRepository",
                "report.SessionAnalyzer -> exercise.PoseDataRepository",
                "report.SessionReportWriter -> exercise.PoseDataRepository",
                "report.SquatDepthAnalysisCalculator -> exercise.ExerciseReferenceReader",
                "report.WeeklyReportService -> member.MemberRepository",
                "socket.GroupSocketAccess -> group.GroupMemberRepository",
                "verdict.VerdictReportService -> exercise.SessionFeedbackLogRepository",
                "verdict.VerdictReportService -> exercise.SessionRepository");
    }

    /** {@code com.shadowfit.service.report.llm} → {@code report} */
    private static String feature(JavaClass c) {
        String[] parts = c.getPackageName().substring(ROOT.length()).split("\\.");
        return parts.length < 2 ? "" : parts[1];
    }

    /** 시각은 주입받은 {@code Clock} 으로 읽는다(ClockConfig, #640) — 그래야 테스트가 «지금» 을 정할 수 있다. */
    @Test
    @DisplayName("인자 없는 now() 로 현재 시각을 읽지 않는다")
    void clock() {
        Set<String> callers = new TreeSet<>();
        for (JavaClass c : classes) {
            c.getMethodCallsFromSelf().stream()
                    .filter(call -> call.getName().equals("now")
                            && call.getTargetOwner().getPackageName().equals("java.time")
                            && call.getTarget().getRawParameterTypes().isEmpty())
                    .forEach(call -> callers.add(name(c)));
        }
        assertThat(callers).containsExactlyInAnyOrder(
                "global.error.ErrorResponseDto",
                "model.exercise.Exercise",
                "model.group.GroupInvitation");
    }

    private static Set<String> violations(String from, String... forbidden) {
        Set<String> found = new TreeSet<>();
        for (JavaClass c : classes) {
            if (!in(c, from)) {
                continue;
            }
            c.getDirectDependenciesFromSelf().stream()
                    .map(d -> d.getTargetClass().getBaseComponentType())
                    .filter(target -> Arrays.stream(forbidden).anyMatch(layer -> in(target, layer)))
                    .forEach(target -> found.add(name(c) + " -> " + name(target)));
        }
        return found;
    }

    private static boolean in(JavaClass c, String layer) {
        String p = c.getPackageName();
        return p.equals(ROOT + layer) || p.startsWith(ROOT + layer + ".");
    }

    /** 중첩 클래스는 바깥 클래스 이름으로 묶는다. */
    private static String name(JavaClass c) {
        String n = c.getName().substring(ROOT.length());
        int nested = n.indexOf('$');
        return nested < 0 ? n : n.substring(0, nested);
    }
}
