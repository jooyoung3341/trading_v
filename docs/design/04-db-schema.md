# 04. DB 테이블 정의서

- DBMS: PostgreSQL 16 / 스키마: `public` / 마이그레이션: Flyway `src/main/resources/db/migration/` (사본: [V1](ddl/V1__init_schema.sql) → [V2](ddl/V2__relax_symbol_contract_type.sql) → [V3](ddl/V3__single_user_remove_auth.sql))
- **단일 사용자 앱**: 사용자 테이블과 `user_id` 컬럼 없음 (V3 에서 제거). 이 문서는 V3 적용 후 최종 상태 기준.
- 공통 규칙
  - PK: `BIGSERIAL id` (복합키 테이블 제외). JPA `@GeneratedValue(strategy = IDENTITY)`
  - 금액·가격·수량: `NUMERIC(36,18)` ↔ `BigDecimal`. 비율: `NUMERIC(10,6)` 이하
  - 시간: `TIMESTAMPTZ` ↔ `Instant`. 일자: `DATE`(UTC 기준) ↔ `LocalDate`
  - 코드값: `VARCHAR + CHECK` ↔ `@Enumerated(EnumType.STRING)`
  - JSON: `JSONB` ↔ `@JdbcTypeCode(SqlTypes.JSON)`, 배열: `TEXT[]` ↔ `@JdbcTypeCode(SqlTypes.ARRAY) List<String>`
  - 소프트 삭제: `deleted` 또는 `status='DELETED'` (주문/체결 등 원장성 데이터는 삭제 금지)
  - 키워드 충돌 회피: `interval` → `bar_interval`, `position` → `futures_position`

## 1. ERD (논리)

```
exchange_account 1─┬─1 risk_rule
                   ├─N kill_switch
                   ├─N account_symbol_setting
                   ├─N balance_snapshot
                   ├─N futures_order 1─┬─N order_event
                   │                   ├─N order_fill N─1 round_trip
                   │                   └─0..1 parent(TP/SL) ─ self
                   ├─N futures_position ─ (TP/SL order FK)
                   ├─N round_trip 1─0..1 journal_entry
                   ├─N income_history
                   ├─N account_daily_pnl
                   ├─N risk_event
                   ├─N alert_rule 1─N alert_event
                   └─N bot

strategy 1─N strategy_version 1─┬─N bot 1─┬─N bot_signal ─0..1 futures_order
                                │         ├─N bot_log
                                │         └─N futures_order / futures_position / round_trip (bot_id)
                                └─N backtest_job 1─┬─N backtest_trade
                                                   ├─N backtest_equity_point
                                                   └─N backtest_job (최적화 자식)

journal_entry N─M journal_tag (journal_entry_tag), 1─N journal_attachment

(단독) app_setting(1행), favorite_symbol, notification_channel, audit_log
(마스터) symbol 1─N symbol_leverage_bracket,   candle(파티션),   funding_rate
```

## 2. 테이블 목록

| 영역 | 테이블 | 설명 | 예상 건수/증가 | 보존 |
|---|---|---|---|---|
| 설정 | app_setting | 화면/주문 설정 (단일 행 id=1) | 1 | 영구 |
| | favorite_symbol | 즐겨찾기 심볼 | ~20 | 영구 |
| 계정 | exchange_account | 거래소 계정/API 키(암호화) | 1~5 | 영구 |
| | account_symbol_setting | 계정·심볼별 레버리지/마진모드 | 계정당 ~50 | 영구 |
| | balance_snapshot | 잔고 스냅샷(LATEST/HOURLY/DAILY) | 계정당 시간 1 | HOURLY 90일, DAILY 영구 |
| 시장 | symbol | 선물 계약 스펙 | ~400 | 영구 |
| | symbol_leverage_bracket | 레버리지 구간별 유지증거금률 | ~4,000 | 영구 |
| | candle | OHLCV (월 파티션) | 심볼×인터벌, 1m 기준 심볼당 월 43,200 | 1m 6개월, 그 외 영구 |
| | funding_rate | 펀딩비 이력 | 심볼당 일 3 | 영구 |
| 거래 | futures_order | 주문 | 일 수천 | 영구 |
| | order_event | 주문 상태 변경 이력 | 주문당 2~5 | 1년 |
| | order_fill | 체결 | 일 수천 | 영구 |
| | futures_position | 현재 포지션 | 계정당 ~10 | 현재값 |
| | round_trip | 종료 포지션(라운드트립) | 일 수십~수백 | 영구 |
| | income_history | 실현손익/수수료/펀딩 수입·지출 | 일 수천 | 영구 |
| | account_daily_pnl | 일별 손익 집계 | 계정당 일 1 | 영구 |
| 리스크 | risk_rule | 계정 리스크 규칙 | 계정당 1 | 영구 |
| | kill_switch | 킬스위치 이력 | 적음 | 영구 |
| | risk_event | 리스크 위반/조치 이력 | 일 수십 | 1년 |
| 전략/봇 | strategy | 전략 | ~20 | 영구 |
| | strategy_version | 전략 버전(불변) | 전략당 ~10 | 영구 |
| | bot | 봇 인스턴스 | ~10 | 영구 |
| | bot_signal | 봇 평가 결과(신호) | 봇당 봉마다 1 | 180일 (NONE 은 30일) |
| | bot_log | 봇 실행 로그 | 봇당 일 수백 | 30일 |
| 백테스트 | backtest_job | 백테스트 작업/결과 요약 | 수백 | 영구 (자식 작업 90일) |
| | backtest_trade | 백테스트 거래 | 작업당 ~수천 | 작업 삭제 시 CASCADE |
| | backtest_equity_point | 자산 곡선 (최대 2,000점) | 작업당 ≤2,000 | 〃 |
| 일지 | journal_entry / journal_tag / journal_entry_tag / journal_attachment | 매매일지 | | 영구 |
| 알림 | notification_channel | 알림 채널 | ≤3 | 영구 |
| | alert_rule | 알림 규칙 | ~50 | 영구 |
| | alert_event | 알림 발생/수신함 | 일 수백 | 180일 |
| 감사 | audit_log | 감사 로그 | 일 수천 | 3년 |

보존기간 경과 데이터 삭제: `DataRetentionJob` (매일 03:00 UTC, 배치 10,000건 단위 DELETE / 캔들은 파티션 DROP).

---

## 3. 테이블 상세

> 표기: **PK** 기본키, **FK** 외래키, **UK** 유니크, **NN** NOT NULL. 기본값 없는 NN 컬럼은 애플리케이션에서 반드시 설정.

> `created_at` / `updated_at` (TIMESTAMPTZ, NN, 기본 now()) 은 대부분 테이블 공통이며 이하 "공통 시각"으로 표기.

### 3.1 ~ 3.2 app_setting (앱 설정, 단일 행)

| 컬럼 | 타입 | 제약 | 기본값 | 설명 |
|---|---|---|---|---|
| id | SMALLINT | PK, CHECK(id=1) | 1 | 항상 1행 (V3 에서 INSERT) |
| timezone | VARCHAR(40) | NN | 'Asia/Seoul' | IANA TZ |
| locale | VARCHAR(10) | NN | 'ko' | |
| theme | VARCHAR(10) | NN | 'DARK' | DARK/LIGHT |
| color_scheme | VARCHAR(10) | NN | 'GLOBAL' | GLOBAL(상승=녹) / KR(상승=적) |
| default_account_id | BIGINT | | | 마지막 선택 계정 |
| default_symbol | VARCHAR(30) | NN | 'BTCUSDT' | |
| chart_interval | VARCHAR(5) | NN | '15m' | |
| confirm_order | BOOLEAN | NN | TRUE | 주문 확인 팝업 |
| default_order_type | VARCHAR(20) | NN | 'LIMIT' | |
| default_qty_unit | VARCHAR(10) | NN | 'BASE' | BASE(코인)/QUOTE(USDT) |
| default_tif | VARCHAR(5) | NN | 'GTC' | |
| default_working_type | VARCHAR(15) | NN | 'MARK_PRICE' | TP/SL 트리거 기준 |
| chart_layout_json | JSONB | | | 지표 선택/파라미터 |
| updated_at | TIMESTAMPTZ | NN | now() | |

### 3.3 favorite_symbol

| 테이블 | 컬럼 | 설명 |
|---|---|---|
| favorite_symbol | **PK(exchange, symbol)**, sort_order INT, created_at | 즐겨찾기 |

### 3.4 exchange_account (거래소 계정)

| 컬럼 | 타입 | 제약 | 기본값 | 설명 |
|---|---|---|---|---|
| id | BIGSERIAL | PK | | |
| alias | VARCHAR(50) | NN, UK | | 별칭 |
| exchange | VARCHAR(30) | NN | | BINANCE_FUTURES / BYBIT_FUTURES |
| environment | VARCHAR(10) | NN | | MAINNET / TESTNET / **PAPER**(가상계좌, 키 없음) |
| api_key_enc | VARCHAR(512) | | | AES-256-GCM, Base64(iv‖cipher‖tag) |
| api_secret_enc | VARCHAR(512) | | | 〃 |
| api_key_masked | VARCHAR(20) | | | `aB3d****9xYz` (화면 표시용) |
| key_version | INT | NN | 1 | 마스터키 버전(로테이션) |
| permissions | VARCHAR(100) | | | 'READ,FUTURES' – 등록 시 거래소에서 조회 |
| position_mode | VARCHAR(10) | NN | 'ONE_WAY' | ONE_WAY / HEDGE |
| multi_assets_margin | BOOLEAN | NN | FALSE | |
| paper_initial_balance | NUMERIC(36,18) | | | PAPER 계좌 초기 자본 |
| status | VARCHAR(20) | NN | 'ACTIVE' | ACTIVE / INVALID(키 오류) / DISABLED / DELETED |
| status_message | VARCHAR(255) | | | 마지막 오류 메시지 |
| last_synced_at | TIMESTAMPTZ | | | |
| 공통 시각 | | | | |

> **PAPER 계좌**: 페이퍼 봇·모의 수동거래용. 주문/체결/포지션 테이블을 실계좌와 동일하게 사용하고, `ExchangeClient` 대신 `PaperExchangeClient`(시뮬레이터, 실시간 시세로 체결)가 주입된다.

### 3.5 account_symbol_setting

| 컬럼 | 타입 | 제약 | 설명 |
|---|---|---|---|
| account_id | BIGINT | PK, FK | |
| symbol | VARCHAR(30) | PK | |
| leverage | INT | NN, 1~125 | 거래소와 동기화된 현재 레버리지 |
| margin_type | VARCHAR(10) | NN | CROSS / ISOLATED |
| updated_at | TIMESTAMPTZ | NN | |

### 3.6 balance_snapshot

| 컬럼 | 타입 | 제약 | 설명 |
|---|---|---|---|
| id | BIGSERIAL | PK | |
| account_id | BIGINT | NN, FK | |
| asset | VARCHAR(10) | NN | 기본 USDT |
| wallet_balance | NUMERIC(36,18) | NN | 지갑 잔고 |
| unrealized_pnl | NUMERIC(36,18) | NN | |
| margin_balance | NUMERIC(36,18) | NN | wallet + unrealized |
| available_balance | NUMERIC(36,18) | NN | 신규 주문 가능액 |
| total_initial_margin | NUMERIC(36,18) | NN | |
| total_maint_margin | NUMERIC(36,18) | NN | 마진비율 = maint / margin_balance |
| snapshot_type | VARCHAR(10) | NN | LATEST(계정·자산당 1행 UPSERT) / HOURLY / DAILY |
| captured_at | TIMESTAMPTZ | NN | |

인덱스: `UQ(account_id, asset) WHERE snapshot_type='LATEST'`, `IX(account_id, snapshot_type, captured_at DESC)`

### 3.7 symbol (선물 계약 스펙)

| 컬럼 | 타입 | 제약 | 설명 |
|---|---|---|---|
| exchange | VARCHAR(30) | PK | |
| symbol | VARCHAR(30) | PK | BTCUSDT |
| base_asset / quote_asset / margin_asset | VARCHAR | NN | BTC / USDT / USDT |
| contract_type | VARCHAR(30) | NN | 거래소 원문 저장 (PERPETUAL / CURRENT_QUARTER / NEXT_QUARTER / TRADIFI_PERPETUAL …). V2 에서 CHECK 제거 — 거래소가 유형을 계속 추가함 |
| delivery_date | TIMESTAMPTZ | | 분기물 만기 |
| status | VARCHAR(20) | NN | TRADING 만 주문 허용 |
| tick_size | NUMERIC | NN | 가격 단위 (PRICE_FILTER) |
| step_size / min_qty / max_qty | NUMERIC | NN | 지정가 수량 단위 (LOT_SIZE) |
| market_step_size / market_max_qty | NUMERIC | NN | 시장가 수량 (MARKET_LOT_SIZE) |
| min_notional | NUMERIC | NN | 최소 주문 명목가 |
| price_precision / qty_precision | SMALLINT | NN | 표시 자릿수 |
| max_leverage | INT | NN | bracket 1 기준 |
| maker_fee_rate / taker_fee_rate | NUMERIC(10,6) | NN | 기본 0.0002 / 0.0005 (계정 등급별 실제 수수료는 체결 데이터 기준) |
| price_up_pct / price_down_pct | NUMERIC(10,6) | | 마크가 대비 허용 가격 범위 |
| onboard_date | TIMESTAMPTZ | | 상장일 (백필 시작점) |
| synced_at | TIMESTAMPTZ | NN | |

### 3.8 symbol_leverage_bracket

| 컬럼 | 타입 | 제약 | 설명 |
|---|---|---|---|
| exchange, symbol | | PK, FK→symbol | |
| bracket | INT | PK | 구간 번호 1.. |
| initial_leverage | INT | NN | 해당 구간 최대 레버리지 |
| notional_floor / notional_cap | NUMERIC | NN | 명목가 구간 |
| maint_margin_ratio | NUMERIC(10,6) | NN | 유지증거금률 |
| maint_amount | NUMERIC | NN | 유지증거금 공제액(cum) → MM = notional × mmr − cum |

### 3.9 candle (OHLCV, `PARTITION BY RANGE(open_time)` 월 단위)

| 컬럼 | 타입 | 제약 | 설명 |
|---|---|---|---|
| exchange, symbol, bar_interval, open_time | | **PK** | bar_interval: 1m,3m,5m,15m,30m,1h,4h,1d |
| open, high, low, close | NUMERIC | NN | |
| volume | NUMERIC | NN | 기초자산 수량 |
| quote_volume | NUMERIC | NN | USDT 거래대금 |
| trade_count | INT | NN | |
| taker_buy_volume | NUMERIC | NN | |

- 적재: `INSERT ... ON CONFLICT (exchange, symbol, bar_interval, open_time) DO UPDATE` (확정 봉만).
- 파티션: `candle_YYYY_MM`, `CandlePartitionJob` 이 매월 25일 다음 달 파티션 생성. `candle_default` 는 안전망.
- 상위 인터벌은 1m 에서 합성하지 않고 거래소 원본 저장(정합성/속도).

### 3.10 funding_rate

| 컬럼 | 타입 | 제약 | 설명 |
|---|---|---|---|
| exchange, symbol, funding_time | | PK | |
| funding_rate | NUMERIC(12,8) | NN | 0.00010000 = 0.01% |
| mark_price | NUMERIC | | 펀딩 시점 마크가 |

### 3.11 futures_order (주문)

| 컬럼 | 타입 | 제약 | 기본값 | 설명 |
|---|---|---|---|---|
| id | BIGSERIAL | PK | | 내부 주문 ID |
| account_id | BIGINT | NN, FK | | |
| symbol | VARCHAR(30) | NN | | |
| client_order_id | VARCHAR(36) | NN, UK(account_id, client_order_id) | | `tv-{accountId}-{ULID}` – 거래소 newClientOrderId(최대 36자) |
| exchange_order_id | VARCHAR(40) | | | 거래소 orderId |
| parent_order_id | BIGINT | FK→self | | TP/SL 동반 주문의 원주문 |
| side | VARCHAR(4) | NN | | BUY / SELL |
| position_side | VARCHAR(5) | NN | 'BOTH' | BOTH(One-way) / LONG / SHORT(Hedge) |
| order_type | VARCHAR(30) | NN | | LIMIT / MARKET / STOP / STOP_MARKET / TAKE_PROFIT / TAKE_PROFIT_MARKET / TRAILING_STOP_MARKET |
| time_in_force | VARCHAR(5) | | | GTC / IOC / FOK / GTX |
| price | NUMERIC | | | 지정가 |
| stop_price | NUMERIC | | | 트리거 가격 |
| working_type | VARCHAR(15) | | | MARK_PRICE / CONTRACT_PRICE |
| callback_rate | NUMERIC(6,3) | | | 트레일링 % |
| quantity | NUMERIC | | | close_position=true 면 NULL |
| executed_qty | NUMERIC | NN | 0 | 누적 체결 수량 |
| avg_price | NUMERIC | | | 평균 체결가 |
| cum_quote | NUMERIC | NN | 0 | 누적 체결 금액 |
| reduce_only | BOOLEAN | NN | FALSE | |
| close_position | BOOLEAN | NN | FALSE | 전량 종료 조건부 주문 |
| status | VARCHAR(20) | NN | | 아래 상태도 |
| reject_reason | VARCHAR(500) | | | `[-2019] Margin is insufficient` / `RISK:MAX_LEVERAGE` |
| source | VARCHAR(10) | NN | | MANUAL / BOT / SYSTEM(킬스위치·리스크 자동청산) |
| bot_id | BIGINT | FK | | source=BOT 시 |
| leverage_at_order | INT | | | 주문 시점 레버리지 (분석용) |
| submitted_at | TIMESTAMPTZ | | | 거래소 전송 시각 |
| exchange_updated_at | TIMESTAMPTZ | | | 거래소 이벤트 시각(순서 역전 방지: 이 값보다 과거 이벤트는 무시) |
| version | BIGINT | NN | 0 | 낙관적 락 (`@Version`) |
| 공통 시각 | | | | |

주문 상태도:
```
PENDING_SUBMIT ──► NEW ──► PARTIALLY_FILLED ──► FILLED
      │             │              │
      │             ├──────────────┴──► CANCELED / EXPIRED
      ├──► REJECTED
      └──► UNKNOWN (타임아웃) ──► 조회로 NEW/FILLED/REJECTED 확정
```
인덱스: `IX(account_id, created_at DESC)`, 미체결 부분 인덱스 `IX(account_id, symbol) WHERE status IN (PENDING_SUBMIT, NEW, PARTIALLY_FILLED, UNKNOWN)`, `IX(bot_id, created_at DESC)`, `IX(account_id, exchange_order_id)`

### 3.12 order_event (주문 상태 이력)

| 컬럼 | 타입 | 설명 |
|---|---|---|
| id | BIGSERIAL PK | |
| order_id | BIGINT FK (CASCADE) | |
| status | VARCHAR(20) | 변경 후 상태 |
| executed_qty | NUMERIC | 시점 누적 체결량 |
| event_source | VARCHAR(10) | API(응답) / STREAM(User Data) / RECONCILE / LOCAL |
| raw_json | JSONB | 거래소 원문(디버깅용) |
| event_time | TIMESTAMPTZ | 거래소 이벤트 시각 |

### 3.13 order_fill (체결)

| 컬럼 | 타입 | 제약 | 설명 |
|---|---|---|---|
| id | BIGSERIAL | PK | |
| account_id | BIGINT | NN, FK | |
| order_id | BIGINT | NN, FK | |
| exchange_trade_id | VARCHAR(40) | NN, UK(account_id, symbol, exchange_trade_id) | 중복 수신 방지 |
| symbol / side / position_side | | NN | |
| price / quantity / quote_qty | NUMERIC | NN | |
| commission | NUMERIC | NN | 양수 = 지불 |
| commission_asset | VARCHAR(10) | NN | USDT / BNB |
| realized_pnl | NUMERIC | NN | 감소 체결 시 거래소 제공값 |
| is_maker | BOOLEAN | NN | |
| round_trip_id | BIGINT | FK | 포지션 종료 시 연결 |
| trade_time | TIMESTAMPTZ | NN | |

### 3.14 futures_position (현재 포지션)

| 컬럼 | 타입 | 제약 | 설명 |
|---|---|---|---|
| id | BIGSERIAL | PK | |
| account_id, symbol, position_side | | NN, UK | One-way: BOTH 1행 / Hedge: LONG·SHORT 각 1행 |
| direction | VARCHAR(5) | NN | LONG / SHORT (BOTH 일 때 수량 부호로 판정) |
| quantity | NUMERIC | NN | 절대값 |
| entry_price / break_even_price | NUMERIC | | |
| mark_price / liquidation_price | NUMERIC | | 거래소 값 |
| leverage / margin_type / isolated_margin | | | |
| unrealized_pnl | NUMERIC | NN | 저장값은 마지막 스냅샷, 화면은 마크가로 실시간 계산 |
| accumulated_funding | NUMERIC | NN | 보유 중 누적 펀딩 |
| take_profit_order_id / stop_loss_order_id | BIGINT | FK→futures_order | 연결된 TP/SL |
| source / bot_id | | | 최초 진입 주체 |
| opened_at | TIMESTAMPTZ | NN | |
| version | BIGINT | NN | 낙관적 락 (`@Version`) |
| updated_at | TIMESTAMPTZ | NN | |

라이프사이클: 수량 0→양수 시 INSERT, 변경 시 UPDATE, 0 이 되면 **round_trip 생성 후 DELETE** (현재 포지션 테이블은 항상 보유분만 유지).

### 3.15 round_trip (종료 포지션)

| 컬럼 | 타입 | 설명 |
|---|---|---|
| id | BIGSERIAL PK | |
| account_id, symbol, direction | | |
| max_quantity | NUMERIC | 보유 중 최대 수량 |
| avg_entry_price / avg_exit_price | NUMERIC | 수량가중 평균 |
| gross_pnl | NUMERIC | Σ realized_pnl |
| commission / funding_fee | NUMERIC | 보유기간 합계 (지불 = 음수) |
| net_pnl | NUMERIC | gross + commission + funding |
| return_pct | NUMERIC(12,6) | net_pnl / 최대 초기증거금 × 100 |
| max_leverage | INT | |
| exit_reason | VARCHAR(15) | MANUAL / SIGNAL / TP / SL / LIQUIDATION / KILL_SWITCH / RISK |
| source / bot_id | | |
| opened_at / closed_at / holding_seconds | | |

### 3.16 income_history

| 컬럼 | 타입 | 제약 | 설명 |
|---|---|---|---|
| id | BIGSERIAL | PK | |
| account_id | BIGINT | NN, FK | |
| income_type | VARCHAR(30) | NN | REALIZED_PNL / COMMISSION / FUNDING_FEE / TRANSFER / INSURANCE_CLEAR / ... |
| symbol | VARCHAR(30) | | |
| amount | NUMERIC | NN | 부호 포함 (+수취 / −지불) |
| asset | VARCHAR(10) | NN | |
| tran_id | VARCHAR(40) | NN, UK(account_id, income_type, tran_id) | |
| trade_id | VARCHAR(40) | | |
| income_time | TIMESTAMPTZ | NN | |

### 3.17 account_daily_pnl

| 컬럼 | 타입 | 설명 |
|---|---|---|
| **PK(account_id, trade_date)** | | trade_date = UTC 일자 |
| start_equity / end_equity | NUMERIC | 00:00 UTC margin_balance |
| realized_pnl / commission / funding_fee | NUMERIC | income_history 합계 |
| net_transfer | NUMERIC | 입출금(수익률 계산 제외) |
| net_pnl | NUMERIC | end − start − net_transfer |
| trade_count / win_count | INT | round_trip 기준 |

### 3.18 risk_rule (계정당 1행)

| 컬럼 | 타입 | 기본값 | 설명 |
|---|---|---|---|
| account_id | BIGINT PK FK | | |
| daily_loss_limit / daily_loss_limit_unit | NUMERIC / VARCHAR | – / PERCENT | NULL 이면 미적용 |
| weekly_loss_limit / weekly_loss_limit_unit | | – / USDT | |
| loss_limit_action | VARCHAR(20) | BLOCK_ENTRY | BLOCK_ENTRY / CLOSE_ALL |
| max_leverage | INT | 20 | |
| max_total_notional / max_symbol_notional | NUMERIC | | |
| max_open_positions | INT | 5 | |
| max_daily_orders | INT | 200 | |
| require_stop_loss | BOOLEAN | FALSE | |
| max_risk_per_trade_pct | NUMERIC(6,3) | | |
| symbol_whitelist | TEXT[] | NULL(전체) | |
| liq_warn_distance_pct | NUMERIC(6,3) | 10 | |
| liq_auto_reduce_pct | NUMERIC(6,3) | | |
| cooldown_loss_count / cooldown_minutes | INT | | |
| relax_apply_next_day | BOOLEAN | TRUE | 완화 변경 지연 적용 |
| pending_rule_json / pending_apply_at | JSONB / TIMESTAMPTZ | | 대기 중 규칙 |
| updated_at | TIMESTAMPTZ | | |

### 3.19 kill_switch / risk_event

| 테이블 | 주요 컬럼 | 비고 |
|---|---|---|
| kill_switch | id, scope(ACCOUNT/GLOBAL), account_id, active, close_positions, stop_bots, reason, activated_at, released_at | `UQ(scope, COALESCE(account_id,0)) WHERE active` – 활성 1건 보장 |
| risk_event | id, account_id, rule_code, action(REJECT/WARN/BLOCK_ENTRY/REDUCE/CLOSE_ALL/KILL_SWITCH), symbol, message, detail_json, order_source, bot_id, created_at | rule_code 는 §4.4 |

### 3.20 strategy / strategy_version

| 테이블 | 컬럼 | 설명 |
|---|---|---|
| strategy | id, name(UQ, deleted 제외), description, strategy_type(RULE/CODE), code_class, default_interval, latest_version, deleted, 공통 시각 | |
| strategy_version | id, strategy_id, version(UQ per strategy), param_schema_json, definition_json, change_note, created_at | **불변** – 수정 시 새 버전 INSERT. 봇·백테스트는 version id 참조 |

### 3.21 bot

| 컬럼 | 타입 | 설명 |
|---|---|---|
| id | BIGSERIAL PK | |
| account_id / strategy_version_id | FK | PAPER 모드는 environment=PAPER 계정 사용 |
| name | VARCHAR(50) | |
| symbol / bar_interval | | |
| mode | VARCHAR(10) | PAPER / LIVE |
| params_json | JSONB | 파라미터 값 `{"fast":20,"slow":50}` |
| allocated_capital | NUMERIC | 사이징 기준 자본 |
| leverage / margin_type | | |
| max_concurrent_positions | INT | |
| daily_loss_limit | NUMERIC | 봇 단위 일손실 한도 |
| status | VARCHAR(10) | STOPPED / RUNNING / PAUSED(신호 평가 중지, 포지션 유지) / ERROR |
| status_message / consecutive_errors | | 오류 3회 → ERROR |
| source_backtest_id | BIGINT | 생성 근거 백테스트 |
| started_at / stopped_at / last_signal_at | TIMESTAMPTZ | |
| deleted | BOOLEAN | |

제약: `UQ(account_id, symbol) WHERE mode='LIVE' AND status IN ('RUNNING','PAUSED') AND NOT deleted`

### 3.22 bot_signal / bot_log

| 테이블 | 주요 컬럼 |
|---|---|
| bot_signal | id, bot_id, candle_time, signal_type(ENTER_LONG/ENTER_SHORT/EXIT_LONG/EXIT_SHORT/NONE), price, stop_loss, take_profit, quantity, indicators_json(평가 시 지표값), action_result(ORDER_PLACED/SKIPPED/RISK_REJECTED/ERROR), result_message, order_id FK, created_at |
| bot_log | id, bot_id, level(DEBUG/INFO/WARN/ERROR), message(2000), context_json, created_at |

### 3.23 backtest_job / backtest_trade / backtest_equity_point

| 테이블 | 주요 컬럼 |
|---|---|
| backtest_job | id, strategy_version_id, parent_job_id(최적화 시 자식), exchange, symbols TEXT[], bar_interval, start_time, end_time, params_json, optimize_json, initial_capital, leverage, margin_type, maker_fee_rate, taker_fee_rate, slippage_bps, include_funding, status(QUEUED/RUNNING/COMPLETED/FAILED/CANCELED), progress_pct, error_message, result_json, total_return_pct, max_drawdown_pct, sharpe, trade_count(정렬용 비정규화), started_at, finished_at, created_at |
| backtest_trade | id, job_id(CASCADE), seq(UQ), symbol, direction, entry_time, entry_price, exit_time, exit_price, quantity, commission, funding_fee, net_pnl, return_pct, exit_reason(SIGNAL/SL/TP/LIQUIDATION/END), mae_pct, mfe_pct |
| backtest_equity_point | **PK(job_id, point_time)**, equity, drawdown_pct, benchmark(Buy&Hold) |

`result_json` 예:
```json
{"totalReturnPct":38.2,"cagrPct":11.9,"maxDrawdownPct":-12.4,"sharpe":1.42,"sortino":2.01,
 "winRatePct":41.3,"profitFactor":1.68,"avgWinLossRatio":2.4,"tradeCount":184,"avgHoldingHours":19.0,
 "totalCommission":-412.3,"totalFunding":-88.1,"liquidations":0,"maxConsecutiveLosses":7,
 "monthlyReturns":{"2024-01":2.1,"2024-02":-1.3}}
```

### 3.24 journal_entry / journal_tag / journal_entry_tag / journal_attachment

| 테이블 | 주요 컬럼 |
|---|---|
| journal_entry | id, round_trip_id(UQ, nullable), trade_date, title, entry_reason, exit_reason, lesson, plan_followed, emotion_score(1~5), mistake_codes TEXT[], 공통 시각 |
| journal_tag | id, name (UQ) |
| journal_entry_tag | PK(entry_id, tag_id) |
| journal_attachment | id, entry_id, storage_key, original_name, content_type(image/png, image/jpeg, image/webp), size_bytes(≤5MB), created_at |

### 3.25 notification_channel / alert_rule / alert_event

| 테이블 | 주요 컬럼 |
|---|---|
| notification_channel | id, channel_type(WEB/TELEGRAM/EMAIL) UQ, target(chat_id/email), link_code, enabled, verified, created_at |
| alert_rule | id, account_id, alert_type, exchange, symbol, condition_json, channels('WEB,TELEGRAM'), repeat_mode(ONCE/EVERY), min_interval_min, memo, enabled, last_triggered_at, 공통 시각 |
| alert_event | id, alert_rule_id(SET NULL), alert_type, severity(INFO/WARN/CRITICAL), title, message, link_url, delivered_channels, delivery_error, read_at, created_at |

### 3.26 audit_log

| 컬럼 | 설명 |
|---|---|
| id, action, target_type, target_id | action 코드 §4.6 |
| before_json / after_json | 변경 전/후 (API Secret 등 민감값은 `***` 마스킹) |
| ip, result(SUCCESS/FAIL), error_message, created_at | |

---

## 4. 공통 코드

### 4.1 거래
| 코드 그룹 | 값 |
|---|---|
| OrderSide | BUY, SELL |
| PositionSide | BOTH, LONG, SHORT |
| OrderType | LIMIT, MARKET, STOP, STOP_MARKET, TAKE_PROFIT, TAKE_PROFIT_MARKET, TRAILING_STOP_MARKET |
| TimeInForce | GTC, IOC, FOK, GTX |
| WorkingType | MARK_PRICE, CONTRACT_PRICE |
| OrderStatus | PENDING_SUBMIT, NEW, PARTIALLY_FILLED, FILLED, CANCELED, REJECTED, EXPIRED, UNKNOWN |
| OrderSource | MANUAL, BOT, SYSTEM |
| MarginType | CROSS, ISOLATED |
| PositionMode | ONE_WAY, HEDGE |
| ExitReason | MANUAL, SIGNAL, TP, SL, LIQUIDATION, KILL_SWITCH, RISK, END(백테스트 종료) |

### 4.2 시장
| 코드 그룹 | 값 |
|---|---|
| Exchange | BINANCE_FUTURES, BYBIT_FUTURES |
| Environment | MAINNET, TESTNET, PAPER |
| ContractType | PERPETUAL, CURRENT_QUARTER, NEXT_QUARTER |
| BarInterval | 1m, 3m, 5m, 15m, 30m, 1h, 4h, 1d |
| IncomeType | REALIZED_PNL, COMMISSION, FUNDING_FEE, TRANSFER, INSURANCE_CLEAR, OTHER |

### 4.3 봇/전략/백테스트
| 코드 그룹 | 값 |
|---|---|
| StrategyType | RULE, CODE |
| BotMode | PAPER, LIVE |
| BotStatus | STOPPED, RUNNING, PAUSED, ERROR |
| SignalType | ENTER_LONG, ENTER_SHORT, EXIT_LONG, EXIT_SHORT, NONE |
| SignalResult | ORDER_PLACED, SKIPPED, RISK_REJECTED, ERROR |
| BacktestStatus | QUEUED, RUNNING, COMPLETED, FAILED, CANCELED |

### 4.4 리스크 규칙 코드 (risk_event.rule_code)
| 코드 | 의미 |
|---|---|
| KILL_SWITCH_ACTIVE | 킬스위치 활성 중 주문 |
| DAILY_LOSS_LIMIT | 일 손실 한도 도달 |
| WEEKLY_LOSS_LIMIT | 주간 손실 한도 도달 |
| MAX_LEVERAGE | 레버리지 상한 초과 |
| MAX_TOTAL_NOTIONAL | 총 명목가 초과 |
| MAX_SYMBOL_NOTIONAL | 심볼 명목가 초과 |
| MAX_OPEN_POSITIONS | 동시 포지션 수 초과 |
| MAX_DAILY_ORDERS | 일 주문 수 초과 |
| STOP_LOSS_REQUIRED | SL 미지정 신규 진입 |
| MAX_RISK_PER_TRADE | 1회 손실 위험 초과 |
| SYMBOL_NOT_ALLOWED | 화이트리스트 외 심볼 |
| COOLDOWN | 연속 손실 쿨다운 중 |
| LIQUIDATION_PROXIMITY | 청산 근접 (경고/자동축소) |
| BOT_DAILY_LOSS_LIMIT | 봇 일손실 한도 |

### 4.5 알림 / 매매일지
| 코드 그룹 | 값 |
|---|---|
| AlertType | PRICE, PRICE_CHANGE, FUNDING_RATE, LIQUIDATION_RISK, PNL, ORDER_FILLED, BOT_STATUS, RISK_EVENT |
| ChannelType | WEB, TELEGRAM, EMAIL |
| Severity | INFO, WARN, CRITICAL |
| MistakeCode | EARLY_EXIT(조기청산), SL_IGNORED(손절미준수), OVER_LEVERAGE(과레버리지), FOMO, REVENGE(복수매매), OVERTRADING(과매매), NO_PLAN(계획없음) |

### 4.6 감사 액션 (audit_log.action)
`API_KEY_CREATE`, `API_KEY_DELETE`, `POSITION_MODE_CHANGE`, `LEVERAGE_CHANGE`, `MARGIN_TYPE_CHANGE`, `ORDER_PLACE`, `ORDER_AMEND`, `ORDER_CANCEL`, `ORDER_CANCEL_ALL`, `POSITION_CLOSE`, `TPSL_SET`, `RISK_RULE_UPDATE`, `KILL_SWITCH_ON`, `KILL_SWITCH_OFF`, `BOT_CREATE`, `BOT_START`, `BOT_STOP`, `BOT_UPDATE`

---

## 5. JSON 컬럼 스키마

### 5.1 strategy_version.param_schema_json / definition_json (RULE 전략)

```json
// param_schema_json
[
  {"name":"fast",   "type":"INT", "default":20, "min":5,  "max":50,  "optimizable":true},
  {"name":"slow",   "type":"INT", "default":50, "min":20, "max":200, "optimizable":true},
  {"name":"rsiMax", "type":"NUM", "default":70, "min":50, "max":90,  "optimizable":false}
]
```

```json
// definition_json
{
  "schemaVersion": 1,
  "entryLong":  {"all": [
      {"left":{"ind":"EMA","args":["$fast"]}, "op":"CROSS_ABOVE", "right":{"ind":"EMA","args":["$slow"]}},
      {"left":{"ind":"RSI","args":[14]},      "op":"LT",          "right":{"value":"$rsiMax"}}
  ]},
  "entryShort": {"all": [
      {"left":{"ind":"EMA","args":["$fast"]}, "op":"CROSS_BELOW", "right":{"ind":"EMA","args":["$slow"]}}
  ]},
  "exit":       {"mode":"OPPOSITE_SIGNAL"},             // OPPOSITE_SIGNAL | CONDITION (+ "long":{...}, "short":{...})
  "stopLoss":   {"type":"ATR", "period":14, "multiplier":2.0},   // PERCENT{pct} | ATR | SWING{lookback}
  "takeProfit": {"type":"R_MULTIPLE", "r":3.0, "trailingPct":null}, // PERCENT{pct} | R_MULTIPLE | NONE
  "sizing":     {"type":"RISK_PERCENT", "pct":1.0},              // FIXED_QTY{qty} | EQUITY_PERCENT{pct} | RISK_PERCENT{pct}
  "filters":    {"maxFundingRateAbs":0.001, "sessionHoursUtc":null}
}
```

- 그룹: `{"all":[...]}`(AND), `{"any":[...]}`(OR), 중첩 허용(최대 깊이 3)
- 연산자 `op`: `GT, GTE, LT, LTE, CROSS_ABOVE, CROSS_BELOW`
- 지표 `ind`: `PRICE(close|open|high|low)`, `SMA, EMA, WMA, RSI, MACD(line|signal|hist), BB(upper|middle|lower), ATR, STOCH(k|d), ADX, VWAP, VOLUME, FUNDING_RATE, HIGHEST(n), LOWEST(n)` — 다중 출력 지표는 `"output":"upper"`
- `$name` 은 파라미터 참조. 서버 `RuleDefinitionValidator` 로 저장 시 검증.

### 5.2 alert_rule.condition_json

| alert_type | condition_json 예 |
|---|---|
| PRICE | `{"priceType":"MARK","op":"GTE","value":"100000"}` (op: GTE, LTE, CROSS_ABOVE, CROSS_BELOW) |
| PRICE_CHANGE | `{"windowMinutes":15,"changePct":"3.0","direction":"BOTH"}` |
| FUNDING_RATE | `{"absGte":"0.0005"}` |
| LIQUIDATION_RISK | `{"distancePctLte":"10"}` |
| PNL | `{"scope":"POSITION","lte":"-200","gte":null}` |
| ORDER_FILLED | `{"sources":["MANUAL","BOT"]}` |
| BOT_STATUS | `{"statuses":["ERROR","STOPPED"],"botIds":null}` |
| RISK_EVENT | `{"actions":["REJECT","CLOSE_ALL","KILL_SWITCH"]}` |

---

## 6. JPA 매핑 메모

```java
@Entity @Table(name = "futures_order")
public class FuturesOrder {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long id;
    @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "account_id") private ExchangeAccount account;
    private String symbol;
    private String clientOrderId;
    @Enumerated(EnumType.STRING) private OrderSide side;
    @Enumerated(EnumType.STRING) private PositionSide positionSide;
    @Enumerated(EnumType.STRING) private OrderType orderType;
    @Column(precision = 36, scale = 18) private BigDecimal price;
    @Column(precision = 36, scale = 18) private BigDecimal quantity;
    @Enumerated(EnumType.STRING) private OrderStatus status;
    private Instant exchangeUpdatedAt;
    @Version private Long version;   // 스트림/재조정 동시 갱신 충돌 방지 (futures_order, futures_position)
    // 상태 전이 메서드: applyExchangeUpdate(ExOrder ex) – exchangeUpdatedAt 비교 후 반영
}
```

- 캔들/펀딩/체결 대량 적재는 JPA 대신 `JdbcTemplate.batchUpdate` + `ON CONFLICT`.
- 분석 쿼리(`analytics`)는 QueryDSL 또는 네이티브 SQL + DTO 프로젝션, 엔티티 로딩 금지.
- `spring.jpa.open-in-view=false`, 조회 서비스는 `@Transactional(readOnly = true)`.
