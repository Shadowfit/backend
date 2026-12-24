package com.shadowfit.controller;

import com.shadowfit.dto.common.PageResponse;
import com.shadowfit.dto.notice.AdminNoticeDto;
import com.shadowfit.dto.notice.NoticeSaveRequestDto;
import com.shadowfit.global.security.auth.CustomUserDetails;
import com.shadowfit.service.notice.NoticeService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "관리자 - 공지사항", description = "공지 쓰기·고치기·내리기·지우기 (운영자 전용, 문서 43)")
@RestController
@RequestMapping("/admin/notices")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
public class AdminNoticeController {

    private final NoticeService noticeService;

    @Operation(summary = "공지 목록", description = "초안과 내린 글까지, 최근에 만든 것부터.")
    @GetMapping
    public ResponseEntity<PageResponse<AdminNoticeDto>> list(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok(noticeService.list(page, size));
    }

    @Operation(summary = "공지 쓰기", description = "published=false 면 초안으로 저장한다.")
    @PostMapping
    public ResponseEntity<AdminNoticeDto> create(@Valid @RequestBody NoticeSaveRequestDto request,
                                                 @AuthenticationPrincipal CustomUserDetails admin) {
        return ResponseEntity.status(HttpStatus.CREATED).body(noticeService.create(request, admin.getMember().getEmail()));
    }

    @Operation(summary = "공지 고치기·게시·내리기",
            description = "게시 중인 글을 고쳐도 게시 시각은 그대로다. 내렸다가 다시 게시하면 새 시각이 된다. 없는 공지 404(NT001).")
    @PutMapping("/{id}")
    public ResponseEntity<AdminNoticeDto> update(@PathVariable Long id, @Valid @RequestBody NoticeSaveRequestDto request,
                                                 @AuthenticationPrincipal CustomUserDetails admin) {
        return ResponseEntity.ok(noticeService.update(id, request, admin.getMember().getEmail()));
    }

    @Operation(summary = "공지 지우기", description = "되돌릴 수 없다. 잠시 안 보이게 하려면 published=false 로 고친다. 없는 공지 404(NT001).")
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable Long id) {
        noticeService.delete(id);
        return ResponseEntity.noContent().build();
    }
}
