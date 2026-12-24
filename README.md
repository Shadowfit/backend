# ShadowFit 백엔드

운동 세션을 관리하고, AI 서버가 보낸 분석 결과를 저장해 리포트를 만드는 Spring Boot 서버입니다.

[ShadowFit](https://github.com/Shadowfit/init)은 3인 팀 졸업작품입니다. 이 폴더는 `Shadowfit/backend` 저장소로 자동 복사됩니다. 전체 구조와 실행 방법은 [통합 저장소](https://github.com/Shadowfit/init)에 있습니다.

| 영역 | 기술 |
| :--- | :--- |
| 언어·프레임워크 | Java 21 · Spring Boot 4.2 · Spring Security(JWT) |
| 데이터 | MySQL 8.4 · JPA · QueryDSL · Flyway · Caffeine |
| 연동 | gRPC(AI 서버) · Gemini(주간 총평) · Expo Push |
| 장애 대응·관측 | Resilience4j · Micrometer · Prometheus · Grafana |
| 테스트 | JUnit · H2 · Testcontainers(MySQL) |

---

## 서비스 사이의 흐름

```mermaid
flowchart LR
    App["앱<br/>관절 좌표 추출"]
    AI["AI 서버<br/>횟수 · 싱크로율"]
    API["Spring Boot"]
    DB[("MySQL")]

    App -->|"REST · 세션 시작 / 종료 / 조회"| API
    App -->|"관절 좌표 묶음"| AI
    API -->|"gRPC · 분석 시작 / 중단 / 재연결"| AI
    AI -->|"gRPC · 좌표 / 미인정 시도 / 피드백 / 완료 결과"| API
    API --> DB
```

- 앱은 영상을 서버로 보내지 않습니다. 폰에서 찾은 관절 좌표만 AI 서버로 보냅니다([ADR-0014](https://github.com/Shadowfit/init/blob/main/docs/adr/0014-detect-pose-on-device-keep-analysis-on-server.md)).
- AI 서버는 운동 1회가 끝날 때마다 좌표와 자세 피드백을 백엔드로 보냅니다. 세지 않은 스쿼트도 이유와 함께 1건씩 보냅니다.
- 세션이 끝나면 저장된 좌표로 리포트를 미리 계산해 둡니다.

---

## 세션 종료를 안전하게 처리하는 방법

운동 세션은 Spring과 AI 서버가 함께 다룹니다. 끝나는 순간에 두 가지 문제가 있었습니다.

| 문제 | 해결 |
| :--- | :--- |
| 세션은 끝났는데 AI 서버에 알림이 가지 않을 수 있음 | 세션 변경과 알림을 한 트랜잭션에 저장하고, 별도 작업이 전송합니다(Transactional Outbox) |
| 타임아웃 처리(`FAILED`)와 AI 완료 결과(`COMPLETED`)가 같은 세션을 동시에 수정함 | `@Version`으로 충돌을 감지하고, 완료 결과를 최대 3번까지 다시 저장합니다 |

```mermaid
sequenceDiagram
    participant App as 앱
    participant BE as Spring
    participant DB as MySQL
    participant P as OutboxPublisher
    participant AI as AI 서버

    App->>BE: PATCH /sessions/{id}/end
    BE->>DB: 종료 시각 + 알림을 한 트랜잭션에 저장
    BE-->>App: 200 OK
    P->>DB: 보낼 알림을 먼저 차지함
    P->>AI: gRPC StopAnalysis (제한 시간 5초)
    P->>DB: 결과 저장. 실패하면 간격을 늘려 재시도
    AI->>BE: gRPC CompleteAnalysis
    BE->>DB: COMPLETED로 저장. 충돌하면 재시도
```

- **전송은 트랜잭션 밖에서 합니다.** AI 서버의 응답을 기다리는 동안 DB 커넥션을 붙잡지 않기 위해서입니다. 대신 `PROCESSING` 상태와 만료 시각을 저장해, 다른 작업이 같은 알림을 가져가지 않게 합니다. 보내던 중 서버가 죽으면 만료된 뒤 다시 보냅니다.
- **같은 알림이 두 번 가도 괜찮습니다.** AI 서버는 이미 끝난 세션을 다시 처리하지 않고, 백엔드도 완료된 세션에 온 같은 결과를 무시합니다.
- **유실이 절대 없다는 뜻은 아닙니다.** 10번 모두 실패하면 `FAILED`로 남고, 관리자가 다시 보내야 합니다.

결정 과정은 [ADR-0001](https://github.com/Shadowfit/init/blob/main/docs/adr/0001-use-transactional-outbox-for-session-end-notification.md)에 있습니다.

---

## DB 성능 개선

`pose_data`에 합성 데이터를 최대 1억 행까지 넣고 측정했습니다. 실제 사용자 트래픽이 아니며, 측정은 MySQL 8.0에서 했습니다.

| 문제 | 개선 | 결과 |
| :--- | :--- | :--- |
| 리포트 계산에 쓰지 않는 JSON까지 조회 | 필요한 컬럼만 조회 | DB가 보내는 데이터 **98.7% 감소** |
| 좌표를 한 행씩 저장(`IDENTITY` PK라 JPA가 묶지 못함) | `JdbcTemplate`으로 한 번에 저장 | 처리량 **2배**, p99 37% 감소 |
| 오래된 좌표를 `DELETE`로 지우면 오래 걸림 | 월별 파티션을 `DROP` | 약 800만 행 삭제 **18.6분 → 1.8초** |
| 모든 프레임을 저장해 쓰기가 많음 | 5프레임 중 1개만 저장 | 초당 요청 **222 → 914건** |

### 쓰기가 느린 원인을 다시 찾은 과정

처음에는 커밋할 때마다 디스크에 쓰는 `fsync`가 원인이라고 결론 냈습니다. `fsync`를 줄이자 3.47배 빨라졌기 때문입니다. 나중에 부하 테스트가 모든 요청을 **세션 하나에** 보내고 있었던 것을 찾았습니다.

여러 세션으로 나누자 `fsync`의 효과는 1.03배로 줄었습니다. 실제 원인은 같은 세션 행을 기다리는 **락 대기**였습니다. EC2에서 10개 세션으로 나눠 다시 재니 처리량은 초당 267건에서 1,013건이 됐습니다. 데이터를 잃을 위험이 있는 `fsync` 완화는 적용하지 않았습니다.

수치마다 측정 조건이 다릅니다. 인용할 때는 [성능 측정 요약](https://github.com/Shadowfit/init/blob/main/docs/portfolio/one-pager.md)과 [MySQL 실험 기록](https://github.com/Shadowfit/init/blob/main/docs/portfolio/realmysql-experiments.md)의 조건을 함께 봐 주세요.

---

## 장애 대응과 운영

| 항목 | 지금 구현 | 한계 |
| :--- | :--- | :--- |
| AI 서버 장애 | gRPC 제한 시간 5초, AI 워커마다 서킷 브레이커 분리([ADR-0003](https://github.com/Shadowfit/init/blob/main/docs/adr/0003-split-circuit-breaker-per-ai-worker.md)) | 서킷 기준(최근 10회 중 50% 실패)은 측정해서 정한 값이 아님 |
| 알림 전송 | 최대 10번 재시도, 실패한 알림은 관리자가 다시 전송 | 한 번에 하나씩 보내므로 AI 서버가 느리면 밀림 |
| 관측 | 요청 번호로 두 서버의 로그 연결, 세션·outbox·스케줄러 지표 | 실제 사용자 트래픽에서 확인하지 못함 |
| 캐시 | 종목, 기준 좌표, 피드백 문구를 서버 메모리에 1시간 보관 | 서버를 늘리면 서버마다 값이 다를 수 있음 |
| 좌표 보관 | 만료된 파티션 삭제와 다음 파티션 생성을 스케줄러가 처리 | 파티션 테이블에 외래 키를 쓸 수 없어 탈퇴 회원의 좌표를 지우는 작업을 따로 둠 |

생길 수 있는 장애는 [장애 유형과 대응](https://github.com/Shadowfit/init/blob/main/docs/portfolio/failure-modes.md)에 정리했습니다.

---

## 주요 API

| 메서드 | 경로 | 설명 |
| :--- | :--- | :--- |
| `POST` | `/exercises/sessions` | 운동 시작. AI 서버에는 응답 뒤에 알림 |
| `GET` | `/sessions/active` | 진행 중인 세션 조회 |
| `PATCH` | `/sessions/{sessionId}/end` | 운동 종료 |
| `POST` | `/sessions/{sessionId}/reattach` | AI 서버와 다시 연결해 이어 하기 |
| `GET` | `/sessions/{sessionId}/feedbacks` | 운동 중 나온 자세 피드백 |
| `GET` | `/reports/session/{sessionId}` | 세션 리포트 |
| `GET` | `/reports/weekly-summary` | 주간 요약 |
| `GET` | `/admin/sessions` | 관리자 세션 목록. QueryDSL로 조건을 조합 |
| `POST` | `/admin/outbox/{id}/requeue` | 실패한 알림 다시 보내기 |

전체 목록은 [API 설계](https://github.com/Shadowfit/init/blob/main/docs/07-api-design.md)와 개발 환경의 Swagger(`/swagger-ui`)에서 볼 수 있습니다.

---

## 실행과 테스트

MySQL과 환경 변수 준비는 [실행 가이드](https://github.com/Shadowfit/init/blob/main/docs/14-how-to-run.md)를 참고해 주세요.

```bash
./gradlew bootRun --args='--spring.profiles.active=dev'
./gradlew test
```

기본 테스트는 H2를 쓰고, 동시성과 마이그레이션은 Testcontainers로 띄운 MySQL에서 확인합니다.
