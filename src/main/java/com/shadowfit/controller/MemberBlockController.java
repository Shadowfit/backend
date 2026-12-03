package com.shadowfit.controller;

import com.shadowfit.dto.block.BlockedMemberDto;
import com.shadowfit.global.security.auth.CustomUserDetails;
import com.shadowfit.service.member.MemberBlockService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@Tag(name = "차단", description = "회원 차단(문서 40 R3) — 서로의 글·응원·알림이 안 보인다. 모임 멤버십은 유지")
@RestController
@RequestMapping("/blocks")
@RequiredArgsConstructor
public class MemberBlockController {

    private final MemberBlockService blockService;

    @Operation(summary = "차단한 사용자 목록", description = "내가 막은 사람만, 최근 것부터. 앱은 이 목록으로 실시간 피드 이벤트도 거른다.")
    @GetMapping
    public ResponseEntity<List<BlockedMemberDto>> list(@AuthenticationPrincipal CustomUserDetails userDetails) {
        return ResponseEntity.ok(blockService.blockedByMe(userDetails.getMember().getId()));
    }

    @Operation(summary = "차단 (멱등)", description = "이미 막았으면 그대로 204. 자기 자신 400(BL001), 없는 회원 404(U001).")
    @PostMapping("/{memberId}")
    public ResponseEntity<Void> block(@PathVariable Long memberId,
                                      @AuthenticationPrincipal CustomUserDetails userDetails) {
        blockService.block(userDetails.getMember().getId(), memberId);
        return ResponseEntity.noContent().build();
    }

    @Operation(summary = "차단 해제 (멱등)", description = "내가 막은 것만 풀린다. 없으면 그대로 204.")
    @DeleteMapping("/{memberId}")
    public ResponseEntity<Void> unblock(@PathVariable Long memberId,
                                        @AuthenticationPrincipal CustomUserDetails userDetails) {
        blockService.unblock(userDetails.getMember().getId(), memberId);
        return ResponseEntity.noContent().build();
    }
}
