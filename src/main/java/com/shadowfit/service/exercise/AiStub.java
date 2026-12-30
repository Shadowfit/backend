package com.shadowfit.service.exercise;

import com.shadowfit.grpc.AnalyzeRequest;
import com.shadowfit.grpc.AnalyzeResponse;
import com.shadowfit.grpc.ExtractRequest;
import com.shadowfit.grpc.ExtractResponse;
import com.shadowfit.grpc.ReattachRequest;
import com.shadowfit.grpc.ReattachResponse;
import com.shadowfit.grpc.StopRequest;
import com.shadowfit.grpc.StopResponse;

/** AI 워커 하나를 향한 호출. 모두 응답까지 기다리며, 실패는 {@link com.shadowfit.global.rpc.RpcException} 이다. */
public interface AiStub {
    AnalyzeResponse startAnalysis(AnalyzeRequest request);

    ReattachResponse reattachAnalysis(ReattachRequest request);

    StopResponse stopAnalysis(StopRequest request);

    ExtractResponse extractReferenceData(ExtractRequest request);
}
