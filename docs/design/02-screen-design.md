# 02. 상세 화면 설계서

## 1. 공통 사항

### 1.1 레이아웃

| 영역 | 내용 | 구현 |
|---|---|---|
| GNB (상단, 56px) | 로고 · 거래소 계정 선택 드롭다운 · 총 자산(USDT) · 미실현손익 · 킬스위치 버튼 · 알림 벨(미확인 수) · 연결 상태 | `fragments/header.html` |
| LNB (좌측, 220px / 접힘 64px) | 메뉴 트리 (1.2 참조), 현재 메뉴 하이라이트 | `fragments/sidebar.html` |
| Content | 화면 본문 | `layout:fragment="content"` |
| Toast (우하단) | 체결/알림/오류 메시지, 5초 자동 닫힘(오류는 수동) | `common.js showToast()` |
| 연결 상태 표시 (GNB 우측 점) | 녹색: STOMP 연결 / 노랑: 재연결 중 / 빨강: 끊김 (거래소 스트림 상태 포함) | `stomp-client.js` |

- 해상도 기준: 1440×900 (최소 1280). 트레이딩 터미널은 1920 대응 그리드. 모바일은 조회 화면만 반응형(주문은 데스크톱 전용).
- 테마: 다크(기본) / 라이트, `app_setting.theme`.
- 색상 규칙: **롱/매수/이익 = 녹색 `#16C784`**, **숏/매도/손실 = 적색 `#EA3943`** (설정에서 반전 가능 – 국내 관례 빨강=상승 선택 옵션 `color_scheme=KR`).
- 숫자 표시: 가격은 심볼 `price_precision`, 수량은 `qty_precision`, 금액 USDT 소수 2자리, 비율 소수 2자리 + `%`. 천단위 콤마.
- 시간 표시: `yyyy-MM-dd HH:mm:ss` (사용자 타임존).

### 1.2 메뉴 구조

```
대시보드                       SCR-DASH-001
트레이딩
 ├ 트레이딩 터미널             SCR-TRD-001
 └ 포지션/미체결               SCR-POS-001
거래 이력
 ├ 주문 이력                   SCR-HIS-001
 ├ 체결 이력                   SCR-HIS-002
 └ 손익·수수료·펀딩            SCR-HIS-003
자동매매
 ├ 전략                        SCR-STR-001 / 002
 ├ 백테스트                    SCR-BT-001 / 002 / 003
 └ 봇                          SCR-BOT-001 / 002
분석
 ├ 성과 분석                   SCR-ANL-001
 └ 매매일지                    SCR-JNL-001 / 002
리스크 관리                    SCR-RSK-001
알림                           SCR-ALT-001
설정
 ├ 거래소 계정                 SCR-ACC-001
 └ 환경설정                    SCR-SET-001
시스템 상태                    SCR-SYS-001
```

### 1.3 공통 컴포넌트

| ID | 컴포넌트 | 설명 |
|---|---|---|
| CMP-01 | 심볼 선택기 | 검색(자동완성) · 즐겨찾기 탭 · 컬럼(심볼, 현재가, 24h 변동률, 거래대금, 펀딩비). `fragments/symbol-selector.html` |
| CMP-02 | 페이지네이션 | page/size 쿼리스트링, 기본 size=20, 선택 20/50/100 |
| CMP-03 | 기간 필터 | 오늘/7일/30일/90일/직접입력(최대 1년) |
| CMP-04 | 확인 모달 | 제목·본문·확인/취소, 위험 동작은 확인 버튼 적색 + 텍스트 입력 확인 옵션 |
| CMP-05 | 손익 셀 | 값 부호에 따라 색상, `+` 기호 표시 |
| CMP-06 | 빈 상태 | 아이콘 + 안내문 + 주요 액션 버튼 |

### 1.4 공통 팝업

| ID | 팝업 | 호출 화면 | 주요 항목 | API |
|---|---|---|---|---|
| POP-001 | 심볼 선택 | TRD, BT, BOT, ALT | CMP-01 | `GET /api/v1/market/symbols` |
| POP-002 | 레버리지 조정 | TRD, POS | 슬라이더 1~maxLeverage, 프리셋(1,2,3,5,10,20,50,max), 해당 레버리지 최대 포지션 명목가 안내, 리스크 규칙 상한 초과 시 비활성 | `PUT /api/v1/accounts/{id}/symbols/{symbol}/leverage` |
| POP-003 | 마진 모드 | TRD | CROSS / ISOLATED 라디오, 포지션·미체결 존재 시 변경 불가 안내 | `PUT .../margin-type` |
| POP-004 | 포지션 TP/SL | TRD, POS | 트리거 기준(MARK/LAST), TP 가격 또는 ROE%, SL 가격 또는 ROE%, 예상 손익 | `POST /api/v1/positions/{id}/tpsl` |
| POP-005 | 주문 확인 | TRD | 심볼/방향/유형/가격/수량/명목가/필요 증거금/예상 청산가/수수료. "다시 보지 않기" (app_setting.confirm_order) | – |
| POP-006 | 킬스위치 | GNB | 옵션: 미체결 전체 취소(고정 체크) / 전 포지션 시장가 청산 / 봇 전체 정지, "STOP" 입력 확인 | `POST /api/v1/risk/kill-switch` |
| POP-007 | 포지션 종료 | TRD, POS | 시장가/지정가, 비율(25/50/75/100%) 또는 수량 | `POST /api/v1/positions/{id}/close` |

### 1.5 공통 처리 규칙

- 서버 검증 실패 시 폼 필드 하단에 `th:errors` 메시지, REST 는 `ApiResponse.error.fieldErrors` 를 필드에 매핑.
- 거래소 API 오류: 거래소 원문 코드/메시지를 `[BINANCE -2019] Margin is insufficient` 형태로 토스트 표시.
- 계정 미등록 사용자: TRD/POS/BOT(LIVE) 접근 시 `SCR-ACC-001` 로 안내 배너.
- 목록 정렬 기본: 최신순(`created_at desc`).

---

## 2. 화면 목록

> 단일 사용자 앱 — 로그인 없이 모든 화면에 바로 접근한다.

| 화면 ID | 화면명 | URL | 템플릿 | Phase |
|---|---|---|---|---|
| SCR-DASH-001 | 대시보드 | `/`, `/dashboard` | dashboard/index | 2 |
| SCR-TRD-001 | 트레이딩 터미널 | `/trade/{symbol}` | trade/terminal | 1 |
| SCR-POS-001 | 포지션/미체결 | `/positions` | position/index | 1 |
| SCR-HIS-001 | 주문 이력 | `/history/orders` | history/orders | 1 |
| SCR-HIS-002 | 체결 이력 | `/history/fills` | history/fills | 2 |
| SCR-HIS-003 | 손익·수수료·펀딩 | `/history/income` | history/income | 2 |
| SCR-STR-001 | 전략 목록 | `/strategies` | strategy/list | 3 |
| SCR-STR-002 | 전략 편집 | `/strategies/new`, `/strategies/{id}/edit` | strategy/edit | 3 |
| SCR-BT-001 | 백테스트 실행 | `/backtests/new` | backtest/form | 3 |
| SCR-BT-002 | 백테스트 결과 | `/backtests/{id}` | backtest/result | 3 |
| SCR-BT-003 | 백테스트 목록 | `/backtests` | backtest/list | 3 |
| SCR-BOT-001 | 봇 목록 | `/bots` | bot/list | 3 |
| SCR-BOT-002 | 봇 상세 | `/bots/{id}` | bot/detail | 3 |
| SCR-ANL-001 | 성과 분석 | `/analytics` | analytics/index | 4 |
| SCR-JNL-001 | 매매일지 목록 | `/journal` | journal/list | 4 |
| SCR-JNL-002 | 매매일지 작성/상세 | `/journal/new`, `/journal/{id}` | journal/edit | 4 |
| SCR-RSK-001 | 리스크 관리 | `/risk` | risk/index | 2 |
| SCR-ALT-001 | 알림 관리 | `/alerts` | alert/index | 2 |
| SCR-ACC-001 | 거래소 계정 | `/accounts` | account/exchange-accounts | 1 |
| SCR-SET-001 | 환경설정 | `/settings` | settings/index | 1 |
| SCR-SYS-001 | 시스템 상태 | `/system` | system/index | 4 |

---

## 3. 화면별 상세

### SCR-DASH-001 대시보드

| 구분 | 내용 |
|---|---|
| 목적 | 계정 상태·손익·리스크·봇 상태를 한눈에 확인 |
| Controller | `DashboardController#index` → Model: `summary`, `positions(top5)`, `bots`, `riskStatus`, `recentAlerts` |
| 실시간 | `/topic/balance`, `/topic/positions`, `/topic/bots` |

| 영역 | 항목 | 데이터/계산 | 갱신 |
|---|---|---|---|
| A. 자산 요약 카드(4) | 총 자산(Wallet+미실현) / 가용 잔고 / 미실현 손익(+ROE) / 금일 실현손익 | `balance_snapshot`, `account_daily_pnl` | 실시간 |
| B. 자산 추이 차트 | 30일 일별 자산 라인, 7D/30D/90D 토글 | `GET /api/v1/analytics/equity-curve` | 페이지 로드 |
| C. 리스크 게이지 | 일 손실 한도 사용률(%), 계정 마진 비율(유지증거금/마진잔고), 최대 레버리지 사용 | `GET /api/v1/risk/status` | 30초 + 이벤트 |
| D. 보유 포지션(상위 5) | 심볼, 방향, 수량, 진입가, 마크가, 미실현손익, 청산가, 청산까지 거리(%) | | 실시간 |
| E. 봇 상태 | 봇명, 모드(PAPER/LIVE), 상태, 금일 손익, 최근 신호 시각 | | 실시간 |
| F. 관심 종목 | 즐겨찾기 심볼 현재가/24h 변동/펀딩비/다음 펀딩까지 남은 시간 | `/topic/market.{s}.ticker` | 실시간 |
| G. 최근 알림 | 최근 10건 | | 실시간 |

| 이벤트 | 동작 |
|---|---|
| 포지션 행 클릭 | `/trade/{symbol}` 이동 |
| 봇 행 클릭 | `/bots/{id}` 이동 |
| 계정 드롭다운 변경 | `POST /api/v1/session/account` → 페이지 리로드 (선택 계정은 세션 보관) |
| 청산 거리 < 10% | D 행 적색 배경 + 경고 아이콘 |

---

### SCR-TRD-001 트레이딩 터미널 (핵심 화면)

| 구분 | 내용 |
|---|---|
| 목적 | 실시간 시세·차트 확인 및 선물 주문/포지션 관리 |
| URL | `/trade/{symbol}` (예: `/trade/BTCUSDT`), 미지정 시 `app_setting.default_symbol` |
| Controller | `TradePageController#terminal(symbol)` → Model: `symbol(계약스펙)`, `account`, `leverage`, `marginType`, `positionMode`, `availableBalance`, `riskLimits`, `favorites` |
| JS | `trade-terminal.js`, `chart.js`, `orderbook.js` |
| 구독 | `/topic/market.{symbol}.ticker`, `.depth`, `.trade`, `.kline.{interval}`, `.mark`; `/topic/orders`, `/topic/positions`, `/topic/balance` |

#### 영역 구성 (그리드)

| 영역 | 위치 | 설명 |
|---|---|---|
| A. 심볼 헤더 | 상단 전폭 | 심볼(클릭 시 POP-001), 최근가, 24h 변동/고/저/거래량(USDT), 마크가, 인덱스가, 펀딩비 / 다음 펀딩 카운트다운, 즐겨찾기 ★ |
| B. 차트 | 좌측 중앙(60%) | 인터벌(1m,3m,5m,15m,30m,1h,4h,1d), 지표(MA, EMA, BB, RSI, MACD, VOL) 토글, 포지션 진입가/청산가/TP·SL/미체결 주문 가격선, 체결 마커 |
| C. 호가창 | 우측 상단(20%) | 매도 20호가/매수 20호가, 가격·수량·누적, 그룹핑(tickSize 배수), 스프레드, 호가 클릭 시 주문 가격 입력 |
| D. 최근 체결 | 우측 하단 | 시간/가격/수량, 매수·매도 색상, 최근 50건 |
| E. 주문 패널 | 우측 전체 높이(20%) | 아래 항목 정의 참조 |
| F. 하단 탭 | 좌측 하단 | 포지션 / 미체결 주문 / 조건부(TP·SL) / 주문 이력(당일) / 체결(당일) |

#### E. 주문 패널 항목

| 항목 | 유형 | 필수 | 검증/규칙 | 설명 |
|---|---|---|---|---|
| 마진 모드 | button | | | CROSS/ISOLATED 표시, 클릭 시 POP-003 |
| 레버리지 | button | | | `20x` 표시, 클릭 시 POP-002 |
| 포지션 모드 표시 | badge | | | One-way / Hedge |
| 주문 유형 탭 | tab | Y | | 지정가(LIMIT) / 시장가(MARKET) / 스탑지정가(STOP) / 스탑시장가(STOP_MARKET) |
| 가용 잔고 | label | | | USDT, 실시간 |
| 트리거 가격 | number | 스탑 시 Y | tickSize 배수, 현재가 대비 방향 검증 | 트리거 기준 MARK/LAST 선택 |
| 가격 | number | 지정가 시 Y | tickSize 배수, 마크가 ±(거래소 가격 밴드) 이내 | `BBO`(최우선호가) 버튼 |
| 수량 | number | Y | stepSize 배수, ≥ minQty, 명목가 ≥ minNotional | 단위 토글: 코인 / USDT |
| 비율 슬라이더 | range | | 0/25/50/75/100% | 가용잔고 × 레버리지 기준 최대 수량 비율 |
| TP/SL 체크 | checkbox | | 정책 `require_stop_loss=true` 면 SL 필수 | 체크 시 TP 가격, SL 가격 입력란 노출, 트리거 기준 선택 |
| Reduce-Only | checkbox | | One-way 모드에서만 | 포지션 감소 전용 |
| Time in Force | select | | 지정가 시 | GTC / IOC / FOK / GTX(Post-only) |
| 예상 정보 | label | | | 명목가, 필요 증거금, 예상 청산가, 예상 수수료 (클라이언트 계산, 서버 재검증) |
| 매수/롱 버튼 | button(녹) | | | Hedge 모드: "롱 진입"/"롱 청산" 구분 |
| 매도/숏 버튼 | button(적) | | | |

#### F. 하단 탭 - 포지션 컬럼

심볼 · 방향(LONG/SHORT 배지) · 수량 · 명목가 · 진입가 · 마크가 · 청산가 · 마진(격리 시 증감 버튼) · 마진비율 · 미실현손익(ROE%) · TP/SL · [시장가 종료] [지정가 종료] [TP/SL] 버튼

#### F. 하단 탭 - 미체결 컬럼

시간 · 심볼 · 유형 · 방향 · 가격 · 트리거 · 수량 · 체결량 · Reduce-Only · 출처(MANUAL/BOT) · [수정] [취소], 탭 헤더 [전체 취소]

#### 이벤트

| 이벤트 | 동작 | API |
|---|---|---|
| 화면 진입 | 계약스펙/설정 SSR 렌더 → 캔들 500개 로드 → STOMP 구독 | `GET /api/v1/market/candles` |
| 심볼 변경 | `history.pushState` + 기존 구독 해제 후 재구독, 주문폼 초기화 (전체 리로드 X) | `GET /api/v1/market/symbols/{symbol}` |
| 인터벌 변경 | 캔들 재조회, kline 구독 교체, `app_setting.chart_interval` 저장 | |
| 호가 클릭 | 가격 입력란에 해당 가격 세팅 | |
| 차트 가격선 드래그 (미체결) | 주문 가격 수정 확인 모달 → 수정 | `PUT /api/v1/orders/{id}` |
| 매수/매도 클릭 | 클라이언트 검증 → (설정 시) POP-005 → 주문 | `POST /api/v1/orders` |
| 주문 응답 202 | 버튼 1초 비활성(중복 방지), 미체결 탭 행 추가(PENDING) | |
| `/topic/orders` 수신 | 상태별 행 갱신, FILLED/PARTIALLY_FILLED 토스트, 차트 체결 마커 | |
| `/topic/positions` 수신 | 포지션 행/차트 가격선 갱신 | |
| 마크가 수신 | 미실현손익/ROE 클라이언트 재계산 | |
| 주문 취소 | 행 단위 취소 | `DELETE /api/v1/orders/{id}` |
| 전체 취소 | CMP-04 확인 → 심볼 전체 취소 | `DELETE /api/v1/orders?symbol=` |
| 리스크 거절(422 RISK_REJECTED) | 오류 토스트 + 위반 규칙명 표시, "리스크 설정으로 이동" 링크 | |
| 킬스위치 활성 상태 | 주문 패널 전체 비활성 + "킬스위치 활성: 해제는 리스크 관리 화면에서" 배너 | |
| STOMP 끊김 | 상단 경고 배너, 재연결 시 REST 로 포지션/미체결 재조회(스냅샷 동기화) | `GET /api/v1/positions`, `GET /api/v1/orders/open` |

#### 클라이언트 계산식 (서버 `FuturesCalculator` 와 동일 로직)

```
명목가(Notional)       = 가격 × 수량
초기증거금(IM)          = 명목가 / 레버리지
예상수수료             = 명목가 × (taker | maker 수수료율)
미실현손익(LONG)        = (마크가 − 진입가) × 수량
미실현손익(SHORT)       = (진입가 − 마크가) × 수량
ROE(%)                = 미실현손익 / 초기증거금 × 100
청산가(격리, LONG)     ≈ 진입가 × (1 − 1/레버리지 + 유지증거금률)
청산가(격리, SHORT)    ≈ 진입가 × (1 + 1/레버리지 − 유지증거금률)
```
> 청산가 정확값은 거래소 응답 `liquidationPrice` 를 표시하고, 클라이언트 값은 주문 전 "예상" 용도로만 사용. 유지증거금률은 `symbol_leverage_bracket` 테이블의 명목가 구간별 값 사용.

---

### SCR-POS-001 포지션/미체결

| 구분 | 내용 |
|---|---|
| 목적 | 전 심볼 포지션과 미체결 주문 통합 관리 |
| Controller | `PositionPageController#index` |

| 영역 | 내용 |
|---|---|
| A. 요약 바 | 포지션 수, 총 명목가, 총 미실현손익, 계정 마진 비율, 롱/숏 노출 비율 막대 |
| B. 포지션 테이블 | SCR-TRD-001 F 포지션 컬럼 + 진입 시각, 보유 시간, 출처(MANUAL/BOT명), 누적 펀딩비 |
| C. 미체결 주문 테이블 | 필터: 심볼, 유형(일반/조건부), 출처 |
| D. 일괄 액션 | 선택 포지션 시장가 종료, 선택 주문 취소 |

| 이벤트 | 동작 | API |
|---|---|---|
| 정렬 | 미실현손익/명목가/청산거리 정렬 (클라이언트) | |
| 일괄 종료 | CMP-04 확인 (종료 대상 목록 표시) | `POST /api/v1/positions/close-batch` |
| 격리마진 증감 | 금액 입력 모달 | `POST /api/v1/positions/{id}/margin` |
| 심볼 클릭 | `/trade/{symbol}` | |

---

### SCR-HIS-001 주문 이력

| 검색조건 | 유형 | 기본값 |
|---|---|---|
| 기간 | CMP-03 | 7일 |
| 심볼 | select(검색) | 전체 |
| 방향 | select | 전체/BUY/SELL |
| 상태 | multi-select | 전체 |
| 유형 | select | 전체 |
| 출처 | select | 전체/MANUAL/BOT/SYSTEM |

목록 컬럼: 주문시각 · 심볼 · 유형 · 방향 · 포지션측 · 가격 · 평균체결가 · 수량 · 체결량 · 상태 · Reduce-Only · 출처 · 거절사유(툴팁)
행 클릭 → 우측 드로어: 주문 상세 + 체결 목록 + 상태 변경 타임라인(`order_event`).
버튼: [CSV 다운로드] → `GET /api/v1/orders/export?...` (최대 10,000행).
조회 방식: 검색 폼 GET 제출 → SSR 목록 (`/history/orders?from=&to=&symbol=&page=`), htmx `hx-get` 으로 테이블만 부분 교체.

### SCR-HIS-002 체결 이력

검색조건: 기간, 심볼, 방향. 컬럼: 체결시각 · 심볼 · 방향 · 가격 · 수량 · 체결금액 · 수수료(자산) · Maker/Taker · 실현손익 · 주문ID. 하단 합계(체결금액, 수수료, 실현손익).

### SCR-HIS-003 손익·수수료·펀딩

| 영역 | 내용 |
|---|---|
| 탭 | 실현손익(REALIZED_PNL) / 수수료(COMMISSION) / 펀딩비(FUNDING_FEE) / 전체 |
| 요약 | 기간 합계: 실현손익, 수수료, 펀딩 수취/지불, 순손익 |
| 차트 | 일별 누적 막대(손익·수수료·펀딩 스택) |
| 목록 | 시각 · 유형 · 심볼 · 금액 · 자산 · 거래소 tranId |

---

### SCR-STR-001 전략 목록

컬럼: 전략명 · 유형(RULE/CODE) · 최신 버전 · 대상 인터벌 · 최근 백테스트 수익률/MDD · 사용 중 봇 수 · 수정일
버튼: [새 전략] [복제] [삭제(사용 중 봇 있으면 비활성)] [백테스트]

### SCR-STR-002 전략 편집

| 영역 | 항목 | 유형 | 필수 | 검증 |
|---|---|---|---|---|
| 기본 정보 | 전략명 | text | Y | 2~50자, 사용자 내 중복 불가 |
| | 설명 | textarea | N | 1000자 |
| | 유형 | radio | Y | RULE / CODE |
| | 코드 전략 클래스 | select | CODE 시 Y | 서버 등록 전략 목록 (`GET /api/v1/strategies/code-classes`) |
| | 기본 인터벌 | select | Y | |
| 파라미터 | 이름/타입/기본값/최소/최대 | 동적 행 | | 숫자 범위 검증, 최적화 대상 체크 |
| 진입 조건(롱) | 조건 빌더 | | RULE 시 롱/숏 중 1개 이상 | 좌항(지표+파라미터) · 연산자(>, <, crossAbove, crossBelow) · 우항(지표/상수), AND/OR 그룹 |
| 진입 조건(숏) | 조건 빌더 | | | |
| 청산 조건 | 조건 빌더 + 고정 | | | 반대 신호 청산 / 조건 청산 |
| 손절/익절 | SL 방식 | select | Y | 고정%, ATR 배수, 직전 스윙 |
| | TP 방식 | select | N | 고정%, R배수, 트레일링% |
| 포지션 사이징 | 방식 | select | Y | 고정 수량 / 자본 % / 리스크 % (SL 기준 손실액 = 자본 × r%) |
| 미리보기 | JSON 정의 | readonly code | | 조건 빌더 → `definition_json` 실시간 반영 |

| 이벤트 | 동작 | API |
|---|---|---|
| 저장 | 검증 후 새 버전 생성(기존 버전 불변) | `POST /api/v1/strategies/{id}/versions` |
| 검증 | 최근 500봉으로 신호 수 미리보기(차트에 신호 마커) | `POST /api/v1/strategies/validate` |
| 백테스트 실행 | 저장 후 `/backtests/new?strategyVersionId=` | |

`definition_json` 스키마는 04 문서 §5 참조.

---

### SCR-BT-001 백테스트 실행

| 항목 | 유형 | 필수 | 검증 |
|---|---|---|---|
| 전략/버전 | select | Y | |
| 파라미터 값 | 동적 | Y | 정의된 범위 내 |
| 심볼 | multi-select(최대 10) | Y | |
| 인터벌 | select | Y | |
| 기간 | date range | Y | 최대 3년, 1m 인터벌은 최대 90일 |
| 초기 자본(USDT) | number | Y | 100 ~ 10,000,000 |
| 레버리지 | number | Y | 1 ~ 125 |
| 마진 모드 | radio | Y | ISOLATED / CROSS |
| 수수료 maker/taker(%) | number | Y | 기본 0.02 / 0.05 |
| 슬리피지(bps) | number | Y | 기본 2 |
| 펀딩비 반영 | checkbox | | 기본 ON |
| 파라미터 최적화 | checkbox | | ON 시 그리드 범위/스텝 입력, 조합 최대 500 |

이벤트: [실행] → `POST /api/v1/backtests` → 202 → `/backtests/{id}` 이동(진행률 표시). 캔들 데이터 부족 시 "데이터 수집 후 실행" 안내 + 자동 백필 요청.

### SCR-BT-002 백테스트 결과

| 영역 | 내용 |
|---|---|
| A. 진행 상태 | QUEUED/RUNNING 시 진행률 바(`/topic/backtests`), [취소] |
| B. 요약 지표 | 총수익률, CAGR, MDD, Sharpe, Sortino, 승률, Profit Factor, 평균 손익비, 총 거래수, 평균 보유시간, 총 수수료, 총 펀딩비, 최대 연속 손실, 청산 횟수 |
| C. 자산 곡선 | 전략 equity vs Buy&Hold, 하단 Drawdown 영역 차트 |
| D. 가격 차트 | 캔들 + 진입/청산 마커 (거래 클릭 시 해당 구간 이동) |
| E. 월별 수익률 히트맵 | 연 × 월 |
| F. 거래 목록 | 진입/청산 시각, 방향, 진입가, 청산가, 수량, 손익, 수익률, 청산 사유(SIGNAL/SL/TP/LIQUIDATION) |
| G. 최적화 결과 | (최적화 시) 파라미터 조합별 수익률/MDD/Sharpe 테이블, 정렬 |
| H. 실행 조건 | 입력값 전체 표시 |

버튼: [이 설정으로 봇 생성] → `/bots?create&backtestId=`, [재실행], [CSV(거래목록)].

### SCR-BT-003 백테스트 목록

컬럼: 실행일 · 전략(버전) · 심볼 · 인터벌 · 기간 · 상태 · 수익률 · MDD · Sharpe. 체크박스 2~4개 선택 → [비교] (자산 곡선 중첩 + 지표 비교표, `/backtests/compare?ids=`).

---

### SCR-BOT-001 봇 목록

| 영역 | 내용 |
|---|---|
| 목록 | 봇명 · 전략(버전) · 심볼 · 인터벌 · 모드(PAPER/LIVE) · 상태(STOPPED/RUNNING/PAUSED/ERROR) · 할당 자본 · 누적 손익 · 금일 손익 · 현재 포지션 · 시작일 |
| 행 액션 | [시작] [일시정지] [정지] [상세] |
| 생성 모달 | 봇명, 거래소 계정, 전략 버전, 파라미터, 심볼, 인터벌, 모드, 할당 자본(USDT), 레버리지, 마진모드, 최대 동시 포지션, 봇 일손실 한도 |

| 규칙 | 내용 |
|---|---|
| LIVE 시작 | "실제 자금으로 거래됩니다" 확인 모달, 해당 전략 버전 백테스트 이력 없으면 경고 |
| 동일 계정·심볼 | RUNNING LIVE 봇 1개만 허용(포지션 충돌 방지), 수동 주문과 공존 시 경고 배지 |
| 정지 옵션 | 정지 시 "보유 포지션 유지 / 시장가 청산" 선택 |

### SCR-BOT-002 봇 상세

| 영역 | 내용 |
|---|---|
| A. 헤더 | 봇명, 상태, 모드, 가동시간, [시작/정지/일시정지], [설정 수정](정지 상태에서만) |
| B. 성과 카드 | 누적 손익, 수익률, MDD, 승률, 거래수, 금일 손익 |
| C. 차트 | 캔들 + 봇 신호/체결 마커 + 현재 포지션 라인 |
| D. 자산 곡선 | 봇 할당 자본 기준 |
| E. 탭 | 신호(bot_signal) / 주문 / 거래(라운드트립) / 로그(INFO/WARN/ERROR 필터, 실시간 tail) |
| F. 설정 | 파라미터 및 리스크 설정 readonly |

---

### SCR-ANL-001 성과 분석

| 영역 | 내용 |
|---|---|
| 필터 | 계정, 기간(CMP-03), 출처(전체/수동/봇별), 심볼 |
| A. KPI | 순손익, 수익률, MDD, Sharpe, 승률, Profit Factor, 기대값(거래당), 평균 보유시간, 총 수수료, 순 펀딩 |
| B. 자산 곡선 + Drawdown | 일별 |
| C. 일별 손익 캘린더 | 월 달력, 셀 색 농도 = 손익 크기 |
| D. 심볼별 성과 | 심볼 · 거래수 · 승률 · 순손익 · 수수료 (막대 차트 + 표) |
| E. 롱/숏 비교 | 방향별 거래수, 승률, 손익 |
| F. 시간대/요일별 손익 | 히트맵 (요일 × 시간) |
| G. 보유시간 분포 | 히스토그램 (손익 색 구분) |

API: `GET /api/v1/analytics/summary`, `/equity-curve`, `/daily-pnl`, `/by-symbol`, `/by-hour`. 모두 `round_trip`(포지션 라운드트립) 테이블 기반.

### SCR-JNL-001 매매일지 목록

카드/표 전환. 항목: 날짜 · 심볼 · 방향 · 손익 · 태그 · 감정 점수 · 계획 준수 여부 · 제목. 필터: 기간, 태그, 손익 구분(이익/손실), 계획 준수.
버튼: [새 일지], 미작성 라운드트립 알림("일지 미작성 거래 N건") → 클릭 시 선택하여 작성.

### SCR-JNL-002 매매일지 작성/상세

| 항목 | 유형 | 필수 | 설명 |
|---|---|---|---|
| 연결 거래 | select | N | `round_trip` 선택 → 심볼/방향/진입·청산/손익 자동 채움 + 미니 차트 |
| 제목 | text | Y | 100자 |
| 진입 근거 | textarea | N | |
| 청산 근거 | textarea | N | |
| 계획 준수 | toggle | N | |
| 감정 점수 | 1~5 | N | |
| 실수 유형 | multi-select | N | 조기청산, 손절미준수, 과레버리지, FOMO, 복수매매 등 (코드) |
| 태그 | tag input | N | 사용자 정의, 자동완성 |
| 스크린샷 | file(이미지 5개, 각 5MB) | N | |
| 교훈 | textarea | N | |

---

### SCR-RSK-001 리스크 관리

| 영역 | 항목 | 유형 | 기본값 | 설명 |
|---|---|---|---|---|
| A. 현재 상태 | 일 손실 사용률, 금일 주문 수, 계정 마진비율, 최대 레버리지 사용, 킬스위치 상태 | 게이지 | | 실시간 |
| B. 계정 한도 | 일 최대 손실(USDT 또는 자본 %) | number | 자본 5% | 도달 시 신규 진입 차단 (+옵션: 전 포지션 청산) |
| | 주간 최대 손실 | number | 미설정 | |
| | 최대 레버리지 | number | 20 | 레버리지 변경/주문 시 검증 |
| | 최대 총 명목가(USDT) | number | 자본 × 5 | |
| | 심볼당 최대 명목가 | number | 미설정 | |
| | 최대 동시 포지션 수 | number | 5 | |
| | 일 최대 주문 수 | number | 200 | |
| | 신규 진입 시 SL 필수 | toggle | OFF | |
| | 1회 주문 최대 리스크(자본 %) | number | 2% | SL 필수 ON 시 (진입가-SL)×수량 ≤ 자본×% 검증 |
| | 허용 심볼 화이트리스트 | multi-select | 전체 | |
| C. 청산 보호 | 청산가 근접 경고 거리(%) | number | 10% | 알림 발송 |
| | 자동 축소 거리(%) | number | 미설정 | 도달 시 포지션 50% 자동 감소 |
| D. 쿨다운 | 연속 손실 N회 시 M분 진입 차단 | number×2 | 3회/60분 | |
| E. 킬스위치 | [킬스위치 활성화] / [해제] | button | | 활성화는 즉시, 해제는 활성화 후 최소 30분 경과해야 가능(충동적 재진입 방지) |
| F. 리스크 이벤트 이력 | 시각 · 규칙 · 내용 · 조치(REJECT/WARN/CLOSE) | table | | |

저장: `PUT /api/v1/risk/rules` (audit_log 기록, 규칙 완화 변경은 다음 UTC 일자부터 적용 옵션 `apply_next_day` – 감정적 한도 해제 방지).

---

### SCR-ALT-001 알림 관리

| 영역 | 내용 |
|---|---|
| A. 알림 규칙 목록 | 유형 · 대상 · 조건 · 채널 · 반복 · 활성 토글 · 최근 발동 |
| B. 규칙 생성 모달 | 아래 표 |
| C. 알림 수신함 | 전체 알림 이벤트, 읽음 처리, 필터(유형) |
| D. 채널 설정 | Telegram 연결(봇 토큰 X, 시스템 봇에 `/start {연결코드}`), 이메일, 웹 푸시 |

| 알림 유형(alert_type) | 조건 입력 |
|---|---|
| PRICE | 심볼, 기준(LAST/MARK), 연산(≥, ≤, 상향돌파, 하향돌파), 가격 |
| PRICE_CHANGE | 심볼, N분 내 ±X% 변동 |
| FUNDING_RATE | 심볼, 펀딩비 절대값 ≥ X% |
| LIQUIDATION_RISK | (포지션 공통) 청산 거리 ≤ X% |
| PNL | 미실현손익 ≤ −X USDT 또는 ≥ +X |
| ORDER_FILLED | 체결 시 (기본 ON) |
| BOT_STATUS | 봇 상태 변경/오류 |
| RISK_EVENT | 리스크 규칙 위반 |

반복: 1회 / 매번(최소 간격 N분).

---

### SCR-ACC-001 거래소 계정

| 영역 | 내용 |
|---|---|
| 목록 | 별칭 · 거래소 · 환경(MAINNET/TESTNET) · API Key(마스킹 `abcd****wxyz`) · 권한(읽기/선물거래) · 상태(ACTIVE/INVALID/DISABLED) · 포지션 모드 · 최근 동기화 · [테스트] [수정] [삭제] |
| 등록 모달 | 별칭(필수), 거래소(select), 환경(radio), API Key(필수), Secret(필수, password) |

| 이벤트 | 동작 | API |
|---|---|---|
| 등록 | 서버가 거래소 계정 조회로 키 유효성 + 권한 검증 (출금 권한 → 거절 `API_KEY_WITHDRAW_ENABLED`) → 암호화 저장 → 포지션 모드/잔고 초기 동기화 | `POST /api/v1/accounts` |
| 연결 테스트 | 잔고 조회 + 지연시간(ms) 표시 | `POST /api/v1/accounts/{id}/test` |
| 포지션 모드 변경 | One-way ↔ Hedge (포지션/미체결 없을 때만) | `PUT /api/v1/accounts/{id}/position-mode` |
| 삭제 | RUNNING 봇 있으면 불가, CMP-04 확인 | `DELETE /api/v1/accounts/{id}` |

### SCR-SET-001 환경설정

| 탭 | 항목 |
|---|---|
| 화면 | 테마, 색상 체계(GLOBAL/KR), 타임존, 언어(ko/en), 기본 심볼, 기본 차트 인터벌 |
| 주문 | 주문 확인 팝업 사용, 기본 주문 유형, 기본 수량 단위(코인/USDT), 기본 TIF, 기본 TP/SL 트리거 기준 |
| 즐겨찾기 | 심볼 즐겨찾기 정렬/삭제 |

### SCR-SYS-001 시스템 상태

거래소 REST 지연(p50/p95)·레이트리밋 사용률, Market/User 스트림 연결 상태(계정별), 구독 심볼 수, 브라우저(STOMP) 연결 수, 스케줄 작업 최근 실행/결과, 실행 중 봇/백테스트 수, reconcile mismatch 최근 목록.
