-- =====================================================================
-- V3: 단일 사용자 앱으로 전환 — 로그인/회원가입/사용자 개념 제거
--  * app_user, login_history 삭제
--  * user_setting → app_setting (단일 행)
--  * 모든 테이블의 user_id 컬럼 제거 (관련 FK/인덱스/유니크는 컬럼과 함께 삭제됨)
-- =====================================================================

DROP TABLE login_history;

-- 설정: 사용자별 → 앱 전역 1행
DROP TABLE user_setting;
CREATE TABLE app_setting (
    id                      SMALLINT     PRIMARY KEY DEFAULT 1 CHECK (id = 1),
    timezone                VARCHAR(40)  NOT NULL DEFAULT 'Asia/Seoul',
    locale                  VARCHAR(10)  NOT NULL DEFAULT 'ko',
    theme                   VARCHAR(10)  NOT NULL DEFAULT 'DARK'   CHECK (theme IN ('DARK','LIGHT')),
    color_scheme            VARCHAR(10)  NOT NULL DEFAULT 'GLOBAL' CHECK (color_scheme IN ('GLOBAL','KR')),
    default_account_id      BIGINT,
    default_symbol          VARCHAR(30)  NOT NULL DEFAULT 'BTCUSDT',
    chart_interval          VARCHAR(5)   NOT NULL DEFAULT '15m',
    confirm_order           BOOLEAN      NOT NULL DEFAULT TRUE,
    default_order_type      VARCHAR(20)  NOT NULL DEFAULT 'LIMIT',
    default_qty_unit        VARCHAR(10)  NOT NULL DEFAULT 'BASE'   CHECK (default_qty_unit IN ('BASE','QUOTE')),
    default_tif             VARCHAR(5)   NOT NULL DEFAULT 'GTC',
    default_working_type    VARCHAR(15)  NOT NULL DEFAULT 'MARK_PRICE' CHECK (default_working_type IN ('MARK_PRICE','CONTRACT_PRICE')),
    chart_layout_json       JSONB,
    updated_at              TIMESTAMPTZ  NOT NULL DEFAULT now()
);
INSERT INTO app_setting (id) VALUES (1);

-- 즐겨찾기
ALTER TABLE user_favorite_symbol DROP CONSTRAINT user_favorite_symbol_pkey;
ALTER TABLE user_favorite_symbol DROP COLUMN user_id;
ALTER TABLE user_favorite_symbol ADD PRIMARY KEY (exchange, symbol);
ALTER TABLE user_favorite_symbol RENAME TO favorite_symbol;

-- 거래소 계정
ALTER TABLE exchange_account DROP COLUMN user_id;
ALTER TABLE exchange_account ADD CONSTRAINT uq_exchange_account_alias UNIQUE (alias);

-- 전략 / 봇 / 백테스트
ALTER TABLE strategy DROP COLUMN user_id;
CREATE UNIQUE INDEX uq_strategy_name ON strategy (name) WHERE NOT deleted;
ALTER TABLE bot DROP COLUMN user_id;
ALTER TABLE backtest_job DROP COLUMN user_id;
CREATE INDEX ix_backtest_created ON backtest_job (created_at DESC) WHERE parent_job_id IS NULL;

-- 매매일지
ALTER TABLE journal_entry DROP COLUMN user_id;
CREATE INDEX ix_journal_date ON journal_entry (trade_date DESC);
ALTER TABLE journal_tag DROP COLUMN user_id;
ALTER TABLE journal_tag ADD CONSTRAINT uq_journal_tag_name UNIQUE (name);

-- 알림
ALTER TABLE notification_channel DROP COLUMN user_id;
ALTER TABLE notification_channel ADD CONSTRAINT uq_notification_channel_type UNIQUE (channel_type);
ALTER TABLE alert_rule DROP COLUMN user_id;
ALTER TABLE alert_event DROP COLUMN user_id;
CREATE INDEX ix_alert_event_created ON alert_event (created_at DESC);
CREATE INDEX ix_alert_event_unread ON alert_event (created_at DESC) WHERE read_at IS NULL;

-- 리스크 / 감사
ALTER TABLE kill_switch DROP COLUMN activated_by;
ALTER TABLE kill_switch DROP COLUMN released_by;
ALTER TABLE audit_log DROP COLUMN user_id;

DROP TABLE app_user;
