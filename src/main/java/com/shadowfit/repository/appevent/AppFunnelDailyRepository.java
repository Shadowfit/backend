package com.shadowfit.repository.appevent;

import com.shadowfit.model.appevent.AppFunnelDaily;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.List;

public interface AppFunnelDailyRepository extends JpaRepository<AppFunnelDaily, Long> {

    List<AppFunnelDaily> findAllByCountedOnBetween(LocalDate from, LocalDate to);

    @Query("select max(d.countedOn) from AppFunnelDaily d")
    LocalDate findLastDay();

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from AppFunnelDaily d where d.countedOn between :from and :to")
    int deleteBetween(@Param("from") LocalDate from, @Param("to") LocalDate to);
}
