package com.shadowfit.repository.group;

import com.shadowfit.model.group.EventCheer;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface EventCheerRepository extends JpaRepository<EventCheer, Long> {

    boolean existsByEventIdAndMemberId(Long eventId, Long memberId);

    /** 피드 한 페이지의 응원 전부 — 글마다 쿼리를 따로 날리지 않는다. 오래된 것부터(화면에 쌓이는 순서). */
    @Query("select c from EventCheer c join fetch c.member where c.event.id in :eventIds order by c.createdAt asc, c.id asc")
    List<EventCheer> findAllByEventIds(@Param("eventIds") Collection<Long> eventIds);

    /**
     * 자동 숨김(문서 40 R2) — 아직 정상(null)일 때만 HIDDEN 으로. 조건부라 동시 신고 여럿이 기준을 같이 넘어도 한 번만 전환된다
     * (반환값 1 인 쪽만 «내가 숨겼다»). 이미 REMOVED 면 건드리지 않는다.
     */
    @org.springframework.data.jpa.repository.Modifying(clearAutomatically = true, flushAutomatically = true)
    @org.springframework.data.jpa.repository.Query("update EventCheer x set x.moderationStatus = "
            + "com.shadowfit.model.moderation.ModerationStatus.HIDDEN where x.id = :id and x.moderationStatus is null")
    int hideIfVisible(@org.springframework.data.repository.query.Param("id") Long id);

    /** 지우기·고치기용 — 잠그지 않으면 읽은 뒤에 커밋된 자동 숨김이나 지우기를 못 보고 옛 상태로 판단한다. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from EventCheer c where c.event.id = :eventId and c.member.id = :memberId")
    Optional<EventCheer> findForUpdate(@Param("eventId") Long eventId, @Param("memberId") Long memberId);

    /** 신고용 — 잠그지 않으면 신고가 커밋되기 전에 작성자가 행을 지워 신고가 끊긴다. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from EventCheer c where c.id = :id")
    Optional<EventCheer> findByIdForUpdate(@Param("id") Long id);

    /** 관리자 신고 목록 — 글과 모임 이름까지 한 번에 읽는다(응원마다 따로 읽지 않는다, #1365). */
    @Query("select c from EventCheer c join fetch c.event e join fetch e.group where c.id in :ids")
    List<EventCheer> findAllWithGroupByIdIn(@Param("ids") Collection<Long> ids);
}
