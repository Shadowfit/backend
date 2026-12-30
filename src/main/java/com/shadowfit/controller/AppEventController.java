package com.shadowfit.controller;

import com.shadowfit.dto.appevent.AppEventBatchDto;
import com.shadowfit.global.security.auth.CustomUserDetails;
import com.shadowfit.service.appevent.AppEventService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "앱 이벤트", description = "운동 화면에서 어디까지 갔는지(선택 동의한 회원만)")
@RestController
@RequiredArgsConstructor
@RequestMapping("/app-events")
public class AppEventController {

    private final AppEventService appEventService;

    @Operation(summary = "모아 둔 이벤트 보내기",
            description = "한 번에 50개까지. 같은 eventId 는 다시 보내도 한 번만 저장한다. 목록(api/app-events.json)에 없는 이름이나 값, "
                    + "7일이 지난 것은 그 건만 버리고 나머지는 저장한다. 이용 기록 수집에 동의하지 않은 회원의 것은 저장하지 않고 204 로 답한다.")
    @PostMapping
    public ResponseEntity<Void> receive(@AuthenticationPrincipal CustomUserDetails userDetails,
                                        @Valid @RequestBody AppEventBatchDto batch) {
        appEventService.receive(userDetails.getMember().getId(), batch);
        return ResponseEntity.noContent().build();
    }
}
