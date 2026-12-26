package com.shadowfit.service.moderation;

import com.shadowfit.dto.moderation.ReportRequestDto;
import com.shadowfit.global.error.BusinessException;
import com.shadowfit.global.error.ErrorCode;
import com.shadowfit.model.group.EventCheer;
import com.shadowfit.model.group.GroupEvent;
import com.shadowfit.model.group.GroupMemberStatus;
import com.shadowfit.model.member.Member;
import com.shadowfit.model.moderation.ContentReport;
import com.shadowfit.model.moderation.ReportTargetType;
import com.shadowfit.repository.group.EventCheerRepository;
import com.shadowfit.repository.group.GroupEventRepository;
import com.shadowfit.repository.group.GroupMemberRepository;
import com.shadowfit.repository.member.MemberRepository;
import com.shadowfit.repository.moderation.ContentReportRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 신고(문서 40 R1·R2, 2026-12-03 결정).
 *
 * <p><b>즉시 효과</b> — 신고한 사람에게는 1건부터 그 글·응원이 안 보인다(피드가 «내가 신고한 것» 을 뺀다). 서로 다른 신고자가
 * {@code moderation.auto-hide-threshold}(기본 3)명 이상이면 모두에게서 숨기고(HIDDEN) 관리자 검토를 기다린다.
 *
 * <p><b>사용자 신고는 자동 숨김이 없다</b> — 사람을 자동으로 지우면 집단 허위 신고에 너무 약하다. 관리자 검토만 한다.
 *
 * <p><b>내가 볼 수 없는 대상은 404</b> — 다른 모임의 글·응원, 모임을 같이 안 하는 회원. 신고가 «그런 글이 있나» 를 떠보는
 * 수단이 되지 않게 «없음» 과 같은 응답을 준다.
 */
@Slf4j
@Service
public class ContentReportService {

    private final ContentReportRepository reportRepository;
    private final GroupEventRepository groupEventRepository;
    private final EventCheerRepository eventCheerRepository;
    private final GroupMemberRepository groupMemberRepository;
    private final MemberRepository memberRepository;
    private final ModerationMetrics moderationMetrics;
    private final TransactionTemplate tx;
    private final int autoHideThreshold;

    public ContentReportService(ContentReportRepository reportRepository,
                                GroupEventRepository groupEventRepository,
                                EventCheerRepository eventCheerRepository,
                                GroupMemberRepository groupMemberRepository,
                                MemberRepository memberRepository,
                                ModerationMetrics moderationMetrics,
                                TransactionTemplate tx,
                                @Value("${moderation.auto-hide-threshold:3}") int autoHideThreshold) {
        this.reportRepository = reportRepository;
        this.groupEventRepository = groupEventRepository;
        this.eventCheerRepository = eventCheerRepository;
        this.groupMemberRepository = groupMemberRepository;
        this.memberRepository = memberRepository;
        this.moderationMetrics = moderationMetrics;
        this.tx = tx;
        this.autoHideThreshold = autoHideThreshold;
    }

    /**
     * 신고 — 같은 대상을 다시 신고하면 그대로 성공(멱등).
     *
     * <p>{@code @Transactional} 을 붙이지 않는다 — UNIQUE 위반을 트랜잭션 안에서 잡으면 커밋이 실패한다({@code MemberBlockService.block}
     * 과 같은 이유). 누적 판정은 저장이 <b>커밋된 뒤</b> 새 트랜잭션에서 한다 — 한 트랜잭션으로 묶으면 동시에 온 2·3번째 신고가
     * 서로의 커밋 안 된 행을 못 봐 둘 다 «2명» 으로 세고, 3명이 신고했는데도 안 숨겨졌다(2026-12-25). 판정은 몇 번 해도 결과가 같다.
     */
    public void report(Long reporterId, ReportRequestDto request) {
        try {
            tx.executeWithoutResult(s -> save(reporterId, request));
        } catch (DataIntegrityViolationException e) {
            // 더블탭 — exists 와 INSERT 사이로 같은 요청이 먼저 넣었다(UNIQUE). 원하는 상태는 이미 됐다.
            if (!reportRepository.existsByReporterIdAndTargetTypeAndTargetId(
                    reporterId, request.targetType(), request.targetId())) {
                throw e;
            }
        }
        tx.executeWithoutResult(s -> hideIfThresholdReached(request.targetType(), request.targetId()));
    }

    private void save(Long reporterId, ReportRequestDto request) {
        ReportTargetType type = request.targetType();
        Long targetId = request.targetId();
        Member owner = ownerOf(reporterId, type, targetId);
        if (owner.getId().equals(reporterId)) {
            throw new BusinessException(ErrorCode.REPORT_SELF_NOT_ALLOWED);
        }
        if (reportRepository.existsByReporterIdAndTargetTypeAndTargetId(reporterId, type, targetId)) {
            return;
        }
        String detail = request.detail() == null || request.detail().isBlank() ? null : request.detail().strip();
        reportRepository.saveAndFlush(ContentReport.builder()
                .reporter(memberRepository.getReferenceById(reporterId))
                .targetType(type).targetId(targetId).targetOwner(owner)
                .reason(request.reason()).detail(detail)
                .reportedText(type != ReportTargetType.CHEER ? null
                        : eventCheerRepository.findById(targetId).map(EventCheer::getMessage).orElse(null))
                .build());
        moderationMetrics.reported(type);
    }

    /**
     * 누적 판정. 동시 신고 여럿이 같이 기준을 넘어도 전환은 조건부 UPDATE
     * ({@code moderation_status IS NULL})라 한 번만 일어나고, 지표도 그 한 번만 오른다.
     */
    private void hideIfThresholdReached(ReportTargetType type, Long targetId) {
        if (type == ReportTargetType.MEMBER) {
            return;
        }
        if (reportRepository.countOpenReporters(type, targetId) < autoHideThreshold) {
            return;
        }
        int changed = type == ReportTargetType.FEED_POST
                ? groupEventRepository.hideIfVisible(targetId)
                : eventCheerRepository.hideIfVisible(targetId);
        if (changed == 1) {
            moderationMetrics.autoHidden(type);
            log.warn("누적 신고로 자동 숨김 — {} {} (기준 {}명). 관리자 검토 대기", type, targetId, autoHideThreshold);
        }
    }

    /** 대상의 주인(피신고자). 신고자가 볼 수 없는 대상이면 404. */
    private Member ownerOf(Long reporterId, ReportTargetType type, Long targetId) {
        return switch (type) {
            case FEED_POST -> {
                GroupEvent e = groupEventRepository.findById(targetId)
                        .orElseThrow(() -> new BusinessException(ErrorCode.REPORT_TARGET_NOT_FOUND));
                assertActiveMember(e.getGroup().getId(), reporterId);
                if (e.getSender() == null) {
                    throw new BusinessException(ErrorCode.REPORT_TARGET_NOT_REPORTABLE);
                }
                yield e.getSender();
            }
            case CHEER -> {
                EventCheer c = eventCheerRepository.findByIdForUpdate(targetId)
                        .orElseThrow(() -> new BusinessException(ErrorCode.REPORT_TARGET_NOT_FOUND));
                assertActiveMember(c.getEvent().getGroup().getId(), reporterId);
                if (c.isWithdrawn()) {
                    throw new BusinessException(ErrorCode.REPORT_TARGET_NOT_FOUND);
                }
                yield c.getMember();
            }
            case MEMBER -> {
                if (targetId.equals(reporterId)) {
                    throw new BusinessException(ErrorCode.REPORT_SELF_NOT_ALLOWED);
                }
                Member m = memberRepository.findById(targetId)
                        .orElseThrow(() -> new BusinessException(ErrorCode.REPORT_TARGET_NOT_FOUND));
                if (!groupMemberRepository.shareGroupWithStatus(reporterId, targetId, GroupMemberStatus.ACTIVE)) {
                    throw new BusinessException(ErrorCode.REPORT_TARGET_NOT_FOUND);
                }
                yield m;
            }
        };
    }

    private void assertActiveMember(Long groupId, Long memberId) {
        if (!groupMemberRepository.existsByGroupIdAndMemberIdAndStatus(groupId, memberId, GroupMemberStatus.ACTIVE)) {
            throw new BusinessException(ErrorCode.REPORT_TARGET_NOT_FOUND);
        }
    }
}
