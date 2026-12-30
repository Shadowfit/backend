-- 문의에 붙는 기기 정보 (#1507). 회원이 화면에서 보고 빼지 않은 것만 온다. 전부 NULL 이면 붙이지 않은 문의(옛 앱 포함)다.
-- 관절 좌표, 키·몸무게, 다른 회원의 정보는 담지 않는다. 문의와 같은 행이라 문의가 지워지면 함께 지워진다.
ALTER TABLE inquiries
    ADD COLUMN diag_app_version VARCHAR(20)  NULL COMMENT '앱 버전',
    ADD COLUMN diag_os          VARCHAR(40)  NULL COMMENT '운영체제와 버전',
    ADD COLUMN diag_device      VARCHAR(60)  NULL COMMENT '기기 모델 이름',
    ADD COLUMN diag_pose_model  VARCHAR(20)  NULL COMMENT '관절 모델: full, lite, unsupported',
    ADD COLUMN diag_fps         DECIMAL(5,1) NULL COMMENT '모델을 고를 때 잰 초당 처리 장수',
    ADD COLUMN diag_network     VARCHAR(20)  NULL COMMENT '연결 종류: wifi, cellular, none, other',
    ADD COLUMN diag_error_id    VARCHAR(64)  NULL COMMENT '마지막 서버 오류의 문의 번호(X-Request-Id)';
