package com.shadowfit.architecture;

import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaCodeUnit;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import jakarta.persistence.LockModeType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 잠그는 트랜잭션의 격리 수준 — 새로 생기는 것만 막는다(#1466).
 *
 * <p>MySQL 기본 격리 수준({@code REPEATABLE READ})에서는 두 가지가 거듭 버그가 됐다. 잠금을 기다린 뒤의 일반 조회가
 * 기다리는 동안 커밋된 내용을 못 보고(#1352, #1322), 없는 행을 잠그며 읽으면 인덱스의 빈 구간이 잠겨 교착이 난다(#1242).
 * 그래서 행을 잠그는 쓰기 트랜잭션은 {@code READ_COMMITTED} 이거나, 아래 목록에 있어야 한다.
 *
 * <p>목록은 지금 코드의 현황이다. 안전하다고 하나씩 확인한 것이 아니다. 새 메서드를 더할 때는 먼저
 * {@code READ_COMMITTED} 를 검토하고, 아니어야 하면 이유를 적고 더한다.
 *
 * <p>못 보는 것: {@code TransactionTemplate} 으로 여는 트랜잭션, 잠금 순서가 엇갈리는 교착(#1265),
 * 잠금 없이 서로 덮어쓰는 갱신(#1299).
 */
@DisplayName("행을 잠그는 트랜잭션은 READ_COMMITTED 이거나 목록에 있는가")
class LockIsolationTest {

    @Test
    void lockingTransactions() {
        JavaClasses classes = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("com.shadowfit");
        assertThat(classes.size()).isGreaterThan(300);

        Set<String> violations = new TreeSet<>();
        for (JavaClass c : classes) {
            for (JavaMethod m : c.getMethods()) {
                if (needsReadCommitted(m) && reachesLock(m)) {
                    violations.add(name(m));
                }
            }
        }
        assertThat(violations).containsExactlyInAnyOrder(
                "exercise.AdminExerciseService.attachReferenceVideo(Long,String,Consumer)",
                "exercise.AdminExerciseService.replaceReferencePoses(Long,AdminReferencePosesDto)",
                "exercise.AdminExerciseService.updateAnalysisSupport(Long,boolean)",
                "exercise.AdminExerciseService.updateExercise(Long,ExerciseUpdateDto)",
                "exercise.AdminExerciseService.updateThresholds(Long,ThresholdUpdateDto)",
                "exercise.PoseDataService.saveReferencePoses(Long,List,String)",
                "exercise.ReferenceExtractionStatusService.markFailed(Long,String)",
                "exercise.SessionService.createSession(VideoRequestDto,Long,String)",
                "group.GroupEventService.publish(Long,Long,String,String)",
                "group.GroupEventService.publish(Long,Long,String,String,Long)",
                "group.GroupFeedFanoutTx.publishSessionCompleted(Long)",
                "group.GroupService.admit(Group,Member)",
                "group.GroupService.joinByInviteCode(Long,JoinGroupRequestDto)",
                "group.GroupService.leaveGroup(Long,Long)",
                "group.GroupService.regenerateInviteCode(Long,Long)",
                "group.GroupService.transferOwnership(Long,Long,Long)",
                "group.GroupWithdrawalService.detachHandingOver(Long)",
                "group.GroupWithdrawalService.detachMember(Long)",
                "moderation.AdminModerationService.restore(ReportTargetType,Long,String,String)",
                "moderation.AdminModerationService.suspend(Long,Period,String,String)",
                "moderation.AdminModerationService.unsuspend(Long,String,String)",
                "outbox.OutboxEventStore.claimPending(String)",
                "outbox.OutboxEventStore.claimStale(String)",
                "outbox.OutboxEventStore.recordSentBatch(List,String,LocalDateTime)");
    }

    private static boolean needsReadCommitted(JavaMethod m) {
        Transactional tx = m.tryGetAnnotationOfType(Transactional.class)
                .or(() -> m.getOwner().tryGetAnnotationOfType(Transactional.class))
                .orElse(null);
        return tx != null && !tx.readOnly() && tx.isolation() != Isolation.READ_COMMITTED
                && m.getOwner().getPackageName().startsWith("com.shadowfit.service");
    }

    /** 이 메서드에서 우리 코드를 따라갔을 때 행을 잠그는 곳에 닿는가. */
    private static boolean reachesLock(JavaMethod start) {
        Deque<JavaCodeUnit> todo = new ArrayDeque<>();
        Set<JavaCodeUnit> seen = new HashSet<>();
        todo.add(start);
        while (!todo.isEmpty()) {
            JavaCodeUnit unit = todo.pop();
            if (!seen.add(unit)) {
                continue;
            }
            if (Stream.concat(unit.getMethodCallsFromSelf().stream(), unit.getMethodReferencesFromSelf().stream())
                    .anyMatch(LockIsolationTest::locksDirectly)) {
                return true;
            }
            Stream.concat(unit.getMethodCallsFromSelf().stream(), unit.getMethodReferencesFromSelf().stream())
                    .filter(a -> a.getTargetOwner().getPackageName().startsWith("com.shadowfit"))
                    .forEach(a -> a.getTarget().resolveMember().ifPresent(t -> todo.add((JavaCodeUnit) t)));
        }
        return false;
    }

    private static boolean locksDirectly(JavaAccess<?> access) {
        // em.find(..., LockModeType.…) 처럼 잠금 종류를 인자로 넘기는 호출
        if (access.getTargetOwner().isEquivalentTo(jakarta.persistence.EntityManager.class)) {
            return access.getTarget().getFullName().contains(LockModeType.class.getName());
        }
        if (!(access.getTarget().resolveMember().orElse(null) instanceof JavaMethod target)) {
            return false;
        }
        boolean locked = target.tryGetAnnotationOfType(Lock.class)
                .map(l -> l.value().name().startsWith("PESSIMISTIC"))
                .orElse(false);
        boolean forUpdate = target.tryGetAnnotationOfType(Query.class)
                .map(q -> q.value().toUpperCase().contains("FOR UPDATE"))
                .orElse(false);
        return locked || forUpdate;
    }

    private static String name(JavaMethod m) {
        return m.getOwner().getName().substring("com.shadowfit.service.".length()) + "." + m.getName()
                + "(" + String.join(",", Arrays.stream(m.getRawParameterTypes().toArray(new JavaClass[0]))
                .map(JavaClass::getSimpleName).toList()) + ")";
    }
}
