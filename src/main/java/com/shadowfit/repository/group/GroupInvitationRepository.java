package com.shadowfit.repository.group;

import com.shadowfit.model.group.GroupInvitation;
import com.shadowfit.model.group.InvitationStatus;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface GroupInvitationRepository extends JpaRepository<GroupInvitation, Long> {

    // 초대 생성 시 중복 초대 방지 — 이미 PENDING 인 초대가 있으면 재초대를 막는다.
    boolean existsByGroupIdAndInviteeIdAndStatus(Long groupId, Long inviteeId, InvitationStatus status);

    // 수락·거절 — 초대받은 본인 것만 찾는다. 남의 초대는 없는 것과 같다(404, 존재 여부 비공개).
    Optional<GroupInvitation> findByIdAndInviteeId(Long invitationId, Long inviteeId);

    // GET /invitations/mine — 응답에 모임 이름이 있어 group 을 함께 읽는다(없으면 모임 수만큼 N+1).
    @EntityGraph(attributePaths = "group")
    List<GroupInvitation> findAllByInviteeIdAndStatus(Long inviteeId, InvitationStatus status);

    // 코드 참여 시 같은 (그룹, 회원)의 PENDING 초대를 닫는 데 쓴다 — invite() 가 PENDING 중복을
    // 막으므로(INVITATION_ALREADY_PENDING) 결과는 최대 1건이다.
    Optional<GroupInvitation> findByGroupIdAndInviteeIdAndStatus(Long groupId, Long inviteeId, InvitationStatus status);
}