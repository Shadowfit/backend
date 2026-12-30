package com.shadowfit.service.member;

import com.shadowfit.global.error.BusinessException;

import java.util.List;

/**
 * 탈퇴할 회원을 그룹에서 떼어 내는 일. 회원 쪽이 필요한 것을 여기 적고 그룹 쪽({@code GroupWithdrawalService})이 구현한다 —
 * 그룹이 이미 회원 패키지를 쓰므로, 회원이 그룹을 직접 부르면 두 패키지가 서로 의존한다.
 *
 * <p>둘 다 탈퇴 트랜잭션 안에서 부르고, 커밋 뒤에 지워야 할 피드 사진 파일명을 돌려준다.
 */
public interface GroupDetachment {

    /** @throws BusinessException {@code OWNER_MUST_TRANSFER_FIRST} — 다른 ACTIVE 멤버가 있는 모임의 그룹장일 때 */
    List<String> detachMember(Long memberId);

    /**
     * 스스로 그룹장을 넘길 수 없는 회원용(백업 복원으로 되살아난 탈퇴 회원, 정지 중 삭제 요청) —
     * 그룹장이면 거절하지 않고 가장 먼저 가입한 멤버에게 넘긴다.
     */
    List<String> detachHandingOver(Long memberId);
}
