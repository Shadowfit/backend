package com.shadowfit.service.notice;

import com.shadowfit.dto.common.PageResponse;
import com.shadowfit.dto.notice.AdminNoticeDto;
import com.shadowfit.dto.notice.NoticeDto;
import com.shadowfit.dto.notice.NoticeSaveRequestDto;
import com.shadowfit.global.error.BusinessException;
import com.shadowfit.global.error.ErrorCode;
import com.shadowfit.model.notice.Notice;
import com.shadowfit.repository.notice.NoticeRepository;
import com.shadowfit.service.member.AdminMemberService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;

/** 공지사항(문서 43). 관리자가 쓰고 회원은 게시된 것만 읽는다. */
@Service
@RequiredArgsConstructor
public class NoticeService {

    private final NoticeRepository noticeRepository;
    private final Clock clock;

    @Transactional(readOnly = true)
    public List<NoticeDto> published() {
        return noticeRepository.findTop50ByPublishedAtIsNotNullOrderByPinnedDescPublishedAtDescIdDesc().stream()
                .map(NoticeDto::from).toList();
    }

    @Transactional(readOnly = true)
    public PageResponse<AdminNoticeDto> list(int page, int size) {
        int safeSize = size <= 0 ? AdminMemberService.DEFAULT_PAGE_SIZE : Math.min(size, AdminMemberService.MAX_PAGE_SIZE);
        int safePage = PageResponse.safePage(page, safeSize);
        Page<Notice> found = noticeRepository.findAllByOrderByIdDesc(PageRequest.of(safePage, safeSize));
        return PageResponse.of(found.map(AdminNoticeDto::from).getContent(), safePage, safeSize, found.getTotalElements());
    }

    @Transactional
    public AdminNoticeDto create(NoticeSaveRequestDto r, String adminEmail) {
        return AdminNoticeDto.from(noticeRepository.save(
                new Notice(r.title().strip(), r.content().strip(), r.pinned(), r.published(), adminEmail, now())));
    }

    @Transactional
    public AdminNoticeDto update(Long id, NoticeSaveRequestDto r, String adminEmail) {
        Notice notice = find(id);
        notice.update(r.title().strip(), r.content().strip(), r.pinned(), r.published(), adminEmail, now());
        return AdminNoticeDto.from(notice);
    }

    @Transactional
    public void delete(Long id) {
        noticeRepository.delete(find(id));
    }

    private Notice find(Long id) {
        return noticeRepository.findById(id).orElseThrow(() -> new BusinessException(ErrorCode.NOTICE_NOT_FOUND));
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS); // DATETIME 은 초 단위
    }
}
