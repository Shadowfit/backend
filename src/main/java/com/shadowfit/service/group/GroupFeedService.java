package com.shadowfit.service.group;

import com.shadowfit.service.photo.FeedPhotoUrlSigner;
import com.shadowfit.dto.group.EventCheerDto;
import com.shadowfit.dto.group.GroupEventResponseDto;
import com.shadowfit.dto.group.GroupFeedResponseDto;
import com.shadowfit.dto.group.ReactionSummaryDto;
import com.shadowfit.model.group.EventCheer;
import com.shadowfit.repository.group.EventCheerRepository;
import com.shadowfit.global.error.BusinessException;
import com.shadowfit.global.error.ErrorCode;
import com.shadowfit.model.group.GroupEvent;
import com.shadowfit.model.group.ReactionKind;
import com.shadowfit.model.member.Member;
import com.shadowfit.repository.group.EventReactionRepository;
import com.shadowfit.repository.group.GroupEventRepository;
import com.shadowfit.repository.member.MemberRepository;
import com.shadowfit.service.member.AdminMemberService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * 모임 피드 읽기 + 리액션 — social-cheer-and-group-feed.md §4-5.
 *
 * <p>피드는 {@code group_events} 를 최신순 keyset 으로 읽고 리액션 카운트·내 리액션을 쿼리 둘로 붙인다
 * (한 페이지에 N+1 없음). 리액션 쓰기는 멱등 — PUT 은 «있으면 그대로», DELETE 는 «없으면 그대로», 둘 다 갱신된
 * 요약을 돌려준다. 알림·WS 발행은 없다(§3-D 결정).
 *
 * <p>권한은 «같은 그룹 ACTIVE» 하나 — 피드 읽기·리액션 모두 {@link GroupService#assertActiveMember}.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class GroupFeedService {

    private final GroupService groupService;
    private final GroupEventRepository groupEventRepository;
    private final EventReactionRepository eventReactionRepository;
    private final EventReactionStore eventReactionStore;
    private final MemberRepository memberRepository;
    private final EventCheerRepository eventCheerRepository;
    private final FeedPhotoUrlSigner photoUrls;
    private final com.shadowfit.service.member.MemberBlockService memberBlockService;
    private final com.shadowfit.repository.moderation.ContentReportRepository contentReportRepository;
    private final com.shadowfit.service.moderation.ProfanityFilter profanityFilter;
    private final com.shadowfit.service.member.ConsentService consentService;
    private final TransactionTemplate tx;

    @Transactional(readOnly = true)
    public GroupFeedResponseDto feed(Long groupId, Long memberId, Long beforeSeq, int size) {
        groupService.assertActiveMember(groupId, memberId);
        // 기본 20·상한 100 — 알림 목록과 같은 값(관례 통일, §4-5 ②).
        int safeSize = size <= 0 ? AdminMemberService.DEFAULT_PAGE_SIZE : Math.min(size, AdminMemberService.MAX_PAGE_SIZE);
        long cursor = beforeSeq == null ? Long.MAX_VALUE : beforeSeq;

        // 차단 관계(양방향)인 사람의 글·응원은 빼고 준다(문서 40 R3). 리액션은 개수뿐이라 그대로 센다.
        // 검수 상태가 있는(숨김·삭제) 글과 내가 신고한 글도 뺀다(R2) — 같은 쿼리에서 거르므로 커서 규칙이 그대로다.
        java.util.Set<Long> hidden = memberBlockService.hiddenMemberIds(memberId);
        List<GroupEvent> events = groupEventRepository.findVisibleFeed(groupId, cursor,
                com.shadowfit.service.member.MemberBlockService.forNotIn(hidden),
                com.shadowfit.service.member.MemberBlockService.forNotIn(reportedBy(memberId,
                        com.shadowfit.model.moderation.ReportTargetType.FEED_POST)),
                PageRequest.of(0, safeSize));
        Map<Long, ReactionSummaryDto> summaries = summarize(events, memberId);
        Map<Long, List<EventCheerDto>> cheers = cheersOf(events, memberId, hidden);

        List<GroupFeedResponseDto.Item> items = events.stream()
                .map(e -> GroupFeedResponseDto.Item.of(e, summaries.get(e.getId()), cheers.get(e.getId()),
                        photoUrls.signPayload(e.getPayload())))
                .toList();
        Long next = items.size() == safeSize ? items.get(items.size() - 1).getSeq() : null;
        return GroupFeedResponseDto.builder().items(items).nextBeforeSeq(next).build();
    }

    /** 재연결 백필 — {@code afterSeq} 뒤에 온 이벤트를 seq 오름차순으로 전부. */
    @Transactional(readOnly = true)
    public List<GroupEventResponseDto> eventsAfter(Long groupId, Long memberId, Long afterSeq) {
        groupService.assertActiveMember(groupId, memberId);
        // 차단 관계인 사람의 글은 빼고 준다(문서 40 R3) — 피드와 같은 규칙. 실시간 WS 이벤트는 앱이 거른다.
        // 숨김·삭제된 글과 내가 신고한 글도 뺀다(문서 40 R2) — 피드와 같은 규칙.
        return groupEventRepository.findVisibleAfter(groupId, afterSeq,
                        com.shadowfit.service.member.MemberBlockService.forNotIn(
                                memberBlockService.hiddenMemberIds(memberId)),
                        com.shadowfit.service.member.MemberBlockService.forNotIn(reportedBy(memberId,
                                com.shadowfit.model.moderation.ReportTargetType.FEED_POST))).stream()
                .map(e -> GroupEventResponseDto.from(e, photoUrls.signPayload(e.getPayload())))
                .toList();
    }

    /** 있으면 그대로, 없으면 만든다 — 어느 쪽이든 갱신된 요약(§4-5 ④). */
    public ReactionSummaryDto react(Long groupId, Long seq, Long memberId, ReactionKind kind) {
        GroupEvent event = target(groupId, seq, memberId);
        if (!eventReactionRepository.existsByEventIdAndMemberIdAndKind(event.getId(), memberId, kind)) {
            Member member = memberRepository.findById(memberId)
                    .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND));
            try {
                eventReactionStore.insert(event, member, kind);
            } catch (DataIntegrityViolationException e) {
                // 무결성 위반은 둘 중 하나다 — 더블탭(UNIQUE: 위 exists 와 INSERT 사이에 같은 요청이 먼저 넣었다)이면
                // 원하는 상태(«하나 있음»)가 이미 됐으므로 성공이고, FK(그새 그룹 삭제·회원 탈퇴)면 저장이 안 된 것이라
                // 200 을 주면 거짓이다. 행이 있는지로 가른다.
                if (!eventReactionRepository.existsByEventIdAndMemberIdAndKind(event.getId(), memberId, kind)) {
                    throw e;
                }
                log.debug("리액션 중복 INSERT — 이미 있음 (eventId={}, memberId={}, kind={})", event.getId(), memberId, kind);
            }
        }
        return summaryOf(event, memberId);
    }

    /** 있으면 지우고, 없으면 그대로 — 어느 쪽이든 갱신된 요약. */
    public ReactionSummaryDto unreact(Long groupId, Long seq, Long memberId, ReactionKind kind) {
        GroupEvent event = target(groupId, seq, memberId);
        eventReactionStore.delete(event.getId(), memberId, kind);
        return summaryOf(event, memberId);
    }

    /**
     * 응원 한마디 — 한 글에 회원당 한 줄(V27 UNIQUE). 있으면 문구를 바꾸고 없으면 만든다. 응답은 그 글의 응원 전부.
     * 리액션처럼 알림 · WS 발행은 없다 — 화면을 다시 열면 보인다.
     *
     * <p>첫 응원을 동시에 두 번 보내면 늦은 쪽이 UNIQUE 에 걸린다. 그 트랜잭션은 못 살리므로 새 트랜잭션으로 한 번 더 한다 —
     * 이번에는 먼저 저장된 줄이 보여 문구 바꾸기가 된다. 그래서 {@code @Transactional} 을 붙이지 않는다.
     */
    public List<EventCheerDto> cheer(Long groupId, Long seq, Long memberId, String message) {
        try {
            return tx.execute(s -> writeCheer(groupId, seq, memberId, message));
        } catch (DataIntegrityViolationException e) {
            return tx.execute(s -> writeCheer(groupId, seq, memberId, message));
        }
    }

    private List<EventCheerDto> writeCheer(Long groupId, Long seq, Long memberId, String message) {
        consentService.requireCommunity(memberId);
        GroupEvent event = target(groupId, seq, memberId);
        profanityFilter.check(message);
        String text = message.strip();
        // 있을 때만 잠근다 — 없는 행을 잠그면 빈 자리(갭)가 잠겨, 같은 글에 첫 응원이 동시에 오면 교착이 난다.
        Optional<EventCheer> mine = eventCheerRepository.existsByEventIdAndMemberId(event.getId(), memberId)
                ? eventCheerRepository.findForUpdate(event.getId(), memberId) : Optional.empty();
        mine.ifPresentOrElse(
                c -> c.changeMessage(text),
                () -> eventCheerRepository.save(EventCheer.builder()
                        .event(event)
                        .member(memberRepository.findById(memberId)
                                .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND)))
                        .message(text)
                        .build()));
        eventCheerRepository.flush();
        return cheersOf(List.of(event), memberId, memberBlockService.hiddenMemberIds(memberId)).get(event.getId());
    }

    /**
     * 내 응원 지우기 — 없어도 200(멱등). 신고됐거나 숨김·삭제된 응원은 행을 남긴다 — 지우고 다시 쓰면 새 행이라 숨김이
     * 풀리고 신고 수도 처음부터 다시 셌다(2026-12-26).
     */
    // READ COMMITTED — 기본(REPEATABLE READ)이면 아래 신고 확인이 잠금을 기다리기 전의 스냅숏을 봐서, 기다리는 동안 커밋된 신고를 놓친다.
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<EventCheerDto> uncheer(Long groupId, Long seq, Long memberId) {
        GroupEvent event = target(groupId, seq, memberId);
        eventCheerRepository.findForUpdate(event.getId(), memberId).ifPresent(c -> {
            if (c.getModerationStatus() == null && !contentReportRepository.existsByTargetTypeAndTargetId(
                    com.shadowfit.model.moderation.ReportTargetType.CHEER, c.getId())) {
                eventCheerRepository.delete(c);
            } else {
                c.withdraw();
            }
        });
        eventCheerRepository.flush();
        return cheersOf(List.of(event), memberId, memberBlockService.hiddenMemberIds(memberId)).get(event.getId());
    }

    /** 이벤트 목록의 응원을 쿼리 하나로 — 응원이 없는 글은 빈 리스트. 차단 관계인 사람의 응원은 뺀다(문서 40 R3). */
    private Map<Long, List<EventCheerDto>> cheersOf(List<GroupEvent> events, Long viewerId, java.util.Set<Long> hidden) {
        // 숨김·삭제된 응원과 내가 신고한 응원도 뺀다(R2).
        java.util.Set<Long> reported = reportedBy(viewerId, com.shadowfit.model.moderation.ReportTargetType.CHEER);
        Map<Long, List<EventCheerDto>> out = new HashMap<>();
        events.forEach(e -> out.put(e.getId(), new ArrayList<>()));
        if (!events.isEmpty()) {
            for (EventCheer c : eventCheerRepository.findAllByEventIds(events.stream().map(GroupEvent::getId).toList())) {
                if (hidden.contains(c.getMember().getId()) || c.getModerationStatus() != null || c.isWithdrawn()
                        || reported.contains(c.getId())) {
                    continue;
                }
                out.get(c.getEvent().getId()).add(EventCheerDto.from(c));
            }
        }
        return out;
    }

    private GroupEvent target(Long groupId, Long seq, Long memberId) {
        groupService.assertActiveMember(groupId, memberId);
        GroupEvent event = groupEventRepository.findByGroupIdAndSeq(groupId, seq)
                .orElseThrow(() -> new BusinessException(ErrorCode.GROUP_EVENT_NOT_FOUND));
        // 차단 관계이거나 정지 중인 사람의 글, 숨김·삭제된 글, 내가 신고한 글에는 반응·응원을 못 단다 —
        // 피드에서 안 보이는 글이므로 «없는 글» 과 같은 404.
        if (event.getSender() != null && memberBlockService.isHiddenFrom(memberId, event.getSender().getId())) {
            throw new BusinessException(ErrorCode.GROUP_EVENT_NOT_FOUND);
        }
        if (event.getModerationStatus() != null || contentReportRepository.existsByReporterIdAndTargetTypeAndTargetId(
                memberId, com.shadowfit.model.moderation.ReportTargetType.FEED_POST, event.getId())) {
            throw new BusinessException(ErrorCode.GROUP_EVENT_NOT_FOUND);
        }
        return event;
    }

    private java.util.Set<Long> reportedBy(Long memberId, com.shadowfit.model.moderation.ReportTargetType type) {
        return new java.util.HashSet<>(contentReportRepository.findTargetIdsByReporter(memberId, type));
    }

    private ReactionSummaryDto summaryOf(GroupEvent event, Long memberId) {
        return summarize(List.of(event), memberId).get(event.getId());
    }

    /** 이벤트 목록의 요약을 쿼리 둘로 — 카운트(GROUP BY)와 내 것(IN + member). 없는 종류는 0 으로 채운다(⑨). */
    private Map<Long, ReactionSummaryDto> summarize(List<GroupEvent> events, Long memberId) {
        Map<Long, Map<ReactionKind, Long>> counts = new HashMap<>();
        Map<Long, List<ReactionKind>> mine = new HashMap<>();
        for (GroupEvent e : events) {
            Map<ReactionKind, Long> zero = new EnumMap<>(ReactionKind.class);
            for (ReactionKind k : ReactionKind.values()) {
                zero.put(k, 0L);
            }
            counts.put(e.getId(), zero);
            mine.put(e.getId(), new ArrayList<>());
        }
        if (!events.isEmpty()) {
            List<Long> ids = events.stream().map(GroupEvent::getId).toList();
            for (EventReactionRepository.KindCount c : eventReactionRepository.countByEventIds(ids)) {
                counts.get(c.eventId()).put(c.kind(), c.count());
            }
            for (EventReactionRepository.MemberKind m : eventReactionRepository.findKindsByEventIdsAndMemberId(ids, memberId)) {
                mine.get(m.eventId()).add(m.kind());
            }
        }
        return events.stream().collect(Collectors.toMap(GroupEvent::getId, e -> ReactionSummaryDto.builder()
                .reactions(counts.get(e.getId()))
                .myReactions(mine.get(e.getId()))
                .build()));
    }
}
