package com.shadowfit.repository.audit;

import com.shadowfit.model.audit.DerivedValueChange;
import org.springframework.data.jpa.repository.JpaRepository;

public interface DerivedValueChangeRepository extends JpaRepository<DerivedValueChange, Long> {
}
