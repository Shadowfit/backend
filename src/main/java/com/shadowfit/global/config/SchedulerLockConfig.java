package com.shadowfit.global.config;

import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.provider.jdbctemplate.JdbcTemplateLockProvider;
import net.javacrumbs.shedlock.spring.annotation.EnableSchedulerLock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;

/**
 * 스케줄러 중복 실행 방지 — ShedLock (문서 38 D7, 2026-12-02 결정: 지금 넣는다).
 *
 * <p>지금은 서버 1대가 전제라(문서 39 D-3) 데이터는 안전하다. 그러나 서버를 둘로 늘리는 날 아래 넷이 서버마다 같이 돈다
 * (#420 «@Scheduled 넷 중 셋이 다중화를 못 견딘다»). 그날 고치려면 잠금 테이블·마이그레이션·검증이 한꺼번에 몰리므로
 * 지금 넣어 둔다.
 *
 * <table>
 *   <tr><th>작업</th><th>잠금</th><th>이유</th></tr>
 *   <tr><td>{@code SessionTimeoutScheduler}</td><td>✅</td><td>같은 세션을 두 서버가 동시에 FAILED 로 — 데이터는 {@code @Version} 으로 안전하지만 낭비·로그 혼선</td></tr>
 *   <tr><td>{@code PoseDataPartitionScheduler}</td><td>✅</td><td>DDL(ADD/DROP PARTITION)이 두 서버에서 겹치면 한쪽이 실패·경합</td></tr>
 *   <tr><td>{@code PoseDataOrphanMonitor}</td><td>✅</td><td>전체 스캔이 두 번 — 같은 지표를 두 번 쓴다</td></tr>
 *   <tr><td>{@code OutboxRetentionCleaner}</td><td>✅</td><td>대량 DELETE 가 두 서버에서 겹치면 잠금 경합</td></tr>
 *   <tr><td>아웃박스 발행기(분석·주간 리포트)</td><td>❌</td><td>이미 행 단위로 나눠 잡는다(SKIP LOCKED, {@code OutboxEventStore}) — 여러 서버가 나눠 처리하는 것이 맞다</td></tr>
 *   <tr><td>{@code TrainerConnectionRegistry} 하트비트</td><td>❌</td><td>각 서버가 자기 연결에 보낸다 — 서버마다 돌아야 한다</td></tr>
 * </table>
 *
 * <p>하루 한 번 도는 작업들은 잠금 안에서 실행 기록({@code job_runs})도 남기고, 빠지면 {@code DailyJobCatchUp} 이 다시 돌린다(#1453).
 *
 * <p><b>잠금만으로는 겹침을 완전히 막지 못한다.</b> 서버가 {@code lockAtMostFor} 보다 오래 멈췄다 깨어나면 다른 서버가 이미 돈 뒤에도
 * 하던 일을 이어서 한다. 그래서 목록을 읽고 바꾸는 작업은 <b>바꾸기 직전에 행을 잠그고 조건을 다시 본다</b>(#1562,
 * {@code JobLockOverlapRaceTest}).
 *
 * <p>시각은 DB 시계({@code usingDbTime})를 쓴다 — 서버마다 시계가 어긋나도 «잠금이 아직 유효한가» 판정이 갈리지 않는다.
 * 잠금 테이블은 Flyway {@code V38__add_shedlock.sql}.
 *
 * <p>{@code shedlock.enabled=false} 면 끈다 — H2 테스트는 Flyway 를 끄고 Hibernate 가 엔티티로 스키마를 만들어
 * 잠금 테이블이 없다(test application.yml). 잠금 동작 자체는 {@code SchedulerLockTest} 가 테이블을 만들고 켠 채로 본다.
 */
@Configuration
@ConditionalOnProperty(name = "shedlock.enabled", havingValue = "true", matchIfMissing = true)
@EnableSchedulerLock(defaultLockAtMostFor = "PT30M")
public class SchedulerLockConfig {

    @Bean
    public LockProvider lockProvider(DataSource dataSource) {
        return new JdbcTemplateLockProvider(JdbcTemplateLockProvider.Configuration.builder()
                .withJdbcTemplate(new JdbcTemplate(dataSource))
                .usingDbTime()
                .build());
    }
}
