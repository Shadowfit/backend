package com.shadowfit.controller;

import com.shadowfit.dto.admin.AdminExerciseDetailDto;
import com.shadowfit.dto.admin.AdminExerciseListItemDto;
import com.shadowfit.dto.admin.AdminExerciseSearchCondition;
import com.shadowfit.dto.admin.AdminExerciseSortKey;
import com.shadowfit.dto.admin.AdminReferencePosesDto;
import com.shadowfit.dto.admin.AdminReferenceSummaryDto;
import com.shadowfit.dto.admin.AnalysisSupportUpdateDto;
import com.shadowfit.dto.admin.ExerciseCreateDto;
import com.shadowfit.dto.admin.ExerciseThresholdResponseDto;
import com.shadowfit.dto.admin.ExerciseUpdateDto;
import com.shadowfit.dto.admin.ThresholdUpdateDto;
import com.shadowfit.dto.common.PageResponse;
import com.shadowfit.service.exercise.AdminExerciseService;
import com.shadowfit.service.exercise.ReferenceVideoService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.util.UriComponentsBuilder;

@Tag(name = "관리자 - 운동 종목", description = "운동 종목 CRUD · 임계값 등 운영자 전용")
@RestController
@RequestMapping("/admin/exercises")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
public class AdminExerciseController {
    private final AdminExerciseService adminExerciseService;
    private final ReferenceVideoService referenceVideoService;

    @Operation(summary = "운동 종목 목록 조회",
               description = "필터 2종(검색어·카테고리)의 임의 조합으로 조회한다. "
                       + "기본 정렬은 등록일 최신순이며, 페이지 크기는 최대 100 으로 제한된다.")
    @GetMapping
    public ResponseEntity<PageResponse<AdminExerciseListItemDto>> searchExercises(
            @ModelAttribute AdminExerciseSearchCondition condition,

            @Parameter(description = "정렬 키 (기본 CREATED_AT)")
            @RequestParam(defaultValue = "CREATED_AT") AdminExerciseSortKey sort,

            @Parameter(description = "오름차순 여부. 기본은 false(최신순)")
            @RequestParam(defaultValue = "false") boolean asc,

            @Parameter(description = "페이지 번호 (0부터)")
            @RequestParam(defaultValue = "0") int page,

            @Parameter(description = "페이지 크기 (최대 100)")
            @RequestParam(defaultValue = "20") int size
    ) {
        return ResponseEntity.ok(
                adminExerciseService.searchExercises(condition, sort, asc, page, size));
    }

    @Operation(summary = "운동 종목 상세 조회",
               description = "수정 폼을 채우는 데 필요한 전 필드를 돌려준다. 판정 기준 한 쌍(syncGoodThreshold·syncWarnThreshold)도 "
                       + "포함 — 값을 바꾸는 경로는 따로 있지만 보는 경로는 여기뿐이다.")
    @GetMapping("/{exerciseId}")
    public ResponseEntity<AdminExerciseDetailDto> getExercise(@PathVariable Long exerciseId) {
        return ResponseEntity.ok(adminExerciseService.getExercise(exerciseId));
    }

    @Operation(summary = "운동 종목 등록",
               description = "analysisSupported 는 서버가 false 로 고정한다 — 분석기(ai-server)가 "
                       + "붙기 전에 세션이 열리는 것을 막기 위해서다. 판정 기준도 기본값(정석 80 / 위험 60)에서 "
                       + "시작하며, 바꾸려면 등록 후 PATCH /{id}/thresholds 를 쓴다.")
    @PostMapping
    public ResponseEntity<AdminExerciseDetailDto> createExercise(
            @Valid @RequestBody ExerciseCreateDto dto) {
        AdminExerciseDetailDto created = adminExerciseService.createExercise(dto);
        // 201 + Location. 생성된 자원의 위치를 헤더로 주는 편이 관리자 화면에서 바로 상세로
        // 이동하기 쉽다. fromPath 로 만들어 컨텍스트 경로·프록시 접두를 보존한다.
        return ResponseEntity
                .created(UriComponentsBuilder.fromPath("/admin/exercises/{id}")
                        .buildAndExpand(created.id())
                        .toUri())
                .body(created);
    }

    @Operation(summary = "운동 종목 수정",
               description = "보낸 필드만 갱신한다(부분 수정). 생략한 필드는 그대로 남는다. "
                       + "임계값과 analysisSupported 는 이 경로로 바꿀 수 없다.")
    @PatchMapping("/{exerciseId}")
    public ResponseEntity<AdminExerciseDetailDto> updateExercise(
            @PathVariable Long exerciseId,
            @Valid @RequestBody ExerciseUpdateDto dto) {
        return ResponseEntity.ok(adminExerciseService.updateExercise(exerciseId, dto));
    }

    @Operation(summary = "기준 영상(mp4) 업로드 → 기준 좌표 추출",
               description = "multipart 필드 `file` 로 mp4 를 올리면 공유 볼륨에 저장하고 ai-server 에 기준 좌표 추출을 "
                       + "요청한다. **202 는 «추출이 시작됐다» 이지 «끝났다» 가 아니다** — 좌표는 AI 가 역호출로 "
                       + "`exercise_references` 에 저장할 때 바뀐다. 진행 상황은 GET /{id}/reference 의 "
                       + "extractionStatus(EXTRACTING → READY/FAILED, 실패 사유 extractionError)로 본다. "
                       + "기준이 이미 있으면 받지 않는다 — 분석을 끄고 기준을 지운 뒤 올린다.\n\n"
                       + "- 409(W024): 이미 등록된 기준이 있다\n"
                       + "- 400(W016): 비었거나 .mp4 가 아니거나 mp4 파일 머리(ftyp)가 아니다\n"
                       + "- 413(C007): 크기 상한 초과(application.yml `spring.servlet.multipart.max-file-size`)\n"
                       + "- 503(W017): AI 서킷브레이커 OPEN — 파일·DB 를 건드리기 전에 거부한다")
    @PostMapping(value = "/{exerciseId}/reference-video", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<AdminExerciseDetailDto> uploadReferenceVideo(
            @PathVariable Long exerciseId,
            @Parameter(description = "기준 영상 mp4") @RequestPart("file") MultipartFile file) {
        return ResponseEntity.accepted().body(referenceVideoService.upload(exerciseId, file));
    }

    @Operation(summary = "기준 좌표 요약",
               description = "등록된 기준 좌표의 프레임 수·출처(MANNEQUIN_3D/VIDEO)·길이(없으면 frameCount=0), "
                       + "기준 깊이(minKneeDeg·minHipDeg — AI 와 같은 2D 각도, depthVerdict: 무릎 최솟값 60° 미만 STRICT · "
                       + "95° 초과 LENIENT · 그 사이 OK), 가장 최근 등록 시도 결과(extractionStatus NONE/EXTRACTING/READY/FAILED, "
                       + "extractionError, extractionAt). EXTRACTING 이 10분 넘게 그대로면 FAILED 로 보인다.")
    @GetMapping("/{exerciseId}/reference")
    public ResponseEntity<AdminReferenceSummaryDto> getReferenceSummary(@PathVariable Long exerciseId) {
        return ResponseEntity.ok(adminExerciseService.referenceSummary(exerciseId));
    }

    @Operation(summary = "기준 좌표 직접 등록 (3D 시범)",
               description = "관리자 웹이 3D 시범 마네킹의 관절을 가상 랜드마크 프레임으로 보내면 exercise_references 에 저장한다. 이미 있으면 409(W024). "
                       + "영상 업로드와 달리 AI 추출을 거치지 않는다. 형식이 틀리면 400(W021).")
    @PutMapping("/{exerciseId}/reference-poses")
    public ResponseEntity<AdminReferenceSummaryDto> putReferencePoses(
            @PathVariable Long exerciseId,
            @Valid @RequestBody AdminReferencePosesDto dto) {
        return ResponseEntity.ok(adminExerciseService.replaceReferencePoses(exerciseId, dto));
    }

    @Operation(summary = "기준 좌표 삭제",
               description = "기준을 바꾸려면 분석을 끄고 여기서 지운 뒤 다시 등록한다. 분석이 켜진 종목은 409(W025).")
    @DeleteMapping("/{exerciseId}/reference-poses")
    public ResponseEntity<Void> deleteReferencePoses(@PathVariable Long exerciseId) {
        adminExerciseService.deleteReferencePoses(exerciseId);
        return ResponseEntity.noContent().build();
    }

    @Operation(summary = "운동 싱크로율 판정 기준 변경",
               description = "본문 {\"good\": 80, \"warn\": 60}. 점수 ≥ good = 정석, ≥ warn = 교정 필요, < warn = 위험 — "
                       + "페르소나와 무관한 종목당 한 쌍(V34). 신규 세션부터 AI 판정과 앱 표시에 같이 적용된다. "
                       + "0 < warn < good ≤ 100 이 아니면 400(W022), 값이 빠지면 400(C001).")
    @PatchMapping("/{exerciseId}/thresholds")
    public ResponseEntity<ExerciseThresholdResponseDto> updateThresholds(
            @PathVariable Long exerciseId,
            @Valid @RequestBody ThresholdUpdateDto dto) {
        return ResponseEntity.ok(adminExerciseService.updateThresholds(exerciseId, dto));
    }

    @Operation(summary = "AI 분석 활성화 여부 변경",
               description = "true 로 바꾸면 이 종목으로 세션을 시작할 수 있게 된다(W007 가드가 열린다). "
                       + "기준 좌표가 0건이면 400(W012) 으로 거부한다 — 비어 있으면 ai-server 가 "
                       + "경고만 하고 진행해 싱크로율이 전부 0 이 되기 때문이다. 횟수만 세는 종목은 기준 좌표가 없어도 된다.\n\n"
                       + "⚠️ **이 검사는 필요조건이지 충분조건이 아니다.** ai-server 에 이 종목 코드의 분석기가 "
                       + "없으면 분석 시작이 거절돼 세션이 FAILED 로 닫힌다.")
    @PatchMapping("/{exerciseId}/analysis-support")
    public ResponseEntity<AdminExerciseDetailDto> updateAnalysisSupport(
            @PathVariable Long exerciseId,
            @Valid @RequestBody AnalysisSupportUpdateDto dto) {
        return ResponseEntity.ok(
                adminExerciseService.updateAnalysisSupport(exerciseId, dto.supported()));
    }

    @Operation(summary = "운동 종목 삭제",
               description = "기준 좌표·피드백 멘트는 FK CASCADE 로 함께 삭제된다. "
                       + "다만 이 종목으로 만들어진 세션이 한 건이라도 있으면 409(W011) 로 거부한다 — "
                       + "회원의 운동 이력은 종목을 지운다고 없앨 데이터가 아니다.")
    @DeleteMapping("/{exerciseId}")
    public ResponseEntity<Void> deleteExercise(@PathVariable Long exerciseId) {
        adminExerciseService.deleteExercise(exerciseId);
        return ResponseEntity.noContent().build();
    }
}