package com.shadowfit.repository.member;

import com.shadowfit.model.member.MemberErasure;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

public interface MemberErasureRepository extends JpaRepository<MemberErasure, Long> {

    /**
     * 회원 행에서 가입 시각을 <b>DB 값 그대로</b> 옮겨 파기 기록을 남긴다 — 회원 행을 지우기 전에 부른다.
     * 자바의 {@code LocalDateTime} 을 거치면 소수 초 반올림·잘림이 DB 와 어긋나 복원 뒤 대조가 빗나갈 수 있다.
     * 같은 id 의 옛 기록은 {@link #deleteByMemberIdNative} 로 먼저 지운다(복원 뒤 다시 지우는 경우).
     */
    @Modifying
    @Query(value = "INSERT INTO member_erasures (member_id, member_created_at, erased_at) "
            + "SELECT id, created_at, :erasedAt FROM users WHERE id = :memberId", nativeQuery = true)
    int record(@Param("memberId") Long memberId, @Param("erasedAt") LocalDateTime erasedAt);

    @Modifying
    @Query(value = "DELETE FROM member_erasures WHERE member_id = :memberId", nativeQuery = true)
    int deleteByMemberIdNative(@Param("memberId") Long memberId);

    /**
     * 파기 기록이 있는데 회원 행이 남아 있는 회원의 이메일 — 복원으로 되살아난 사람이다.
     * id 와 가입 시각이 둘 다 같아야 같은 사람이다(복원 뒤 새 가입자가 같은 id 를 받았을 수 있다).
     */
    @Query("select m.email from Member m, MemberErasure e where e.memberId = m.id "
            + "and (m.createdAt = e.memberCreatedAt or (m.createdAt is null and e.memberCreatedAt is null))")
    List<String> findResurrectedEmails();

    /** 이 회원이 {@link #findResurrectedEmails} 의 조건에 지금도 맞는가. 지우기 직전에 다시 본다(#1562). */
    @Query("select count(m) > 0 from Member m, MemberErasure e where m.id = :memberId and e.memberId = m.id "
            + "and (m.createdAt = e.memberCreatedAt or (m.createdAt is null and e.memberCreatedAt is null))")
    boolean isResurrected(@Param("memberId") Long memberId);

    /** 같은 id 인데 가입 시각이 다른 회원 수 — 지우지 않는다. 기록에만 남긴다. */
    @Query("select count(m) from Member m, MemberErasure e where e.memberId = m.id "
            + "and not (m.createdAt = e.memberCreatedAt or (m.createdAt is null and e.memberCreatedAt is null))")
    long countIdReusedByOthers();

    /**
     * 보관 기간이 지난 기록을 지운다. 단, 그 회원 행이 아직 남아 있으면(복원으로 되살아났는데 다른 멤버가 있는 모임의 그룹장이라
     * 못 지운 경우) 지우지 않는다 — 기록이 사라지면 다시 지울 근거가 없어 탈퇴한 회원이 영영 남는다(2026-12-25).
     *
     * <p>트랜잭션을 여기 둔다 — 매일 작업이 같은 클래스의 메서드로 부르면 서비스 쪽 {@code @Transactional} 은 프록시를 안 타 무시된다.
     */
    @Transactional
    @Modifying
    @Query("delete from MemberErasure e where e.erasedAt < :before and not exists ("
            + "select 1 from Member m where m.id = e.memberId "
            + "and (m.createdAt = e.memberCreatedAt or (m.createdAt is null and e.memberCreatedAt is null)))")
    int deleteOlderThan(@Param("before") LocalDateTime before);
}
