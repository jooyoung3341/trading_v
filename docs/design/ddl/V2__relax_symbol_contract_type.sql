-- 거래소가 계약 유형을 계속 추가하므로(예: Binance TRADIFI_PERPETUAL) CHECK 제약을 제거하고 원문을 저장한다.
-- 화면/주문에서 지원 유형 필터링은 애플리케이션(FuturesSymbol)에서 처리.
ALTER TABLE symbol DROP CONSTRAINT IF EXISTS symbol_contract_type_check;
ALTER TABLE symbol ALTER COLUMN contract_type TYPE VARCHAR(30);
