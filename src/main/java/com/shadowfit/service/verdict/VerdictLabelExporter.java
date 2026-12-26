package com.shadowfit.service.verdict;

import com.shadowfit.dto.verdict.VerdictLabelExportDto;
import com.shadowfit.model.verdict.VerdictReport;
import com.shadowfit.model.verdict.VerdictTruth;
import com.shadowfit.repository.verdict.VerdictReportRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Locale;

/**
 * 확인한 신고를 {@code ai-server/scripts/accuracy_report.py} 의 라벨·결과 형식으로 만든다.
 *
 * <p>그 스크립트는 한 영상의 모든 회차에 라벨이 있어야 받는다. 신고는 회차 하나씩 오므로 회차 하나를 «한 회짜리 영상» 하나로 적는다.
 * 신고하지 않은 회차를 «맞았다» 고 채워 넣지 않기 위해서다. 세지 말았어야 할 회차는 정답 0회, 세지 않은 시도는 AI 결과 0회가 된다.
 *
 * <p>회원과 관리자를 알아볼 수 있는 값은 넣지 않는다. 세션 번호는 되짚어 보는 데 필요해 남긴다.
 */
@Service
@RequiredArgsConstructor
public class VerdictLabelExporter {

    static final String LABEL_HEADER = "video_id,labeler,exercise,camera_angle,lighting,true_rep_count,rep_no,rep_label,bad_type,note\n";
    static final String RESULT_HEADER = "video_id,ai_total_reps,rep_no,ai_rep_label,ai_sync_rate,ai_feedback_type,measured_status,judgement_rule\n";

    private final VerdictReportRepository verdictReportRepository;

    @Transactional(readOnly = true)
    public VerdictLabelExportDto export() {
        List<VerdictReport> reports = verdictReportRepository.findByTruthInOrderByIdAsc(
                List.of(VerdictTruth.GOOD, VerdictTruth.BAD, VerdictTruth.NOT_A_REP));
        StringBuilder labels = new StringBuilder(LABEL_HEADER);
        StringBuilder results = new StringBuilder(RESULT_HEADER);
        for (VerdictReport v : reports) {
            String video = "session" + v.getSession().getId() + (v.isRepCounted() ? "-rep" : "-attempt") + v.getRepNo();
            String code = v.getSession().getExercise().getCode();
            labels.append(video).append(",admin,").append(code == null ? "" : code.toLowerCase(Locale.ROOT)).append(",,,")
                    .append(v.getTruth() == VerdictTruth.NOT_A_REP ? "0,," : "1,1," + v.getTruth().name().toLowerCase(Locale.ROOT))
                    .append(",,").append(v.getReason()).append('\n');
            results.append(video).append(v.isRepCounted() ? ",1,1," + (v.isAiGood() ? "good" : "bad") : ",0,,").append(',')
                    .append(v.getAiSyncRate()).append(',')
                    .append(v.getAiFeedback() == null ? "" : v.getAiFeedback().replace(',', '|')).append(",ok,")
                    .append(v.getSession().getJudgementRule() == null ? "" : v.getSession().getJudgementRule()).append('\n');
        }
        return new VerdictLabelExportDto(reports.size(), labels.toString(), results.toString());
    }
}
