package com.shadowfit.global.error;


import lombok.Getter;

@Getter
public enum ErrorCode {

    // code 값은 ErrorResponseDto.code 로 클라이언트에 나가는 계약이다 — 한 번 쓴 번호는 뜻을 바꾸거나
    // 다른 항목에 재사용하지 않는다. 비어 있는 번호(C004·C005·A003·U002·W002·W004·V001~V003·AI*·I*)는
    // 호출부 없이 정의만 있다가 2026-09-23 에 지운 것들이라 결번으로 남긴다.

    // --- Common ---
    INVALID_INPUT_VALUE(400, "C001", "올바르지 않은 입력값입니다."),
    METHOD_NOT_ALLOWED(405, "C002", "허용되지 않은 HTTP 메서드입니다."),
    INTERNAL_SERVER_ERROR(500, "C003", "서버 내부 오류가 발생했습니다."),
    RESOURCE_NOT_FOUND(404, "C006", "요청한 경로를 찾을 수 없습니다."),
    // 관리자 — 실패한 아웃박스 재전송(문서 38 D2)
    OUTBOX_EVENT_NOT_FOUND(404, "OB001", "존재하지 않는 아웃박스 이벤트입니다."),
    OUTBOX_NOT_REQUEUEABLE(409, "OB002", "다시 보낼 수 없는 이벤트입니다(이미 다시 보냈거나 재전송 대상이 아닌 종류)."),
    FILE_TOO_LARGE(413, "C007", "파일 크기가 제한을 초과했습니다."),
    UNSUPPORTED_MEDIA_TYPE(415, "C008", "지원하지 않는 Content-Type 입니다."),
    // 인증 필터가 회원 조회 중 DB 장애를 만났을 때(#848). 토큰이 틀린 것(401)이 아니라 서버가 잠시 못 받는 것이다.
    SERVICE_UNAVAILABLE(503, "C009", "일시적으로 서비스를 이용할 수 없습니다. 잠시 후 다시 시도해 주세요."),
    // 점검 직전·점검 중의 운동 시작(#1470). 503 이 아닌 이유: 앱은 503 을 «시작됐는데 답만 잃었을 수 있다» 로 보고 이어할 세션을 찾는다.
    MAINTENANCE(409, "C010", "곧 서비스 점검이 있어 새 운동을 시작할 수 없어요. 점검이 끝난 뒤 다시 시도해 주세요."),

    // --- Auth ---
    UNAUTHORIZED(401, "A001", "로그인이 필요한 서비스입니다."),
    ACCESS_DENIED(403, "A002", "해당 리소스에 대한 접근 권한이 없습니다."),
    INVALID_TOKEN(401, "A004", "잘못된 인증 토큰입니다."),
    LOGIN_INPUT_INVALID(401, "A005", "이메일 또는 비밀번호가 올바르지 않습니다."),
    // 폐기된 refresh token 이 도착했다 — 재시도 유예 밖이라 탈취로 본다 (이슈 #135).
    //
    // 문구에 «탈취» 라고 쓰지 않는 것은 의도다 — 낡은 기기가 살아 있을 때도 같은 코드가 나가고
    // (decisions/token-lifecycle.md §4-3), 서버는 그 둘을 구분하지 못한다.
    //
    // 2026-09-23 부터 ErrorResponseDto 가 code 를 싣는다 — 프론트는 A004(단순 무효)와 이걸 code 로
    // 가를 수 있다(그 전엔 message 문자열뿐이었다). 프론트가 실제로 가르는지는 별개다.
    REFRESH_TOKEN_REUSED(401, "A006", "만료된 로그인 정보입니다. 보안을 위해 다시 로그인해 주세요."),

    // --- User & Persona ---
    // 관리자가 정지한 계정(문서 40 R4) — 로그인·재발급·API 모두 이 코드다. 401 이 아닌 이유: 401 이면 앱이 재발급을 시도하고
    // «만료» 로 안내한다. 신원은 맞고 이용이 막힌 것이다. 응답 문구에는 풀리는 날이 붙는다(AccountSuspendedException).
    ACCOUNT_SUSPENDED(403, "A009", "이용이 정지된 계정입니다."),
    // 비밀번호 재설정(문서 41). 없는 계정·틀린 코드·지난 코드·횟수 초과를 나누지 않는다 — 나누면 가입 여부가 드러난다.
    PASSWORD_RESET_CODE_INVALID(400, "A010", "코드가 맞지 않거나 시간이 지났습니다. 코드를 다시 받아 주세요."),
    // 메일 접속 정보(MAIL_HOST·MAIL_FROM)가 없는 서버.
    PASSWORD_RESET_UNAVAILABLE(503, "A011", "지금은 메일로 비밀번호를 재설정할 수 없습니다."),

    // 구글·카카오 로그인(oauth-implementation-considerations.md §9)
    SOCIAL_TOKEN_INVALID(401, "A012", "소셜 로그인 정보를 확인하지 못했습니다. 다시 시도해 주세요."),
    SOCIAL_EMAIL_UNVERIFIED(400, "A013", "확인된 이메일이 필요합니다. 이메일 제공에 동의해 주세요."),
    SOCIAL_LOGIN_UNAVAILABLE(503, "A014", "지금은 소셜 로그인을 사용할 수 없습니다. 잠시 후 다시 시도해 주세요."),
    SOCIAL_ALREADY_LINKED(409, "A015", "이미 연결된 소셜 계정입니다."),

    USER_NOT_FOUND(404, "U001", "존재하지 않는 사용자입니다."),
    USERID_DUPLICATION(400, "U003", "이미 가입된 사용자입니다."),
    // 이슈 #195 — username 도 UNIQUE(V1__baseline.sql:28)인데 사전검사가 email 에만 있어
    // 겹친 닉네임으로 가입하면 400 이 아니라 500 이 나갔다.
    //
    // U003 을 재사용하지 않는 이유는 «코드» 가 아니라 «문구» 다. 프론트는 message 를 그대로
    // 사용자에게 띄운다(frontend/app/(auth)/login.tsx:229-231). 닉네임만 겹친
    // 신규 사용자에게 "이미 가입된 사용자입니다"가 나가면, 있지도 않은 자기 계정을 찾아
    // 로그인·비밀번호 찾기로 가게 된다.
    //
    // status 를 409 가 아니라 400 으로 두는 것은 바로 위 U003(email 중복)과 맞추기 위해서다.
    // 같은 폼의 두 필드가 다른 status 를 내는 쪽이 «충돌은 409» 라는 의미상의 정확함보다
    // 프론트에 해롭다. 옮기려면 U003 도 같이 옮겨야 하고 그건 계약 변경이다.
    USERNAME_DUPLICATION(400, "U004", "이미 사용 중인 닉네임입니다."),

    // 약관·개인정보 동의 (V36, docs/tasks/39 §A-1). 400 — 요청에 필요한 동의가 빠졌다.
    CONSENT_REQUIRED(400, "U005", "필수 약관에 동의해야 이용할 수 있습니다."),
    // 409 — 요청은 형식이 맞지만 «현재 문서 버전» 과 어긋난다. 문서가 개정됐다는 뜻이라 앱이 최신 버전(GET /member/consents 의
    // current)으로 다시 동의를 받아야 한다. 400 이 아닌 이유는 입력 오류가 아니라 서버 상태(현재 버전)와의 충돌이기 때문이다.
    CONSENT_VERSION_MISMATCH(409, "U006", "약관이 개정되었습니다. 최신 버전에 동의해 주세요."),
    // 키·몸무게를 저장하려는데 건강정보 동의가 없다. U005 와 문구를 나눈 것은 사용자가 «무엇에 동의해야 하는지» 를 알아야 해서다 —
    // 이용약관·개인정보 동의는 이미 했는데 «필수 약관에 동의하라» 고 하면 막힌 이유를 알 수 없다.
    CONSENT_HEALTH_REQUIRED(400, "U007", "키·몸무게를 저장하려면 건강정보 수집·이용에 동의해야 합니다."),
    // 관리자 회원 삭제(웹·메일 삭제 요청 처리) — 지울 회원의 이메일을 다시 입력받아 id 를 잘못 고른 삭제를 막는다.
    ADMIN_DELETE_CONFIRM_MISMATCH(400, "U008", "확인용 이메일이 회원 이메일과 다릅니다."),
    // 관리자 계정은 관리자 화면에서 지우지 않는다 — 실수로 마지막 관리자를 지우면 복구할 화면이 없다.
    ADMIN_DELETE_ADMIN_FORBIDDEN(409, "U009", "관리자 계정은 이 화면에서 삭제할 수 없습니다."),
    // 커뮤니티 이용 동의(문서 40 R6) 없이 모임을 만들거나 들어가거나 글·응원을 남기려 할 때. 앱은 모임 첫 화면에서 받는다.
    CONSENT_COMMUNITY_REQUIRED(403, "U010", "모임을 이용하려면 커뮤니티 이용 규칙에 동의해야 합니다."),
    // 본인을 포함한 관리자 계정의 정지 — 운영자를 잠그는 사고를 막는다(U009 와 같은 결).
    ADMIN_SUSPEND_ADMIN_FORBIDDEN(409, "U011", "관리자 계정은 정지할 수 없습니다."),
    // 가입할 때 받은 생년월일로 확인한다. 생년월일은 저장하지 않는다(#1514).
    SIGNUP_AGE_RESTRICTED(400, "U012", "만 14세 이상만 가입할 수 있습니다."),

    // --- Workout Session  ---
    EXERCISE_NOT_FOUND(404, "W001", "존재하지 않는 운동 종목입니다."),
    SESSION_NOT_FOUND(404, "W003", "진행 중인 운동 세션을 찾을 수 없습니다."),
    SESSION_ALREADY_IN_PROGRESS(409, "W005", "이미 진행 중인 운동 세션이 있습니다."),
    SESSION_DELETE_NOT_ALLOWED(409, "W006", "진행 중인 세션은 삭제할 수 없습니다."),
    // 종목 행은 있으나 ai-server에 분석기가 아직 없는 경우(런지·플랭크). 409가 아닌 400인 이유는
    // 세션 "상태" 충돌이 아니라 요청 자체가 처리 불가한 종목이기 때문.
    EXERCISE_NOT_SUPPORTED(400, "W007", "아직 분석을 지원하지 않는 운동입니다."),
    // 재부착 시도 시점에 이미 타임아웃 기준을 지난 세션(이슈 #59 2단계). 스케줄러가 아직 FAILED 로
    // 바꾸기 전이라 상태만 보면 IN_PROGRESS 로 보이는 틈이 있어, 상태와 별개로 시각을 확인한다.
    // 410 인 이유: 요청은 유효했고 세션도 실재했으나 이어붙일 수 있는 시간이 지났다.
    SESSION_REATTACH_EXPIRED(410, "W008", "재개할 수 있는 시간이 지난 세션입니다. 새로 시작해 주세요."),
    // 재부착을 지금은 못 하는 경우. 세션은 IN_PROGRESS 로 그대로 둔다 — 재부착은 복구 동작이라,
    // 일시적 장애로 세션을 FAILED 처리해버리면 되살릴 수 있었던 rep 을 이 기능이 스스로 없애는 꼴이
    // 된다. 클라는 잠시 후 같은 요청을 재시도하면 된다(멱등).
    //
    // 두 분기가 이 코드를 공유한다: ① AI 서버 연결 실패(서킷 OPEN / gRPC 에러) ② AI 가 재부착을
    // 거절(기준 좌표 복원 실패 등). 그래서 메시지에 원인을 단정하지 않는다 — "연결할 수 없어"라고
    // 쓰면 ②일 때 사용자에게 틀린 원인을 알려주게 된다(2026-07-31 통합 검증에서 발견).
    // 원인 구분은 서버 로그에 남는다.
    SESSION_REATTACH_UNAVAILABLE(503, "W009", "지금은 이어하기를 할 수 없습니다. 잠시 후 다시 시도해 주세요."),
    // 운동이 실제로 진행 중인 회원의 탈퇴 시도. 세션 1건 삭제(W006)와 같은 방침을 탈퇴에도 적용한다
    // — 그 전까지는 "진행 중 세션 1건은 못 지우는데 그 세션을 가진 회원 전체는 지울 수 있는" 상태였다
    // (docs/decisions/withdrawal-with-active-session.md, 이슈 #87).
    //
    // "진행 중"의 판정은 상태값이 아니라 데이터 흐름으로 한다 — 아래 메시지가 "운동을 종료한 뒤"라고
    // 말할 수 있는 근거가 그것이다. 상태값으로 막으면 앱이 죽어 IN_PROGRESS 로 남은 세션 때문에
    // 운동 중이 아닌 사용자에게 이 메시지가 나가고, 그때 이 안내는 거짓말이 된다.
    WITHDRAWAL_BLOCKED_BY_ACTIVE_SESSION(409, "W010", "운동을 종료한 뒤 탈퇴할 수 있습니다."),
    // 관리자 운동 종목 삭제 거부. exercise_references·exercise_feedback_templates 는 FK 가
    // ON DELETE CASCADE 라 같이 지워지지만, exercise_sessions 만 CASCADE 가 없다
    // (V1__baseline.sql:83·278 vs :110). 즉 "이 종목으로 운동한 이력이 한 건이라도 있으면
    // 지울 수 없다"가 스키마가 이미 내린 결정이고, 이 코드는 그걸 500 대신 409 로 옮긴 것이다.
    //
    // 세션이 있는데도 지우려면 이력을 먼저 처리해야 하는데, 그건 "운동 종목 삭제"가 아니라
    // "회원 운동 기록 삭제"라 별개 결정이다. 그래서 여기서는 거부만 한다.
    EXERCISE_DELETE_NOT_ALLOWED(409, "W011", "운동 이력이 있는 종목은 삭제할 수 없습니다."),
    // analysis_supported 를 TRUE 로 켜려는데 기준 좌표(exercise_references)가 0건인 경우.
    // 기준 좌표는 분석의 실제 입력이다 — AnalysisRequestSender 가 DB 에서 읽어 AnalyzeRequest
    // 에 실어 보내고(:215·:376), ai-server 는 그게 비면 "reference 각도 시퀀스가 비어 있음 —
    // sync_rate는 0으로 계산됨" 을 경고만 하고 **그대로 진행**한다(exercise_servicer.py:78-82).
    // 즉 켜두면 세션은 열리는데 결과가 전부 0 이 되므로, 켜기 전에 막는다.
    //
    // ⚠️ 이건 필요조건이지 충분조건이 아니다. W007 주석 참고.
    EXERCISE_ANALYSIS_ENABLE_BLOCKED(400, "W012", "기준 좌표가 없어 분석을 활성화할 수 없습니다."),
    // BE-04 — 카테고리 CRUD. 셋 다 EXERCISE_DELETE_NOT_ALLOWED(W011)와 같은 결이다: DB FK가
    // 이미 RESTRICT 로 막지만(V11__add_categories_table.sql), 그걸 500 대신 이 코드들로
    // 앞단에서 걸러 사용자에게 이유를 준다.
    CATEGORY_NOT_FOUND(404, "W013", "존재하지 않는 카테고리입니다."),
    CATEGORY_NAME_DUPLICATION(409, "W014", "이미 존재하는 카테고리 이름입니다."),
    CATEGORY_IN_USE(409, "W015", "사용 중인 카테고리는 삭제할 수 없습니다."),
    // 관리자 mp4 업로드 → 기준 좌표 추출. 확장자·파일 머리(ftyp) 검사에 걸린 것 — C001 로 뭉개면
    // 관리자가 «뭐가 틀렸는지» 를 못 본다.
    INVALID_REFERENCE_VIDEO(400, "W016", "mp4 영상 파일만 등록할 수 있습니다."),
    // AI 서킷브레이커가 OPEN 이면 파일도 DB 도 건드리기 **전에** 거부한다 (2026-09-17 confirm ㄴ). 저장은
    // 됐는데 추출은 조용히 안 된 상태를 안 만들기 위해서다 — 재추출 API 가 없어 그 상태에서 복구하려면
    // 관리자가 같은 파일을 다시 올려야 한다.
    REFERENCE_EXTRACTION_UNAVAILABLE(503, "W017", "AI 서버에 연결할 수 없어 기준 영상을 등록할 수 없습니다. 잠시 후 다시 시도해 주세요."),
    // 종목 코드(exercises.code, V25) — docs/decisions/lunge-and-set-backend.md §3-B.
    //
    // W018: 코드 하나 = 분석기 하나. UNIQUE 가 어차피 막지만 500 대신 이유를 준다(W014 와 같은 결).
    // W019: 분석이 켜진 종목의 코드를 바꾸면 진행 중 세션이 다른 분석기 기준으로 넘어간다 — 먼저 끄고 바꾼다.
    // W020: 코드가 없는 종목은 ai-server 가 어느 분석기를 쓸지 알 수 없어 StartAnalysis 를 거절한다(#147 ㄷ).
    //       W012(기준 좌표 없음)와 나란한 «켜기 전 필요조건» 이다.
    EXERCISE_CODE_DUPLICATION(409, "W018", "이미 사용 중인 종목 코드입니다."),
    EXERCISE_CODE_LOCKED(409, "W019", "분석이 켜진 종목의 코드는 바꿀 수 없습니다. 분석을 끈 뒤 바꿔 주세요."),
    EXERCISE_CODE_REQUIRED(400, "W020", "종목 코드가 없어 분석을 활성화할 수 없습니다."),
    // 기준 좌표 직접 등록(3D 시범) — 프레임의 jointCoordinates 가 JSON 배열이 아니거나 시각이 뒤로 가면 거부
    INVALID_REFERENCE_POSES(400, "W021", "기준 좌표 형식이 올바르지 않습니다 (JSON 배열, 시각은 오름차순)."),
    // 싱크로율 판정 기준(V34, 정석 good · 위험 warn) — 두 값의 관계(0 < warn < good ≤ 100)가 깨진 것.
    // C001 로 뭉개면 관리자가 «어느 숫자가 틀렸는지» 를 못 본다(W016 과 같은 이유).
    INVALID_SYNC_THRESHOLDS(400, "W022", "판정 기준은 0 < 위험 기준 < 정석 기준 ≤ 100 이어야 합니다."),
    // POST /exercises/{id}/reference 에 http(s) URL 을 준 경우 (#800). 예전에는 202 를 주고 AI 가 로그에만 거절해서 «됐다» 로 보였다.
    // C001 로 뭉개면 관리자가 «무엇으로 바꿔야 하는지» 를 못 본다(W016 과 같은 이유).
    REFERENCE_URL_NOT_SUPPORTED(400, "W023", "URL 로는 기준 영상을 등록할 수 없습니다. mp4 파일을 업로드해 주세요 (POST /admin/exercises/{id}/reference-video)."),
    // 채점 기준은 덮어쓰지 않는다 (2027-01-02 사용자 결정, docs/decisions/reference-freeze.md). 바꾸려면 분석을 끄고 지운 뒤 다시 등록한다.
    REFERENCE_ALREADY_EXISTS(409, "W024", "이미 등록된 기준이 있습니다. 바꾸려면 분석을 끄고 기준을 지운 뒤 다시 등록해 주세요."),
    REFERENCE_DELETE_WHILE_SUPPORTED(409, "W025", "분석이 켜진 종목은 기준을 지울 수 없습니다. 분석을 먼저 꺼 주세요."),

    // --- 시도 제한 (이슈 #394) ---
    //
    // 429 를 쓰는 이유: 401/403 이 아니다. 자격증명이 틀린 것도, 권한이 없는 것도 아니라
    // **너무 잦다**는 뜻이고, 클라가 할 일이 «고쳐서 다시» 가 아니라 «기다렸다 다시» 다.
    // 둘 다 Retry-After 헤더를 같이 실어 보낸다 — 429 는 «언제» 를 못 주면 반쪽이다.
    TOO_MANY_LOGIN_ATTEMPTS(429, "A007", "로그인 시도가 너무 많습니다. 잠시 후 다시 시도해 주세요."),
    TOO_MANY_AUTH_REQUESTS(429, "A008", "요청이 너무 많습니다. 잠시 후 다시 시도해 주세요."),

    // --- F10-1 Filtering Engine ---
    DATA_INTEGRITY_VIOLATION(422, "V004", "전달된 좌표 데이터가 손상되었거나 형식이 맞지 않습니다."),

    //Report
    REPORT_NOT_FOUND(404,"R001","리포트를 찾을 수 없습니다"),
    // 주간 리포트 LLM 문장은 «끝난 주» 에만 만든다(report-generation-llm.md §14-2 B-a) — 이번 주·미래 주 요청은 여기
    WEEKLY_REPORT_WEEK_NOT_COMPLETED(400, "R002", "아직 끝나지 않은 주의 리포트는 만들 수 없습니다"),

    // --- 트레이너 실시간 모니터링(SSE) ---
    NOT_ASSIGNED_TRAINER(403, "T001", "담당 사용자가 아닙니다."),

    // --- 운동 목표 (BE-06) ---
    GOAL_NOT_FOUND(404, "GL001", "존재하지 않는 목표입니다."),
    // goalType당 목표 1개 제약(GoalRepository.existsByMemberIdAndGoalType) — 위반 시 이 코드.
    GOAL_TYPE_DUPLICATION(409, "GL002", "이미 같은 종류의 목표가 있습니다."),

    // --- 다중사용자 실시간 동기화(그룹/파트너, WebSocket) ---
    GROUP_NOT_FOUND(404, "G001", "존재하지 않는 그룹입니다."),
    NOT_GROUP_MEMBER(403, "G002", "그룹 멤버만 접근할 수 있습니다."),
    ALREADY_GROUP_MEMBER(409, "G003", "이미 그룹에 가입되어 있습니다."),
    INVITATION_NOT_FOUND(404, "G004", "존재하지 않는 초대입니다."),
    INVITATION_ALREADY_RESPONDED(409, "G005", "이미 응답한 초대입니다."),
    INVITATION_ALREADY_PENDING(409, "G006", "이미 초대를 보냈습니다."),
    NOT_GROUP_OWNER(403, "G007", "그룹장만 할 수 있습니다."),
    INVALID_INVITE_CODE(404, "G008", "유효하지 않은 초대 코드입니다."),
    // 리액션 대상 (groupId, seq) 가 없음 — 그룹은 있는데 그 seq 의 글이 없는 경우(§4-5 ③).
    GROUP_EVENT_NOT_FOUND(404, "G009", "존재하지 않는 피드 글입니다."),
    // OWNER 가 다른 ACTIVE 멤버를 두고 탈퇴하려 함 — 양도(PUT /groups/{id}/owner) 뒤에만 된다(#721).
    OWNER_MUST_TRANSFER_FIRST(409, "G010", "그룹장은 다른 멤버에게 양도한 뒤 탈퇴할 수 있습니다."),
    // 양도 대상이 이 모임의 ACTIVE 멤버가 아님 — 요청자 본인의 권한 문제(G002/G007)와 구분한다.
    GROUP_MEMBER_NOT_FOUND(404, "G011", "모임의 멤버가 아닌 회원입니다."),
    // 같은 운동을 같은 모임에 두 번 공유 — uk_group_events_type_source(V19) 가 최종 판정한다.
    SESSION_ALREADY_SHARED(409, "G012", "이미 이 모임에 공유한 운동입니다."),
    // 공유 대상 세션이 내 것이 아니거나 아직 끝나지 않음 — 남의 세션도 «없음» 과 같게.
    SHAREABLE_SESSION_NOT_FOUND(404, "G013", "공유할 수 있는 운동 기록이 없습니다."),
    // jpg·png·webp 가 아니거나 비었거나 10MB 초과.
    INVALID_FEED_PHOTO(400, "G014", "사진은 10MB 이하의 jpg · png · webp 만 올릴 수 있습니다."),

    // --- 알림·재촉 (social-cheer-and-group-feed.md §3-C) ---
    // 남의 알림 id 도 «없음» 과 같게 404 — 세션 삭제(본인 것 아니면 404)와 같은 모양.
    NOTIFICATION_NOT_FOUND(404, "N001", "존재하지 않는 알림입니다."),
    // uk_notifications_sender_recipient_type_date(V17) 위반 — 같은 사람에게 같은 날 1회. goals 의 GL002 와 같은 결.
    NUDGE_ALREADY_SENT_TODAY(409, "N002", "오늘은 이미 재촉했습니다."),
    NUDGE_SELF_NOT_ALLOWED(400, "N003", "자기 자신은 재촉할 수 없습니다."),
    CHEER_ALREADY_SENT_TODAY(409, "N004", "오늘은 이미 응원했습니다."),
    CHEER_SELF_NOT_ALLOWED(400, "N005", "자기 자신에게는 응원을 보낼 수 없습니다."),

    // --- 차단 (문서 40 R3) ---
    BLOCK_SELF_NOT_ALLOWED(400, "BL001", "자기 자신은 차단할 수 없습니다."),

    // --- 신고·검수 (문서 40 R1·R2·R4) ---
    REPORT_SELF_NOT_ALLOWED(400, "RP001", "자기 자신이나 내 글은 신고할 수 없습니다."),
    // 작성자가 없는 글(시스템 글·탈퇴한 회원의 글)은 책임질 사람이 없어 신고 대상이 아니다.
    REPORT_TARGET_NOT_REPORTABLE(400, "RP002", "신고할 수 없는 대상입니다."),
    // 사용자 신고에는 «콘텐츠 삭제» 가 없다 — 기각하거나 정지(③)한다.
    MODERATION_ACTION_NOT_SUPPORTED(400, "RP003", "이 대상에는 할 수 없는 조치입니다."),
    // 내가 볼 수 없는 대상(다른 모임의 글·응원, 모임을 같이 안 하는 회원)도 «없음» 과 같게 404.
    REPORT_TARGET_NOT_FOUND(404, "RP004", "신고 대상을 찾을 수 없습니다."),

    // --- 금칙어 (문서 40 R5) ---
    // 어느 낱말이 걸렸는지는 싣지 않는다 — 실으면 목록을 하나씩 캐낼 수 있다.
    BANNED_WORD(400, "M001", "사용할 수 없는 표현이 있어요."),

    // 1:1 문의(문서 42)
    INQUIRY_LIMIT_EXCEEDED(409, "IQ001", "답변을 기다리는 문의가 많거나 오늘 보낼 수 있는 문의를 모두 보냈어요. 답변을 받은 뒤 다시 보내 주세요."),
    INQUIRY_NOT_FOUND(404, "IQ002", "문의를 찾을 수 없습니다."),

    // 관리자 설정 변경 이력(docs/46-change-history.md)
    ADMIN_CHANGE_NOT_FOUND(404, "AC001", "변경 기록을 찾을 수 없습니다."),

    // 판정 오류 신고(docs/decisions/verdict-report.md)
    VERDICT_REP_NOT_FOUND(404, "VR001", "이 리포트에 없는 회차입니다."),
    VERDICT_ALREADY_REVIEWED(409, "VR002", "이미 확인한 신고라 바꿀 수 없습니다."),
    VERDICT_REASON_MISMATCH(400, "VR003", "이 회차에는 고를 수 없는 이유입니다."),
    VERDICT_REPORT_NOT_FOUND(404, "VR004", "판정 오류 신고를 찾을 수 없습니다."),

    // 공지사항(문서 43)
    NOTICE_NOT_FOUND(404, "NT001", "공지를 찾을 수 없습니다."),

    // 내 기록에 묻기(docs/decisions/record-question.md)
    RECORD_QUESTION_UNAVAILABLE(503, "RQ001", "지금은 답할 수 없어요. 잠시 후 다시 시도해 주세요."),
    RECORD_QUESTION_LIMIT_EXCEEDED(429, "RQ002", "오늘 물어볼 수 있는 만큼 모두 물어봤어요. 내일 다시 물어봐 주세요.");

    private final int status;
    private final String code;
    private final String message;

    ErrorCode(final int status, final String code, final String message) {
        this.status = status;
        this.message = message;
        this.code = code;
    }
}
