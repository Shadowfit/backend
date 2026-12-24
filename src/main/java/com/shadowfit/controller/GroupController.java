package com.shadowfit.controller;

import com.shadowfit.dto.group.CreateGroupRequestDto;
import com.shadowfit.dto.group.GroupAttendanceCalendarDto;
import com.shadowfit.dto.group.GroupDetailResponseDto;
import com.shadowfit.dto.group.GroupEventResponseDto;
import com.shadowfit.dto.group.GroupResponseDto;
import com.shadowfit.dto.group.InviteCodeResponseDto;
import com.shadowfit.dto.group.JoinGroupRequestDto;
import com.shadowfit.dto.group.MemberAttendanceStatusDto;
import com.shadowfit.dto.group.TransferOwnershipRequestDto;
import com.shadowfit.global.security.auth.CustomUserDetails;
import com.shadowfit.repository.group.GroupEventRepository;
import com.shadowfit.service.group.GroupAttendanceCalendarService;
import com.shadowfit.service.group.GroupService;
import com.shadowfit.service.group.MemberAttendanceStatusService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;
import java.time.Clock;

@Tag(name = "그룹(다중사용자 실시간 동기화)", description = "그룹 생성·조회·탈퇴, 실시간 이벤트 백필")
@RestController
@RequestMapping("/groups")
@RequiredArgsConstructor
public class GroupController {

    private final GroupService groupService;
    private final GroupEventRepository groupEventRepository;
    private final com.shadowfit.service.group.FeedPhotoUrlSigner photoUrls;
    private final com.shadowfit.service.member.MemberBlockService memberBlockService;
    private final com.shadowfit.repository.moderation.ContentReportRepository contentReportRepository;
    private final MemberAttendanceStatusService memberAttendanceStatusService;
    private final GroupAttendanceCalendarService groupAttendanceCalendarService;
    private final Clock clock; // «지금» 의 기준 — ClockConfig 빈(#640)

    @Operation(summary = "그룹 생성", description = "생성자가 OWNER로 자동 가입된다.")
    @PostMapping
    public ResponseEntity<GroupResponseDto> createGroup(
            @Valid @RequestBody CreateGroupRequestDto request,
            @AuthenticationPrincipal CustomUserDetails userDetails
    ) {
        GroupResponseDto response = groupService.createGroup(userDetails.getMember().getId(), request);
        return ResponseEntity.status(201).body(response);
    }

    @Operation(summary = "코드로 모임 참여",
            description = "초대 코드를 입력하면 승인 없이 바로 ACTIVE 멤버가 된다. 코드가 없으면 404, 이미 멤버면 409. "
                    + "참여하면 모임 사람들에게 출석 여부·연속일수가 보인다(social-cheer-and-group-feed.md §3-G).")
    @PostMapping("/join")
    public ResponseEntity<GroupResponseDto> joinByInviteCode(
            @Valid @RequestBody JoinGroupRequestDto request,
            @AuthenticationPrincipal CustomUserDetails userDetails
    ) {
        GroupResponseDto response = groupService.joinByInviteCode(userDetails.getMember().getId(), request);
        return ResponseEntity.status(201).body(response);
    }

    @Operation(summary = "내 그룹 목록", description = "내가 ACTIVE 멤버인 그룹만 반환한다.")
    @GetMapping("/mine")
    public ResponseEntity<List<GroupResponseDto>> listMyGroups(
            @AuthenticationPrincipal CustomUserDetails userDetails
    ) {
        return ResponseEntity.ok(groupService.listMyGroups(userDetails.getMember().getId()));
    }

    @Operation(summary = "그룹 상세 조회", description = "멤버 목록 포함. 그룹 멤버가 아니면 403.")
    @GetMapping("/{groupId}")
    public ResponseEntity<GroupDetailResponseDto> getGroupDetail(
            @PathVariable Long groupId,
            @AuthenticationPrincipal CustomUserDetails userDetails
    ) {
        return ResponseEntity.ok(groupService.getGroupDetail(groupId, userDetails.getMember().getId()));
    }

    @Operation(summary = "구성원 운동 현황",
            description = "ACTIVE 멤버 전원의 오늘 완료 여부·연속일수. 오늘 완료 → 진행 중 → 기록 없음 순. "
                    + "그룹 멤버가 아니면 403. 노출 항목은 이 둘뿐(social-cheer-and-group-feed.md §3-G).")
    @GetMapping("/{groupId}/members/status")
    public ResponseEntity<List<MemberAttendanceStatusDto>> getMemberStatuses(
            @PathVariable Long groupId,
            @AuthenticationPrincipal CustomUserDetails userDetails
    ) {
        return ResponseEntity.ok(memberAttendanceStatusService.groupMemberStatuses(
                groupId, userDetails.getMember().getId(), LocalDate.now(clock)));
    }

    @Operation(summary = "모임 출석 캘린더",
            description = "그 달의 모든 날에 대해 «COMPLETED 세션이 있는 현재 ACTIVE 멤버 수»와 분모(현재 ACTIVE 멤버 수). "
                    + "칸 농도 매핑은 프론트. 그룹 멤버가 아니면 403, month 가 1~12 밖이면 400.")
    @GetMapping("/{groupId}/attendance")
    public ResponseEntity<GroupAttendanceCalendarDto> getAttendanceCalendar(
            @PathVariable Long groupId,
            @RequestParam int year,
            @RequestParam int month,
            @AuthenticationPrincipal CustomUserDetails userDetails
    ) {
        return ResponseEntity.ok(groupAttendanceCalendarService.monthlyCalendar(
                groupId, userDetails.getMember().getId(), year, month));
    }

    @Operation(summary = "초대 코드 재발급",
            description = "코드 유출 시 그룹장이 새 코드로 갈아끼운다. 이전 코드는 즉시 무효. OWNER 가 아니면 403.")
    @PostMapping("/{groupId}/invite-code")
    public ResponseEntity<InviteCodeResponseDto> regenerateInviteCode(
            @PathVariable Long groupId,
            @AuthenticationPrincipal CustomUserDetails userDetails
    ) {
        return ResponseEntity.ok(groupService.regenerateInviteCode(groupId, userDetails.getMember().getId()));
    }

    @Operation(summary = "그룹장 양도",
            description = "OWNER 가 다른 ACTIVE 멤버에게 그룹장을 넘긴다. 넘긴 쪽은 MEMBER 가 된다. "
                    + "OWNER 아니면 403 G007, 대상이 멤버가 아니면 404 G011, 자기 자신이면 400.")
    @PutMapping("/{groupId}/owner")
    public ResponseEntity<Void> transferOwnership(
            @PathVariable Long groupId,
            @Valid @RequestBody TransferOwnershipRequestDto request,
            @AuthenticationPrincipal CustomUserDetails userDetails
    ) {
        groupService.transferOwnership(groupId, userDetails.getMember().getId(), request.getMemberId());
        return ResponseEntity.ok().build();
    }

    @Operation(summary = "그룹 탈퇴",
            description = "MEMBER 는 행이 LEFT 로 남는다. OWNER 는 다른 ACTIVE 멤버가 있으면 409 G010(양도 먼저), "
                    + "혼자 남았으면 모임 자체가 삭제된다.")
    @DeleteMapping("/{groupId}/members/me")
    public ResponseEntity<Void> leaveGroup(
            @PathVariable Long groupId,
            @AuthenticationPrincipal CustomUserDetails userDetails
    ) {
        groupService.leaveGroup(groupId, userDetails.getMember().getId());
        return ResponseEntity.ok().build();
    }

    @Operation(summary = "재연결 백필",
            description = "WebSocket이 끊긴 동안 놓친 이벤트를 seq 오름차순으로 반환한다. afterSeq는 마지막으로 받은 seq.")
    @GetMapping("/{groupId}/events")
    public ResponseEntity<List<GroupEventResponseDto>> getEventsAfter(
            @PathVariable Long groupId,
            @RequestParam(defaultValue = "0") Long afterSeq,
            @AuthenticationPrincipal CustomUserDetails userDetails
    ) {
        Long memberId = userDetails.getMember().getId();
        groupService.assertActiveMember(groupId, memberId);
        // 차단 관계인 사람의 글은 빼고 준다(문서 40 R3) — 피드와 같은 규칙. 실시간 WS 이벤트는 앱이 거른다.
        List<GroupEventResponseDto> events = groupEventRepository
                .findVisibleAfter(groupId, afterSeq, com.shadowfit.service.member.MemberBlockService.forNotIn(
                        memberBlockService.hiddenMemberIds(memberId)),
                        // 숨김·삭제된 글과 내가 신고한 글도 뺀다(문서 40 R2) — 피드와 같은 규칙.
                        com.shadowfit.service.member.MemberBlockService.forNotIn(new java.util.HashSet<>(
                                contentReportRepository.findTargetIdsByReporter(memberId,
                                        com.shadowfit.model.moderation.ReportTargetType.FEED_POST)))).stream()
                .map(e -> GroupEventResponseDto.from(e, photoUrls))
                .toList();
        return ResponseEntity.ok(events);
    }
}