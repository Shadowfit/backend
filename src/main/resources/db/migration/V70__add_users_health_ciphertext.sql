-- 키·몸무게 암호화 1단계(docs/decisions/pii-column-encryption.md). 평문 열은 그대로 두고 암호문 열만 더한다.
-- 기존 행은 키가 앱에만 있어 SQL 로 못 채운다 — 백엔드가 기동하며 채운다(HealthDataEncryptionBackfill).
ALTER TABLE users
    ADD COLUMN height_enc VARCHAR(100) NULL,
    ADD COLUMN weight_enc VARCHAR(100) NULL,
    ALGORITHM = INSTANT;
