package com.shadowfit.repository.member;

import com.shadowfit.model.member.HealthConsentWithdrawal;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface HealthConsentWithdrawalRepository extends JpaRepository<HealthConsentWithdrawal, Long> {

    /** 동의를 거뒀는데 건강정보가 남아 있는 회원 — 백업 복원으로 되살아났거나, 거두는 순간 끝난 운동이 칼로리를 적은 경우다. */
    @Query("select w.memberId from HealthConsentWithdrawal w, Member m where m.id = w.memberId and ("
            + "m.height is not null or m.weight is not null or m.workoutLevel is not null "
            + "or m.heightCiphertext is not null or m.weightCiphertext is not null "
            + "or exists (select 1 from Session s where s.member.id = m.id and s.caloriesBurned is not null) "
            + "or exists (select 1 from MemberConsent c where c.member.id = m.id and c.active = true "
            + "           and c.consentType = com.shadowfit.model.member.ConsentType.HEALTH_INFO))")
    List<Long> findMembersWithLeftovers();

    @Modifying(flushAutomatically = true)
    @Query("update Session s set s.caloriesBurned = null where s.member.id = :memberId and s.caloriesBurned is not null")
    int clearSessionCalories(@Param("memberId") Long memberId);

    @Modifying(flushAutomatically = true)
    @Query("update DailyLog d set d.totalCalories = 0 where d.member.id = :memberId and d.totalCalories <> 0")
    int clearDailyCalories(@Param("memberId") Long memberId);
}
