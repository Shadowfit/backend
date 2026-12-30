package com.shadowfit.repository.appevent;

import com.shadowfit.model.appevent.AppEvent;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Set;

public interface AppEventRepository extends JpaRepository<AppEvent, Long> {

    @Query("select e.eventId from AppEvent e where e.member.id = :memberId and e.eventId in :eventIds")
    Set<String> findStoredEventIds(@Param("memberId") Long memberId, @Param("eventIds") Collection<String> eventIds);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from AppEvent e where e.member.id = :memberId")
    int deleteAllByMemberId(@Param("memberId") Long memberId);

    @Query("select e.id from AppEvent e where e.occurredAt < :before order by e.occurredAt")
    List<Long> findIdsBefore(@Param("before") LocalDateTime before, Limit limit);

    @Modifying
    @Query("delete from AppEvent e where e.id in :ids")
    int deleteByIds(@Param("ids") Collection<Long> ids);
}
