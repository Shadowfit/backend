package com.shadowfit.service.exercise;

import com.shadowfit.model.exercise.PoseInputSource;

/**
 * AI 에 보낼 분석 시작 요청의 내용. 세션을 저장한 트랜잭션 안에서 값을 확정해 담는다.
 *
 * @param referenceSource 회원의 선호 영상 주소. 없으면 빈 문자열이고 AI 는 읽지 않는다
 * @param inputSource     입력 방식. 앱이 안 보냈으면 null
 */
public record AnalysisStartCommand(Long sessionId, Long exerciseId, String referenceSource, String persona,
                                   String sessionNonce, String depthMode, SessionTargets targets,
                                   PoseInputSource inputSource) {}
