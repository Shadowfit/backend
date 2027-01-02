package com.shadowfit.service.group;

import com.shadowfit.global.error.BusinessException;
import com.shadowfit.global.error.ErrorCode;
import com.shadowfit.model.group.EventCheer;
import com.shadowfit.model.group.GroupEvent;
import com.shadowfit.model.group.GroupMemberStatus;
import com.shadowfit.model.member.Member;
import com.shadowfit.model.moderation.ModerationStatus;
import com.shadowfit.model.moderation.ReportTargetType;
import com.shadowfit.repository.group.EventCheerRepository;
import com.shadowfit.repository.group.GroupEventRepository;
import com.shadowfit.repository.group.GroupMemberRepository;
import com.shadowfit.service.photo.FeedPhotoUrlSigner;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 신고 처리(moderation)가 모임의 글·응원을 읽고 바꾸는 창구(#1408). 모임 표와 글 내용(payload)의 모양은 이 안에서만 안다.
 *
 * <p>트랜잭션을 열지 않는다 — 신고 저장·조치 기록과 함께 커밋되어야 하므로 부르는 쪽의 트랜잭션 안에서 부른다.
 * {@code type} 은 FEED_POST 와 CHEER 만 받는다.
 */
@Component
@RequiredArgsConstructor
public class GroupContentAccess {

    private final EntityManager em;
    private final GroupEventRepository posts;
    private final EventCheerRepository cheers;
    private final GroupMemberRepository members;
    private final ObjectMapper objectMapper;
    private final FeedPhotoUrlSigner photoUrls;

    /** 신고할 대상. {@code cheerText} 는 신고 당시의 응원 문구(글은 null). */
    public record Reportable(Member owner, String cheerText) {
    }

    /** 관리자에게 보여 줄 내용. 작성자가 지운 응원은 {@code visible} 이 false 이고 문구가 없지만 숨김 상태는 있다. */
    public record Content(boolean visible, Long groupId, String groupName, String text, String photoUrl, ModerationStatus status) {
    }

    public enum Restored { MISSING, WITHDRAWN, VISIBLE }

    /** 신고자가 볼 수 있는 대상만 준다. 없거나 그 모임의 활동 멤버가 아니면 404. 응원은 잠근다 — 신고가 커밋되기 전에 작성자가 지우지 못하게. */
    public Reportable findReportable(ReportTargetType type, Long id, Long reporterId) {
        if (type == ReportTargetType.FEED_POST) {
            GroupEvent post = posts.findById(id).orElseThrow(GroupContentAccess::notFound);
            assertActiveMember(post.getGroup().getId(), reporterId);
            if (post.getSender() == null) {
                throw new BusinessException(ErrorCode.REPORT_TARGET_NOT_REPORTABLE);
            }
            return new Reportable(post.getSender(), null);
        }
        EventCheer cheer = cheers.findByIdForUpdate(id).orElseThrow(GroupContentAccess::notFound);
        assertActiveMember(cheer.getEvent().getGroup().getId(), reporterId);
        if (cheer.isWithdrawn()) {
            throw notFound();
        }
        return new Reportable(cheer.getMember(), cheer.getMessage());
    }

    public boolean shareActiveGroup(Long memberId, Long otherId) {
        return members.shareGroupWithStatus(memberId, otherId, GroupMemberStatus.ACTIVE);
    }

    /** id → 내용. 이미 지워진 대상은 빠진다. 종류마다 쿼리 한 번이고, id 가 없으면 보내지 않는다(#1365). */
    public Map<Long, Content> findContents(ReportTargetType type, List<Long> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        return type == ReportTargetType.FEED_POST
                ? posts.findAllWithGroupByIdIn(ids).stream().collect(Collectors.toMap(GroupEvent::getId, this::content))
                : cheers.findAllWithGroupByIdIn(ids).stream().collect(Collectors.toMap(EventCheer::getId, this::content));
    }

    /** 자동 숨김 — 정상일 때만 숨긴다. 동시에 여럿이 불러도 true 는 한 번이다. */
    public boolean hideIfVisible(ReportTargetType type, Long id) {
        return (type == ReportTargetType.FEED_POST ? posts.hideIfVisible(id) : cheers.hideIfVisible(id)) == 1;
    }

    /** 관리자 삭제. 대상이 없으면 404. */
    public void remove(ReportTargetType type, Long id) {
        if (type == ReportTargetType.FEED_POST) {
            require(em.find(GroupEvent.class, id)).moderate(ModerationStatus.REMOVED);
        } else {
            require(em.find(EventCheer.class, id)).moderate(ModerationStatus.REMOVED);
        }
    }

    /**
     * 숨김·삭제를 푼다. 잠그고 읽는다 — 읽은 뒤에 자동 숨김이 커밋되면 옛 값(null)에 null 을 넣는 셈이라 UPDATE 가 안 나가고,
     * 신고만 닫힌 채 숨겨져 있다.
     */
    public Restored restore(ReportTargetType type, Long id) {
        if (type == ReportTargetType.FEED_POST) {
            GroupEvent post = em.find(GroupEvent.class, id, LockModeType.PESSIMISTIC_WRITE);
            if (post == null) {
                return Restored.MISSING;
            }
            post.moderate(null);
            return Restored.VISIBLE;
        }
        EventCheer cheer = em.find(EventCheer.class, id, LockModeType.PESSIMISTIC_WRITE);
        if (cheer == null) {
            return Restored.MISSING;
        }
        cheer.moderate(null);
        return cheer.isWithdrawn() ? Restored.WITHDRAWN : Restored.VISIBLE;
    }

    private Content content(GroupEvent post) {
        JsonNode p = parse(post.getPayload());
        return new Content(true, post.getGroup().getId(), post.getGroup().getName(), text(p, "caption"),
                photoUrls.sign(text(p, "photoUrl")), post.getModerationStatus());
    }

    private Content content(EventCheer cheer) {
        return new Content(!cheer.isWithdrawn(), cheer.getEvent().getGroup().getId(), cheer.getEvent().getGroup().getName(),
                cheer.isWithdrawn() ? null : cheer.getMessage(), null, cheer.getModerationStatus());
    }

    private void assertActiveMember(Long groupId, Long memberId) {
        if (!members.existsByGroupIdAndMemberIdAndStatus(groupId, memberId, GroupMemberStatus.ACTIVE)) {
            throw notFound();
        }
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

    private static <T> T require(T target) {
        if (target == null) {
            throw notFound();
        }
        return target;
    }

    private static BusinessException notFound() {
        return new BusinessException(ErrorCode.REPORT_TARGET_NOT_FOUND);
    }
}
