package com.shadowfit.controller;

import com.shadowfit.dto.admin.AdminOutboxFailedDto;
import com.shadowfit.dto.common.PageResponse;
import com.shadowfit.global.security.auth.CustomUserDetails;
import com.shadowfit.model.outbox.OutboxEventType;
import com.shadowfit.service.admin.AdminOutboxService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "관리자 - 아웃박스", description = "끝내 못 보낸(FAILED) 이벤트 확인·재전송 (문서 38 D2)")
@RestController
@RequestMapping("/admin/outbox")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
public class AdminOutboxController {

    private final AdminOutboxService adminOutboxService;

    @Operation(summary = "실패한 이벤트 목록", description = "최근 것부터. type 을 주면 그 종류만. 페이지 크기 최대 100.")
    @GetMapping("/failed")
    public ResponseEntity<PageResponse<AdminOutboxFailedDto>> listFailed(
            @RequestParam(required = false) OutboxEventType type,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok(adminOutboxService.listFailed(type, page, size));
    }

    @Operation(summary = "다시 보내기", description = "FAILED 를 PENDING 으로 되돌리고 재시도 횟수를 0 으로. 누가 언제 했는지 남는다.")
    @PostMapping("/{id}/requeue")
    public ResponseEntity<Void> requeue(@PathVariable Long id, @AuthenticationPrincipal CustomUserDetails admin) {
        adminOutboxService.requeue(id, admin.getMember().getEmail());
        return ResponseEntity.noContent().build();
    }
}
