package com.shadowfit.service.inquiry;

import com.shadowfit.dto.common.PageResponse;
import com.shadowfit.dto.inquiry.AdminInquiryDto;
import com.shadowfit.dto.inquiry.InquiryCauseStatsDto;
import com.shadowfit.dto.inquiry.InquiryCauseStatsDto.CauseRow;
import com.shadowfit.dto.inquiry.InquiryCauseStatsDto.IssueRow;
import com.shadowfit.dto.inquiry.InquiryCreateRequestDto;
import com.shadowfit.dto.inquiry.InquiryDto;
import com.shadowfit.dto.inquiry.InquiryTriageDto;
import com.shadowfit.global.error.BusinessException;
import com.shadowfit.global.error.ErrorCode;
import com.shadowfit.model.inquiry.Inquiry;
import com.shadowfit.model.inquiry.InquiryStatus;
import com.shadowfit.repository.inquiry.InquiryRepository;
import com.shadowfit.repository.inquiry.InquiryRepository.Handling;
import com.shadowfit.repository.member.MemberRepository;
import com.shadowfit.service.member.AdminMemberService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 1:1 문의(문서 42). 회원은 자기 것만 보고, 관리자가 답한다.
 *
 * <p>한도 — 답변을 기다리는 문의 5건, 하루 10건. Claude 선택(사용자 미확정): 한 사람이 목록을 메워 다른 문의가 묻히는 것을
 * 막는 정도면 된다. 동시에 보내면 한두 건 넘을 수 있지만 그래도 목적은 지켜져 잠그지 않는다.
 */
@Service
@RequiredArgsConstructor
public class InquiryService {

    static final int MAX_OPEN = 5;
    static final int MAX_PER_DAY = 10;

    private final InquiryRepository inquiryRepository;
    private final MemberRepository memberRepository;
    private final Clock clock;

    @Transactional
    public InquiryDto create(Long memberId, InquiryCreateRequestDto request) {
        LocalDateTime now = now();
        if (inquiryRepository.countByMemberIdAndAnsweredAtIsNull(memberId) >= MAX_OPEN
                || inquiryRepository.countByMemberIdAndCreatedAtGreaterThanEqual(memberId, now.minusDays(1)) >= MAX_PER_DAY) {
            throw new BusinessException(ErrorCode.INQUIRY_LIMIT_EXCEEDED);
        }
        return InquiryDto.from(inquiryRepository.save(new Inquiry(
                memberRepository.getReferenceById(memberId), request.category(), request.content().strip(), request.diagnostics(), now)));
    }

    /** 내 문의, 최근 것부터 100건. */
    @Transactional(readOnly = true)
    public List<InquiryDto> mine(Long memberId) {
        return inquiryRepository.findTop100ByMemberIdOrderByIdDesc(memberId).stream().map(InquiryDto::from).toList();
    }

    @Transactional(readOnly = true)
    public long unreadAnswers(Long memberId) {
        return inquiryRepository.countByMemberIdAndAnsweredAtIsNotNullAndAnswerReadAtIsNull(memberId);
    }

    @Transactional
    public void markRead(Long memberId, LocalDateTime seenUntil) {
        LocalDateTime now = now();
        if (seenUntil.getYear() < 2000) {
            return; // 이 앱에 있을 수 없는 시각 — DATETIME 범위를 벗어나면 DB 가 오류를 낸다
        }
        inquiryRepository.markRead(memberId, seenUntil.isAfter(now) ? now : seenUntil, now);
    }

    @Transactional(readOnly = true)
    public PageResponse<AdminInquiryDto> list(InquiryStatus status, int page, int size) {
        int safeSize = size <= 0 ? AdminMemberService.DEFAULT_PAGE_SIZE : Math.min(size, AdminMemberService.MAX_PAGE_SIZE);
        int safePage = PageResponse.safePage(page, safeSize);
        PageRequest pageable = PageRequest.of(safePage, safeSize);
        Page<Inquiry> found = status == InquiryStatus.OPEN
                ? inquiryRepository.findByAnsweredAtIsNullOrderByIdAsc(pageable)
                : inquiryRepository.findByAnsweredAtIsNotNullOrderByAnsweredAtDescIdDesc(pageable);
        return PageResponse.of(found.map(AdminInquiryDto::from).getContent(), safePage, safeSize, found.getTotalElements());
    }

    @Transactional
    public void answer(Long id, String answer, InquiryTriageDto triage, String adminEmail) {
        Inquiry inquiry = get(id);
        inquiry.answer(answer.strip(), adminEmail, now());
        if (triage != null) {
            inquiry.triage(triage.cause(), triage.issueNumber(), triage.resolved(), now());
        }
    }

    @Transactional
    public void triage(Long id, InquiryTriageDto request) {
        get(id).triage(request.cause(), request.issueNumber(), request.resolved(), now());
    }

    /** 그달에 <b>온</b> 문의의 원인별 수와 걸린 시간(#1472). 답한 달이 아니라 온 달로 묶어 지난달 값이 뒤에 바뀔 수 있다. */
    @Transactional(readOnly = true)
    public InquiryCauseStatsDto causes(YearMonth month) {
        YearMonth target = month == null ? YearMonth.now(clock) : month;
        List<Handling> rows = inquiryRepository.findHandling(target.atDay(1).atStartOfDay(), target.plusMonths(1).atDay(1).atStartOfDay());

        List<CauseRow> causes = rows.stream()
                .collect(Collectors.groupingBy(r -> Optional.ofNullable(r.getCause())))
                .entrySet().stream()
                .map(e -> new CauseRow(e.getKey().orElse(null), e.getValue().size(),
                        e.getValue().stream().filter(r -> r.getResolvedAt() == null).count(),
                        medianMinutes(e.getValue(), Handling::getFirstAnsweredAt),
                        medianMinutes(e.getValue(), Handling::getResolvedAt)))
                .sorted(Comparator.comparingLong(CauseRow::count).reversed()
                        .thenComparing(CauseRow::cause, Comparator.nullsLast(Comparator.naturalOrder())))
                .toList();
        List<IssueRow> issues = rows.stream().filter(r -> r.getIssueNumber() != null)
                .collect(Collectors.groupingBy(Handling::getIssueNumber, Collectors.counting()))
                .entrySet().stream().map(e -> new IssueRow(e.getKey(), e.getValue()))
                .sorted(Comparator.comparingLong(IssueRow::count).reversed().thenComparingInt(IssueRow::issueNumber))
                .toList();
        return new InquiryCauseStatsDto(target.toString(), rows.size(), causes, issues);
    }

    private static Long medianMinutes(List<Handling> rows, Function<Handling, LocalDateTime> until) {
        long[] minutes = rows.stream().filter(r -> until.apply(r) != null)
                .mapToLong(r -> Math.max(0, Duration.between(r.getCreatedAt(), until.apply(r)).toMinutes())).sorted().toArray();
        int n = minutes.length;
        return n == 0 ? null : Long.valueOf((minutes[(n - 1) / 2] + minutes[n / 2]) / 2);
    }

    private Inquiry get(Long id) {
        return inquiryRepository.findById(id).orElseThrow(() -> new BusinessException(ErrorCode.INQUIRY_NOT_FOUND));
    }

    /** DATETIME 은 초 단위다 — 저장한 값과 비교하는 값이 어긋나지 않게 맞춘다. */
    private LocalDateTime now() {
        return LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
    }
}
