package com.shadowfit.model.exercise;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.Set;
import java.util.StringJoiner;

/**
 * 한 세션이 휴대폰 → AI → 백엔드 → DB 를 지나며 어디서 빠졌는지 맞춰 본 결과(V60, #1454).
 *
 * <p>모르는 값은 {@code null} 이다. 0 으로 채우면 «하나도 안 빠졌다» 로 읽힌다. 결정: docs/decisions/session-delivery-counts.md
 */
@Entity
@Table(name = "session_delivery")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class SessionDelivery {

    private static final int LOST_REPS_MAX_LENGTH = 255;

    @Id
    @Column(name = "session_id")
    private Long sessionId;

    @Column(name = "app_frames_made")
    private Integer appFramesMade;
    @Column(name = "app_frames_discarded")
    private Integer appFramesDiscarded;
    @Column(name = "app_frames_uncertain")
    private Integer appFramesUncertain;
    @Column(name = "ai_frames_received")
    private Integer aiFramesReceived;
    @Column(name = "ai_frames_judged")
    private Integer aiFramesJudged;
    @Column(name = "reps_counted")
    private Integer repsCounted;
    @Column(name = "reps_saved")
    private Integer repsSaved;
    @Column(name = "frames_lost")
    private Integer framesLost;
    @Column(name = "reps_lost_to_backend")
    private Integer repsLostToBackend;
    @Column(name = "reps_lost_to_db")
    private Integer repsLostToDb;
    @Column(name = "lost_reps")
    private String lostReps;
    @Enumerated(EnumType.STRING)
    @Column(name = "result", length = 10)
    private DeliveryResult result;
    @Column(name = "compared_at")
    private LocalDateTime comparedAt;

    public SessionDelivery(Long sessionId) {
        this.sessionId = sessionId;
    }

    public void recordApp(int made, int discarded, int uncertain) {
        this.appFramesMade = made;
        this.appFramesDiscarded = discarded;
        this.appFramesUncertain = uncertain;
    }

    /**
     * 세션이 완료되는 순간 한 번 비교한다.
     *
     * @param ai         AI 가 보낸 숫자. {@code null} = 모름(옛 AI, 재시작으로 상태를 잃은 세션)
     * @param totalReps  AI 가 센 총 횟수
     * @param savedReps  DB 에 있는 회차 번호
     */
    public void compare(AiDeliveryCounts ai, int totalReps, Set<Integer> savedReps, LocalDateTime now) {
        this.repsCounted = totalReps;
        this.repsSaved = savedReps.size();
        this.comparedAt = now;
        if (ai != null) {
            this.aiFramesReceived = ai.framesReceived();
            this.aiFramesJudged = ai.framesJudged();
            this.framesLost = framesLost(ai);
        }

        int toBackend = 0;
        int toDb = 0;
        int unknown = 0;
        StringJoiner lost = new StringJoiner(",");
        for (int rep = 1; rep <= totalReps; rep++) {
            if (savedReps.contains(rep)) {
                continue;
            }
            DeliveryStage stage = stageOf(rep, ai);
            switch (stage) {
                case AI_TO_BACKEND -> toBackend++;
                case BACKEND_TO_DB -> toDb++;
                default -> unknown++;
            }
            String item = rep + ":" + stage;
            if (lost.length() + 1 + item.length() <= LOST_REPS_MAX_LENGTH) {
                lost.add(item);
            }
        }
        this.lostReps = lost.length() == 0 ? null : lost.toString();
        // 구간을 모르는 회차가 섞이면 두 구간의 수는 «적어도» 이고, 숫자를 못 받았으면 모름이다.
        this.repsLostToBackend = ai == null ? null : Integer.valueOf(toBackend);
        this.repsLostToDb = ai == null ? null : Integer.valueOf(toDb);

        boolean anyLost = toBackend + toDb + unknown > 0 || (framesLost != null && framesLost > 0);
        this.result = anyLost ? DeliveryResult.LOST
                : framesLost == null || ai == null ? DeliveryResult.UNKNOWN : DeliveryResult.OK;
    }

    /** 만든 것 − 일부러 버린 것 − AI 가 받은 것. 끝낼 때 보내던 묶음만큼의 차이는 잃은 것으로 보지 않는다. */
    private Integer framesLost(AiDeliveryCounts ai) {
        if (appFramesMade == null || !ai.framesWhole()) {
            return null;
        }
        int gap = appFramesMade - appFramesDiscarded - ai.framesReceived();
        return gap <= appFramesUncertain ? 0 : gap;
    }

    private static DeliveryStage stageOf(int rep, AiDeliveryCounts ai) {
        if (ai == null || rep < ai.firstRepNumber()) {
            return DeliveryStage.UNKNOWN;
        }
        // 목록에 없는 회차는 백엔드가 «저장했다» 고 답한 것이다 — 그런데 DB 에 없으면 백엔드 안에서 빠졌다.
        return ai.repsNoAnswer().contains(rep) ? DeliveryStage.AI_TO_BACKEND : DeliveryStage.BACKEND_TO_DB;
    }

    /**
     * @param framesWhole    세션 처음부터 셌는가. 재부착한 세션은 앱이 센 수와 비교할 수 없다
     * @param firstRepNumber 지금 AI 상태가 처음 센 회차
     * @param repsNoAnswer   보냈지만 백엔드의 답을 받지 못한 회차
     */
    public record AiDeliveryCounts(int framesReceived, int framesJudged, boolean framesWhole, int firstRepNumber,
                                   Collection<Integer> repsNoAnswer) {
        public AiDeliveryCounts {
            repsNoAnswer = Set.copyOf(repsNoAnswer);
        }
    }
}
