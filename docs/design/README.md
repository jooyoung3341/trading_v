# trading_v 설계 문서

> 대상 프로젝트: `trading_v` (Spring Boot 4.2.0 / Java 17 / 패키지 `com.trading.view`)
> 작성일: 2026-11-30 · 버전: v0.1 (초안)

## 1. 프로젝트 방향

| 항목 | 결정 |
|---|---|
| 프론트엔드 | **Thymeleaf** SSR + 최소한의 JS (실시간 영역만 WebSocket/JS로 갱신) |
| 주요 거래시장 | **선물(Futures)** – USDT-M 무기한(Perpetual) 계약 우선, 분기물은 확장 대상 |
| 핵심 목적 | **종합(Comprehensive)** – 시세/차트 · 수동 주문 · 포지션/리스크 관리 · 자동매매 봇 · 백테스트 · 성과분석/매매일지 · 알림 |
| 사용자/인증 | **없음** – 단일 사용자 앱. 로그인·회원가입·사용자 관리 없음. 서버는 기본 `127.0.0.1` 에만 바인딩 (2026-11-30 결정, DB 는 V3 마이그레이션으로 반영) |

## 2. 설계 전제 (변경 시 문서 전체 영향)

1. **거래소**: 1차 연동 대상은 Binance USDT-M Futures. 거래소 연동은 `ExchangeClient` 인터페이스로 추상화하여 Bybit/OKX 등을 추가 어댑터로 붙인다. (국내 KOSPI200 선물 등으로 바꾸면 `02`·`04`의 계약 스펙·증거금 항목과 `01`의 어댑터 부분만 교체)
2. **사용자 규모**: 개인 ~ 소규모 팀(수십 명) 사용. 단일 인스턴스 모듈러 모놀리스로 시작하고 수평 확장 지점은 `01` 문서에 표시.
3. **DB**: PostgreSQL 16 (캔들 테이블은 월 단위 파티션). 캐시/실시간 브로드캐스트: Redis 7.
4. **포지션 모드**: One-way / Hedge 모두 지원 (`position_side` = BOTH | LONG | SHORT).
5. **금액 정밀도**: 모든 가격/수량/금액은 `NUMERIC(36,18)` / Java `BigDecimal`. `double` 사용 금지.
6. **시간**: DB는 `TIMESTAMPTZ`(UTC) 저장, 화면은 사용자 설정 타임존(기본 Asia/Seoul)으로 표시.

## 3. 문서 구성

| # | 문서 | 내용 |
|---|---|---|
| 01 | [시스템 아키텍처](01-system-architecture.md) | 구성도, 모듈/패키지 구조, 실시간 데이터 흐름, 주문 처리 흐름, 보안, 배포 |
| 02 | [상세 화면 설계서](02-screen-design.md) | 화면 목록(ID), 메뉴 구조, 화면별 항목·이벤트·검증·연동 API |
| 03 | [화면별 와이어프레임](03-wireframes.md) | 전 화면 ASCII 와이어프레임 |
| 04 | [DB 테이블 정의서](04-db-schema.md) | ERD, 테이블/컬럼 정의, 인덱스, 코드값 |
| 04-a | DDL (Flyway) [V1](ddl/V1__init_schema.sql) · [V2](ddl/V2__relax_symbol_contract_type.sql) · [V3](ddl/V3__single_user_remove_auth.sql) | PostgreSQL DDL. V1 위에 V2(계약유형 CHECK 제거), V3(사용자/인증 제거) 순서로 적용 |
| 05 | [API 명세서](05-api-spec.md) | 페이지 라우트, REST API, WebSocket 토픽, 에러 코드 |

## 4. 식별자 규칙

- 화면 ID: `SCR-<영역>-<번호>` (예: `SCR-TRD-001`)
- API ID: `API-<영역>-<번호>` (예: `API-ORD-001`)
- 테이블: snake_case 단수형 (예: `futures_order`)
- 공통코드: UPPER_SNAKE (예: `NEW`, `PARTIALLY_FILLED`)

## 5. 개발 단계 제안 (MVP → 확장)

| 단계 | 범위 | 관련 화면 |
|---|---|---|
| Phase 1 | 거래소 API 키 등록, 심볼 동기화, 실시간 시세·차트, 수동 주문, 포지션/주문 조회 | ACC, TRD, POS |
| Phase 2 | 리스크 규칙(일손실 한도·최대 레버리지 등), 알림, 대시보드, 체결/손익 이력 | RSK, ALT, DASH, HIS |
| Phase 3 | 전략 등록, 백테스트, 페이퍼 트레이딩 봇 | STR, BT, BOT |
| Phase 4 | 실거래 봇, 성과분석, 매매일지, 시스템 상태 | BOT, ANL, JNL, SYS |
