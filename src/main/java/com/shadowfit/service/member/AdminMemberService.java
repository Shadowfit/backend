package com.shadowfit.service.member;

import com.shadowfit.dto.admin.AdminMemberListItemDto;
import com.shadowfit.dto.admin.AdminMemberSearchCondition;
import com.shadowfit.dto.admin.AdminMemberSortKey;
import com.shadowfit.dto.common.PageResponse;
import com.shadowfit.global.error.BusinessException;
import com.shadowfit.global.error.ErrorCode;
import com.shadowfit.model.member.Member;
import com.shadowfit.model.member.UserRole;
import com.shadowfit.repository.member.MemberQueryRepository;
import com.shadowfit.repository.member.MemberRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
@RequiredArgsConstructor
public class AdminMemberService {

    /** 페이지 크기 상한. 없으면 size=1000000 한 방으로 전체를 긁어갈 수 있다. */
    public static final int MAX_PAGE_SIZE = 100;
    public static final int DEFAULT_PAGE_SIZE = 20;

    private final MemberQueryRepository memberQueryRepository;
    private final MemberRepository memberRepository;
    private final MemberService memberService;

    /**
     * 관리자 회원 삭제 — 앱을 못 쓰는 사용자의 메일 삭제 요청을 처리한다(계정 삭제 페이지 «방법 3», infra/edge/site).
     *
     * <p>삭제 자체는 사용자 탈퇴({@link MemberService#deleteAccount})와 <b>같은 길</b>을 탄다 — 그룹 정리·사진·좌표·outbox 까지
     * 한 곳에서 지운다. 운동 중이면 W010, 남은 멤버가 있는 그룹장이면 G010 으로 거절되는 것도 같다.
     *
     * <p>가드 둘: ① 지울 회원의 이메일을 다시 받아 대조한다(목록에서 id 를 잘못 고른 삭제를 막는다, 대소문자 무시).
     * ② 관리자 계정은 지우지 않는다. 기록은 로그 한 줄이다 — 별도 감사 테이블은 없고, 관리자 모임 삭제도 같은 방식이다.
     * 회원 이메일은 로그에 남기지 않는다(삭제 요청의 취지와 어긋난다) — id 만.
     */
    public void deleteMember(Long memberId, String confirmEmail) {
        Member member = memberRepository.findById(memberId)
                .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND));
        if (confirmEmail == null || !member.getEmail().equalsIgnoreCase(confirmEmail.trim())) {
            throw new BusinessException(ErrorCode.ADMIN_DELETE_CONFIRM_MISMATCH);
        }
        if (member.getRole() == UserRole.ADMIN) {
            throw new BusinessException(ErrorCode.ADMIN_DELETE_ADMIN_FORBIDDEN);
        }
        memberService.deleteAccount(member.getEmail());
        log.warn("관리자 회원 삭제 — memberId={}", memberId); // 누가: MDC actor(관리자의 member_id). 이메일은 로그에 안 남긴다
    }

    @Transactional(readOnly = true)
    public PageResponse<AdminMemberListItemDto> searchMembers(
            AdminMemberSearchCondition condition,
            AdminMemberSortKey sortKey,
            boolean ascending,
            int page,
            int size
    ) {
        int safeSize = normalizeSize(size);
        int safePage = PageResponse.safePage(page, safeSize);
        return memberQueryRepository.searchForAdmin(condition, sortKey, ascending, safePage, safeSize);
    }

    private int normalizeSize(int size) {
        if (size <= 0) {
            return DEFAULT_PAGE_SIZE;
        }
        return Math.min(size, MAX_PAGE_SIZE);
    }
}
