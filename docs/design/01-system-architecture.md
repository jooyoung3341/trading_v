# 01. 시스템 아키텍처

## 1. 기술 스택

| 계층 | 기술 | 비고 |
|---|---|---|
| Language / Runtime | Java 17 (21 권장), Spring Boot 4.2.0 | 현재 pom 기준 |
| View | Thymeleaf 3.x, thymeleaf-layout-dialect, thymeleaf-extras-springsecurity6 | 레이아웃: `layouts/default.html` |
| UI 라이브러리 | Bootstrap 5.3, htmx 2.x (부분 갱신), Alpine.js(선택) | 빌드 도구 없이 `static/` 에 배치 |
| 차트 | TradingView **Lightweight Charts** 4.x | 캔들/지표/체결 마커 |
| 실시간 | Spring WebSocket + STOMP (SockJS fallback) | 브라우저 ↔ 서버 |
| 거래소 연동 | Spring `RestClient` (REST), JDK `HttpClient` WebSocket / Spring `WebSocketClient` | 거래소 ↔ 서버 |
| 영속성 | Spring Data JPA (Hibernate 7) + QueryDSL(조회), Flyway | 대량 캔들 적재는 `JdbcTemplate` batch |
| DB | PostgreSQL 16 | 캔들 월 파티션 |
| 캐시/메시지 | Redis 7 (Spring Data Redis) | 시세 스냅샷, 분산락, Pub/Sub |
| 보안 | 인증 없음(단일 사용자, 127.0.0.1 바인딩), AES-256-GCM | API 키 암호화 |
| 배치/스케줄 | `@Scheduled` + ShedLock | 다중 인스턴스 중복 실행 방지 |
| 비동기 | Virtual Threads(Java 21 시) 또는 `ThreadPoolTaskExecutor` | 백테스트 작업 |
| 관측성 | Spring Boot Actuator, Micrometer + Prometheus, Grafana, Logback(JSON) | |
| 알림 | Telegram Bot API, Email(SMTP), 웹 푸시(STOMP) | |
| 테스트 | JUnit 5, Testcontainers(PostgreSQL/Redis), WireMock(거래소 Mock) | |

### pom.xml 추가 의존성

```xml
<dependency><groupId>org.springframework.boot</groupId><artifactId>spring-boot-starter-webmvc</artifactId></dependency>
<dependency><groupId>org.springframework.boot</groupId><artifactId>spring-boot-starter-thymeleaf</artifactId></dependency>
<dependency><groupId>org.springframework.boot</groupId><artifactId>spring-boot-starter-websocket</artifactId></dependency>
<dependency><groupId>org.springframework.boot</groupId><artifactId>spring-boot-starter-data-jpa</artifactId></dependency>
<dependency><groupId>org.springframework.boot</groupId><artifactId>spring-boot-starter-data-redis</artifactId></dependency>
<dependency><groupId>org.springframework.boot</groupId><artifactId>spring-boot-starter-validation</artifactId></dependency>
<dependency><groupId>org.springframework.boot</groupId><artifactId>spring-boot-starter-actuator</artifactId></dependency>
<dependency><groupId>org.springframework.boot</groupId><artifactId>spring-boot-starter-mail</artifactId></dependency>
<dependency><groupId>org.springframework.boot</groupId><artifactId>spring-boot-starter-flyway</artifactId></dependency>
<dependency><groupId>org.flywaydb</groupId><artifactId>flyway-database-postgresql</artifactId></dependency>
<dependency><groupId>org.postgresql</groupId><artifactId>postgresql</artifactId><scope>runtime</scope></dependency>
<dependency><groupId>nz.net.ultraq.thymeleaf</groupId><artifactId>thymeleaf-layout-dialect</artifactId></dependency>
<dependency><groupId>net.javacrumbs.shedlock</groupId><artifactId>shedlock-spring</artifactId><version>${shedlock.version}</version></dependency>
<dependency><groupId>net.javacrumbs.shedlock</groupId><artifactId>shedlock-provider-redis-spring</artifactId><version>${shedlock.version}</version></dependency>
<dependency><groupId>io.micrometer</groupId><artifactId>micrometer-registry-prometheus</artifactId></dependency>
<dependency><groupId>org.projectlombok</groupId><artifactId>lombok</artifactId><optional>true</optional></dependency>
```

> Boot 4 에서 Flyway 자동설정은 `spring-boot-starter-flyway` 로 분리되었다. 버전은 Boot BOM 관리 버전을 따르고, BOM에 없는 것(ShedLock 등)만 명시한다.

---

## 2. 전체 구성도

```
                              ┌─────────────────────────────────────────────────────┐
  Browser (Thymeleaf HTML)    │                trading_v (Spring Boot)              │
 ┌──────────────────────┐     │                                                     │
 │ SSR 페이지            │HTTP │  ┌──────────────┐   ┌───────────────────────────┐  │
 │ htmx 부분갱신          ├────►│  │ web (MVC)    │──►│ application services       │  │
 │ Lightweight Charts    │     │  │ Controller   │   │ order / position / risk    │  │
 │ STOMP client          │◄───►│  │ RestController│  │ strategy / backtest / alert│  │
 └──────────────────────┘ WS  │  └──────────────┘   └──────┬───────────┬────────┘  │
                              │  ┌──────────────┐          │           │           │
                              │  │ ws (STOMP)   │◄─────────┤           │           │
                              │  │ /topic,/user │  MarketDataBus       │           │
                              │  └──────────────┘ (ApplicationEvent    │           │
                              │                    + Redis Pub/Sub)    │           │
                              │  ┌───────────────────────────────┐    │           │
                              │  │ exchange (Adapter)            │◄───┘           │
                              │  │  ExchangeClient interface     │                │
                              │  │  ├ BinanceFuturesClient       │                │
                              │  │  └ (BybitFuturesClient ...)   │                │
                              │  │  MarketStreamManager (WS)     │                │
                              │  │  UserDataStreamManager (WS)   │                │
                              │  └──────┬────────────────┬───────┘                │
                              │  ┌──────┴─────┐  ┌───────┴──────┐  ┌───────────┐  │
                              │  │ scheduler  │  │ bot engine   │  │ notifier  │  │
                              │  │ ShedLock   │  │ (strategy    │  │ Telegram/ │  │
                              │  └────────────┘  │  runtime)    │  │ Mail      │  │
                              │                  └──────────────┘  └───────────┘  │
                              └────────┬──────────────┬───────────────┬──────────┘
                                       │              │               │
                              ┌────────▼───┐   ┌──────▼─────┐   ┌─────▼──────────────┐
                              │ PostgreSQL │   │  Redis     │   │ Exchange           │
                              │ (원장/이력) │   │ (시세캐시, │   │ REST  fapi.binance │
                              └────────────┘   │  락,PubSub)│   │ WS    fstream      │
                                               └────────────┘   └────────────────────┘
```

### 설계 원칙

1. **거래소가 진실의 원천(Source of Truth)**: 잔고·포지션·주문 상태는 거래소 User Data Stream 이벤트와 주기적 REST 재조정(Reconciliation)으로 DB를 동기화한다. 로컬 DB는 이력/분석용 사본.
2. **SSR 우선, 실시간만 JS**: 페이지 골격·폼·목록은 Thymeleaf, 호가/시세/포지션 PnL 같은 고빈도 값만 STOMP 구독으로 DOM 갱신.
3. **주문은 반드시 리스크 게이트 통과**: 수동/봇 주문 모두 `RiskGuard` → `OrderService` → `ExchangeClient` 순서.
4. **모듈 경계**: 패키지 단위 모듈러 모놀리스. 모듈 간 호출은 `application` 계층 서비스 인터페이스 또는 도메인 이벤트로만.

---

## 3. 패키지 구조

```
com.trading.view
├─ TradingVApplication.java
├─ common/                 # 공통
│  ├─ config/              # WebSocketConfig, JacksonConfig, RedisConfig, AsyncConfig
│  ├─ error/               # ErrorCode, BusinessException, GlobalExceptionHandler(@RestControllerAdvice), PageErrorController
│  ├─ response/            # ApiResponse<T>, PageResponse<T>
│  ├─ crypto/              # AesGcmEncryptor (API Secret 암호화)
│  ├─ web/                 # GlobalModelAdvice (헤더/사이드바 공통 모델)
│  ├─ util/                # DecimalUtils(틱/스텝 반올림), TimeUtils
│  └─ audit/               # AuditLogAspect, @Audited
├─ settings/               # 앱 설정(app_setting 단일 행), 즐겨찾기
├─ account/                # 거래소 계정, API 자격증명, 잔고
├─ market/                 # 심볼(계약스펙), 캔들, 펀딩비, 시세 캐시, MarketDataBus
├─ trading/                # 주문, 체결, 포지션, 레버리지/마진모드
├─ risk/                   # 리스크 규칙, RiskGuard, 리스크 이벤트, 킬스위치
├─ strategy/               # 전략 정의/버전, 지표 라이브러리, Signal
├─ bot/                    # 봇 인스턴스, BotRunner, 봇 로그
├─ backtest/               # 백테스트 작업, 시뮬레이터(체결/수수료/펀딩/청산 모델)
├─ analytics/              # 일별 손익, 성과지표(MDD, Sharpe, 승률...)
├─ journal/                # 매매일지, 태그
├─ alert/                  # 알림 규칙, 알림 이벤트, Notifier(Telegram/Mail/Web)
├─ system/                 # 시스템 상태(거래소 지연, 스트림, 스케줄 작업)
└─ exchange/               # 거래소 어댑터
   ├─ ExchangeClient.java          (interface)
   ├─ ExchangeStreamClient.java    (interface)
   ├─ dto/                         # 거래소 중립 DTO (ExOrder, ExPosition, ExBalance, ExSymbol ...)
   └─ binance/                     # BinanceFuturesClient, BinanceSigner(HMAC-SHA256), BinanceStreamClient, mapper
```

각 도메인 모듈 내부 구조(예: `trading`):

```
trading/
├─ web/            OrderPageController (@Controller), OrderApiController (@RestController), dto(Request/Response)
├─ application/    OrderService, PositionService, PositionReconciler
├─ domain/         FuturesOrder(@Entity), OrderFill, Position, enums(OrderSide, OrderType, OrderStatus, PositionSide ...)
├─ repository/     FuturesOrderRepository, OrderFillRepository, PositionRepository
└─ event/          OrderUpdatedEvent, PositionUpdatedEvent
```

### Thymeleaf 템플릿 구조

```
src/main/resources/
├─ templates/
│  ├─ layouts/default.html          # 헤더(GNB)+사이드바+컨텐츠+토스트 영역
│  ├─ fragments/                    # header.html, sidebar.html, pagination.html, symbol-selector.html, modal-confirm.html
│  ├─ dashboard/   index.html
│  ├─ trade/       terminal.html, fragments/(orderbook, order-form, position-table, open-orders)
│  ├─ position/    index.html
│  ├─ history/     orders.html, fills.html, income.html
│  ├─ risk/        index.html
│  ├─ strategy/    list.html, edit.html
│  ├─ bot/         list.html, detail.html
│  ├─ backtest/    form.html, result.html, list.html, compare.html
│  ├─ analytics/   index.html
│  ├─ journal/     list.html, edit.html
│  ├─ alert/       index.html
│  ├─ account/     exchange-accounts.html
│  ├─ settings/    index.html
│  ├─ system/      index.html
│  └─ error.html
└─ static/
   ├─ css/app.css  (3분할 .split3 그리드 포함)
   ├─ js/common.js (fetch 래퍼, 토스트, 숫자 포맷)
   ├─ js/stomp-client.js (연결/재연결/구독 관리)
   ├─ js/trade-terminal.js, js/chart.js, js/orderbook.js
   └─ vendor/ (bootstrap, htmx, lightweight-charts, stomp.js, sockjs)
```

---

## 4. 거래소 어댑터 인터페이스

```java
public interface ExchangeClient {
    ExchangeType type();                                   // BINANCE_FUTURES ...
    // Market (public)
    List<ExSymbol> fetchSymbols();
    List<ExCandle> fetchCandles(String symbol, Interval interval, Instant from, Instant to, int limit);
    ExFundingRate fetchFundingRate(String symbol);
    ExOrderBook fetchOrderBook(String symbol, int depth);
    // Account (signed)
    ExAccountSnapshot fetchAccount(ApiCredential cred);          // 잔고 + 포지션
    List<ExPosition> fetchPositions(ApiCredential cred);
    List<ExOrder> fetchOpenOrders(ApiCredential cred, String symbol);
    List<ExIncome> fetchIncome(ApiCredential cred, IncomeType type, Instant from, Instant to);
    // Trading (signed)
    ExOrder placeOrder(ApiCredential cred, ExPlaceOrderRequest req);   // clientOrderId 필수
    ExOrder cancelOrder(ApiCredential cred, String symbol, String clientOrderId);
    void cancelAll(ApiCredential cred, String symbol);
    void changeLeverage(ApiCredential cred, String symbol, int leverage);
    void changeMarginType(ApiCredential cred, String symbol, MarginType type);
    void changePositionMode(ApiCredential cred, boolean hedgeMode);
    String createListenKey(ApiCredential cred);               // User Data Stream
    void keepAliveListenKey(ApiCredential cred, String listenKey);
}
```

- 서명: HMAC-SHA256(`queryString`, secret), `recvWindow=5000`, 서버시간 오프셋 보정(`/fapi/v1/time` 주기 조회).
- 레이트리밋: 응답 헤더 `X-MBX-USED-WEIGHT-1M` 기반 토큰버킷(`ExchangeRateLimiter`), 80% 초과 시 비필수 호출(이력 동기화) 지연.
- 재시도: 네트워크 오류/5xx만 지수 백오프 3회. **주문 생성은 자동 재시도 금지** → 타임아웃 시 `clientOrderId`로 조회하여 상태 확정.

---

## 5. 실시간 데이터 흐름

### 5.1 시장 데이터 (공용)

```
Exchange WS (aggTrade / markPrice@1s / depth20@100ms / kline_1m...)
   │  MarketStreamManager: 구독 심볼 = (브라우저 구독 심볼 ∪ 봇 사용 심볼 ∪ 알림 규칙 심볼)
   ▼
MarketDataBus.publish(TickerEvent | DepthEvent | KlineEvent | MarkPriceEvent)
   ├─► Redis HSET  market:ticker:{symbol}   (최신값 캐시, TTL 10s)
   ├─► Redis PUBLISH market.{type}.{symbol} (다중 인스턴스 시 팬아웃)
   ├─► StompBroadcaster → /topic/market.{symbol}.ticker | .depth | .kline.{interval}
   ├─► BotEngine (KlineEvent closed=true 시 전략 평가)
   ├─► AlertEvaluator (가격/펀딩 알림)
   └─► CandleWriter (closed kline → candle 테이블 upsert, 배치 500건/1s)
```

- 브라우저 전송 스로틀: ticker 250ms, depth 200ms, kline 실시간(미확정 봉 포함). `StompBroadcaster` 에서 심볼별 마지막 값만 보내는 coalescing.
- 구독 참조 카운트: STOMP `SessionSubscribeEvent`/`SessionUnsubscribeEvent`/`SessionDisconnectEvent` 로 증감, 0 이 되면 60초 후 거래소 구독 해제.

### 5.2 사용자 데이터 (계정별)

```
Exchange User Data Stream (ORDER_TRADE_UPDATE / ACCOUNT_UPDATE / MARGIN_CALL)
   │  UserDataStreamManager: 활성 exchange_account 별 listenKey 연결, 30분마다 keepalive, 24h 재연결
   ▼
OrderSyncHandler   → futures_order / order_fill upsert → OrderUpdatedEvent
AccountSyncHandler → futures_position / balance_snapshot 갱신 → PositionUpdatedEvent
                     (포지션 수량 0 → round_trip 생성 후 futures_position 행 삭제)
   ▼
StompBroadcaster → /topic/orders, /topic/positions, /topic/balance, /topic/notifications
RiskMonitor      → 일손실 한도/청산 근접 감시 → risk_event, 킬스위치
```

### 5.3 재조정(Reconciliation)

| 작업 | 주기 | 내용 |
|---|---|---|
| `PositionReconcileJob` | 30초 | REST 포지션/잔고 조회 → DB와 diff → 불일치 시 DB 보정 + `RECONCILE_MISMATCH` 경고 로그 |
| `OpenOrderReconcileJob` | 60초 | 미체결 주문 비교, 로컬 NEW 인데 거래소에 없는 주문은 단건 조회로 확정 |
| `IncomeSyncJob` | 10분 | REALIZED_PNL / COMMISSION / FUNDING_FEE 이력 수집 |
| `SymbolSyncJob` | 매일 00:05 UTC + 기동 시 | 계약 스펙(tickSize, stepSize, minNotional, maxLeverage) 동기화 |
| `FundingRateSyncJob` | 8시간(00/08/16 UTC) +1분 | 펀딩비 이력 저장 |
| `CandleBackfillJob` | 기동 시 + 1시간 | 누락 캔들 채우기 (백테스트용) |
| `DailyPnlJob` | 매일 00:10 (사용자 타임존 기준 아님, UTC) | `account_daily_pnl` 집계 |
| `ListenKeyKeepAliveJob` | 30분 | listenKey 갱신 |

---

## 6. 주문 처리 흐름

```
[주문 폼 제출] POST /api/v1/orders
   │
   ▼ OrderApiController (@Valid PlaceOrderRequest)
   ▼ OrderService.place(account, req)
   │   1. 계정 상태 확인 (status=ACTIVE)
   │   2. 심볼 스펙 로드 → 가격 tickSize, 수량 stepSize 반올림, minNotional 검증
   │   3. RiskGuard.check(ctx)  ── 실패 시 RISK_REJECTED (risk_event 기록)
   │        · 킬스위치 활성 여부
   │        · 최대 레버리지 / 최대 포지션 명목가치 / 심볼 화이트리스트
   │        · 일 손실 한도 도달 여부 / 일 주문 수 제한
   │        · 신규 진입 시 손절가(SL) 필수 정책
   │   4. clientOrderId 생성: "tv-{accountId}-{ULID}"
   │   5. futures_order INSERT (status=PENDING_SUBMIT)          ← 트랜잭션 커밋
   │   6. ExchangeClient.placeOrder()
   │        ├ 성공 → status=NEW(또는 FILLED), exchange_order_id 저장
   │        ├ 거래소 거절(4xx) → status=REJECTED, reject_reason 저장
   │        └ 타임아웃 → status=UNKNOWN → 즉시 queryOrder(clientOrderId) 로 확정
   │   7. TP/SL 동반 주문이면 STOP_MARKET / TAKE_PROFIT_MARKET (reduceOnly, closePosition) 연속 등록
   ▼
   응답 202 { orderId, clientOrderId, status }
   이후 상태 변화는 User Data Stream → /topic/orders 로 푸시
```

- 동시성: 계정+심볼 단위 Redis 분산락(`lock:order:{accountId}:{symbol}`, 3s)으로 중복 클릭/봇 중복 신호 방지.
- 멱등성: 클라이언트는 `Idempotency-Key` 헤더(UUID) 전송, 서버는 Redis에 10분 보관하여 동일 키 재요청 시 이전 응답 반환.

---

## 7. 봇(자동매매) 엔진

```
BotScheduler (봇 상태 RUNNING 목록 로드)
   └─ BotRunner (봇 1개 = 실행 컨텍스트 1개, 단일 스레드 직렬 처리)
        on KlineClosed(symbol, interval)
          1. CandleWindow 갱신 (최근 N개 캔들 메모리 유지)
          2. Strategy.evaluate(ctx) → Signal(ENTER_LONG | ENTER_SHORT | EXIT | NONE, price, sl, tp, sizePct)
          3. bot_signal INSERT
          4. mode = PAPER → PaperExchange(시뮬레이터) 로 체결
             mode = LIVE  → OrderService.place(source=BOT, botId)
          5. bot_log 기록, /topic/bots 푸시
```

- 전략 구현 방식 (2가지 병행)
  1. **규칙 기반(JSON DSL)**: 화면에서 조건 조합 (예: `EMA(20) crossAbove EMA(50) AND RSI(14) < 70`). `strategy_version.definition_json` 에 저장, 서버의 `RuleStrategyInterpreter` 가 해석.
  2. **코드 기반(Java 플러그인)**: `Strategy` 인터페이스 구현 클래스를 `@Component` 로 등록, `strategy.code_class` 로 참조. (사용자 임의 코드 업로드는 보안상 허용하지 않음)
- 동일 엔진을 백테스트에서도 사용 → 백테스트와 실거래 로직 일치 보장.
- 장애 대응: 봇 연속 오류 3회 → 상태 `ERROR`, 알림 발송. 서버 재기동 시 `RUNNING` 봇은 포지션 재조정 후 자동 재개.

## 8. 백테스트 엔진

- 입력: 전략 버전, 심볼(복수), 인터벌, 기간, 초기자본, 레버리지, 수수료(maker/taker), 슬리피지(bps), 펀딩비 반영 여부.
- 체결 모델: 시장가 = 다음 봉 시가 + 슬리피지 / 지정가 = 봉 고저 범위 터치 시 체결 / 손절·익절 = 봉 내 고저 기준(동일 봉 동시 터치 시 보수적으로 손절 우선).
- 선물 특수 처리: 펀딩비(8h 마다 포지션 명목가 × funding_rate), 청산가 계산(격리 마진 기준 유지증거금률 단계 테이블), 레버리지별 증거금.
- 실행: `backtest_job` 상태머신 `QUEUED → RUNNING → COMPLETED | FAILED | CANCELED`, 전용 Executor(동시 2개), 진행률은 `/topic/backtests` 로 푸시.
- 결과: `backtest_trade`, `backtest_equity_point`(봉 단위가 많으면 다운샘플 최대 2,000점), 요약 지표 `backtest_job.result_json`.

---

## 9. 보안

| 항목 | 방식 |
|---|---|
| 인증 | **없음** (단일 사용자 앱). 대신 서버를 `127.0.0.1` 에만 바인딩해 같은 PC 에서만 접속 가능. 외부 접속이 필요하면 `SERVER_ADDRESS` 로 변경 (이 경우 저장된 API 키로 누구나 주문할 수 있으므로 VPN/방화벽 등 네트워크 차원의 보호 필요) |
| API 키 | Secret 은 AES-256-GCM 암호화(키는 환경변수 `TV_MASTER_KEY`, DB 미저장), 화면에는 앞 4자리 + 마스킹. 등록 시 **출금 권한 키 거부**(거래소 API 권한 조회로 검증), IP 화이트리스트 사용 권장 안내 |
| 감사 | 주문/취소/레버리지 변경/키 등록·삭제/봇 시작·정지/리스크 규칙 변경 → `audit_log` |
| 헤더 | CSP(`script-src 'self' cdn 허용목록`), X-Frame-Options DENY, HSTS |
| 킬스위치 | 계정별: 모든 미체결 취소 + (옵션) 전 포지션 시장가 청산 + 봇 전체 정지 |

## 10. 설정 파일 (application.yml 예시)

```yaml
spring:
  application.name: trading_v
  threads.virtual.enabled: true            # Java 21 사용 시
  datasource:
    url: jdbc:postgresql://localhost:5432/trading_v
    username: ${DB_USER}
    password: ${DB_PASSWORD}
  jpa:
    open-in-view: false
    hibernate.ddl-auto: validate
    properties.hibernate.jdbc.batch_size: 500
  flyway.locations: classpath:db/migration
  data.redis.host: localhost
  thymeleaf.cache: false                   # dev 프로필에서만 false
server:
  port: 8083
  address: ${SERVER_ADDRESS:127.0.0.1}
  shutdown: graceful
tv:
  security.master-key: ${TV_MASTER_KEY}
  exchange.binance:
    rest-base-url: https://fapi.binance.com
    ws-base-url: wss://fstream.binance.com
    testnet: false                         # true → testnet.binancefuture.com
    recv-window: 5000
  market.broadcast.ticker-throttle-ms: 250
  backtest.max-concurrent: 2
management.endpoints.web.exposure.include: health,info,prometheus
```

프로필: `local`(Testnet 강제), `dev`, `prod`. **local/dev 에서는 `testnet=true` 가 아니면 기동 실패**하도록 `@PostConstruct` 가드를 둔다.

## 11. 배포 구성

```
[Nginx (TLS, WebSocket Upgrade, gzip)]
        │
[trading_v  (Docker, JVM, 2 vCPU / 4GB)]  ── 다중화 시 Redis Pub/Sub 로 STOMP 브로드캐스트 팬아웃
        │                       │
[PostgreSQL 16 (+ 일 1회 pg_dump, WAL 아카이브)]   [Redis 7 (AOF)]
        │
[Prometheus + Grafana + Loki]  알람: 거래소 WS 끊김 > 30s, 주문 실패율 > 5%, reconcile mismatch, JVM heap > 85%
```

- 거래소 User Data Stream 은 **한 계정당 하나의 인스턴스만** 연결해야 하므로 다중 인스턴스 시 Redis 분산락으로 리더 선출(`leader:uds:{accountId}`).
- 서버 시간 동기화(NTP) 필수 — 서명 요청 `timestamp` 오차 시 `-1021` 오류.
