package com.shadowfit.repository.group;

import com.shadowfit.model.group.GroupEvent;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface GroupEventRepository extends JpaRepository<GroupEvent, Long> {

    // 재연결 백필 — afterSeq 이후 이벤트를 오름차순으로 전부 반환한다(페이지네이션 없음,
    // 근거 없는 limit을 넣지 않기로 한 설계 결정 — 계획 문서 참고).
    List<GroupEvent> findAllByGroupIdAndSeqGreaterThanOrderBySeqAsc(Long groupId, Long afterSeq);

    // 자동 글 재발행 멱등성 — «이 원천의 글이 이 그룹에 이미 있나». 아웃박스 회수분이 다시 오면 발행 대신
    // 여기서 걸러진다. 최종 방어선은 uk_group_events_type_source(V19).
    boolean existsByGroupIdAndEventTypeAndSourceId(Long groupId, String eventType, Long sourceId);

    /** 모임의 모든 글 payload — 모임이 지워질 때 딸린 사진 파일을 찾는다(탈퇴·관리자 삭제 공통). */
    @org.springframework.data.jpa.repository.Query("select e.payload from GroupEvent e where e.group.id = :groupId")
    List<String> findPayloadsByGroupId(@org.springframework.data.repository.query.Param("groupId") Long groupId);

    /** 회원이 쓴 글 payload — 탈퇴 때 사진 파일을 지우려고 행을 지우기 전에 읽는다. */
    @org.springframework.data.jpa.repository.Query("select e.payload from GroupEvent e where e.sender.id = :memberId")
    List<String> findPayloadsBySenderId(@org.springframework.data.repository.query.Param("memberId") Long memberId);

    /**
     * 회원이 쓴 글을 지운다. 이 컬럼은 {@code ON DELETE SET NULL} 이라 그냥 두면 회원이 탈퇴해도 본문이
     * 익명으로 남는다 — 본문에 재식별 가능한 내용이 있을 수 있어 지운다. 반응·응원은 이벤트 FK CASCADE 로 따라간다.
     */
    @org.springframework.data.jpa.repository.Modifying(clearAutomatically = true, flushAutomatically = true)
    @org.springframework.data.jpa.repository.Query("delete from GroupEvent e where e.sender.id = :memberId")
    int deleteBySenderId(@org.springframework.data.repository.query.Param("memberId") Long memberId);

    /**
     * 이 회원이 속했던(나간 곳 포함) 모임의 가입 알림 글. 시스템 글이라 작성자가 없어 {@link #deleteBySenderId} 에 안 걸리는데
     * payload 에 닉네임이 들어 있다. 누구의 알림인지는 payload.memberId 로 부르는 쪽이 가린다.
     */
    @org.springframework.data.jpa.repository.Query("select e from GroupEvent e where e.eventType = '"
            + com.shadowfit.model.group.GroupEventTypes.MEMBER_JOINED + "' and e.sender is null and e.group.id in "
            + "(select gm.group.id from GroupMember gm where gm.member.id = :memberId)")
    List<GroupEvent> findJoinNoticesInGroupsOf(@org.springframework.data.repository.query.Param("memberId") Long memberId);

    /** 같은 원천(세션)으로 이미 글이 있는 그룹들 — 공유 화면의 «공유됨» 표시용. */
    @org.springframework.data.jpa.repository.Query(
            "select e.group.id from GroupEvent e where e.eventType = :eventType and e.sourceId = :sourceId")
    List<Long> findGroupIdsByEventTypeAndSourceId(
            @org.springframework.data.repository.query.Param("eventType") String eventType,
            @org.springframework.data.repository.query.Param("sourceId") Long sourceId);

    // 피드 — 최신순 keyset(social-cheer-and-group-feed.md §4-5 ②). beforeSeq 미만을 seq 내림차순으로 size 개.
    // 백필과 같은 uk_group_events_group_seq 를 반대 방향으로 탄다.
    List<GroupEvent> findAllByGroupIdAndSeqLessThanOrderBySeqDesc(Long groupId, Long beforeSeq, Pageable pageable);

    /**
     * {@link #findAllByGroupIdAndSeqLessThanOrderBySeqDesc} + 차단 관계인 사람의 글 제외(문서 40 R3)
     * + 검수 상태가 있는(숨김·삭제) 글과 내가 신고한 글 제외(R2).
     * {@code hidden}·{@code reported} 둘 다 비면 안 된다({@code MemberBlockService.forNotIn}).
     * DB 에서 거르므로 페이지가 덜 차지 않는다 — 다음 커서 판정(«꽉 찼으면 더 있다»)이 그대로 맞다.
     * {@code hidden} 은 비어 있으면 안 된다({@code MemberBlockService.forNotIn}). 작성자가 없는(탈퇴·시스템) 글은 남는다.
     */
    @org.springframework.data.jpa.repository.Query("""
            select e from GroupEvent e
             where e.group.id = :groupId and e.seq < :beforeSeq
               and (e.sender is null or e.sender.id not in :hidden)
               and e.moderationStatus is null and e.id not in :reported
             order by e.seq desc""")
    List<GroupEvent> findVisibleFeed(@org.springframework.data.repository.query.Param("groupId") Long groupId,
                                     @org.springframework.data.repository.query.Param("beforeSeq") Long beforeSeq,
                                     @org.springframework.data.repository.query.Param("hidden") java.util.Collection<Long> hidden,
                                     @org.springframework.data.repository.query.Param("reported") java.util.Collection<Long> reported,
                                     Pageable pageable);

    /** {@link #findAllByGroupIdAndSeqGreaterThanOrderBySeqAsc} + 차단 관계인 사람의 글 제외(문서 40 R3). */
    @org.springframework.data.jpa.repository.Query("""
            select e from GroupEvent e
             where e.group.id = :groupId and e.seq > :afterSeq
               and (e.sender is null or e.sender.id not in :hidden)
               and e.moderationStatus is null and e.id not in :reported
             order by e.seq asc""")
    List<GroupEvent> findVisibleAfter(@org.springframework.data.repository.query.Param("groupId") Long groupId,
                                      @org.springframework.data.repository.query.Param("afterSeq") Long afterSeq,
                                      @org.springframework.data.repository.query.Param("hidden") java.util.Collection<Long> hidden,
                                      @org.springframework.data.repository.query.Param("reported") java.util.Collection<Long> reported);


    /**
     * 자동 숨김(문서 40 R2) — 아직 정상(null)일 때만 HIDDEN 으로. 조건부라 동시 신고 여럿이 기준을 같이 넘어도 한 번만 전환된다
     * (반환값 1 인 쪽만 «내가 숨겼다»). 이미 REMOVED 면 건드리지 않는다.
     */
    @org.springframework.data.jpa.repository.Modifying(clearAutomatically = true, flushAutomatically = true)
    @org.springframework.data.jpa.repository.Query("update GroupEvent x set x.moderationStatus = "
            + "com.shadowfit.model.moderation.ModerationStatus.HIDDEN where x.id = :id and x.moderationStatus is null")
    int hideIfVisible(@org.springframework.data.repository.query.Param("id") Long id);

    // 리액션 대상 — 프론트가 가진 식별자가 (groupId, seq) 라 id 가 아니라 이걸로 찾는다(§4-5 ③).
    Optional<GroupEvent> findByGroupIdAndSeq(Long groupId, Long seq);

    /** 관리자 신고 목록 — 모임 이름까지 한 번에 읽는다(글마다 따로 읽지 않는다, #1365). */
    @org.springframework.data.jpa.repository.Query("select e from GroupEvent e join fetch e.group where e.id in :ids")
    List<GroupEvent> findAllWithGroupByIdIn(@org.springframework.data.repository.query.Param("ids") java.util.Collection<Long> ids);
}