package com.shadowfit.service.moderation;

import com.shadowfit.repository.member.RefreshTokenRepository;
import com.shadowfit.dto.admin.AdminMemberSuspendRequestDto;
import com.shadowfit.model.member.UserRole;
import com.shadowfit.repository.member.MemberRepository;
import com.shadowfit.repository.notification.PushTokenRepository;
import com.shadowfit.service.group.GroupSocketRegistry;
import java.time.temporal.ChronoUnit;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.shadowfit.dto.common.PageResponse;
import com.shadowfit.dto.moderation.AdminReportTargetDto;
import com.shadowfit.dto.moderation.ModerationActionDto;
import com.shadowfit.global.error.BusinessException;
import com.shadowfit.global.error.ErrorCode;
import com.shadowfit.model.group.EventCheer;
import com.shadowfit.model.group.GroupEvent;
import com.shadowfit.model.member.Member;
import com.shadowfit.model.moderation.ModerationAction;
import com.shadowfit.model.moderation.ModerationActionType;
import com.shadowfit.model.moderation.ModerationStatus;
import com.shadowfit.model.moderation.ReportReason;
import com.shadowfit.model.moderation.ReportStatus;
import com.shadowfit.model.moderation.ReportTargetType;
import com.shadowfit.repository.group.EventCheerRepository;
import com.shadowfit.repository.group.GroupEventRepository;
import com.shadowfit.repository.moderation.ContentReportRepository;
import com.shadowfit.repository.moderation.ModerationActionRepository;
import com.shadowfit.service.group.FeedPhotoUrlSigner;
import com.shadowfit.service.member.AdminMemberService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.time.Clock;

/**
 * 관리자 신고 처리(문서 40 R2·R4). 신고는 대상 단위로 묶어 보여 주고, 처리도 대상 단위다 — 그 대상의 검토 전 신고가 한꺼번에 닫힌다.
 * 모든 조치는 {@code moderation_actions} 에 남는다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AdminModerationService {

    private final EntityManager em;
    private final ContentReportRepository reportRepository;
    private final ModerationActionRepository actionRepository;
    private final ObjectMapper objectMapper;
    private final MemberRepository memberRepository;
    private final GroupEventRepository groupEventRepository;
    private final EventCheerRepository eventCheerRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final PushTokenRepository pushTokenRepository;
    private final GroupSocketRegistry groupSocketRegistry;
    private final FeedPhotoUrlSigner photoUrls;
    private final Clock clock; // «지금» 의 기준 — ClockConfig 빈(#640)

    /** 신고된 대상 목록 — 첫 신고가 오래된 것부터(오래 기다린 것을 먼저 본다). {@code type} 이 null 이면 전부. */
    @Transactional(readOnly = true)
    public PageResponse<AdminReportTargetDto> targets(ReportStatus status, ReportTargetType type, int page, int size) {
        int safeSize = size <= 0 ? AdminMemberService.DEFAULT_PAGE_SIZE : Math.min(size, AdminMemberService.MAX_PAGE_SIZE);
        int safePage = PageResponse.safePage(page, safeSize);
        String where = " WHERE status = :status" + (type == null ? "" : " AND target_type = :type");

        var countQ = em.createNativeQuery("SELECT COUNT(*) FROM (SELECT 1 FROM content_reports" + where
                + " GROUP BY target_type, target_id) t");
        var listQ = em.createNativeQuery("SELECT target_type, target_id, MAX(target_owner_id), COUNT(*), MIN(created_at), MAX(created_at)"
                + " FROM content_reports" + where
                + " GROUP BY target_type, target_id ORDER BY MIN(created_at), target_type, target_id");
        countQ.setParameter("status", status.name());
        listQ.setParameter("status", status.name());
        if (type != null) {
            countQ.setParameter("type", type.name());
            listQ.setParameter("type", type.name());
        }
        long total = ((Number) countQ.getSingleResult()).longValue();
        @SuppressWarnings("unchecked")
        List<Object[]> rows = listQ.setFirstResult(safePage * safeSize).setMaxResults(safeSize).getResultList();

        Map<ReportTargetType, List<Long>> idsByType = new EnumMap<>(ReportTargetType.class);
        for (Object[] r : rows) {
            idsByType.computeIfAbsent(ReportTargetType.valueOf((String) r[0]), k -> new ArrayList<>()).add(((Number) r[1]).longValue());
        }
        Map<String, Map<ReportReason, Long>> reasons = new HashMap<>();
        idsByType.forEach((t, ids) -> {
            for (ContentReportRepository.ReasonCount c : reportRepository.countReasons(t, ids, status)) {
                reasons.computeIfAbsent(t + ":" + c.getTargetId(), k -> new EnumMap<>(ReportReason.class))
                        .put(c.getReason(), c.getCount());
            }
        });

        Map<Long, List<String>> reportedTexts = new HashMap<>();
        List<Long> cheerIds = idsByType.getOrDefault(ReportTargetType.CHEER, List.of());
        if (!cheerIds.isEmpty()) {
            for (ContentReportRepository.ReportedText rt : reportRepository.findReportedTexts(cheerIds, status)) {
                List<String> texts = reportedTexts.computeIfAbsent(rt.getTargetId(), k -> new ArrayList<>());
                if (!texts.contains(rt.getText())) {
                    texts.add(rt.getText());
                }
            }
        }

        // 줄마다 따로 읽으면 쿼리가 대상 수만큼 늘어난다(#1365) — 작성자와 대상을 종류별로 한 번에 읽는다.
        Map<Long, Member> owners = byId(rows.stream().map(r -> ((Number) r[2]).longValue()).distinct().toList(),
                memberRepository::findAllById, Member::getId);
        Map<Long, GroupEvent> posts = byId(idsByType.getOrDefault(ReportTargetType.FEED_POST, List.of()),
                groupEventRepository::findAllWithGroupByIdIn, GroupEvent::getId);
        Map<Long, EventCheer> cheers = byId(cheerIds, eventCheerRepository::findAllWithGroupByIdIn, EventCheer::getId);

        List<AdminReportTargetDto> items = rows.stream().map(r -> {
            ReportTargetType t = ReportTargetType.valueOf((String) r[0]);
            long id = ((Number) r[1]).longValue();
            Member owner = owners.get(((Number) r[2]).longValue());
            return describe(t, id, owner, posts.get(id), cheers.get(id), t == ReportTargetType.CHEER ? reportedTexts.getOrDefault(id, List.of()) : List.of(),
                    ((Number) r[3]).longValue(),
                    reasons.getOrDefault(t + ":" + id, Map.of()), toTime(r[4]), toTime(r[5]));
        }).toList();
        return PageResponse.of(items, safePage, safeSize, total);
    }

    /** 삭제 — 글·응원을 REMOVED 로, 검토 전 신고를 ACTIONED 로. 사용자 신고에는 없다(기각하거나 정지한다). */
    @Transactional
    public void remove(ReportTargetType type, Long targetId, String adminEmail, String reason) {
        if (type == ReportTargetType.MEMBER) {
            throw new BusinessException(ErrorCode.MODERATION_ACTION_NOT_SUPPORTED);
        }
        moderatable(type, targetId).accept(ModerationStatus.REMOVED);
        reportRepository.resolveOpen(type, targetId, ReportStatus.ACTIONED, LocalDateTime.now(clock), adminEmail);
        record(adminEmail, ModerationActionType.REMOVE_CONTENT, type, targetId, reason);
    }

    /** 복구·기각 — 글·응원은 숨김을 풀고, 검토 전 신고를 DISMISSED 로(다음 자동 숨김 판정에 안 센다). 사용자 신고는 기각만. */
    @Transactional
    public void restore(ReportTargetType type, Long targetId, String adminEmail, String reason) {
        if (type == ReportTargetType.MEMBER) {
            if (em.find(Member.class, targetId) == null) {
                throw new BusinessException(ErrorCode.REPORT_TARGET_NOT_FOUND);
            }
            reportRepository.resolveOpen(type, targetId, ReportStatus.DISMISSED, LocalDateTime.now(clock), adminEmail);
            record(adminEmail, ModerationActionType.DISMISS_REPORT, type, targetId, reason);
            return;
        }
        // 잠그고 읽는다 — 읽은 뒤에 자동 숨김이 커밋되면 옛 값(null)에 null 을 넣는 셈이라 UPDATE 가 안 나가고, 신고만 닫힌 채 숨겨져 있다.
        Object target = type == ReportTargetType.FEED_POST
                ? em.find(GroupEvent.class, targetId, LockModeType.PESSIMISTIC_WRITE)
                : em.find(EventCheer.class, targetId, LockModeType.PESSIMISTIC_WRITE);
        if (target == null) {
            // 작성자가 먼저 지웠거나 모임이 없어졌다 — 되돌릴 것은 없지만 신고는 닫을 수 있어야 한다. 못 닫으면 «24시간 넘음» 이 영영
            // 남는다(2026-12-25). 닫을 신고도 없으면 예전처럼 404.
            if (reportRepository.resolveOpen(type, targetId, ReportStatus.DISMISSED, LocalDateTime.now(clock), adminEmail) == 0) {
                throw new BusinessException(ErrorCode.REPORT_TARGET_NOT_FOUND);
            }
            record(adminEmail, ModerationActionType.DISMISS_REPORT, type, targetId, reason);
            return;
        }
        moderatable(type, targetId).accept(null);
        reportRepository.resolveOpen(type, targetId, ReportStatus.DISMISSED, LocalDateTime.now(clock), adminEmail);
        // 작성자가 이미 지운 응원은 복구해도 보이지 않는다 — 신고만 닫은 것이다.
        boolean withdrawn = target instanceof EventCheer c && c.isWithdrawn();
        record(adminEmail, withdrawn ? ModerationActionType.DISMISS_REPORT : ModerationActionType.RESTORE_CONTENT, type, targetId, reason);
    }

    /**
     * 회원 정지(문서 40 R4) — 로그인·토큰 갱신·API 가 막히고 그 사람의 글·응원이 안 보인다(지우지 않는다). 이미 정지 중이면 지금부터
     * 새 기간으로 바꾼다. 그 회원에 대한 검토 전 신고(MEMBER)는 ACTIONED 로 닫는다 — 글·응원 신고는 따로 판단할 일이라 남긴다.
     *
     * <p>기록의 사유 앞에 기간을 붙인다 — 조치 기록만 보고 «얼마나» 를 알 수 있어야 한다.
     */
    @Transactional
    public void suspend(Long memberId, AdminMemberSuspendRequestDto.Period period, String reason, String adminEmail) {
        Member member = memberRepository.findByIdForUpdate(memberId)
                .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND));
        if (member.getRole() == UserRole.ADMIN) {
            throw new BusinessException(ErrorCode.ADMIN_SUSPEND_ADMIN_FORBIDDEN);
        }
        // DB 의 DATETIME 은 초 단위다 — 여기서 잘라 응답과 저장값이 같게 한다.
        LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
        memberRepository.updateSuspendedUntil(memberId,
                period.getDays() == null ? Member.SUSPENDED_FOREVER : now.plusDays(period.getDays()));
        // 로그아웃과 같은 범위로 끊는다 — 갱신 경로와 푸시.
        refreshTokenRepository.deleteByMemberId(memberId);
        pushTokenRepository.deleteByMemberId(memberId);
        reportRepository.resolveOpen(ReportTargetType.MEMBER, memberId, ReportStatus.ACTIONED, now, adminEmail);
        record(adminEmail, ModerationActionType.SUSPEND, ReportTargetType.MEMBER, memberId,
                period.getLabel() + (reason == null || reason.isBlank() ? "" : " · " + reason.strip()));
        // 커밋된 뒤에 끊는다 — 먼저 끊으면 앱이 바로 다시 붙을 때 핸드셰이크가 아직 «정상» 을 본다.
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                groupSocketRegistry.disconnectMember(memberId);
            }
        });
    }

    /** 정지 해제 — 글·응원이 다시 보이고 바로 로그인할 수 있다. 정지 중이 아니면 아무것도 하지 않는다(기록도 없음, 멱등). */
    @Transactional
    public void unsuspend(Long memberId, String reason, String adminEmail) {
        Member member = memberRepository.findByIdForUpdate(memberId)
                .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND));
        if (!member.isSuspendedAt(LocalDateTime.now(clock))) {
            return;
        }
        memberRepository.updateSuspendedUntil(memberId, null);
        record(adminEmail, ModerationActionType.UNSUSPEND, ReportTargetType.MEMBER, memberId, reason);
    }

    @Transactional(readOnly = true)
    public PageResponse<ModerationActionDto> actions(ReportTargetType type, Long targetId, int page, int size) {
        int safeSize = size <= 0 ? AdminMemberService.DEFAULT_PAGE_SIZE : Math.min(size, AdminMemberService.MAX_PAGE_SIZE);
        int safePage = PageResponse.safePage(page, safeSize);
        var found = actionRepository.search(type, targetId, PageRequest.of(safePage, safeSize));
        return PageResponse.of(found.map(ModerationActionDto::from).getContent(), safePage, safeSize, found.getTotalElements());
    }

    private java.util.function.Consumer<ModerationStatus> moderatable(ReportTargetType type, Long targetId) {
        if (type == ReportTargetType.FEED_POST) {
            GroupEvent e = em.find(GroupEvent.class, targetId);
            if (e == null) {
                throw new BusinessException(ErrorCode.REPORT_TARGET_NOT_FOUND);
            }
            return e::moderate;
        }
        EventCheer c = em.find(EventCheer.class, targetId);
        if (c == null) {
            throw new BusinessException(ErrorCode.REPORT_TARGET_NOT_FOUND);
        }
        return c::moderate;
    }

    private void record(String adminEmail, ModerationActionType action, ReportTargetType type, Long targetId, String reason) {
        actionRepository.save(ModerationAction.builder().adminEmail(adminEmail).action(action)
                .targetType(type).targetId(targetId)
                .reason(reason == null || reason.isBlank() ? null : reason.strip()).build());
        log.info("관리자 검수 조치 — {} {} {}", action, type, targetId); // 누가: MDC actor(member_id)와 위 기록. 이메일은 로그에 안 남긴다
    }

    /** id 로 한 번에 읽어 찾기 쉽게 묶는다. 이미 지워진 대상은 빠진다. id 가 없으면 쿼리를 보내지 않는다. */
    private static <T> Map<Long, T> byId(List<Long> ids, Function<List<Long>, List<T>> load, Function<T, Long> idOf) {
        return ids.isEmpty() ? Map.of() : load.apply(ids).stream().collect(Collectors.toMap(idOf, Function.identity()));
    }

    private AdminReportTargetDto describe(ReportTargetType t, long id, Member owner, GroupEvent e, EventCheer c,
                                          List<String> reportedTexts, long count,
                                          Map<ReportReason, Long> reasons, LocalDateTime first, LocalDateTime last) {
        Long ownerId = owner == null ? null : owner.getId();
        String ownerName = owner == null ? null : owner.getUsername();
        LocalDateTime suspended = owner == null ? null : owner.getSuspendedUntil();
        return switch (t) {
            case FEED_POST -> {
                if (e == null) {
                    yield new AdminReportTargetDto(t, id, false, ownerId, ownerName, suspended, null, null, null, reportedTexts, null, null, count, reasons, first, last);
                }
                JsonNode p = parse(e.getPayload());
                yield new AdminReportTargetDto(t, id, true, ownerId, ownerName, suspended, e.getGroup().getId(), e.getGroup().getName(),
                        text(p, "caption"), reportedTexts, photoUrls.sign(text(p, "photoUrl")), e.getModerationStatus(), count, reasons, first, last);
            }
            case CHEER -> {
                if (c == null) {
                    yield new AdminReportTargetDto(t, id, false, ownerId, ownerName, suspended, null, null, null, reportedTexts, null, null, count, reasons, first, last);
                }
                // 작성자가 지운 것은 «지워짐» 으로 보이되 숨김 상태는 준다 — 관리자가 삭제로 확정해 다시 쓰지 못하게 할 수 있다.
                yield new AdminReportTargetDto(t, id, !c.isWithdrawn(), ownerId, ownerName, suspended, c.getEvent().getGroup().getId(),
                        c.getEvent().getGroup().getName(), c.isWithdrawn() ? null : c.getMessage(), reportedTexts, null, c.getModerationStatus(), count, reasons, first, last);
            }
            case MEMBER -> new AdminReportTargetDto(t, id, owner != null, ownerId, ownerName, suspended, null, null,
                    ownerName, reportedTexts, owner == null ? null : owner.getProfileImageUrl(), null, count, reasons, first, last);
        };
    }

    private JsonNode parse(String payload) {
        try {
            return objectMapper.readTree(payload == null ? "{}" : payload);
        } catch (Exception e) {
            return objectMapper.createObjectNode();
        }
    }

    private static String text(JsonNode p, String field) {
        // 클라이언트가 보낸 payload 라 객체·배열일 수 있다 — Jackson 3 의 asString() 은 그때 예외를 던진다(2 는 빈 글자).
        return p.hasNonNull(field) ? p.get(field).asString("") : null;
    }

    private static LocalDateTime toTime(Object v) {
        if (v instanceof Timestamp ts) {
            return ts.toLocalDateTime();
        }
        if (v instanceof LocalDateTime ldt) {
            return ldt;
        }
        return v == null ? null : LocalDateTime.parse(v.toString().replace(' ', 'T'));
    }
}
