# 05. API 명세서

## 1. 공통 규약

| 항목 | 규약 |
|---|---|
| Base URL | `/api/v1` (REST), `/ws` (STOMP), 그 외는 Thymeleaf 페이지 |
| 인증 | **없음** (단일 사용자 앱). 서버는 `127.0.0.1` 에만 바인딩 |
| Content-Type | `application/json; charset=UTF-8` |
| 숫자 | 가격/수량/금액은 **문자열** 로 송수신 (`"97410.5"`) – JS 부동소수 오차 방지. `JacksonConfig` 가 모든 `BigDecimal` 을 plain 문자열로 직렬화 |
| 시간 | ISO-8601 UTC (`2026-11-30T01:21:05.120Z`), 캔들은 epoch ms 허용 (`openTime`) |
| 페이징 | `?page=0&size=20&sort=createdAt,desc` (size 최대 100) |
| 멱등성 | 주문 생성/종료 API 는 `Idempotency-Key: <UUID>` 헤더 권장(10분 유효) |
| 계정 컨텍스트 | 계정 종속 API 는 `accountId` 쿼리/바디로 지정, 생략 시 헤더에서 선택한 계정(HTTP 세션 보관) |
| 레이트리밋 | 주문 API 10 req/s, 그 외 30 req/s → 초과 `429 TOO_MANY_REQUESTS` (거래소 레이트리밋 보호용) |

### 1.1 응답 포맷

```json
// 성공
{ "success": true, "data": { ... }, "error": null, "timestamp": "2026-11-30T01:21:05.120Z" }

// 페이지
{ "success": true,
  "data": { "content": [ ... ], "page": 0, "size": 20, "totalElements": 132, "totalPages": 7 },
  "error": null, "timestamp": "..." }

// 실패
{ "success": false, "data": null,
  "error": {
    "code": "RISK_REJECTED",
    "message": "리스크 규칙 위반: 최대 레버리지(20x) 초과",
    "detail": { "ruleCode": "MAX_LEVERAGE", "limit": "20", "requested": "50" },
    "fieldErrors": [ { "field": "quantity", "message": "수량은 0.001 단위여야 합니다" } ],
    "exchangeError": { "exchange": "BINANCE_FUTURES", "code": -2019, "msg": "Margin is insufficient." }
  },
  "timestamp": "..." }
```

```java
public record ApiResponse<T>(boolean success, T data, ErrorBody error, Instant timestamp) {
    public static <T> ApiResponse<T> ok(T data) { return new ApiResponse<>(true, data, null, Instant.now()); }
}
```

### 1.2 에러 코드

| HTTP | code | 설명 |
|---|---|---|
| 400 | INVALID_REQUEST | 형식 오류 |
| 400 | VALIDATION_FAILED | Bean Validation 실패 (`fieldErrors`) |
| 400 | INVALID_TICK_SIZE / INVALID_STEP_SIZE / MIN_NOTIONAL | 계약 스펙 위반 |
| 404 | NOT_FOUND | 리소스 없음 |
| 409 | DUPLICATE | 중복 (계정 별칭, 전략명) |
| 409 | INVALID_STATE | 상태 전이 불가 (실행 중 봇 수정, 포지션 존재 시 마진모드 변경 등) |
| 409 | BOT_SYMBOL_CONFLICT | 동일 계정·심볼 LIVE 봇 존재 |
| 422 | RISK_REJECTED | 리스크 규칙 위반 (`detail.ruleCode`) |
| 422 | KILL_SWITCH_ACTIVE | 킬스위치 활성 중 |
| 422 | API_KEY_INVALID / API_KEY_WITHDRAW_ENABLED | 키 검증 실패 / 출금권한 키 |
| 422 | INSUFFICIENT_DATA | 백테스트 캔들 부족 |
| 429 | TOO_MANY_REQUESTS | 레이트리밋 |
| 502 | EXCHANGE_ERROR | 거래소 오류 응답 (`exchangeError`) |
| 503 | EXCHANGE_UNAVAILABLE | 거래소 연결 불가/점검 |
| 504 | EXCHANGE_TIMEOUT | 거래소 타임아웃 (주문은 상태 UNKNOWN → 확인 중) |
| 500 | INTERNAL_ERROR | 서버 오류 (traceId 포함) |

---

## 2. 페이지 라우트 (Thymeleaf @Controller)

| Method | URL | Controller#method | View | Model 주요 속성 |
|---|---|---|---|---|
| GET | `/`, `/dashboard` | DashboardController#index | dashboard/index | summary, positions, bots, riskStatus, alerts |
| GET | `/trade`, `/trade/{symbol}` | TradePageController#terminal | trade/terminal | symbol, account, leverage, marginType, positionMode, balance, riskLimits, favorites, settings |
| GET | `/positions` | PositionPageController#index | position/index | positions, openOrders, summary |
| GET | `/history/orders` | HistoryPageController#orders | history/orders | `cond`(검색조건), page |
| GET | `/history/orders/{id}/drawer` | HistoryPageController#orderDrawer | history/fragments/order-drawer :: drawer | order, events, fills (htmx) |
| GET | `/history/fills` | HistoryPageController#fills | history/fills | |
| GET | `/history/income` | HistoryPageController#income | history/income | |
| GET | `/strategies` | StrategyPageController#list | strategy/list | |
| GET | `/strategies/new`, `/strategies/{id}/edit` | StrategyPageController#edit | strategy/edit | strategy, version, indicatorCatalog |
| GET | `/backtests` | BacktestPageController#list | backtest/list | |
| GET | `/backtests/new` | BacktestPageController#form | backtest/form | strategies, prefill |
| GET | `/backtests/{id}` | BacktestPageController#result | backtest/result | job |
| GET | `/backtests/compare?ids=` | BacktestPageController#compare | backtest/compare | jobs |
| GET | `/bots`, `/bots/{id}` | BotPageController#list / detail | bot/list, bot/detail | |
| GET | `/analytics` | AnalyticsPageController#index | analytics/index | filter |
| GET | `/journal`, `/journal/new`, `/journal/{id}` | JournalPageController | journal/list, journal/edit | |
| POST | `/journal`, `/journal/{id}` | JournalPageController#save | → redirect | multipart (스크린샷) |
| GET | `/risk` | RiskPageController#index | risk/index | rule, status, events |
| GET | `/alerts` | AlertPageController#index | alert/index | |
| GET | `/accounts` | AccountPageController#index | account/exchange-accounts | |
| GET/POST | `/settings` | SettingsPageController | settings/index | `settingsForm` |
| GET | `/system` | SystemPageController | system/index | |

> htmx 부분 갱신 엔드포인트는 `HX-Request` 헤더 존재 시 fragment(`view :: fragmentName`)만 반환한다.

---

## 3. REST API

### 3.1 설정 (API-SET)

| ID | Method | Path | 설명 |
|---|---|---|---|
| API-SET-001 | GET | `/settings` | 앱 설정 조회 (`app_setting`) |
| API-SET-002 | PUT | `/settings` | 설정 변경 (부분 갱신) |
| API-SET-003 | GET/PUT/DELETE | `/favorites[/{symbol}]` | 즐겨찾기 조회/추가/삭제, PUT 은 정렬 `{symbols:[...]}` |
| API-SET-004 | POST | `/session/account` | `{ accountId }` 헤더의 현재 계정 선택 변경 |

### 3.2 거래소 계정 (API-ACC)

| ID | Method | Path | 설명 |
|---|---|---|---|
| API-ACC-001 | GET | `/accounts` | 계정 목록 |
| API-ACC-002 | POST | `/accounts` | 등록 (거래소 잔고 조회로 키 검증) |
| API-ACC-003 | PUT | `/accounts/{id}` | 별칭/키 교체 |
| API-ACC-004 | DELETE | `/accounts/{id}` | 삭제 (RUNNING 봇 존재 시 409) |
| API-ACC-005 | POST | `/accounts/{id}/test` | 연결 테스트 → `{ ok, latencyMs, permissions, serverTimeOffsetMs }` |
| API-ACC-006 | PUT | `/accounts/{id}/position-mode` | `{ "mode": "HEDGE" }` |
| API-ACC-007 | GET | `/accounts/{id}/balance` | 최신 잔고 |
| API-ACC-008 | PUT | `/accounts/{id}/symbols/{symbol}/leverage` | `{ "leverage": 20 }` → `{ leverage, maxNotionalValue }` |
| API-ACC-009 | PUT | `/accounts/{id}/symbols/{symbol}/margin-type` | `{ "marginType": "ISOLATED" }` |
| API-ACC-010 | GET | `/accounts/{id}/symbols/{symbol}/setting` | 레버리지·마진모드·브래킷 |

**API-ACC-002 계정 등록**

```http
POST /api/v1/accounts
```
```json
{ "alias": "Binance-Main", "exchange": "BINANCE_FUTURES", "environment": "MAINNET",
  "apiKey": "aB3d...9xYz", "apiSecret": "*****" }
```
| 필드 | 타입 | 필수 | 검증 |
|---|---|---|---|
| alias | string | Y | 1~50자, 유일 |
| exchange | enum | Y | BINANCE_FUTURES |
| environment | enum | Y | MAINNET / TESTNET / PAPER |
| apiKey / apiSecret | string | PAPER 외 Y | 16~128자 |
| paperInitialBalance | string | PAPER 시 Y | 100 ~ 10,000,000 |

응답 `201`:
```json
{ "success": true, "data": {
  "id": 3, "alias": "Binance-Main", "exchange": "BINANCE_FUTURES", "environment": "MAINNET",
  "apiKeyMasked": "aB3d****9xYz", "permissions": ["READ","FUTURES"], "positionMode": "ONE_WAY",
  "status": "ACTIVE", "createdAt": "2026-11-30T01:00:00Z" } }
```
오류: `422 API_KEY_INVALID`, `422 API_KEY_WITHDRAW_ENABLED`, `422 MAINNET_NOT_ALLOWED`(local 프로필), `409 DUPLICATE`

### 3.3 시장 데이터 (API-MKT)

| ID | Method | Path | 설명 |
|---|---|---|---|
| API-MKT-001 | GET | `/market/symbols?exchange=&q=&contractType=` | 심볼 목록 + 24h 티커 요약 (캐시) |
| API-MKT-002 | GET | `/market/symbols/{symbol}` | 계약 스펙 + 레버리지 브래킷 |
| API-MKT-003 | GET | `/market/candles` | 캔들 조회 |
| API-MKT-004 | GET | `/market/ticker/{symbol}` | 최신 티커 (Redis) |
| API-MKT-005 | GET | `/market/orderbook/{symbol}?depth=20` | 호가 스냅샷 (WS 구독 전 초기값) |
| API-MKT-006 | GET | `/market/funding-rates/{symbol}?from=&to=` | 펀딩비 이력 |
| API-MKT-007 | GET | `/market/mark-price/{symbol}` | 마크가·인덱스가·다음 펀딩 시각·예상 펀딩비 |

**API-MKT-003 캔들 조회**

`GET /api/v1/market/candles?symbol=BTCUSDT&interval=15m&endTime=1764465600000&limit=500`

| 파라미터 | 필수 | 설명 |
|---|---|---|
| exchange | N | 기본 BINANCE_FUTURES |
| symbol | Y | |
| interval | Y | 1m~1d |
| startTime / endTime | N | epoch ms, 미지정 시 최근 |
| limit | N | 기본 500, 최대 1500 |

응답 (차트 라이브러리 친화 배열형, 키 단축):
```json
{ "success": true, "data": {
  "symbol": "BTCUSDT", "interval": "15m",
  "candles": [ { "t": 1764464700000, "o": "97300.1", "h": "97450.0", "l": "97280.0", "c": "97410.5", "v": "812.334", "qv": "79102344.12" } ]
} }
```
DB 미보유 구간은 거래소 REST 로 보충 후 비동기 저장.

### 3.4 주문 (API-ORD)

| ID | Method | Path | 설명 |
|---|---|---|---|
| API-ORD-001 | POST | `/orders` | 주문 생성 (TP/SL 동반 가능) |
| API-ORD-002 | PUT | `/orders/{id}` | 지정가 주문 가격/수량 수정 |
| API-ORD-003 | DELETE | `/orders/{id}` | 주문 취소 |
| API-ORD-004 | DELETE | `/orders?accountId=&symbol=` | 전체 취소 (symbol 생략 시 전 심볼) |
| API-ORD-005 | GET | `/orders/open?accountId=&symbol=` | 미체결 (일반 + 조건부) |
| API-ORD-006 | GET | `/orders?accountId=&from=&to=&symbol=&side=&status=&type=&source=&page=&size=` | 주문 이력 |
| API-ORD-007 | GET | `/orders/{id}` | 주문 상세 + events + fills |
| API-ORD-008 | GET | `/orders/export?...` | CSV (text/csv, 최대 10,000행) |
| API-ORD-009 | GET | `/fills?accountId=&from=&to=&symbol=&side=&page=` | 체결 이력 (+ `summary`) |
| API-ORD-010 | GET | `/income?accountId=&type=&from=&to=&symbol=&page=` | 손익/수수료/펀딩 (+ `summary`, `daily`) |

**API-ORD-001 주문 생성**

```http
POST /api/v1/orders
Idempotency-Key: 6c1f9a2e-3b7d-4a0e-9a51-2f2f0d7e1c11
```
```json
{
  "accountId": 3,
  "symbol": "BTCUSDT",
  "side": "BUY",
  "positionSide": "BOTH",
  "type": "LIMIT",
  "price": "97400.0",
  "quantity": "0.010",
  "quantityUnit": "BASE",
  "timeInForce": "GTC",
  "reduceOnly": false,
  "stopPrice": null,
  "workingType": "MARK_PRICE",
  "takeProfit": { "stopPrice": "97800.0", "type": "TAKE_PROFIT_MARKET" },
  "stopLoss":   { "stopPrice": "95500.0", "type": "STOP_MARKET" }
}
```

| 필드 | 타입 | 필수 | 검증 |
|---|---|---|---|
| accountId | long | N | 생략 시 헤더에서 선택한 계정 |
| symbol | string | Y | status=TRADING |
| side | enum | Y | BUY / SELL |
| positionSide | enum | N | One-way=BOTH(기본), Hedge 시 LONG/SHORT 필수 |
| type | enum | Y | LIMIT, MARKET, STOP, STOP_MARKET, TAKE_PROFIT, TAKE_PROFIT_MARKET, TRAILING_STOP_MARKET |
| price | decimal | LIMIT/STOP/TAKE_PROFIT 시 Y | > 0, tickSize 배수, 마크가 기준 허용 범위 |
| stopPrice | decimal | STOP*/TAKE_PROFIT* 시 Y | 현재 마크/최근가 대비 방향 정합 |
| quantity | decimal | Y | > 0, stepSize 배수, ≥ minQty, 명목가 ≥ minNotional |
| quantityUnit | enum | N | BASE(기본) / QUOTE → 서버에서 BASE 로 환산 후 stepSize 내림 |
| timeInForce | enum | LIMIT 시 | 기본 GTC |
| reduceOnly | bool | N | Hedge 모드에서는 무시(포지션측으로 판단) |
| callbackRate | decimal | TRAILING 시 Y | 0.1 ~ 5.0 |
| takeProfit / stopLoss | object | N | 리스크 정책 `require_stop_loss` 시 신규 진입은 stopLoss 필수. 방향 검증(LONG: SL < 진입가 < TP) |

처리: [01 문서 §6](01-system-architecture.md) 참조. 응답 `202 Accepted`:
```json
{ "success": true, "data": {
  "orderId": 10231, "clientOrderId": "tv-3-01JDXK8Q4W1P7Y3M2ZC5R0B9EA",
  "exchangeOrderId": "4012938123", "status": "NEW",
  "linkedOrders": [
    { "orderId": 10232, "type": "TAKE_PROFIT_MARKET", "status": "NEW" },
    { "orderId": 10233, "type": "STOP_MARKET", "status": "NEW" } ],
  "normalized": { "price": "97400.0", "quantity": "0.010" }
} }
```
오류: `400 VALIDATION_FAILED | INVALID_TICK_SIZE | MIN_NOTIONAL`, `422 RISK_REJECTED | KILL_SWITCH_ACTIVE`, `502 EXCHANGE_ERROR`, `504 EXCHANGE_TIMEOUT`(status=UNKNOWN, 이후 WS 로 확정 통지)

**API-ORD-002 주문 수정** `PUT /orders/{id}` `{ "price": "97350.0", "quantity": "0.010" }` → LIMIT 만 허용. 거래소 modify API 사용(미지원 거래소는 취소 후 재주문, `linkedOrders` 반환).

**API-ORD-006 주문 이력 응답 항목**

| 필드 | 설명 |
|---|---|
| id, clientOrderId, exchangeOrderId | |
| symbol, side, positionSide, type, timeInForce | |
| price, stopPrice, avgPrice, quantity, executedQty | 문자열 decimal |
| status, rejectReason | |
| reduceOnly, closePosition | |
| source, botId, botName | |
| createdAt, updatedAt | |

### 3.5 포지션 (API-POS)

| ID | Method | Path | 설명 |
|---|---|---|---|
| API-POS-001 | GET | `/positions?accountId=` | 현재 포지션 + summary |
| API-POS-002 | POST | `/positions/{id}/close` | 종료 (시장가/지정가, 비율/수량) |
| API-POS-003 | POST | `/positions/close-batch` | `{ positionIds:[..] }` 시장가 일괄 종료 |
| API-POS-004 | POST | `/positions/{id}/tpsl` | 포지션 TP/SL 설정/변경 (기존 TP/SL 교체) |
| API-POS-005 | DELETE | `/positions/{id}/tpsl?target=TP|SL|ALL` | TP/SL 제거 |
| API-POS-006 | POST | `/positions/{id}/margin` | 격리 마진 증감 `{ "type": "ADD", "amount": "50" }` |
| API-POS-007 | GET | `/round-trips?accountId=&from=&to=&symbol=&source=&botId=&hasJournal=&page=` | 종료 포지션 이력 |

**API-POS-001 응답**
```json
{ "success": true, "data": {
  "summary": { "count": 3, "totalNotional": "9820.40", "totalUnrealizedPnl": "180.88",
               "marginRatioPct": "18.2", "longNotional": "8127.10", "shortNotional": "1693.30" },
  "positions": [ {
    "id": 55, "symbol": "BTCUSDT", "positionSide": "BOTH", "direction": "LONG",
    "quantity": "0.050", "entryPrice": "96200.0", "breakEvenPrice": "96248.1",
    "markPrice": "97412.1", "liquidationPrice": "88120.0", "liquidationDistancePct": "9.54",
    "leverage": 20, "marginType": "CROSS", "isolatedMargin": null,
    "initialMargin": "240.50", "unrealizedPnl": "60.61", "roePct": "25.20",
    "accumulatedFunding": "-1.20",
    "takeProfit": { "orderId": 10232, "stopPrice": "97800.0" },
    "stopLoss":   { "orderId": 10233, "stopPrice": "95500.0" },
    "source": "MANUAL", "botId": null, "openedAt": "2026-11-29T23:12:44Z" } ]
} }
```

**API-POS-002 포지션 종료**
```json
{ "type": "MARKET", "ratio": "0.5" }              // 또는 { "type":"LIMIT", "price":"97800.0", "quantity":"0.020" }
```
→ 내부적으로 reduceOnly 반대 방향 주문 생성, `202 { orderId, status }`

**API-POS-004 TP/SL**
```json
{ "workingType": "MARK_PRICE",
  "takeProfit": { "stopPrice": "97800.0" },           // 또는 { "roePct": "50" } → 서버 가격 환산
  "stopLoss":   { "stopPrice": "95500.0" } }
```

### 3.6 리스크 (API-RSK)

| ID | Method | Path | 설명 |
|---|---|---|---|
| API-RSK-001 | GET | `/risk/rules?accountId=` | 규칙 조회 (+ pending 규칙) |
| API-RSK-002 | PUT | `/risk/rules?accountId=` | 규칙 저장 → `{ applied: {...}, pending: {...}, pendingApplyAt }` (완화 항목은 pending) |
| API-RSK-003 | GET | `/risk/status?accountId=` | 현재 사용률 |
| API-RSK-004 | POST | `/risk/kill-switch` | 활성화 `{ accountId, closePositions, stopBots, confirmText:"STOP" }` |
| API-RSK-005 | DELETE | `/risk/kill-switch?accountId=` | 해제 (활성 후 30분 경과 시) |
| API-RSK-006 | GET | `/risk/events?accountId=&from=&to=&ruleCode=&page=` | 이벤트 이력 |

**API-RSK-003 응답**
```json
{ "success": true, "data": {
  "dailyLoss":      { "used": "-199.00", "limit": "-622.00", "usagePct": "32.0" },
  "weeklyLoss":     null,
  "dailyOrders":    { "used": 41, "limit": 200 },
  "marginRatioPct": "18.2",
  "maxLeverageUsed": 10, "maxLeverageLimit": 20,
  "openPositions":  { "used": 3, "limit": 5 },
  "cooldownUntil":  null,
  "killSwitch":     { "active": false, "activatedAt": null, "releasableAt": null },
  "entryBlocked":   false, "entryBlockedReason": null
} }
```

### 3.7 전략 (API-STR)

| ID | Method | Path | 설명 |
|---|---|---|---|
| API-STR-001 | GET | `/strategies` | 목록 (최신 백테스트 요약, 사용 봇 수) |
| API-STR-002 | POST | `/strategies` | 생성 (v1 동시 생성) |
| API-STR-003 | GET | `/strategies/{id}` | 상세 + 버전 목록 |
| API-STR-004 | PUT | `/strategies/{id}` | 이름/설명 변경 |
| API-STR-005 | DELETE | `/strategies/{id}` | 소프트 삭제 (사용 중 봇 → 409) |
| API-STR-006 | POST | `/strategies/{id}/versions` | 새 버전 `{ paramSchema, definition, changeNote }` |
| API-STR-007 | GET | `/strategies/{id}/versions/{version}` | 버전 상세 |
| API-STR-008 | POST | `/strategies/{id}/clone` | 복제 |
| API-STR-009 | POST | `/strategies/validate` | `{ definition, paramSchema, params, symbol, interval, bars: 500 }` → `{ valid, errors[], signals:[{t, type, price}] }` |
| API-STR-010 | GET | `/strategies/code-classes` | 등록된 CODE 전략 목록 `[{ className, name, paramSchema }]` |
| API-STR-011 | GET | `/strategies/indicator-catalog` | 지표/연산자 메타 (조건 빌더 UI 구성용) |

### 3.8 백테스트 (API-BT)

| ID | Method | Path | 설명 |
|---|---|---|---|
| API-BT-001 | POST | `/backtests` | 실행 요청 → `202 { id, status:"QUEUED", childCount }` |
| API-BT-002 | GET | `/backtests?strategyId=&status=&page=` | 목록 (부모 작업만) |
| API-BT-003 | GET | `/backtests/{id}` | 상세 (조건 + result_json) |
| API-BT-004 | GET | `/backtests/{id}/trades?page=&size=` | 거래 목록 |
| API-BT-005 | GET | `/backtests/{id}/equity` | 자산 곡선 `[{t, equity, dd, bench}]` |
| API-BT-006 | GET | `/backtests/{id}/optimization?sort=sharpe,desc` | 자식 작업 결과 |
| API-BT-007 | POST | `/backtests/{id}/cancel` | 취소 |
| API-BT-008 | DELETE | `/backtests/{id}` | 삭제 |
| API-BT-009 | GET | `/backtests/data-coverage?symbols=&interval=&from=&to=` | 캔들 보유 구간/누락 구간 |
| API-BT-010 | GET | `/backtests/{id}/trades/export` | CSV |

**API-BT-001 요청**
```json
{ "strategyVersionId": 41, "params": { "fast": 20, "slow": 50, "rsiMax": 70 },
  "symbols": ["BTCUSDT"], "interval": "1h",
  "from": "2024-01-01T00:00:00Z", "to": "2026-11-30T00:00:00Z",
  "initialCapital": "10000", "leverage": 5, "marginType": "ISOLATED",
  "makerFeeRate": "0.0002", "takerFeeRate": "0.0005", "slippageBps": "2", "includeFunding": true,
  "optimize": { "fast": { "from": 10, "to": 30, "step": 5 }, "slow": { "from": 40, "to": 100, "step": 10 } } }
```
검증: 기간 ≤ 3년(1m 은 90일), 조합 수 ≤ 500, 파라미터 범위. 데이터 누락 시 `422 INSUFFICIENT_DATA` + `detail.missingRanges` (클라이언트는 백필 요청 후 재시도 안내).

### 3.9 봇 (API-BOT)

| ID | Method | Path | 설명 |
|---|---|---|---|
| API-BOT-001 | GET | `/bots` | 목록 (성과 요약 포함) |
| API-BOT-002 | POST | `/bots` | 생성 (status=STOPPED) |
| API-BOT-003 | GET | `/bots/{id}` | 상세 + 성과 |
| API-BOT-004 | PUT | `/bots/{id}` | 설정 수정 (STOPPED 만) |
| API-BOT-005 | DELETE | `/bots/{id}` | 삭제 (STOPPED 만) |
| API-BOT-006 | POST | `/bots/{id}/start` | 시작 (LIVE 는 `{ "confirm": true }` 필수) |
| API-BOT-007 | POST | `/bots/{id}/pause` | 일시정지 |
| API-BOT-008 | POST | `/bots/{id}/stop` | `{ "closePosition": false }` |
| API-BOT-009 | GET | `/bots/{id}/signals?page=&type=` | 신호 이력 |
| API-BOT-010 | GET | `/bots/{id}/logs?level=&before=&limit=200` | 로그 (커서 페이징) |
| API-BOT-011 | GET | `/bots/{id}/equity` | 봇 자산 곡선 |

**API-BOT-002 요청**
```json
{ "name": "EMA-Cross BTC", "accountId": 3, "strategyVersionId": 41,
  "params": { "fast": 20, "slow": 50, "rsiMax": 70 },
  "symbol": "BTCUSDT", "interval": "1h", "mode": "PAPER",
  "allocatedCapital": "2000", "leverage": 5, "marginType": "ISOLATED",
  "maxConcurrentPositions": 1, "dailyLossLimit": "100", "sourceBacktestId": 128 }
```
검증: mode=LIVE 는 environment ≠ PAPER 계정, mode=PAPER 는 PAPER 계정 또는 자동 생성. leverage ≤ risk_rule.max_leverage. 시작 시 `409 BOT_SYMBOL_CONFLICT` 가능.

### 3.10 분석 (API-ANL)

| ID | Method | Path | 응답 |
|---|---|---|---|
| API-ANL-001 | GET | `/analytics/summary?accountId=&from=&to=&source=&botId=&symbol=` | `{ netPnl, returnPct, maxDrawdownPct, sharpe, winRatePct, profitFactor, expectancy, avgHoldingSec, totalCommission, totalFunding, tradeCount }` |
| API-ANL-002 | GET | `/analytics/equity-curve?accountId=&from=&to=` | `[{ date, equity, drawdownPct }]` |
| API-ANL-003 | GET | `/analytics/daily-pnl?accountId=&month=2026-11` | `[{ date, netPnl, tradeCount }]` |
| API-ANL-004 | GET | `/analytics/by-symbol?...` | `[{ symbol, tradeCount, winRatePct, netPnl, commission }]` |
| API-ANL-005 | GET | `/analytics/by-direction?...` | `[{ direction, tradeCount, winRatePct, netPnl }]` |
| API-ANL-006 | GET | `/analytics/by-hour?...&tz=Asia/Seoul` | `[{ dow, hour, netPnl, tradeCount }]` |
| API-ANL-007 | GET | `/analytics/holding-distribution?...` | `[{ bucket:"<15m", win, loss }]` |

지표 정의: Sharpe = 일별 수익률 평균 / 표준편차 × √365 (무위험수익률 0), MDD = equity 고점 대비 최대 하락률, PF = Σ이익 / |Σ손실|, Expectancy = net_pnl 평균.

### 3.11 매매일지 (API-JNL)

| ID | Method | Path | 설명 |
|---|---|---|---|
| API-JNL-001 | GET | `/journal?from=&to=&tag=&result=WIN|LOSS&planFollowed=&page=` | 목록 |
| API-JNL-002 | GET | `/journal/{id}` | 상세 |
| API-JNL-003 | POST | `/journal` | 생성 (JSON). 첨부는 API-JNL-006 |
| API-JNL-004 | PUT | `/journal/{id}` | 수정 |
| API-JNL-005 | DELETE | `/journal/{id}` | 삭제 |
| API-JNL-006 | POST | `/journal/{id}/attachments` | multipart `file` (image/*, ≤5MB, 최대 5개) |
| API-JNL-007 | GET | `/journal/attachments/{attId}` | 이미지 다운로드 (소유자 확인) |
| API-JNL-008 | GET | `/journal/tags?q=` | 태그 자동완성 |
| API-JNL-009 | GET | `/journal/pending-round-trips` | 일지 미작성 라운드트립 |

### 3.12 알림 (API-ALT)

| ID | Method | Path | 설명 |
|---|---|---|---|
| API-ALT-001 | GET | `/alerts/rules` | 규칙 목록 |
| API-ALT-002 | POST | `/alerts/rules` | 생성 `{ alertType, accountId, symbol, condition, channels:["WEB","TELEGRAM"], repeatMode, minIntervalMin, memo }` |
| API-ALT-003 | PUT | `/alerts/rules/{id}` | 수정 |
| API-ALT-004 | PATCH | `/alerts/rules/{id}/enabled` | `{ enabled }` |
| API-ALT-005 | DELETE | `/alerts/rules/{id}` | 삭제 |
| API-ALT-006 | GET | `/alerts/events?unread=&type=&page=` | 수신함 |
| API-ALT-007 | POST | `/alerts/events/read` | `{ ids:[...] }` 또는 `{ all:true }` |
| API-ALT-008 | GET | `/alerts/unread-count` | `{ count }` |
| API-ALT-009 | GET/PUT | `/alerts/channels` | 채널 설정 |
| API-ALT-010 | POST | `/alerts/channels/telegram/link` | 연결 코드 발급 `{ linkCode, botUsername, expiresAt }` |
| API-ALT-011 | POST | `/alerts/channels/{type}/test` | 테스트 메시지 발송 |
| (외부) | POST | `/integrations/telegram/webhook/{secretPath}` | Telegram webhook (`/start {linkCode}` 처리, secret 경로 검증) |

### 3.13 시스템 (API-SYS)

| ID | Method | Path | 설명 |
|---|---|---|---|
| API-SYS-001 | GET | `/system/status` | 거래소 지연/weight, 스트림 상태, STOMP 연결 수, 봇/백테스트 수, JVM |
| API-SYS-002 | GET | `/system/jobs` | 스케줄 작업 최근 실행 결과 |
| API-SYS-003 | GET | `/system/reconcile-mismatches?from=` | 불일치 이력 |
| API-SYS-004 | POST | `/system/market/backfill` | `{ symbols, interval, from, to }` 캔들 백필 |
| API-SYS-005 | POST | `/system/market/symbols/sync` | 심볼 즉시 동기화 |

---

## 4. WebSocket (STOMP)

### 4.1 연결

| 항목 | 값 |
|---|---|
| Endpoint | `/ws` (SockJS fallback `/ws-sockjs`) |
| 인증 | 없음 (단일 사용자) |
| Heartbeat | 10000,10000 |
| App prefix | `/app` |
| Broker | `/topic`(공용), `/queue`(개인) – SimpleBroker, 다중 인스턴스 시 Redis Pub/Sub 팬아웃 |
| User prefix | `/user` |
| 메시지 | JSON, 숫자는 문자열 |

```java
@Configuration @EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {
    public void registerStompEndpoints(StompEndpointRegistry r) {
        r.addEndpoint("/ws").setAllowedOriginPatterns("https://your.domain");
        r.addEndpoint("/ws-sockjs").setAllowedOriginPatterns("https://your.domain").withSockJS();
    }
    public void configureMessageBroker(MessageBrokerRegistry r) {
        r.enableSimpleBroker("/topic", "/queue").setHeartbeatValue(new long[]{10000, 10000}).setTaskScheduler(heartbeatScheduler());
        r.setApplicationDestinationPrefixes("/app");
        r.setUserDestinationPrefix("/user");
    }
}
```
단일 사용자이므로 계정/주문 이벤트도 `/topic/*` 으로 브로드캐스트한다 (`/user/queue` 미사용).

### 4.2 공용 토픽 (시장)

| 토픽 | 주기 | Payload |
|---|---|---|
| `/topic/market.{symbol}.ticker` | ≤250ms | `{ "s":"BTCUSDT","c":"97410.5","p":"1742.1","P":"1.82","h":"98100","l":"95320","qv":"8213344123.1","t":1764465665120 }` |
| `/topic/market.{symbol}.mark` | 1s | `{ "s":"BTCUSDT","mark":"97412.1","index":"97405.3","funding":"0.00010000","nextFundingTime":1764475200000 }` |
| `/topic/market.{symbol}.depth` | ≤200ms | `{ "s":"BTCUSDT","bids":[["97410.0","3.20"],...],"asks":[["97410.5","0.01"],...],"u":812331234 }` (스냅샷 20레벨) |
| `/topic/market.{symbol}.trade` | 실시간(50ms 배치) | `[{ "p":"97410.5","q":"0.020","m":false,"t":1764465665100 }]` (m=true: 매도 체결) |
| `/topic/market.{symbol}.kline.{interval}` | 실시간 | `{ "t":1764464700000,"o":"97300.1","h":"97450.0","l":"97280.0","c":"97410.5","v":"812.334","x":false }` (x=true: 확정봉) |
| `/topic/system.notice` | 이벤트 | `{ "level":"WARN","message":"거래소 점검 예정 ..." }` |

### 4.3 계정/주문 이벤트 토픽

| 큐 | 트리거 | Payload |
|---|---|---|
| `/topic/orders` | 주문 상태 변경 | `{ "accountId":3,"orderId":10231,"clientOrderId":"tv-3-...","symbol":"BTCUSDT","side":"BUY","type":"LIMIT","status":"PARTIALLY_FILLED","price":"97400.0","quantity":"0.010","executedQty":"0.004","avgPrice":"97400.0","lastFill":{"price":"97400.0","qty":"0.004","commission":"0.0779","maker":true},"source":"MANUAL","updatedAt":"..." }` |
| `/topic/positions` | 포지션 변경 | API-POS-001 의 position 객체 + `"event":"OPENED|UPDATED|CLOSED"` (CLOSED 시 `roundTripId`, `netPnl`) |
| `/topic/balance` | ACCOUNT_UPDATE / 5s | `{ "accountId":3,"walletBalance":"12268.0","unrealizedPnl":"182.4","marginBalance":"12450.4","availableBalance":"8120.0","marginRatioPct":"18.2" }` |
| `/topic/notifications` | 알림 발생 | `{ "id":901,"type":"PRICE","severity":"INFO","title":"BTCUSDT 100,000 도달","message":"...","linkUrl":"/trade/BTCUSDT","createdAt":"..." }` |
| `/topic/risk` | 리스크 이벤트/킬스위치 | `{ "accountId":3,"ruleCode":"DAILY_LOSS_LIMIT","action":"BLOCK_ENTRY","message":"..." }` |
| `/topic/bots` | 봇 상태/신호/로그 | `{ "botId":7,"kind":"STATUS|SIGNAL|LOG","status":"RUNNING","signal":{...},"log":{"level":"INFO","message":"..."} }` |
| `/topic/backtests` | 진행률/완료 | `{ "jobId":128,"status":"RUNNING","progressPct":61,"processedBars":15320,"totalBars":25100 }` |
| `/topic/errors` | 메시지 처리 오류 | `{ "code":"INVALID_REQUEST","message":"..." }` |

### 4.4 클라이언트 → 서버 (`/app`)

| Destination | Payload | 설명 |
|---|---|---|
| `/app/market.subscribe` | `{ "symbols":["BTCUSDT"],"channels":["ticker","depth","trade","kline.15m","mark"] }` | 거래소 스트림 구독 참조 카운트 증가 (STOMP SUBSCRIBE 이벤트로도 처리되므로 선택) |
| `/app/bots.{id}.tail` | `{ "enabled": true }` | 봇 로그 실시간 tail on/off |

### 4.5 재연결/동기화 규칙 (`stomp-client.js`)

1. 끊김 감지 → 1s, 2s, 4s … 최대 30s 지수 백오프 재연결, GNB 상태 점 노랑.
2. 재연결 성공 → 기존 구독 복원 → **REST 스냅샷 재조회** (`/positions`, `/orders/open`, `/accounts/{id}/balance`, 차트는 마지막 캔들 이후 `/market/candles?startTime=`) 로 누락 보정.
3. depth 는 `u`(update id) 역전 시 무시, kline 은 `t` 동일 시 덮어쓰기.

---

## 5. 거래소 연동 매핑 (Binance USDT-M 참고)

| 내부 기능 | Binance Endpoint | Weight |
|---|---|---|
| 심볼 | `GET /fapi/v1/exchangeInfo` | 1 |
| 레버리지 브래킷 | `GET /fapi/v1/leverageBracket` (signed) | 1 |
| 캔들 | `GET /fapi/v1/klines` | limit 별 1~10 |
| 펀딩비 | `GET /fapi/v1/fundingRate`, `GET /fapi/v1/premiumIndex` | 1 |
| 계정/포지션 | `GET /fapi/v3/account`, `GET /fapi/v3/positionRisk` | 5 |
| 주문 생성/조회/취소 | `POST/GET/DELETE /fapi/v1/order` | 1 |
| 주문 수정 | `PUT /fapi/v1/order` | 1 |
| 전체 취소 | `DELETE /fapi/v1/allOpenOrders` | 1 |
| 미체결 | `GET /fapi/v1/openOrders` | 1 / 40(전체) |
| 레버리지 / 마진모드 / 포지션모드 | `POST /fapi/v1/leverage`, `/marginType`, `/positionSide/dual` | 1 |
| 격리마진 증감 | `POST /fapi/v1/positionMargin` | 1 |
| 수입 이력 | `GET /fapi/v1/income` | 30 |
| 체결 이력 | `GET /fapi/v1/userTrades` | 5 |
| API 권한 | `GET /sapi/v1/account/apiRestrictions` (spot 도메인) | 1 |
| User Data Stream | `POST/PUT/DELETE /fapi/v1/listenKey` | 1 |
| Market WS | `wss://fstream.binance.com/stream?streams=btcusdt@aggTrade/btcusdt@markPrice@1s/btcusdt@depth20@100ms/btcusdt@kline_15m` | |

> 엔드포인트 버전(v1/v2/v3)·weight 는 거래소 공지에 따라 변경되므로 구현 시 공식 문서로 재확인하고 `BinanceEndpoints` 상수 클래스 한 곳에서 관리한다.
