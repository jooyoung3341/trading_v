-- =====================================================================
-- trading_v  V1 초기 스키마 (PostgreSQL 16)
-- 사용: src/main/resources/db/migration/V1__init_schema.sql 로 복사
-- 규칙: 금액/가격/수량 NUMERIC(36,18), 시간 TIMESTAMPTZ(UTC), 코드값 VARCHAR + CHECK
-- =====================================================================

-- ---------------------------------------------------------------------
-- 1. 사용자
-- ---------------------------------------------------------------------
CREATE TABLE app_user (
    id                  BIGSERIAL       PRIMARY KEY,
    email               VARCHAR(100)    NOT NULL UNIQUE,
    password_hash       VARCHAR(100)    NOT NULL,
    nickname            VARCHAR(20)     NOT NULL,
    role                VARCHAR(20)     NOT NULL DEFAULT 'USER'   CHECK (role IN ('USER','ADMIN')),
    status              VARCHAR(20)     NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','LOCKED','DISABLED')),
    totp_secret_enc     VARCHAR(255),
    totp_enabled        BOOLEAN         NOT NULL DEFAULT FALSE,
    failed_login_count  INT             NOT NULL DEFAULT 0,
    locked_until        TIMESTAMPTZ,
    last_login_at       TIMESTAMPTZ,
    risk_agreed_at      TIMESTAMPTZ     NOT NULL,
    created_at          TIMESTAMPTZ     NOT NULL DEFAULT now(),
    updated_at          TIMESTAMPTZ     NOT NULL DEFAULT now()
);

CREATE TABLE user_setting (
    user_id                 BIGINT       PRIMARY KEY REFERENCES app_user(id) ON DELETE CASCADE,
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

CREATE TABLE user_favorite_symbol (
    user_id     BIGINT      NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
    exchange    VARCHAR(30) NOT NULL,
    symbol      VARCHAR(30) NOT NULL,
    sort_order  INT         NOT NULL DEFAULT 0,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, exchange, symbol)
);

CREATE TABLE login_history (
    id          BIGSERIAL    PRIMARY KEY,
    user_id     BIGINT       REFERENCES app_user(id) ON DELETE CASCADE,
    email       VARCHAR(100) NOT NULL,
    success     BOOLEAN      NOT NULL,
    fail_reason VARCHAR(50),
    ip          VARCHAR(45)  NOT NULL,
    user_agent  VARCHAR(300),
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX ix_login_history_user ON login_history (user_id, created_at DESC);

-- ---------------------------------------------------------------------
-- 2. 거래소 계정
-- ---------------------------------------------------------------------
CREATE TABLE exchange_account (
    id                  BIGSERIAL    PRIMARY KEY,
    user_id             BIGINT       NOT NULL REFERENCES app_user(id),
    alias               VARCHAR(50)  NOT NULL,
    exchange            VARCHAR(30)  NOT NULL CHECK (exchange IN ('BINANCE_FUTURES','BYBIT_FUTURES')),
    environment         VARCHAR(10)  NOT NULL CHECK (environment IN ('MAINNET','TESTNET','PAPER')),
    api_key_enc         VARCHAR(512),                 -- PAPER 는 NULL
    api_secret_enc      VARCHAR(512),
    api_key_masked      VARCHAR(20),
    key_version         INT          NOT NULL DEFAULT 1,   -- 마스터키 로테이션 버전
    permissions         VARCHAR(100),                 -- 'READ,FUTURES'
    position_mode       VARCHAR(10)  NOT NULL DEFAULT 'ONE_WAY' CHECK (position_mode IN ('ONE_WAY','HEDGE')),
    multi_assets_margin BOOLEAN      NOT NULL DEFAULT FALSE,
    paper_initial_balance NUMERIC(36,18),            -- PAPER 전용
    status              VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','INVALID','DISABLED','DELETED')),
    status_message      VARCHAR(255),
    last_synced_at      TIMESTAMPTZ,
    created_at          TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at          TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_exchange_account_alias UNIQUE (user_id, alias)
);
CREATE INDEX ix_exchange_account_user ON exchange_account (user_id) WHERE status <> 'DELETED';

CREATE TABLE account_symbol_setting (
    account_id  BIGINT      NOT NULL REFERENCES exchange_account(id) ON DELETE CASCADE,
    symbol      VARCHAR(30) NOT NULL,
    leverage    INT         NOT NULL CHECK (leverage BETWEEN 1 AND 125),
    margin_type VARCHAR(10) NOT NULL CHECK (margin_type IN ('CROSS','ISOLATED')),
    updated_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (account_id, symbol)
);

CREATE TABLE balance_snapshot (
    id                      BIGSERIAL     PRIMARY KEY,
    account_id              BIGINT        NOT NULL REFERENCES exchange_account(id),
    asset                   VARCHAR(10)   NOT NULL DEFAULT 'USDT',
    wallet_balance          NUMERIC(36,18) NOT NULL,
    unrealized_pnl          NUMERIC(36,18) NOT NULL,
    margin_balance          NUMERIC(36,18) NOT NULL,
    available_balance       NUMERIC(36,18) NOT NULL,
    total_initial_margin    NUMERIC(36,18) NOT NULL,
    total_maint_margin      NUMERIC(36,18) NOT NULL,
    snapshot_type           VARCHAR(10)   NOT NULL CHECK (snapshot_type IN ('LATEST','HOURLY','DAILY')),
    captured_at             TIMESTAMPTZ   NOT NULL
);
CREATE UNIQUE INDEX uq_balance_latest ON balance_snapshot (account_id, asset) WHERE snapshot_type = 'LATEST';
CREATE INDEX ix_balance_snapshot ON balance_snapshot (account_id, snapshot_type, captured_at DESC);

-- ---------------------------------------------------------------------
-- 3. 시장 데이터
-- ---------------------------------------------------------------------
CREATE TABLE symbol (
    exchange            VARCHAR(30)    NOT NULL,
    symbol              VARCHAR(30)    NOT NULL,
    base_asset          VARCHAR(15)    NOT NULL,
    quote_asset         VARCHAR(10)    NOT NULL,
    margin_asset        VARCHAR(10)    NOT NULL,
    contract_type       VARCHAR(20)    NOT NULL CHECK (contract_type IN ('PERPETUAL','CURRENT_QUARTER','NEXT_QUARTER')),
    delivery_date       TIMESTAMPTZ,
    status              VARCHAR(20)    NOT NULL,          -- TRADING, SETTLING, CLOSE ...
    tick_size           NUMERIC(36,18) NOT NULL,
    step_size           NUMERIC(36,18) NOT NULL,
    min_qty             NUMERIC(36,18) NOT NULL,
    max_qty             NUMERIC(36,18) NOT NULL,
    market_step_size    NUMERIC(36,18) NOT NULL,
    market_max_qty      NUMERIC(36,18) NOT NULL,
    min_notional        NUMERIC(36,18) NOT NULL,
    price_precision     SMALLINT       NOT NULL,
    qty_precision       SMALLINT       NOT NULL,
    max_leverage        INT            NOT NULL,
    maker_fee_rate      NUMERIC(10,6)  NOT NULL DEFAULT 0.0002,
    taker_fee_rate      NUMERIC(10,6)  NOT NULL DEFAULT 0.0005,
    price_up_pct        NUMERIC(10,6),                    -- PERCENT_PRICE 필터
    price_down_pct      NUMERIC(10,6),
    onboard_date        TIMESTAMPTZ,
    synced_at           TIMESTAMPTZ    NOT NULL DEFAULT now(),
    PRIMARY KEY (exchange, symbol)
);

CREATE TABLE symbol_leverage_bracket (
    exchange            VARCHAR(30)    NOT NULL,
    symbol              VARCHAR(30)    NOT NULL,
    bracket             INT            NOT NULL,
    initial_leverage    INT            NOT NULL,
    notional_floor      NUMERIC(36,18) NOT NULL,
    notional_cap        NUMERIC(36,18) NOT NULL,
    maint_margin_ratio  NUMERIC(10,6)  NOT NULL,
    maint_amount        NUMERIC(36,18) NOT NULL,          -- cum (유지증거금 공제액)
    PRIMARY KEY (exchange, symbol, bracket),
    FOREIGN KEY (exchange, symbol) REFERENCES symbol(exchange, symbol) ON DELETE CASCADE
);

-- 캔들: open_time 기준 월 파티션 (파티션 생성은 CandlePartitionJob 이 매월 25일 다음 달 생성)
CREATE TABLE candle (
    exchange        VARCHAR(30)    NOT NULL,
    symbol          VARCHAR(30)    NOT NULL,
    bar_interval    VARCHAR(5)     NOT NULL,              -- 1m,3m,5m,15m,30m,1h,4h,1d
    open_time       TIMESTAMPTZ    NOT NULL,
    open            NUMERIC(36,18) NOT NULL,
    high            NUMERIC(36,18) NOT NULL,
    low             NUMERIC(36,18) NOT NULL,
    close           NUMERIC(36,18) NOT NULL,
    volume          NUMERIC(36,18) NOT NULL,
    quote_volume    NUMERIC(36,18) NOT NULL,
    trade_count     INT            NOT NULL,
    taker_buy_volume NUMERIC(36,18) NOT NULL,
    PRIMARY KEY (exchange, symbol, bar_interval, open_time)
) PARTITION BY RANGE (open_time);

CREATE TABLE candle_default PARTITION OF candle DEFAULT;
CREATE TABLE candle_2026_11 PARTITION OF candle FOR VALUES FROM ('2026-11-01') TO ('2026-12-01');
CREATE TABLE candle_2026_12 PARTITION OF candle FOR VALUES FROM ('2026-12-01') TO ('2027-01-01');

CREATE TABLE funding_rate (
    exchange        VARCHAR(30)    NOT NULL,
    symbol          VARCHAR(30)    NOT NULL,
    funding_time    TIMESTAMPTZ    NOT NULL,
    funding_rate    NUMERIC(12,8)  NOT NULL,
    mark_price      NUMERIC(36,18),
    PRIMARY KEY (exchange, symbol, funding_time)
);

-- ---------------------------------------------------------------------
-- 4. 리스크 규칙 / 킬스위치
-- ---------------------------------------------------------------------
CREATE TABLE risk_rule (
    account_id                  BIGINT         PRIMARY KEY REFERENCES exchange_account(id) ON DELETE CASCADE,
    daily_loss_limit            NUMERIC(36,18),
    daily_loss_limit_unit       VARCHAR(10)    NOT NULL DEFAULT 'PERCENT' CHECK (daily_loss_limit_unit IN ('USDT','PERCENT')),
    weekly_loss_limit           NUMERIC(36,18),
    weekly_loss_limit_unit      VARCHAR(10)    NOT NULL DEFAULT 'USDT'    CHECK (weekly_loss_limit_unit IN ('USDT','PERCENT')),
    loss_limit_action           VARCHAR(20)    NOT NULL DEFAULT 'BLOCK_ENTRY' CHECK (loss_limit_action IN ('BLOCK_ENTRY','CLOSE_ALL')),
    max_leverage                INT            NOT NULL DEFAULT 20,
    max_total_notional          NUMERIC(36,18),
    max_symbol_notional         NUMERIC(36,18),
    max_open_positions          INT            NOT NULL DEFAULT 5,
    max_daily_orders            INT            NOT NULL DEFAULT 200,
    require_stop_loss           BOOLEAN        NOT NULL DEFAULT FALSE,
    max_risk_per_trade_pct      NUMERIC(6,3),
    symbol_whitelist            TEXT[],                         -- NULL = 전체 허용
    liq_warn_distance_pct       NUMERIC(6,3)   NOT NULL DEFAULT 10,
    liq_auto_reduce_pct         NUMERIC(6,3),
    cooldown_loss_count         INT,
    cooldown_minutes            INT,
    relax_apply_next_day        BOOLEAN        NOT NULL DEFAULT TRUE,
    pending_rule_json           JSONB,                          -- 다음 UTC 일자 적용 대기 규칙
    pending_apply_at            TIMESTAMPTZ,
    updated_at                  TIMESTAMPTZ    NOT NULL DEFAULT now()
);

CREATE TABLE kill_switch (
    id              BIGSERIAL    PRIMARY KEY,
    scope           VARCHAR(10)  NOT NULL CHECK (scope IN ('ACCOUNT','GLOBAL')),
    account_id      BIGINT       REFERENCES exchange_account(id),   -- GLOBAL 은 NULL
    active          BOOLEAN      NOT NULL,
    close_positions BOOLEAN      NOT NULL DEFAULT FALSE,
    stop_bots       BOOLEAN      NOT NULL DEFAULT TRUE,
    reason          VARCHAR(255),
    activated_by    BIGINT       REFERENCES app_user(id),
    activated_at    TIMESTAMPTZ  NOT NULL,
    released_by     BIGINT       REFERENCES app_user(id),
    released_at     TIMESTAMPTZ
);
CREATE UNIQUE INDEX uq_kill_switch_active ON kill_switch (scope, COALESCE(account_id, 0)) WHERE active;

-- ---------------------------------------------------------------------
-- 5. 전략 / 봇
-- ---------------------------------------------------------------------
CREATE TABLE strategy (
    id              BIGSERIAL    PRIMARY KEY,
    user_id         BIGINT       NOT NULL REFERENCES app_user(id),
    name            VARCHAR(50)  NOT NULL,
    description     VARCHAR(1000),
    strategy_type   VARCHAR(10)  NOT NULL CHECK (strategy_type IN ('RULE','CODE')),
    code_class      VARCHAR(200),
    default_interval VARCHAR(5)  NOT NULL,
    latest_version  INT          NOT NULL DEFAULT 0,
    deleted         BOOLEAN      NOT NULL DEFAULT FALSE,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX uq_strategy_name ON strategy (user_id, name) WHERE NOT deleted;

CREATE TABLE strategy_version (
    id                  BIGSERIAL    PRIMARY KEY,
    strategy_id         BIGINT       NOT NULL REFERENCES strategy(id),
    version             INT          NOT NULL,
    param_schema_json   JSONB        NOT NULL,     -- [{name,type,default,min,max,optimizable}]
    definition_json     JSONB,                     -- RULE 전용
    change_note         VARCHAR(500),
    created_at          TIMESTAMPTZ  NOT NULL DEFAULT now(),
    UNIQUE (strategy_id, version)
);

CREATE TABLE bot (
    id                      BIGSERIAL      PRIMARY KEY,
    user_id                 BIGINT         NOT NULL REFERENCES app_user(id),
    account_id              BIGINT         NOT NULL REFERENCES exchange_account(id),
    strategy_version_id     BIGINT         NOT NULL REFERENCES strategy_version(id),
    name                    VARCHAR(50)    NOT NULL,
    symbol                  VARCHAR(30)    NOT NULL,
    bar_interval            VARCHAR(5)     NOT NULL,
    mode                   VARCHAR(10)    NOT NULL CHECK (mode IN ('PAPER','LIVE')),
    params_json             JSONB          NOT NULL,
    allocated_capital       NUMERIC(36,18) NOT NULL,
    leverage                INT            NOT NULL,
    margin_type             VARCHAR(10)    NOT NULL CHECK (margin_type IN ('CROSS','ISOLATED')),
    max_concurrent_positions INT           NOT NULL DEFAULT 1,
    daily_loss_limit        NUMERIC(36,18),
    status                  VARCHAR(10)    NOT NULL DEFAULT 'STOPPED' CHECK (status IN ('STOPPED','RUNNING','PAUSED','ERROR')),
    status_message          VARCHAR(500),
    consecutive_errors      INT            NOT NULL DEFAULT 0,
    source_backtest_id      BIGINT,
    started_at              TIMESTAMPTZ,
    stopped_at              TIMESTAMPTZ,
    last_signal_at          TIMESTAMPTZ,
    deleted                 BOOLEAN        NOT NULL DEFAULT FALSE,
    created_at              TIMESTAMPTZ    NOT NULL DEFAULT now(),
    updated_at              TIMESTAMPTZ    NOT NULL DEFAULT now()
);
CREATE INDEX ix_bot_user ON bot (user_id) WHERE NOT deleted;
CREATE INDEX ix_bot_status ON bot (status) WHERE status = 'RUNNING';
-- 동일 계정·심볼 RUNNING LIVE 봇 1개 제한
CREATE UNIQUE INDEX uq_bot_live_symbol ON bot (account_id, symbol) WHERE mode = 'LIVE' AND status IN ('RUNNING','PAUSED') AND NOT deleted;

CREATE TABLE bot_signal (
    id              BIGSERIAL      PRIMARY KEY,
    bot_id          BIGINT         NOT NULL REFERENCES bot(id),
    candle_time     TIMESTAMPTZ    NOT NULL,
    signal_type     VARCHAR(15)    NOT NULL CHECK (signal_type IN ('ENTER_LONG','ENTER_SHORT','EXIT_LONG','EXIT_SHORT','NONE')),
    price           NUMERIC(36,18),
    stop_loss       NUMERIC(36,18),
    take_profit     NUMERIC(36,18),
    quantity        NUMERIC(36,18),
    indicators_json JSONB,
    action_result   VARCHAR(20)    NOT NULL CHECK (action_result IN ('ORDER_PLACED','SKIPPED','RISK_REJECTED','ERROR')),
    result_message  VARCHAR(500),
    order_id        BIGINT,
    created_at      TIMESTAMPTZ    NOT NULL DEFAULT now()
);
CREATE INDEX ix_bot_signal ON bot_signal (bot_id, created_at DESC);

CREATE TABLE bot_log (
    id          BIGSERIAL    PRIMARY KEY,
    bot_id      BIGINT       NOT NULL REFERENCES bot(id),
    level       VARCHAR(5)   NOT NULL CHECK (level IN ('DEBUG','INFO','WARN','ERROR')),
    message     VARCHAR(2000) NOT NULL,
    context_json JSONB,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX ix_bot_log ON bot_log (bot_id, created_at DESC);

-- ---------------------------------------------------------------------
-- 6. 주문 / 체결 / 포지션
-- ---------------------------------------------------------------------
CREATE TABLE futures_order (
    id                  BIGSERIAL      PRIMARY KEY,
    account_id          BIGINT         NOT NULL REFERENCES exchange_account(id),
    symbol              VARCHAR(30)    NOT NULL,
    client_order_id     VARCHAR(36)    NOT NULL,
    exchange_order_id   VARCHAR(40),
    parent_order_id     BIGINT         REFERENCES futures_order(id),   -- TP/SL 동반 주문의 원주문
    side                VARCHAR(4)     NOT NULL CHECK (side IN ('BUY','SELL')),
    position_side       VARCHAR(5)     NOT NULL DEFAULT 'BOTH' CHECK (position_side IN ('BOTH','LONG','SHORT')),
    order_type          VARCHAR(30)    NOT NULL CHECK (order_type IN ('LIMIT','MARKET','STOP','STOP_MARKET','TAKE_PROFIT','TAKE_PROFIT_MARKET','TRAILING_STOP_MARKET')),
    time_in_force       VARCHAR(5)     CHECK (time_in_force IN ('GTC','IOC','FOK','GTX')),
    price               NUMERIC(36,18),
    stop_price          NUMERIC(36,18),
    working_type        VARCHAR(15)    CHECK (working_type IN ('MARK_PRICE','CONTRACT_PRICE')),
    callback_rate       NUMERIC(6,3),
    quantity            NUMERIC(36,18),                 -- closePosition=true 면 NULL
    executed_qty        NUMERIC(36,18) NOT NULL DEFAULT 0,
    avg_price           NUMERIC(36,18),
    cum_quote           NUMERIC(36,18) NOT NULL DEFAULT 0,
    reduce_only         BOOLEAN        NOT NULL DEFAULT FALSE,
    close_position      BOOLEAN        NOT NULL DEFAULT FALSE,
    status              VARCHAR(20)    NOT NULL CHECK (status IN ('PENDING_SUBMIT','NEW','PARTIALLY_FILLED','FILLED','CANCELED','REJECTED','EXPIRED','UNKNOWN')),
    reject_reason       VARCHAR(500),
    source              VARCHAR(10)    NOT NULL CHECK (source IN ('MANUAL','BOT','SYSTEM')),
    bot_id              BIGINT         REFERENCES bot(id),
    leverage_at_order   INT,
    submitted_at        TIMESTAMPTZ,
    exchange_updated_at TIMESTAMPTZ,
    version             BIGINT         NOT NULL DEFAULT 0,      -- JPA @Version
    created_at          TIMESTAMPTZ    NOT NULL DEFAULT now(),
    updated_at          TIMESTAMPTZ    NOT NULL DEFAULT now(),
    CONSTRAINT uq_order_client_id UNIQUE (account_id, client_order_id)
);
CREATE INDEX ix_order_account_created ON futures_order (account_id, created_at DESC);
CREATE INDEX ix_order_open ON futures_order (account_id, symbol) WHERE status IN ('PENDING_SUBMIT','NEW','PARTIALLY_FILLED','UNKNOWN');
CREATE INDEX ix_order_bot ON futures_order (bot_id, created_at DESC) WHERE bot_id IS NOT NULL;
CREATE INDEX ix_order_exchange_id ON futures_order (account_id, exchange_order_id);

CREATE TABLE order_event (
    id              BIGSERIAL    PRIMARY KEY,
    order_id        BIGINT       NOT NULL REFERENCES futures_order(id) ON DELETE CASCADE,
    status          VARCHAR(20)  NOT NULL,
    executed_qty    NUMERIC(36,18),
    event_source    VARCHAR(10)  NOT NULL CHECK (event_source IN ('API','STREAM','RECONCILE','LOCAL')),
    raw_json        JSONB,
    event_time      TIMESTAMPTZ  NOT NULL,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX ix_order_event ON order_event (order_id, event_time);

CREATE TABLE order_fill (
    id                  BIGSERIAL      PRIMARY KEY,
    account_id          BIGINT         NOT NULL REFERENCES exchange_account(id),
    order_id            BIGINT         NOT NULL REFERENCES futures_order(id),
    exchange_trade_id   VARCHAR(40)    NOT NULL,
    symbol              VARCHAR(30)    NOT NULL,
    side                VARCHAR(4)     NOT NULL,
    position_side       VARCHAR(5)     NOT NULL,
    price               NUMERIC(36,18) NOT NULL,
    quantity            NUMERIC(36,18) NOT NULL,
    quote_qty           NUMERIC(36,18) NOT NULL,
    commission          NUMERIC(36,18) NOT NULL,
    commission_asset    VARCHAR(10)    NOT NULL,
    realized_pnl        NUMERIC(36,18) NOT NULL DEFAULT 0,
    is_maker            BOOLEAN        NOT NULL,
    round_trip_id       BIGINT,
    trade_time          TIMESTAMPTZ    NOT NULL,
    created_at          TIMESTAMPTZ    NOT NULL DEFAULT now(),
    CONSTRAINT uq_fill_trade UNIQUE (account_id, symbol, exchange_trade_id)
);
CREATE INDEX ix_fill_account_time ON order_fill (account_id, trade_time DESC);
CREATE INDEX ix_fill_order ON order_fill (order_id);

-- 현재 보유 포지션 (수량 0 이 되면 행 삭제가 아닌 closed 처리 후 round_trip 생성)
CREATE TABLE futures_position (
    id                  BIGSERIAL      PRIMARY KEY,
    account_id          BIGINT         NOT NULL REFERENCES exchange_account(id),
    symbol              VARCHAR(30)    NOT NULL,
    position_side       VARCHAR(5)     NOT NULL CHECK (position_side IN ('BOTH','LONG','SHORT')),
    direction           VARCHAR(5)     NOT NULL CHECK (direction IN ('LONG','SHORT')),
    quantity            NUMERIC(36,18) NOT NULL,        -- 항상 양수
    entry_price         NUMERIC(36,18) NOT NULL,
    break_even_price    NUMERIC(36,18),
    mark_price          NUMERIC(36,18),
    liquidation_price   NUMERIC(36,18),
    leverage            INT            NOT NULL,
    margin_type         VARCHAR(10)    NOT NULL,
    isolated_margin     NUMERIC(36,18),
    unrealized_pnl      NUMERIC(36,18) NOT NULL DEFAULT 0,
    accumulated_funding NUMERIC(36,18) NOT NULL DEFAULT 0,
    take_profit_order_id BIGINT        REFERENCES futures_order(id),
    stop_loss_order_id  BIGINT         REFERENCES futures_order(id),
    source              VARCHAR(10)    NOT NULL DEFAULT 'MANUAL',
    bot_id              BIGINT         REFERENCES bot(id),
    opened_at           TIMESTAMPTZ    NOT NULL,
    version             BIGINT         NOT NULL DEFAULT 0,      -- JPA @Version
    updated_at          TIMESTAMPTZ    NOT NULL DEFAULT now(),
    CONSTRAINT uq_position UNIQUE (account_id, symbol, position_side)
);

-- 종료된 포지션 1건(진입~완전 청산) = 라운드트립. 성과분석/매매일지 기준 단위
CREATE TABLE round_trip (
    id                  BIGSERIAL      PRIMARY KEY,
    account_id          BIGINT         NOT NULL REFERENCES exchange_account(id),
    symbol              VARCHAR(30)    NOT NULL,
    direction           VARCHAR(5)     NOT NULL CHECK (direction IN ('LONG','SHORT')),
    max_quantity        NUMERIC(36,18) NOT NULL,
    avg_entry_price     NUMERIC(36,18) NOT NULL,
    avg_exit_price      NUMERIC(36,18) NOT NULL,
    gross_pnl           NUMERIC(36,18) NOT NULL,
    commission          NUMERIC(36,18) NOT NULL,
    funding_fee         NUMERIC(36,18) NOT NULL,
    net_pnl             NUMERIC(36,18) NOT NULL,
    return_pct          NUMERIC(12,6)  NOT NULL,       -- 초기증거금 대비
    max_leverage        INT            NOT NULL,
    exit_reason         VARCHAR(15)    CHECK (exit_reason IN ('MANUAL','SIGNAL','TP','SL','LIQUIDATION','KILL_SWITCH','RISK')),
    source              VARCHAR(10)    NOT NULL,
    bot_id              BIGINT         REFERENCES bot(id),
    opened_at           TIMESTAMPTZ    NOT NULL,
    closed_at           TIMESTAMPTZ    NOT NULL,
    holding_seconds     BIGINT         NOT NULL,
    created_at          TIMESTAMPTZ    NOT NULL DEFAULT now()
);
CREATE INDEX ix_round_trip_account ON round_trip (account_id, closed_at DESC);
CREATE INDEX ix_round_trip_bot ON round_trip (bot_id, closed_at DESC) WHERE bot_id IS NOT NULL;

ALTER TABLE order_fill ADD CONSTRAINT fk_fill_round_trip FOREIGN KEY (round_trip_id) REFERENCES round_trip(id);
ALTER TABLE bot_signal ADD CONSTRAINT fk_signal_order FOREIGN KEY (order_id) REFERENCES futures_order(id);

CREATE TABLE income_history (
    id              BIGSERIAL      PRIMARY KEY,
    account_id      BIGINT         NOT NULL REFERENCES exchange_account(id),
    income_type     VARCHAR(30)    NOT NULL,     -- REALIZED_PNL, COMMISSION, FUNDING_FEE, TRANSFER, INSURANCE_CLEAR ...
    symbol          VARCHAR(30),
    amount          NUMERIC(36,18) NOT NULL,
    asset           VARCHAR(10)    NOT NULL,
    tran_id         VARCHAR(40)    NOT NULL,
    trade_id        VARCHAR(40),
    income_time     TIMESTAMPTZ    NOT NULL,
    created_at      TIMESTAMPTZ    NOT NULL DEFAULT now(),
    CONSTRAINT uq_income UNIQUE (account_id, income_type, tran_id)
);
CREATE INDEX ix_income_account_time ON income_history (account_id, income_time DESC);

CREATE TABLE account_daily_pnl (
    account_id          BIGINT         NOT NULL REFERENCES exchange_account(id),
    trade_date          DATE           NOT NULL,     -- UTC 일자
    start_equity        NUMERIC(36,18) NOT NULL,
    end_equity          NUMERIC(36,18) NOT NULL,
    realized_pnl        NUMERIC(36,18) NOT NULL,
    commission          NUMERIC(36,18) NOT NULL,
    funding_fee         NUMERIC(36,18) NOT NULL,
    net_transfer        NUMERIC(36,18) NOT NULL DEFAULT 0,  -- 입출금 (수익률 계산 시 제외)
    net_pnl             NUMERIC(36,18) NOT NULL,
    trade_count         INT            NOT NULL,
    win_count           INT            NOT NULL,
    PRIMARY KEY (account_id, trade_date)
);

-- ---------------------------------------------------------------------
-- 7. 리스크 이벤트
-- ---------------------------------------------------------------------
CREATE TABLE risk_event (
    id              BIGSERIAL    PRIMARY KEY,
    account_id      BIGINT       NOT NULL REFERENCES exchange_account(id),
    rule_code       VARCHAR(40)  NOT NULL,
    action          VARCHAR(20)  NOT NULL CHECK (action IN ('REJECT','WARN','BLOCK_ENTRY','REDUCE','CLOSE_ALL','KILL_SWITCH')),
    symbol          VARCHAR(30),
    message         VARCHAR(500) NOT NULL,
    detail_json     JSONB,
    order_source    VARCHAR(10),
    bot_id          BIGINT       REFERENCES bot(id),
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX ix_risk_event ON risk_event (account_id, created_at DESC);

-- ---------------------------------------------------------------------
-- 8. 백테스트
-- ---------------------------------------------------------------------
CREATE TABLE backtest_job (
    id                  BIGSERIAL      PRIMARY KEY,
    user_id             BIGINT         NOT NULL REFERENCES app_user(id),
    strategy_version_id BIGINT         NOT NULL REFERENCES strategy_version(id),
    parent_job_id       BIGINT         REFERENCES backtest_job(id),     -- 최적화 시 자식 작업
    exchange            VARCHAR(30)    NOT NULL,
    symbols             TEXT[]         NOT NULL,
    bar_interval        VARCHAR(5)     NOT NULL,
    start_time          TIMESTAMPTZ    NOT NULL,
    end_time            TIMESTAMPTZ    NOT NULL,
    params_json         JSONB          NOT NULL,
    optimize_json       JSONB,                                          -- {param:{from,to,step}}
    initial_capital     NUMERIC(36,18) NOT NULL,
    leverage            INT            NOT NULL,
    margin_type         VARCHAR(10)    NOT NULL,
    maker_fee_rate      NUMERIC(10,6)  NOT NULL,
    taker_fee_rate      NUMERIC(10,6)  NOT NULL,
    slippage_bps        NUMERIC(8,3)   NOT NULL,
    include_funding     BOOLEAN        NOT NULL DEFAULT TRUE,
    status              VARCHAR(10)    NOT NULL DEFAULT 'QUEUED' CHECK (status IN ('QUEUED','RUNNING','COMPLETED','FAILED','CANCELED')),
    progress_pct        SMALLINT       NOT NULL DEFAULT 0,
    error_message       VARCHAR(1000),
    result_json         JSONB,          -- 요약 지표
    total_return_pct    NUMERIC(12,4),  -- 목록 정렬용 비정규화
    max_drawdown_pct    NUMERIC(12,4),
    sharpe              NUMERIC(10,4),
    trade_count         INT,
    started_at          TIMESTAMPTZ,
    finished_at         TIMESTAMPTZ,
    created_at          TIMESTAMPTZ    NOT NULL DEFAULT now()
);
CREATE INDEX ix_backtest_user ON backtest_job (user_id, created_at DESC) WHERE parent_job_id IS NULL;
CREATE INDEX ix_backtest_parent ON backtest_job (parent_job_id) WHERE parent_job_id IS NOT NULL;

CREATE TABLE backtest_trade (
    id              BIGSERIAL      PRIMARY KEY,
    job_id          BIGINT         NOT NULL REFERENCES backtest_job(id) ON DELETE CASCADE,
    seq             INT            NOT NULL,
    symbol          VARCHAR(30)    NOT NULL,
    direction       VARCHAR(5)     NOT NULL,
    entry_time      TIMESTAMPTZ    NOT NULL,
    entry_price     NUMERIC(36,18) NOT NULL,
    exit_time       TIMESTAMPTZ    NOT NULL,
    exit_price      NUMERIC(36,18) NOT NULL,
    quantity        NUMERIC(36,18) NOT NULL,
    commission      NUMERIC(36,18) NOT NULL,
    funding_fee     NUMERIC(36,18) NOT NULL,
    net_pnl         NUMERIC(36,18) NOT NULL,
    return_pct      NUMERIC(12,6)  NOT NULL,
    exit_reason     VARCHAR(15)    NOT NULL,
    mae_pct         NUMERIC(12,6),     -- 최대 역행
    mfe_pct         NUMERIC(12,6),     -- 최대 순행
    UNIQUE (job_id, seq)
);

CREATE TABLE backtest_equity_point (
    job_id      BIGINT         NOT NULL REFERENCES backtest_job(id) ON DELETE CASCADE,
    point_time  TIMESTAMPTZ    NOT NULL,
    equity      NUMERIC(36,18) NOT NULL,
    drawdown_pct NUMERIC(12,6) NOT NULL,
    benchmark   NUMERIC(36,18),
    PRIMARY KEY (job_id, point_time)
);

-- ---------------------------------------------------------------------
-- 9. 매매일지
-- ---------------------------------------------------------------------
CREATE TABLE journal_entry (
    id              BIGSERIAL     PRIMARY KEY,
    user_id         BIGINT        NOT NULL REFERENCES app_user(id),
    round_trip_id   BIGINT        REFERENCES round_trip(id),
    trade_date      DATE          NOT NULL,
    title           VARCHAR(100)  NOT NULL,
    entry_reason    TEXT,
    exit_reason     TEXT,
    lesson          TEXT,
    plan_followed   BOOLEAN,
    emotion_score   SMALLINT      CHECK (emotion_score BETWEEN 1 AND 5),
    mistake_codes   TEXT[],
    created_at      TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ   NOT NULL DEFAULT now()
);
CREATE INDEX ix_journal_user ON journal_entry (user_id, trade_date DESC);
CREATE UNIQUE INDEX uq_journal_round_trip ON journal_entry (round_trip_id) WHERE round_trip_id IS NOT NULL;

CREATE TABLE journal_tag (
    id          BIGSERIAL   PRIMARY KEY,
    user_id     BIGINT      NOT NULL REFERENCES app_user(id),
    name        VARCHAR(30) NOT NULL,
    UNIQUE (user_id, name)
);

CREATE TABLE journal_entry_tag (
    entry_id    BIGINT NOT NULL REFERENCES journal_entry(id) ON DELETE CASCADE,
    tag_id      BIGINT NOT NULL REFERENCES journal_tag(id) ON DELETE CASCADE,
    PRIMARY KEY (entry_id, tag_id)
);

CREATE TABLE journal_attachment (
    id              BIGSERIAL    PRIMARY KEY,
    entry_id        BIGINT       NOT NULL REFERENCES journal_entry(id) ON DELETE CASCADE,
    storage_key     VARCHAR(255) NOT NULL,      -- 로컬 경로 또는 S3 key
    original_name   VARCHAR(255) NOT NULL,
    content_type    VARCHAR(50)  NOT NULL,
    size_bytes      INT          NOT NULL,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now()
);

-- ---------------------------------------------------------------------
-- 10. 알림
-- ---------------------------------------------------------------------
CREATE TABLE notification_channel (
    id              BIGSERIAL    PRIMARY KEY,
    user_id         BIGINT       NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
    channel_type    VARCHAR(10)  NOT NULL CHECK (channel_type IN ('WEB','TELEGRAM','EMAIL')),
    target          VARCHAR(255),               -- telegram chat_id / email
    link_code       VARCHAR(20),                -- 텔레그램 연결 대기 코드
    enabled         BOOLEAN      NOT NULL DEFAULT TRUE,
    verified        BOOLEAN      NOT NULL DEFAULT FALSE,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    UNIQUE (user_id, channel_type)
);

CREATE TABLE alert_rule (
    id                  BIGSERIAL    PRIMARY KEY,
    user_id             BIGINT       NOT NULL REFERENCES app_user(id),
    account_id          BIGINT       REFERENCES exchange_account(id),
    alert_type          VARCHAR(20)  NOT NULL CHECK (alert_type IN ('PRICE','PRICE_CHANGE','FUNDING_RATE','LIQUIDATION_RISK','PNL','ORDER_FILLED','BOT_STATUS','RISK_EVENT')),
    exchange            VARCHAR(30),
    symbol              VARCHAR(30),             -- NULL = 전체
    condition_json      JSONB        NOT NULL,   -- 04 문서 §5.2
    channels            VARCHAR(50)  NOT NULL,   -- 'WEB,TELEGRAM'
    repeat_mode         VARCHAR(10)  NOT NULL CHECK (repeat_mode IN ('ONCE','EVERY')),
    min_interval_min    INT,
    memo                VARCHAR(200),
    enabled             BOOLEAN      NOT NULL DEFAULT TRUE,
    last_triggered_at   TIMESTAMPTZ,
    created_at          TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at          TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX ix_alert_rule_active ON alert_rule (alert_type, symbol) WHERE enabled;

CREATE TABLE alert_event (
    id              BIGSERIAL    PRIMARY KEY,
    user_id         BIGINT       NOT NULL REFERENCES app_user(id),
    alert_rule_id   BIGINT       REFERENCES alert_rule(id) ON DELETE SET NULL,
    alert_type      VARCHAR(20)  NOT NULL,
    severity        VARCHAR(10)  NOT NULL DEFAULT 'INFO' CHECK (severity IN ('INFO','WARN','CRITICAL')),
    title           VARCHAR(100) NOT NULL,
    message         VARCHAR(1000) NOT NULL,
    link_url        VARCHAR(255),
    delivered_channels VARCHAR(50),
    delivery_error  VARCHAR(500),
    read_at         TIMESTAMPTZ,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX ix_alert_event_user ON alert_event (user_id, created_at DESC);
CREATE INDEX ix_alert_event_unread ON alert_event (user_id) WHERE read_at IS NULL;

-- ---------------------------------------------------------------------
-- 11. 감사 로그
-- ---------------------------------------------------------------------
CREATE TABLE audit_log (
    id              BIGSERIAL    PRIMARY KEY,
    user_id         BIGINT,
    action          VARCHAR(50)  NOT NULL,   -- ORDER_PLACE, ORDER_CANCEL, LEVERAGE_CHANGE, API_KEY_CREATE, BOT_START, RISK_RULE_UPDATE, KILL_SWITCH ...
    target_type     VARCHAR(30),
    target_id       VARCHAR(50),
    before_json     JSONB,
    after_json      JSONB,
    ip              VARCHAR(45),
    result          VARCHAR(10)  NOT NULL CHECK (result IN ('SUCCESS','FAIL')),
    error_message   VARCHAR(500),
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX ix_audit_user ON audit_log (user_id, created_at DESC);
CREATE INDEX ix_audit_action ON audit_log (action, created_at DESC);
