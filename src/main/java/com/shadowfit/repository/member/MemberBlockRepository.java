package com.shadowfit.repository.member;

import com.shadowfit.model.member.MemberBlock;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface MemberBlockRepository extends JpaRepository<MemberBlock, Long> {

    boolean existsByBlockerIdAndBlockedId(Long blockerId, Long blockedId);

    /** 내가 막은 사람들 — 마이페이지 «차단한 사용자». 최근 것부터, 상대 프로필을 같이 읽는다. */
    @Query("select b from MemberBlock b join fetch b.blocked where b.blocker.id = :blockerId order by b.createdAt desc, b.id desc")
    List<MemberBlock> findAllByBlockerIdWithBlocked(@Param("blockerId") Long blockerId);

    /**
     * 나와 차단 관계인 사람 전부 — 내가 막은 사람과 나를 막은 사람의 합집합(문서 40 R3 «양방향»).
     * 두 방향이 각자의 인덱스(uk 선두 blocker_id / ix blocked_id)를 탄다.
     */
    @Query("select b.blocked.id from MemberBlock b where b.blocker.id = :memberId")
    List<Long> findBlockedIds(@Param("memberId") Long memberId);

    @Query("select b.blocker.id from MemberBlock b where b.blocked.id = :memberId")
    List<Long> findBlockerIds(@Param("memberId") Long memberId);

    /** 두 사람 사이에 어느 방향이든 차단이 있는가. */
    @Query("select count(b) > 0 from MemberBlock b "
            + "where (b.blocker.id = :a and b.blocked.id = :b) or (b.blocker.id = :b and b.blocked.id = :a)")
    boolean existsBetween(@Param("a") Long a, @Param("b") Long b);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("delete from MemberBlock b where b.blocker.id = :blockerId and b.blocked.id = :blockedId")
    int deleteByBlockerIdAndBlockedId(@Param("blockerId") Long blockerId, @Param("blockedId") Long blockedId);
}
