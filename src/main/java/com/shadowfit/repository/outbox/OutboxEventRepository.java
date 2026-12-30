package com.shadowfit.repository.outbox;

import com.shadowfit.model.outbox.OutboxEvent;
import com.shadowfit.model.outbox.OutboxEventType;
import com.shadowfit.model.outbox.OutboxStatus;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

/**
 * 아웃박스 발행기용 조회·상태전이 쿼리.
 *
 * <p>[왜 네이티브 쿼리인가] {@code FOR UPDATE SKIP LOCKED} 는 JPQL 에 없다. 그리고 이 락은
 * <b>비관적 락을 걸되 이미 잠긴 행은 건너뛴다</b>는 의미라 {@code @Lock(PESSIMISTIC_WRITE)} 로
 * 대체되지 않는다 — 그건 다른 발행기를 <i>대기</i>시켜 직렬화해 버린다. 여러 발행기가 서로 다른 행을
 * 동시에 집게 하는 게 목적이므로 SKIP LOCKED 가 필수다.
 *
 * <p>[왜 두 갈래를 따로 조회하나] 폴링 조건이 둘(신규·재시도 / 유실 회수)이고 성격이 다르다.
 * {@code OR} 한 방으로 합치면 옵티마이저의 index_merge 에 맡기게 돼 실행계획이 흔들린다.
 *
 * <p>[인덱스는 하나뿐이다] 처음엔 두 쿼리에 각각 인덱스를 두려 했으나, 실측 결과 <b>둘 다 선두
 * 컬럼이 {@code status} 라 옵티마이저가 구분하지 못하고 아무거나 골라 양쪽 다 status 프리픽스만
 * 쓰는</b> 역효과가 났다(key_len 1, filtered 33~40%). 회수용 인덱스를 지우자 신규·재시도 쿼리가
 * 정상화됐다(key_len 7, filtered 100%). 그래서 {@link #lockStaleProcessingBatch} 는 인덱스를
 * 제대로 타지 못하는데, {@code PROCESSING} 행이 구조적으로 수십 건을 넘지 않아 감수한다.
 * 자세한 근거는 schema.sql 의 {@code outbox_events} 주석.
 *
 * <p>[차선별 타입 필터] 두 선점 쿼리 모두 {@code event_type IN (:types)} 로 차선(lane)의 타입만 집는다
 * (report-generation-llm.md §5-2 안 A). 기본 차선은 {@code idx_outbox_dispatch(status, next_retry_at)} 로
 * 범위를 잡은 뒤 event_type 은 행 필터다 — 위 실측이 튜닝한 인덱스를 안 건드린다. 주간 리포트 차선은
 * 타입 하나라 V21 의 {@code idx_outbox_report_dispatch(event_type, status, next_retry_at)} 가 정확히 맞는다.
 *
 * <p>설계 근거: docs/decisions/outbox-reliable-messaging.md §4-3-1
 */
@Repository
public interface OutboxEventRepository extends JpaRepository<OutboxEvent, Long> {

    /**
     * ① 신규·재시도분 선점. 호출자는 <b>같은 트랜잭션 안에서</b> 곧바로
     * {@link #markProcessing}로 소유권을 넘기고 커밋해야 한다 — 락은 트랜잭션과 함께 풀리므로,
     * 상태를 안 바꾸고 트랜잭션을 끝내면 다른 발행기가 같은 행을 집는다.
     *
     * <p>{@code ORDER BY id} 는 대체로 등록 순서 전달을 의도한 것이지, 순서 보장이 아니다 —
     * 재시도 백오프가 걸린 행은 뒤로 밀리므로 전역 FIFO 는 성립하지 않는다.
     */
    @Query(value = """
            SELECT * FROM outbox_events
            WHERE status = 'PENDING'
              AND event_type IN (:types)
              AND (next_retry_at IS NULL OR next_retry_at <= :now)
            ORDER BY id
            LIMIT :limit
            FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    List<OutboxEvent> lockPendingBatch(@Param("types") Collection<String> types,
                                       @Param("now") LocalDateTime now, @Param("limit") int limit);

    /**
     * ② 유실 회수분 선점 — 선점 후 만료된 {@code PROCESSING}.
     *
     * <p>이 행들은 <b>송신이 실제로 나갔는지 알 수 없다</b>(발행기가 송신 도중 죽었을 수 있다).
     * 그래서 재전송은 중복을 만들 수 있으며, 이는 at-least-once 의 본질이라 수신측 멱등성이
     * 흡수한다.
     */
    @Query(value = """
            SELECT * FROM outbox_events
            WHERE status = 'PROCESSING'
              AND event_type IN (:types)
              AND lock_expires_at <= :now
            ORDER BY id
            LIMIT :limit
            FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    List<OutboxEvent> lockStaleProcessingBatch(@Param("types") Collection<String> types,
                                               @Param("now") LocalDateTime now, @Param("limit") int limit);

    /** 선점한 행들의 소유권을 넘긴다. 회수분도 같은 메서드로 다시 선점한다(만료 시각 갱신). */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE OutboxEvent e
               SET e.status = com.shadowfit.model.outbox.OutboxStatus.PROCESSING,
                   e.lockedBy = :lockedBy,
                   e.lockExpiresAt = :expiresAt
             WHERE e.id IN :ids
            """)
    int markProcessing(@Param("ids") Collection<Long> ids,
                       @Param("lockedBy") String lockedBy,
                       @Param("expiresAt") LocalDateTime expiresAt);

    /**
     * 전달 성공. 선점 흔적을 지워 회수 대상에서 완전히 빠지게 한다.
     *
     * <p>[왜 {@code lockedBy} 를 조건에 거나] 소유권을 잃은 발행기가 뒤늦게 쓰는 것을 막는다.
     * GC 스톱 등으로 lease 만 만료되면 다른 발행기가 이 행을 회수해 다시 보내는 중일 수 있는데,
     * 그때 원래 발행기가 깨어나 상태를 덮으면 <b>새 소유자의 진행을 망가뜨린다</b>(예: 아직 송신
     * 중인 행을 PENDING 으로 되돌려 세 번째 발행기가 또 집게 만든다). 조건이 안 맞으면 0 을
     * 돌려주므로 호출자가 "소유권을 잃었다"를 알 수 있다 — 조건부 갱신(CAS)에 의한 경량 펜싱.
     *
     * <p>중복 <b>송신</b> 자체를 막지는 못한다(그건 이미 나간 뒤다). 막는 것은 <b>상태 오염</b>이다.
     * 중복 송신은 수신측 멱등성이 흡수한다.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE OutboxEvent e
               SET e.status = com.shadowfit.model.outbox.OutboxStatus.SENT,
                   e.sentAt = :sentAt,
                   e.lockedBy = NULL,
                   e.lockExpiresAt = NULL
             WHERE e.id = :id
               AND e.lockedBy = :lockedBy
               AND e.status = com.shadowfit.model.outbox.OutboxStatus.PROCESSING
            """)
    int markSent(@Param("id") Long id, @Param("lockedBy") String lockedBy,
                 @Param("sentAt") LocalDateTime sentAt);

    /**
     * 묶음 기록({@link #markSentAll}) 직전에 «아직 내 것» 인 행만 잠그고 고른다. 갱신 건수만 보면 몇 건을 잃었는지는 알아도
     * <b>어느 행</b>인지 몰라, 잃은 행까지 전달로 세게 된다. 소유권 조건은 {@link #markSent} 와 같다.
     */
    @Query(value = """
            SELECT id FROM outbox_events
             WHERE id IN (:ids) AND locked_by = :lockedBy AND status = 'PROCESSING'
             ORDER BY id
               FOR UPDATE
            """, nativeQuery = true)
    List<Long> lockOwnedProcessingIds(@Param("ids") Collection<Long> ids, @Param("lockedBy") String lockedBy);

    /** {@link #markSent} 의 묶음판(#573). 반드시 같은 트랜잭션에서 {@link #lockOwnedProcessingIds} 가 고른 id 만 넘긴다. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE OutboxEvent e
               SET e.status = com.shadowfit.model.outbox.OutboxStatus.SENT,
                   e.sentAt = :sentAt,
                   e.lockedBy = NULL,
                   e.lockExpiresAt = NULL
             WHERE e.id IN :ids
            """)
    int markSentAll(@Param("ids") Collection<Long> ids, @Param("sentAt") LocalDateTime sentAt);

    /** 재시도 예약 — {@code PENDING} 으로 되돌리고 백오프를 건다. 소유권 조건은 {@link #markSent} 와 동일. */
    default int markForRetry(Long id, String lockedBy, LocalDateTime nextRetryAt) {
        return markForRetry(id, lockedBy, nextRetryAt, null);
    }

    /** {@link #markForRetry(Long, String, LocalDateTime)} + 실패 원인 기록(문서 38 D2). 원인이 null 이면 이전 값을 둔다. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE OutboxEvent e
               SET e.status = com.shadowfit.model.outbox.OutboxStatus.PENDING,
                   e.retryCount = e.retryCount + 1,
                   e.nextRetryAt = :nextRetryAt,
                   e.lockedBy = NULL,
                   e.lockExpiresAt = NULL,
                   e.lastError = COALESCE(:lastError, e.lastError)
             WHERE e.id = :id
               AND e.lockedBy = :lockedBy
               AND e.status = com.shadowfit.model.outbox.OutboxStatus.PROCESSING
            """)
    int markForRetry(@Param("id") Long id, @Param("lockedBy") String lockedBy,
                     @Param("nextRetryAt") LocalDateTime nextRetryAt, @Param("lastError") String lastError);

    /** 종료 상태의 실패(재시도 한도 초과 / AI 가 세션을 잃어 재시도가 무의미한 경우). */
    default int markFailed(Long id, String lockedBy) {
        return markFailed(id, lockedBy, null);
    }

    /** {@link #markFailed(Long, String)} + 실패 원인 기록(문서 38 D2). 원인이 null 이면 이전 값(마지막 재시도의 원인)을 둔다. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE OutboxEvent e
               SET e.status = com.shadowfit.model.outbox.OutboxStatus.FAILED,
                   e.lockedBy = NULL,
                   e.lockExpiresAt = NULL,
                   e.lastError = COALESCE(:lastError, e.lastError)
             WHERE e.id = :id
               AND e.lockedBy = :lockedBy
               AND e.status = com.shadowfit.model.outbox.OutboxStatus.PROCESSING
            """)
    int markFailed(@Param("id") Long id, @Param("lockedBy") String lockedBy, @Param("lastError") String lastError);

    /**
     * 관리자 재전송(문서 38 D2) — {@code FAILED} 인 행만 {@code PENDING} 으로 되돌리고 재시도 횟수를 0 으로, 감사 기록을 남긴다.
     *
     * <p>조건부 갱신이라 두 관리자가 동시에 눌러도 한 번만 반영된다(두 번째는 0 행). {@code lastError} 는 지우지 않는다 —
     * 다시 실패하면 새 원인으로 덮이고, 성공하면 «전에 왜 실패했나» 가 남는다.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE OutboxEvent e
               SET e.status = com.shadowfit.model.outbox.OutboxStatus.PENDING,
                   e.retryCount = 0,
                   e.nextRetryAt = NULL,
                   e.lockedBy = NULL,
                   e.lockExpiresAt = NULL,
                   e.requeueCount = e.requeueCount + 1,
                   e.lastRequeuedAt = :now,
                   e.lastRequeuedBy = :by
             WHERE e.id = :id
               AND e.status = com.shadowfit.model.outbox.OutboxStatus.FAILED
               AND e.eventType IN :types
            """)
    int requeueFailed(@Param("id") Long id, @Param("types") Collection<com.shadowfit.model.outbox.OutboxEventType> types,
                      @Param("now") LocalDateTime now, @Param("by") String by);

    /** 관리자 목록 — FAILED 를 최근 것부터. {@code type} 이 null 이면 전부. */
    @Query("""
            SELECT e FROM OutboxEvent e
             WHERE e.status = com.shadowfit.model.outbox.OutboxStatus.FAILED
               AND (:type IS NULL OR e.eventType = :type)
               AND e.eventType IN :known
             ORDER BY e.id DESC
            """)
    org.springframework.data.domain.Page<OutboxEvent> findFailed(
            @Param("type") com.shadowfit.model.outbox.OutboxEventType type,
            /* 이 버전이 아는 종류만 — 롤백 뒤 새 버전의 행이 섞이면 enum 변환이 실패해 목록 전체가 안 열린다(#1409). */
            @Param("known") Collection<com.shadowfit.model.outbox.OutboxEventType> known,
            org.springframework.data.domain.Pageable pageable);

    /**
     * 종료 훅 전용 — 이 인스턴스가 들고 있던 lease 를 반납한다 (#208 조치 후보 2).
     *
     * <p>{@link #markForRetry} 와 달리 {@code retryCount} 를 안 올린다 — 이건 실패가 아니라
     * 정상 종료 중의 자발적 반납이다. 아직 송신을 시도조차 안 했을 수도 있는 행을 "재시도"로
     * 세면 관측이 왜곡된다. {@code lock_expires_at} 을 못 지웠을 때(비정상 종료, SIGKILL 등)는
     * 기존 lease 만료 경로(§4-3-1)가 안전망으로 그대로 남는다 — 이 메서드는 그 대기 시간을
     * 줄여주는 최적화지, 대체가 아니다.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE OutboxEvent e
               SET e.status = com.shadowfit.model.outbox.OutboxStatus.PENDING,
                   e.lockedBy = NULL,
                   e.lockExpiresAt = NULL
             WHERE e.lockedBy = :lockedBy
               AND e.status = com.shadowfit.model.outbox.OutboxStatus.PROCESSING
            """)
    int releaseOwnedLeases(@Param("lockedBy") String lockedBy);

    /**
     * 적체 감시 게이지용. 계수기가 없으면 "PENDING 이 조용히 쌓이는 것"을 아무도 모른다 —
     * outbox 의 대표적 실패 양상이다.
     */
    long countByStatus(OutboxStatus status);

    /**
     * 보존 정책 정리용 — 상태 하나를 기준 시각으로 한 번에 지운다.
     *
     * <p>⚠️ {@code LIMIT} 이 없고 {@code status} 인덱스의 해당 구간 전체를 훑는다 — 처음 켜는 순간 쌓인 행 전체를 문장 하나로
     * 지우고, 발행기의 {@code markSent} 와 락 구간이 겹칠 수 있다(docs/decisions/outbox-retention-cleanup.md §3-1).
     * 운영 정리는 이걸 쓰지 않고 {@link #findIdAndCreatedAtAfter} + {@link #deleteExpiredInRange} 의 PK 범위 배치를 쓴다
     * ({@code OutboxRetentionCleaner}). 이 메서드는 테스트·수동 정리용으로 남긴다.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM OutboxEvent e WHERE e.status = :status AND e.createdAt < :threshold")
    int deleteByStatusAndCreatedAtBefore(@Param("status") OutboxStatus status,
                                         @Param("threshold") LocalDateTime threshold);

    /** 정리 순회용 프로젝션 — 엔티티 전체를 올리지 않는다. */
    interface IdAndCreatedAt {
        Long getId();

        LocalDateTime getCreatedAt();
    }

    /**
     * 정리 순회 한 걸음 — {@code cursor} 보다 큰 id 를 오름차순으로 {@code pageable} 크기만큼.
     * PK 범위 스캔이라 {@code status} 인덱스를 타지 않는다.
     */
    @Query("select e.id as id, e.createdAt as createdAt from OutboxEvent e where e.id > :cursor order by e.id")
    List<IdAndCreatedAt> findIdAndCreatedAtAfter(@Param("cursor") Long cursor, Pageable pageable);

    /**
     * PK 범위 안에서 기준 시각보다 오래된 {@code status} 행을 지운다. 범위는 {@link #findIdAndCreatedAtAfter} 가
     * 돌려준 첫·끝 id 이고, 행마다 status·created_at 조건을 다시 걸므로 id 순서가 시각 순서와 어긋나도 틀린 행은 지우지 않는다.
     * 호출자가 짧은 트랜잭션 하나로 감싼다.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM OutboxEvent e WHERE e.id BETWEEN :fromId AND :toId "
            + "AND e.status = :status AND e.createdAt < :threshold")
    int deleteExpiredInRange(@Param("fromId") Long fromId, @Param("toId") Long toId,
                             @Param("status") OutboxStatus status,
                             @Param("threshold") LocalDateTime threshold);

    /**
     * 이미 대기·처리 중인 같은 종류 이벤트가 있는가 — 중복 등록 가드.
     *
     * <p>서킷브레이커는 OPEN↔HALF_OPEN↔CLOSED 를 짧은 시간에 여러 번 오갈 수 있다(플래핑).
     * 그때마다 같은 세션에 {@code REATTACH_ANALYSIS} 행을 새로 꽂으면 발행기가 같은 세션을
     * 여러 번 재부착하게 된다 — AI 쪽 {@code already_active} 가 응답을 안전하게 만들어주지만
     * (재부착 자체는 멱등), 낭비인 건 여전하다. {@code SENT}·{@code FAILED}(종료 상태)는
     * 대상에서 뺀다 — 이미 끝난 시도는 새 시도를 막을 이유가 없다.
     */
    boolean existsByAggregateIdAndEventTypeAndStatusIn(Long aggregateId, OutboxEventType eventType,
                                                        Collection<OutboxStatus> statuses);

    /** 관리자 운동 시간표(#1508). (aggregate_type, aggregate_id) 색인이 없어 표를 훑는다 — 보낸 행은 며칠 뒤 지워지고 관리자만 가끔 부른다. */
    List<OutboxEvent> findByAggregateTypeAndAggregateIdOrderByIdAsc(String aggregateType, Long aggregateId);
}
