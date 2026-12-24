package com.shadowfit.repository.member;

import com.shadowfit.model.member.PasswordResetCode;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;

public interface PasswordResetCodeRepository extends JpaRepository<PasswordResetCode, Long> {

    /**
     * 시도 한 번을 쓴다. 0 이면 코드가 없거나, 지났거나, 횟수를 다 썼다. 읽고 나서 올리지 않고 한 문장으로 한다 —
     * 나눠 두면 동시에 온 요청이 전부 같은 횟수를 보고 한도를 넘는다.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE PasswordResetCode c SET c.attempts = c.attempts + 1 "
            + "WHERE c.memberId = :memberId AND c.attempts < :max AND c.expiresAt > :now")
    int tryAttempt(@Param("memberId") Long memberId, @Param("max") int max, @Param("now") LocalDateTime now);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM PasswordResetCode c WHERE c.memberId = :memberId")
    void deleteByMemberId(@Param("memberId") Long memberId);
}
