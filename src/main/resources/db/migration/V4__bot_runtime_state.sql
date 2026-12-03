-- V4: 봇 실행 상태 저장 (페이퍼 모드 가상 잔고 / 보유 포지션)
ALTER TABLE bot ADD COLUMN paper_equity  NUMERIC(36,18);
ALTER TABLE bot ADD COLUMN position_json JSONB;

-- 봇은 기본적으로 PAPER 계정에 붙을 수 있으므로 계정 1개당 LIVE 봇 1개 제한은 유지하되,
-- 같은 계정·심볼에 PAPER 봇은 여러 개 허용 (기존 uq_bot_live_symbol 은 LIVE 만 대상이라 그대로 둠)
