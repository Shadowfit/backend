package com.shadowfit.model.group;

import java.util.Set;
import java.util.regex.Pattern;

/**
 * 서버가 만드는 그룹 이벤트 타입 — social-cheer-and-group-feed.md §4-4 ⑦.
 *
 * <p>enum 이 아니라 상수인 이유: {@code group_events.event_type} 은 소켓 클라이언트가 임의 문자열을 보내
 * 그대로 발행·릴레이되는 채널이라({@code GroupSocketHandler}) 닫힌 집합이 아니다. 서버 쪽에서 나가는
 * 값만 여기서 한 번 적어, 발행처와 조회처(멱등성 exists)가 같은 철자를 쓰게 한다.
 */
public final class GroupEventTypes {

    /** 가입(초대 수락·코드 참여) — {@code GroupService.admit}. 발신자 없음, 원천 없음. */
    public static final String MEMBER_JOINED = "MEMBER_JOINED";

    /**
     * 세션 완료 자동 글 — 아웃박스 {@code SESSION_COMPLETED} 를 {@code SessionCompletedFeedService} 가
     * 회원의 ACTIVE 그룹마다 하나씩 발행한다. 발신자 = 완료한 회원, 원천 = 세션 id.
     */
    public static final String SESSION_COMPLETED = "SESSION_COMPLETED";

    /**
     * 회원이 직접 올린 운동 공유 글 — {@code GroupShareService}. 발신자 = 공유한 회원, 원천 = 세션 id.
     * 원천이 있으므로 V19 UNIQUE(group_id, event_type, source_id) 가 «같은 운동을 같은 모임에 두 번» 을 막는다.
     * 자동 글({@link #SESSION_COMPLETED})과 타입이 달라 둘은 서로를 막지 않는다.
     */
    public static final String SESSION_SHARED = "SESSION_SHARED";

    private static final Set<String> SERVER_ONLY = Set.of(MEMBER_JOINED, SESSION_COMPLETED, SESSION_SHARED);

    /**
     * 소켓 클라이언트가 보낼 수 있는 타입 모양. DB 비교({@code utf8mb4_0900_ai_ci})는 대소문자·악센트를 무시하므로
     * {@code session_shared} 나 {@code SESSION_SHÁRED} 도 서버 글로 조회된다 — 모양부터 ASCII 대문자로 좁혀야
     * 아래 예약어 비교를 못 피한다. 길이는 {@code event_type VARCHAR(50)}.
     * Claude 선택(사용자 미확정): 허용 목록이 아니라 «모양 + 예약어 금지» — 지금 채널이 임의 타입을 받는 계약이라 넓게 둔다.
     */
    private static final Pattern CLIENT_TYPE = Pattern.compile("[A-Z][A-Z0-9_]{0,49}");

    /** 소켓으로 들어온 타입을 그대로 발행해도 되는가 — 서버가 만드는 글은 회원이 흉내낼 수 없다. */
    public static boolean isClientPublishable(String type) {
        return CLIENT_TYPE.matcher(type).matches() && !SERVER_ONLY.contains(type);
    }

    private GroupEventTypes() {
    }
}
