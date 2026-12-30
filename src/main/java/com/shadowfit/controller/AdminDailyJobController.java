package com.shadowfit.controller;

import com.shadowfit.dto.admin.AdminDailyJobDto;
import com.shadowfit.service.jobs.AdminDailyJobService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@Tag(name = "관리자 - 정기 작업", description = "하루 한 번 도는 작업의 실행 기록 (#1453)")
@RestController
@RequestMapping("/admin/daily-jobs")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
public class AdminDailyJobController {

    private final AdminDailyJobService adminDailyJobService;

    @Operation(summary = "작업별 최근 결과", description = "오늘부터 거꾸로 days 일(1~31). 실행이 없던 날은 MISSED 다.")
    @GetMapping
    public ResponseEntity<List<AdminDailyJobDto>> recent(@RequestParam(defaultValue = "7") int days) {
        return ResponseEntity.ok(adminDailyJobService.recent(days));
    }
}
