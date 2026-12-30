package com.shadowfit.repository.admin;

import com.shadowfit.model.admin.AdminChange;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AdminChangeRepository extends JpaRepository<AdminChange, Long> {

    Page<AdminChange> findAllByOrderByIdDesc(Pageable pageable);
}
