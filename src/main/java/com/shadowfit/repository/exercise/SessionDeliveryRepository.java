package com.shadowfit.repository.exercise;

import com.shadowfit.model.exercise.DeliveryResult;
import com.shadowfit.model.exercise.SessionDelivery;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;

public interface SessionDeliveryRepository extends JpaRepository<SessionDelivery, Long> {

    @Query("SELECT COUNT(CASE WHEN d.result = com.shadowfit.model.exercise.DeliveryResult.OK THEN 1 END) AS ok, "
            + "COUNT(CASE WHEN d.result = com.shadowfit.model.exercise.DeliveryResult.LOST THEN 1 END) AS lost, "
            + "COUNT(CASE WHEN d.result = com.shadowfit.model.exercise.DeliveryResult.UNKNOWN THEN 1 END) AS unknown, "
            + "COUNT(CASE WHEN d.framesLost > 0 THEN 1 END) AS phoneToAi, "
            + "COUNT(CASE WHEN d.repsLostToBackend > 0 THEN 1 END) AS aiToBackend, "
            + "COUNT(CASE WHEN d.repsLostToDb > 0 THEN 1 END) AS backendToDb "
            + "FROM SessionDelivery d WHERE d.comparedAt >= :since")
    Summary summarizeSince(@Param("since") LocalDateTime since);

    List<SessionDelivery> findByResultAndComparedAtGreaterThanEqualOrderByComparedAtDesc(
            DeliveryResult result, LocalDateTime since, Limit limit);

    interface Summary {
        long getOk();
        long getLost();
        long getUnknown();
        long getPhoneToAi();
        long getAiToBackend();
        long getBackendToDb();
    }
}
