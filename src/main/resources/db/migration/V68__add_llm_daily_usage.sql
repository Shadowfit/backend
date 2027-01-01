-- 하루 LLM 호출 수·비용 (#1680). 상한을 재시작이나 겹쳐 뜬 백엔드와 상관없이 지키려고 DB 에 센다.
--
-- usage_date     : 서울 날짜.
-- calls          : 부르기 전에 올린다. 실패한 호출과 재시도도 센다.
-- cost_micro_usd : 100만분의 1달러. 토큰 수 × 설정한 단가라 실제 청구액과 다를 수 있다.
-- 하루 한 행이라 지우는 작업은 두지 않는다.
CREATE TABLE llm_daily_usage (
    usage_date     DATE   NOT NULL,
    calls          INT    NOT NULL,
    cost_micro_usd BIGINT NOT NULL,
    PRIMARY KEY (usage_date)
);
