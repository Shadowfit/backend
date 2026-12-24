package com.shadowfit.service.notification;

import com.shadowfit.dto.common.PageResponse;
import com.shadowfit.dto.notification.NotificationDto;
import com.shadowfit.global.error.BusinessException;
import com.shadowfit.global.error.ErrorCode;
import com.shadowfit.model.group.GroupMemberStatus;
import com.shadowfit.model.member.Member;
import com.shadowfit.model.notification.Notification;
import com.shadowfit.model.notification.NotificationType;
import com.shadowfit.repository.group.GroupMemberRepository;
import com.shadowfit.repository.member.MemberRepository;
import com.shadowfit.repository.notification.NotificationRepository;
import com.shadowfit.service.member.AdminMemberService;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 재촉하기·응원 보내기·알림함 (social-cheer-and-group-feed.md §3-C c, §4-1 #6).
 *
 * <p><b>저장이 원천</b>이다. 접속 중인 상대에게 WebSocket 으로 밀어주기({@link NotificationRelay}, #7)와
 * 푸시(#9)는 이 행이 생긴 뒤에 붙는 전달 수단이다 — 전달이 실패해도 재촉은 성공이다.
 *
 * <p><b>권한</b> (§3-G): 보낸 사람과 받는 사람이 같은 그룹에 둘 다 ACTIVE 여야 한다 — «친구 = 같은 모임
 * 멤버»(§3-A b)라 그 조인 하나가 곧 친구 판정이다. 아니면 403. 자기 자신은 400.
 *
 * <p><b>하루 1회</b> (§3-C 하위 ②): 존재 확인 → 409 가 1차, 그 틈을 뚫은 더블탭은
 * {@code uk_notifications_sender_recipient_type_date} 가 막고 그 위반을 트랜잭션 밖에서 409 로 옮긴다
 * ({@link NotificationWriter}). 제한은 <b>종류별</b>이라 재촉 한 번과 응원 한 번은 같은 날 둘 다 된다.
 * 서버는 «상대가 오늘 이미 완료했는가» 는 안 본다 — 재촉 버튼 노출은 프론트 규칙
 * ({@code MemberAttendanceStatusDto} 주석). 응원은 완료한 상대에게 보내는 것이 오히려 정상 경로다.
 */
@Service
@RequiredArgsConstructor
public class NotificationService {

    private final NotificationRepository notificationRepository;
    private final NotificationWriter notificationWriter;
    private final MemberRepository memberRepository;
    private final GroupMemberRepository groupMemberRepository;
    private final NotificationRelay notificationRelay;
    private final com.shadowfit.service.member.MemberBlockService memberBlockService;
    private final com.shadowfit.service.moderation.ProfanityFilter profanityFilter;
    private final com.shadowfit.service.member.ConsentService consentService;

    /** 재촉하기 — 본문 없음. */
    public NotificationDto nudge(Long senderId, Long recipientId, LocalDate today) {
        return send(senderId, recipientId, NotificationType.NUDGE, null, today,
                ErrorCode.NUDGE_SELF_NOT_ALLOWED, ErrorCode.NUDGE_ALREADY_SENT_TODAY);
    }

    /** 응원 보내기 — 본문 필수(빈 문자열은 컨트롤러의 {@code @NotBlank} 가 막고, 여기선 앞뒤 공백만 지운다). */
    public NotificationDto cheer(Long senderId, Long recipientId, String message, LocalDate today) {
        consentService.requireCommunity(senderId);
        // 응원 문구는 받는 사람의 알림·푸시에 그대로 실린다(문서 40 R5).
        profanityFilter.check(message);
        return send(senderId, recipientId, NotificationType.CHEER, message.strip(), today,
                ErrorCode.CHEER_SELF_NOT_ALLOWED, ErrorCode.CHEER_ALREADY_SENT_TODAY);
    }

    /**
     * 일부러 트랜잭션이 아니다: 검사(읽기)는 각자 돌고, INSERT 만 {@link NotificationWriter} 의 트랜잭션이다.
     * 여기에 {@code @Transactional} 을 붙이면 writer 가 이 트랜잭션에 합류해 UNIQUE 위반이 커밋 시점에
     * 터지고 아래 catch 에 안 걸린다.
     */
    private NotificationDto send(Long senderId, Long recipientId, NotificationType type, String message,
                                 LocalDate today, ErrorCode selfCode, ErrorCode duplicateCode) {
        if (senderId.equals(recipientId)) {
            throw new BusinessException(selfCode);
        }
        Member recipient = memberRepository.findById(recipientId)
                .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND));
        // 차단 관계(어느 방향이든)면 «없는 사람» 과 같은 404 — 403 이면 상대가 차단 사실을 알아챈다(문서 40 R3).
        if (memberBlockService.isBlockedBetween(senderId, recipientId)) {
            throw new BusinessException(ErrorCode.USER_NOT_FOUND);
        }
        if (!groupMemberRepository.shareGroupWithStatus(senderId, recipientId, GroupMemberStatus.ACTIVE)) {
            throw new BusinessException(ErrorCode.NOT_GROUP_MEMBER);
        }
        if (notificationRepository.existsBySenderIdAndRecipientIdAndTypeAndTargetDate(
                senderId, recipientId, type, today)) {
            throw new BusinessException(duplicateCode);
        }
        Member sender = memberRepository.findById(senderId)
                .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND));
        NotificationDto saved;
        try {
            saved = NotificationDto.from(notificationWriter.insert(sender, recipient, type, today, message));
        } catch (DataIntegrityViolationException e) {
            // 존재 확인과 INSERT 사이로 들어온 더블탭 — 제약이 막았고, 첫 요청이 이미 알림을 남겼다.
            throw new BusinessException(duplicateCode);
        }
        // writer 의 트랜잭션은 이미 커밋됐다 — 여기서 밀어주는 프레임은 «DB 에 있는 것» 만 가리킨다.
        notificationRelay.relay(recipientId, saved);
        return saved;
    }

    /** 알림함 — 내 것만, 최신순. 페이지 크기 기본·상한은 관리자 목록과 같은 값(그쪽 주석의 이유 그대로). */
    @Transactional(readOnly = true)
    public PageResponse<NotificationDto> list(Long recipientId, int page, int size) {
        int safeSize = size <= 0 ? AdminMemberService.DEFAULT_PAGE_SIZE
                : Math.min(size, AdminMemberService.MAX_PAGE_SIZE);
        int safePage = PageResponse.safePage(page, safeSize);
        // 차단 관계인 사람이 보낸 알림은 빼고 준다(문서 40 R3) — 차단 전에 받은 것도. 해제하면 돌아온다.
        Page<Notification> found = notificationRepository.findVisibleByRecipientId(recipientId,
                com.shadowfit.service.member.MemberBlockService.forNotIn(memberBlockService.hiddenMemberIds(recipientId)),
                PageRequest.of(safePage, safeSize));
        return PageResponse.of(found.map(NotificationDto::from).getContent(),
                safePage, safeSize, found.getTotalElements());
    }

    /** 안 읽은 알림 수 — 홈 종 아이콘 배지. */
    @Transactional(readOnly = true)
    public long unreadCount(Long recipientId) {
        // 목록과 같은 규칙 — 배지 숫자와 목록이 어긋나면 «안 읽은 1» 을 끝내 못 지운다.
        return notificationRepository.countVisibleUnread(recipientId,
                com.shadowfit.service.member.MemberBlockService.forNotIn(memberBlockService.hiddenMemberIds(recipientId)));
    }

    /** 오늘 내가 이미 재촉한 회원 id — 화면을 다시 열어도 «재촉함» 을 유지하는 근거. 날짜는 하루 1회 판정과 같은 기준. */
    @Transactional(readOnly = true)
    public java.util.List<Long> nudgedToday(Long senderId, LocalDate today) {
        return notificationRepository.findRecipientIdsBySenderIdAndTypeAndTargetDate(senderId, NotificationType.NUDGE, today);
    }

    /** 읽음 처리 — 내 것이 아니거나 없으면 404, 이미 읽었으면 그대로 200. */
    @Transactional
    public NotificationDto markRead(Long recipientId, Long notificationId, LocalDateTime now) {
        Notification n = notificationRepository.findByIdAndRecipientId(notificationId, recipientId)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOTIFICATION_NOT_FOUND));
        n.markRead(now);
        return NotificationDto.from(n);
    }
}
