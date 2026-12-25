package com.shadowfit.repository.exercise;

import com.shadowfit.model.exercise.Exercise;
import jakarta.persistence.LockModeType;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface ExercisesRepository extends JpaRepository<Exercise,Long> {

    // 읽기 전용 캐시 조회. findById(관리자 쓰기 경로)와 분리 — 캐시가 반환하는 detached 엔티티에
    // setter로 값을 바꿔도 dirty-checking이 안 걸려 저장이 조용히 무시되기 때문에, 임계값을
    // 갱신하는 AdminExerciseService.updateThresholds는 이 메서드를 쓰면 안 됨(findByIdForUpdate 를 쓴다).
    @Cacheable(cacheNames = "exercises", key = "#id", sync = true)
    @Query("SELECT e FROM Exercise e WHERE e.id = :id")
    Optional<Exercise> findByIdCached(@Param("id") Long id);

    /**
     * 종목을 고치는 모든 경로(관리자 수정, AI 기준 좌표 등록)가 쓰는 조회. 행을 잠가 한 줄로 세운다.
     *
     * <p>Hibernate 는 바뀐 필드만이 아니라 모든 컬럼을 UPDATE 해서, 잠그지 않으면 나중에 커밋한 쪽이 상대의 변경을 옛 값으로
     * 되돌린다(예: 관리자가 이름을 고치면 READY 가 EXTRACTING 으로 돌아간다).
     *
     * <p>{@code @DynamicUpdate} 로는 부족하다 — 필드끼리 지켜야 할 규칙(warn < good, 분석을 켜려면 코드가 있어야 함)이 있어
     * 각자 검증을 통과한 변경이 합쳐져 규칙을 어긴 행이 될 수 있다.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT e FROM Exercise e WHERE e.id = :id")
    Optional<Exercise> findByIdForUpdate(@Param("id") Long id);

    // 카테고리 삭제 전 사용 여부 확인용 (AdminCategoryService, #CATEGORY_IN_USE).
    boolean existsByCategoryId(Long categoryId);

    // 종목 코드 중복 검사 (AdminExerciseService, W018). 수정 경로는 자기 행을 제외한다.
    boolean existsByCode(String code);
    boolean existsByCodeAndIdNot(String code, Long id);

    // 회원용 종목 목록 (GET /exercises). 카테고리를 같이 읽는다 — LAZY 를 행마다 따로 치면 N+1 이고,
    // 이 목록의 행마다 카테고리 이름이 필요하다. 캐시하지 않는 이유는 ExerciseCatalogService 주석.
    @Query("SELECT e FROM Exercise e JOIN FETCH e.category ORDER BY e.id")
    List<Exercise> findAllForCatalog();
}
