package com.shadowfit.service.member;

import java.time.Clock;
import java.time.LocalDateTime;
import com.shadowfit.dto.block.BlockedMemberDto;
import com.shadowfit.global.error.BusinessException;
import com.shadowfit.global.error.ErrorCode;
import com.shadowfit.model.member.Member;
import com.shadowfit.model.member.MemberBlock;
import com.shadowfit.repository.member.MemberBlockRepository;
import com.shadowfit.repository.member.MemberRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 회원 차단 (문서 40 R3, 2026-12-03 결정: 양방향으로 안 보임, 모임 멤버십은 유지).
 *
 * <p>차단이 바꾸는 것은 «보이는 것» 뿐이다 — 피드 글·응원, 재연결 백필, 알림함, 친구 현황에서 상대가 빠지고,
 * 재촉하기·응원 보내기가 «없는 사람» 과 같은 404 로 거절된다(403 이면 상대가 차단 사실을 알아챈다).
 * 모임 멤버 목록은 그대로다 — 같은 모임에 남는 것이 결정이다.
 *
 * <p>실시간(WebSocket) 이벤트는 모임 단위 fan-out 이라 서버가 받는 사람별로 거르지 않는다. 앱이 {@code GET /blocks}
 * 로 받은 목록으로 거른다(문서 40 §4). 새로고침(REST)은 여기서 거르므로 최종 상태는 맞다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MemberBlockService {

    private final MemberBlockRepository blockRepository;
    private final MemberRepository memberRepository;
    private final Clock clock;
    private final TransactionTemplate tx;

    /**
     * 차단 — 이미 막았으면 그대로 200(멱등). 자기 자신 400, 없는 회원 404.
     *
     * <p>{@code @Transactional} 을 붙이지 않는다. UNIQUE 위반은 그 트랜잭션을 롤백 전용으로 만들고 Hibernate 세션도 깨뜨려,
     * 안에서 잡아 넘겨도 커밋이 실패한다. 그래서 저장만 트랜잭션으로 하고 위반은 밖에서 판정한다.
     */
    public void block(Long blockerId, Long blockedId) {
        if (blockerId.equals(blockedId)) {
            throw new BusinessException(ErrorCode.BLOCK_SELF_NOT_ALLOWED);
        }
        try {
            tx.executeWithoutResult(s -> insertIfAbsent(blockerId, blockedId));
        } catch (DataIntegrityViolationException e) {
            // 더블탭 — 위 exists 와 INSERT 사이로 같은 요청이 먼저 넣었다. 원하는 상태(«막음»)는 이미 됐다.
            // FK(그새 상대가 탈퇴)면 행이 없으므로 다시 던진다 — 리액션의 같은 분기와 같은 판단.
            if (!blockRepository.existsByBlockerIdAndBlockedId(blockerId, blockedId)) {
                throw e;
            }
            log.debug("차단 중복 INSERT — 이미 있음 (blocker={}, blocked={})", blockerId, blockedId);
        }
    }

    private void insertIfAbsent(Long blockerId, Long blockedId) {
        if (blockRepository.existsByBlockerIdAndBlockedId(blockerId, blockedId)) {
            return;
        }
        Member blocked = memberRepository.findById(blockedId)
                .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND));
        Member blocker = memberRepository.getReferenceById(blockerId);
        blockRepository.saveAndFlush(MemberBlock.builder().blocker(blocker).blocked(blocked).build());
    }

    /** 해제 — 내가 막은 것만 풀린다. 없으면 그대로 200(멱등). 상대가 나를 막은 것은 내가 못 푼다. */
    @Transactional
    public void unblock(Long blockerId, Long blockedId) {
        blockRepository.deleteByBlockerIdAndBlockedId(blockerId, blockedId);
    }

    @Transactional(readOnly = true)
    public List<BlockedMemberDto> blockedByMe(Long blockerId) {
        return blockRepository.findAllByBlockerIdWithBlocked(blockerId).stream().map(BlockedMemberDto::from).toList();
    }

    /**
     * 나에게 안 보여야 하는 사람 전부 — 차단 관계(양방향)와 <b>지금 정지 중인 회원</b>(문서 40 R4). 거르는 쪽이 쓰는 단일 진입점이라
     * 정지도 여기 넣으면 피드·응원·백필·친구 현황·알림함이 함께 걸러진다. 글을 지우는 것이 아니라서 정지가 끝나면 그대로 돌아온다.
     */
    @Transactional(readOnly = true)
    public Set<Long> hiddenMemberIds(Long memberId) {
        Set<Long> ids = new HashSet<>(blockRepository.findBlockedIds(memberId));
        ids.addAll(blockRepository.findBlockerIds(memberId));
        ids.addAll(memberRepository.findSuspendedIds(LocalDateTime.now(clock)));
        return ids;
    }

    /**
     * 한 사람에 대한 {@link #hiddenMemberIds} — 글 하나를 볼 때 목록을 다 읽지 않게. 회원 객체가 아니라 id 를 받는다:
     * 부르는 쪽(리액션)이 트랜잭션 밖이라 글쓴이의 지연 로딩 프록시에서 정지 시각을 읽을 수 없다.
     */
    @Transactional(readOnly = true)
    public boolean isHiddenFrom(Long viewerId, Long otherId) {
        return isBlockedBetween(viewerId, otherId)
                || memberRepository.existsByIdAndSuspendedUntilAfter(otherId, LocalDateTime.now(clock));
    }

    @Transactional(readOnly = true)
    public boolean isBlockedBetween(Long a, Long b) {
        return blockRepository.existsBetween(a, b);
    }

    /**
     * JPQL {@code NOT IN} 에 넘길 목록. 빈 컬렉션의 {@code NOT IN ()} 은 DB 마다 문법 오류이거나 «아무것도 안 맞음» 이라
     * 쓸 수 없는 id(-1) 하나를 넣는다 — 그러면 조건이 늘 참이 돼 아무것도 안 거른다.
     */
    public static List<Long> forNotIn(Set<Long> ids) {
        return ids.isEmpty() ? List.of(-1L) : List.copyOf(ids);
    }
}
