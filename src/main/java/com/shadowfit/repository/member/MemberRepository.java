package com.shadowfit.repository.member;

import org.springframework.data.jpa.repository.Modifying;
import com.shadowfit.model.member.Member;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import org.springframework.data.domain.Pageable;
import java.util.List;
import java.util.Optional;

@Repository
public interface MemberRepository extends JpaRepository<Member,Long> {
    Optional<Member> findByEmail(String email);

    boolean existsByEmail(String email);

    boolean existsByUsername(String username);

    /** 평문이든 암호문이든 키·몸무게가 있는 회원({@code HealthDataEncryptionBackfill}). */
    @Query("select m.id from Member m where m.id > :after and (m.height is not null or m.weight is not null "
            + "or m.heightCiphertext is not null or m.weightCiphertext is not null) order by m.id")
    List<Long> findIdsWithHealthData(@Param("after") long after, Pageable pageable);

    /** 이 회원이 지금 정지 중인가(문서 40 R4). */
    boolean existsByIdAndSuspendedUntilAfter(Long id, LocalDateTime now);

    // 세션 생성 시 같은 회원에 대한 동시 요청을 직렬화 — existsByMemberIdAndStatus 체크와
    // save() 사이의 TOCTOU 레이스(둘 다 커밋 전이라 서로의 상태를 못 봄)를 막기 위함
    // (2026-07-16, SessionService.createSession).
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT m FROM Member m WHERE m.id = :id")
    Optional<Member> findByIdForUpdate(@Param("id") Long id);

    /** 정지·해제(문서 40 R4) — {@code Member.suspendedUntil} 을 바꾸는 유일한 길(그 필드 주석의 이유). */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE Member m SET m.suspendedUntil = :until WHERE m.id = :id")
    int updateSuspendedUntil(@Param("id") Long id, @Param("until") LocalDateTime until);

    /** 비밀번호 재설정(문서 41) — 비밀번호를 바꾸는 유일한 길. 바꾼 시각을 같이 남겨 이전 토큰을 끊는다. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE Member m SET m.password = :hash, m.credentialsChangedAt = :at WHERE m.id = :id")
    int updatePassword(@Param("id") Long id, @Param("hash") String hash, @Param("at") LocalDateTime at);

    /** 지금 정지 중인 회원들 — 피드·친구 현황에서 뺀다. {@code ix_users_suspended_until}(V46)을 탄다. */
    @Query("SELECT m.id FROM Member m WHERE m.suspendedUntil > :now")
    java.util.List<Long> findSuspendedIds(@Param("now") LocalDateTime now);

    /**
     * 기간 내 신규 가입자 수 (관리자 대시보드, {@code admin-page-scope.md} §3-D).
     *
     * <p>다섯 위젯 중 <b>인덱스를 탈 수 있는 유일한 후보</b>다 —
     * {@code idx_users_created_at (created_at)} 이 단일 컬럼이고 조건이 그 컬럼의 범위라
     * 인덱스만 읽고 셀 수 있을 것으로 예측한다. 세션 쪽 집계들이 전수 스캔인 것과 대비된다.
     * 확인은 {@code AdminStatsExplainCaptureTest}.
     */
    @Query("SELECT COUNT(m) FROM Member m WHERE m.createdAt >= :from AND m.createdAt < :to")
    long countJoinedBetween(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to);
}
