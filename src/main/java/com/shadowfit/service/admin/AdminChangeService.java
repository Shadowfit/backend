package com.shadowfit.service.admin;

import com.shadowfit.dto.admin.AdminChangeDto;
import com.shadowfit.dto.common.PageResponse;
import com.shadowfit.global.error.BusinessException;
import com.shadowfit.global.error.ErrorCode;
import com.shadowfit.model.admin.AdminChange;
import com.shadowfit.repository.admin.AdminChangeRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

/** 관리자가 바꾼 판정 설정의 이력(#1474). 바꾼 것과 같은 트랜잭션에 남긴다. */
@Slf4j
@Service
@RequiredArgsConstructor
public class AdminChangeService {

    private static final int MAX_PAGE_SIZE = 100;

    private final AdminChangeRepository repository;
    private final Clock clock;

    /**
     * @param before 바꾸기 전 값, {@code after} 와 같으면 남기지 않는다
     */
    @Transactional
    public void record(Long exerciseId, String exerciseName, String what, Object before, Object after) {
        if (String.valueOf(before).equals(String.valueOf(after))) {
            return;
        }
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        AdminChange saved = repository.save(new AdminChange(LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS),
                auth == null ? null : auth.getName(), exerciseId, exerciseName + " " + what + " " + before + " → " + after));
        // ⚠️ 이 줄의 앞부분을 알람 람다(infra/terraform/lambda/recent_changes.py)가 로그에서 찾는다. 바꾸면 거기도 바꾼다. 누가 했는지는 적지 않는다(이메일).
        log.info("관리자 설정 변경 #{}: {}", saved.getId(), saved.getSummary());
    }

    @Transactional(readOnly = true)
    public PageResponse<AdminChangeDto> list(int page, int size) {
        int safeSize = Math.clamp(size, 1, MAX_PAGE_SIZE);
        int safePage = PageResponse.safePage(page, safeSize);
        Page<AdminChange> found = repository.findAllByOrderByIdDesc(PageRequest.of(safePage, safeSize));
        return PageResponse.of(found.map(AdminChangeDto::from).getContent(), safePage, safeSize, found.getTotalElements());
    }

    @Transactional
    public void writeReason(Long id, String reason) {
        repository.findById(id).orElseThrow(() -> new BusinessException(ErrorCode.ADMIN_CHANGE_NOT_FOUND)).writeReason(reason.strip());
    }
}
