package com.shadowfit.repository.notice;

import com.shadowfit.model.notice.Notice;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface NoticeRepository extends JpaRepository<Notice, Long> {

    /** 회원에게 보이는 것 — 고정한 것 먼저, 그다음 최근에 게시한 것부터. */
    List<Notice> findTop50ByPublishedAtIsNotNullOrderByPinnedDescPublishedAtDescIdDesc();

    /** 관리자 — 초안과 내린 글까지, 최근에 만든 것부터. */
    Page<Notice> findAllByOrderByIdDesc(Pageable pageable);
}
