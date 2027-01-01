package com.shadowfit.service.exercise;

import com.shadowfit.model.exercise.ExerciseReference;
import com.shadowfit.repository.exercise.ExerciseReferenceRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;

/**
 * 기준 좌표를 읽는 한 곳 (#1564). 캐시는 트랜잭션 <b>밖에서만</b> 채운다.
 *
 * <p>밖에서는 {@code findByExerciseId}({@code sync = true})가 키마다 한 번만 불러온다. 안에서는 캐시에 있으면 그것을 쓰고,
 * 없으면 기다리지도 채우지도 않고 자기 연결로 읽는다. 이유는 둘이다.
 * <ul>
 *   <li>연결을 쥔 채 «다른 스레드의 불러오기» 를 기다리면, 그 불러오기가 필요로 하는 연결이 풀에 안 남아 서로 막힌다.</li>
 *   <li>옛 스냅숏을 보는 트랜잭션이 방금 비운 캐시를 옛 값으로 채울 수 있다.</li>
 * </ul>
 * 대가로 캐시가 빈 동안 안에서 몰린 요청은 각자 읽는다. 수십 행짜리 조회이고 동시에 도는 수는 연결 풀(15)을 넘지 못한다.
 * 재현: {@code ReferenceCacheInTransactionTest}.
 */
@Component
@RequiredArgsConstructor
public class ExerciseReferenceReader {

    private final ExerciseReferenceRepository referenceRepository;
    private final CacheManager cacheManager;

    @SuppressWarnings("unchecked")
    public List<ExerciseReference> read(Long exerciseId) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            return referenceRepository.findByExerciseId(exerciseId);
        }
        Cache cache = cacheManager.getCache("exerciseReferences");
        Cache.ValueWrapper cached = cache == null ? null : cache.get(exerciseId);
        return cached != null
                ? (List<ExerciseReference>) cached.get()
                : referenceRepository.findUncachedByExerciseId(exerciseId);
    }
}
