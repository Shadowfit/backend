package com.shadowfit.controller;

import com.shadowfit.dto.admin.AdminActivationWeekDto;
import com.shadowfit.dto.admin.AdminCommunityStatsDto;
import com.shadowfit.dto.admin.AdminDailyStatDto;
import com.shadowfit.dto.admin.AdminExerciseFunnelDto;
import com.shadowfit.dto.admin.AdminStatsOverviewDto;
import com.shadowfit.service.admin.AdminActivationService;
import com.shadowfit.service.admin.AdminInsightService;
import com.shadowfit.service.admin.AdminStatsService;
import com.shadowfit.service.appevent.AppFunnelService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import org.springframework.web.bind.annotation.RequestParam;

import java.time.LocalDate;
import java.util.List;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import java.time.Clock;

@Tag(name = "관리자 - 통계", description = "대시보드 통계 (운영자 전용)")
@RestController
@RequestMapping("/admin/stats")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
public class AdminStatsController {

    private final AdminStatsService adminStatsService;
    private final AdminInsightService adminInsightService;
    private final AdminActivationService adminActivationService;
    private final AppFunnelService appFunnelService;
    private final Clock clock; // «지금» 의 기준 — ClockConfig 빈(#640)

    @Operation(summary = "대시보드 통계 조회",
               description = "위젯 5종(오늘 세션 수·상태별 분포·오늘 평균 싱크로율·오늘 신규 가입자·활성 회원)을 "
                       + "한 번에 반환한다. 필터는 없다. "
                       + "현재는 매 요청 실시간 집계이며, 사전집계·캐시 도입 여부는 실측 후 결정한다.")
    @GetMapping("/overview")
    public ResponseEntity<AdminStatsOverviewDto> getOverview() {
        return ResponseEntity.ok(adminStatsService.getOverview());
    }

    @Operation(summary = "일별 추이",
               description = "최근 days 일(오늘 포함, 최대 365)의 하루치 세션 수·완료 수·완료 평균 싱크로율·신규 가입자. "
                       + "기록이 없는 날도 0 으로 채워 돌려준다(그래프 축이 끊기지 않게).")
    @GetMapping("/daily")
    public ResponseEntity<List<AdminDailyStatDto>> getDaily(
            @Parameter(description = "기간 (일, 1~365)") @RequestParam(defaultValue = "14") int days
    ) {
        return ResponseEntity.ok(adminInsightService.daily(days, LocalDate.now(clock)));
    }

    @Operation(summary = "가입 주별 첫 운동·재방문",
               description = "최근 weeks 주(이번 주 포함, 최대 26)에 가입한 회원이 첫 운동 시작 → 완료 → 7일 안 재방문까지 "
                       + "몇 명 왔는지. 최근 주부터. 탈퇴한 회원은 기록이 지워져 빠진다.")
    @GetMapping("/activation")
    public ResponseEntity<List<AdminActivationWeekDto>> getActivation(
            @Parameter(description = "기간 (주, 1~26)") @RequestParam(defaultValue = "8") int weeks
    ) {
        return ResponseEntity.ok(adminActivationService.weekly(weeks));
    }

    @Operation(summary = "운동 화면에서 멈춘 단계",
               description = "최근 days 일(오늘 포함, 최대 365)에 운동 화면을 연 횟수를 가장 멀리 간 단계별로 센다. "
                       + "이용 기록 수집에 동의한 회원만 세므로 전체 회원의 비율과 다를 수 있다.")
    @GetMapping("/exercise-funnel")
    public ResponseEntity<AdminExerciseFunnelDto> getExerciseFunnel(
            @Parameter(description = "기간 (일, 1~365)") @RequestParam(defaultValue = "30") int days
    ) {
        return ResponseEntity.ok(appFunnelService.funnel(days));
    }

    @Operation(summary = "커뮤니티 지표",
               description = "모임 수 · ACTIVE 멤버십 · 공유 글 · 응원 한마디 · 오늘 재촉 수.")
    @GetMapping("/community")
    public ResponseEntity<AdminCommunityStatsDto> getCommunity() {
        return ResponseEntity.ok(adminInsightService.community(LocalDate.now(clock)));
    }
}
