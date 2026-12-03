/* 봇 상세 — 5초마다 상태/거래/로그 갱신, 차트는 15초마다 */
(function () {
    'use strict';
    const { api, showError, showToast } = window.TV;
    const root = document.getElementById('bdRoot');
    if (!root) return;
    const id = root.dataset.id;
    const $ = x => document.getElementById(x);
    const LWC = window.LightweightCharts;
    const esc = s => String(s ?? '').replace(/[&<>"]/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[c]));
    const n = v => v == null ? null : Number(v);
    const money = v => v == null ? '-' : Math.abs(n(v)) < 1 && n(v) !== 0 ? n(v).toFixed(4) : n(v).toLocaleString('en-US', { maximumFractionDigits: 2 }); // 1 미만은 소수 4자리
    const signed = v => v == null ? '-' : (n(v) > 0 ? '+' : '') + money(v);
    const cls = v => n(v) > 0 ? 'text-long' : n(v) < 0 ? 'text-short' : '';
    const px = v => v == null ? '-' : n(v).toPrecision(7).replace(/\.?0+$/, '');
    const dt = t => { const d = new Date(t); const p = x => String(x).padStart(2, '0'); return `${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`; };
    const STATUS = { RUNNING: ['실행 중', 'success'], PAUSED: ['일시정지', 'warning'], STOPPED: ['정지', 'secondary'], ERROR: ['오류', 'danger'] };
    const REASON = { SIGNAL: '신호', SL: '손절', TP: '익절', LIQUIDATION: '강제청산', MANUAL: '수동' };
    const SIG = { ENTER_LONG: '롱 진입', ENTER_SHORT: '숏 진입', EXIT_LONG: '롱 청산', EXIT_SHORT: '숏 청산' };

    let bot, chart, candles, markers, priceLines = [], lastPrice = null, chartKey = '';

    async function load() {
        try {
            bot = await api('GET', `/api/v1/bots/${id}`);
            render();
        } catch (e) { showError(e); }
    }

    function render() {
        const [label, color] = STATUS[bot.status] || [bot.status, 'secondary'];
        $('bdName').textContent = bot.name;
        $('bdStatus').innerHTML = `<span class="badge text-bg-${color}">${label}</span>`;
        $('bdMode').innerHTML = bot.mode === 'LIVE' ? '<span class="badge text-bg-danger">실거래</span>' : '<span class="badge text-bg-info">모의</span>';
        $('bdSub').textContent = `${bot.strategyName} v${bot.version} · ${bot.symbol} ${bot.interval}`
            + (bot.lastEvaluatedAt ? ` · 마지막 평가 ${dt(bot.lastEvaluatedAt)}` : '') + (bot.statusMessage ? ` · ${bot.statusMessage}` : '');

        const running = bot.status === 'RUNNING';
        $('bdActions').innerHTML = running
            ? '<button class="btn btn-sm btn-outline-warning" data-act="pause">일시정지</button><button class="btn btn-sm btn-outline-secondary" data-act="stop">정지</button>'
            : `<button class="btn btn-sm btn-success" data-act="start">${bot.status === 'PAUSED' ? '재개' : '시작'}</button>`
              + (bot.status === 'PAUSED' ? '<button class="btn btn-sm btn-outline-secondary" data-act="stop">정지</button>' : '');

        const equity = bot.mode === 'PAPER' ? n(bot.paperEquity) : n(bot.allocatedCapital) + n(bot.totalPnl);
        const ret = (equity / n(bot.allocatedCapital) - 1) * 100;
        const card = (l, v, s, c = '') => `<div class="br-metric"><div class="br-m-label">${l}</div><div class="br-m-value ${c}">${v}</div>${s ? `<div class="br-m-sub">${s}</div>` : ''}</div>`;
        const unreal = unrealized();
        $('bdMetrics').innerHTML = [
            card(bot.mode === 'PAPER' ? '가상 잔고' : '할당 자본 + 실현손익', money(equity) + ' USDT', `시작 ${money(bot.allocatedCapital)}`),
            card('누적 실현 손익', signed(bot.totalPnl), (ret >= 0 ? '+' : '') + ret.toFixed(2) + '%', cls(bot.totalPnl)),
            card('오늘 손익', signed(bot.todayPnl), bot.dailyLossLimit ? `한도 −${money(bot.dailyLossLimit)}` : '한도 없음', cls(bot.todayPnl)),
            card('거래 / 승률', `${bot.tradeCount}회`, bot.tradeCount ? `승률 ${(bot.winCount / bot.tradeCount * 100).toFixed(1)}%` : ''),
            card('미실현 손익', unreal == null ? '-' : signed(unreal), bot.position ? '현재가 기준 (수수료 제외)' : '보유 포지션 없음', cls(unreal))
        ].join('');

        const p = bot.position;
        $('bdPosition').innerHTML = p ? `
            <div class="br-kv"><span>방향</span><b class="${p.dir === 'LONG' ? 'text-long' : 'text-short'}">${p.dir === 'LONG' ? '롱' : '숏'}</b></div>
            <div class="br-kv"><span>수량</span><b>${n(p.qty).toPrecision(6)}</b></div>
            <div class="br-kv"><span>진입가</span><b>${px(p.entry)}</b></div>
            <div class="br-kv"><span>손절가</span><b class="text-short">${px(p.sl)}</b></div>
            <div class="br-kv"><span>익절가</span><b class="text-long">${px(p.tp)}</b></div>
            <div class="br-kv"><span>청산가 (추정)</span><b>${px(p.liq)}</b></div>
            <div class="br-kv"><span>진입 시각</span><b>${dt(p.entryTime)}</b></div>` : '<div class="text-secondary">보유 포지션 없음</div>';
        $('bdConfig').innerHTML = `
            <div class="br-kv"><span>전략</span><a href="/strategies/${bot.strategyId}">${esc(bot.strategyName)} v${bot.version}</a></div>
            <div class="br-kv"><span>파라미터</span><b>${Object.entries(bot.params || {}).map(([k, v]) => `${esc(k)}=${v}`).join(', ') || '-'}</b></div>
            <div class="br-kv"><span>계정</span><b>${esc(bot.accountAlias)}</b></div>
            <div class="br-kv"><span>레버리지 · 마진</span><b>${bot.leverage}x · ${bot.marginType === 'CROSS' ? '교차' : '격리'}</b></div>
            ${bot.mode === 'PAPER' ? '<div class="text-secondary mt-1">모의 모드: 수수료는 반영, 펀딩비는 미반영</div>' : ''}`;

        renderTrades();
        renderSignals();
        renderLogs();
        updateChartMarks();
    }

    function unrealized() {
        const p = bot?.position;
        if (!p || lastPrice == null) return null;
        return (p.dir === 'LONG' ? lastPrice - n(p.entry) : n(p.entry) - lastPrice) * n(p.qty);
    }

    function renderTrades() {
        $('bdTradeCnt').textContent = bot.trades.length;
        $('bdTrades').innerHTML = '<thead><tr><th>방향</th><th>진입</th><th class="text-end">진입가</th><th>청산</th><th class="text-end">청산가</th><th class="text-end">수량</th><th class="text-end">손익</th><th class="text-end">수익률</th><th>사유</th></tr></thead><tbody>'
            + (bot.trades.length ? [...bot.trades].reverse().map(t => `<tr>
                <td class="${t.direction === 'LONG' ? 'text-long' : 'text-short'}">${t.direction === 'LONG' ? '롱' : '숏'}</td>
                <td class="small">${dt(t.openedAt)}</td><td class="text-end">${px(t.entryPrice)}</td>
                <td class="small">${dt(t.closedAt)}</td><td class="text-end">${px(t.exitPrice)}</td>
                <td class="text-end">${n(t.quantity).toPrecision(4)}</td>
                <td class="text-end ${cls(t.netPnl)}">${signed(t.netPnl)}</td>
                <td class="text-end ${cls(t.returnPct)}">${n(t.returnPct).toFixed(2)}%</td>
                <td>${REASON[t.exitReason] || t.exitReason}</td></tr>`).join('') : '<tr><td colspan="9" class="text-secondary">아직 완료된 거래가 없습니다</td></tr>') + '</tbody>';
    }

    function renderSignals() {
        $('bdSignals').innerHTML = '<thead><tr><th>봉 시각</th><th>신호</th><th class="text-end">가격</th><th class="text-end">손절</th><th class="text-end">익절</th><th>결과</th><th>메모</th></tr></thead><tbody>'
            + (bot.signals.length ? bot.signals.map(s => `<tr>
                <td class="small">${dt(s.t)}</td><td>${SIG[s.type] || s.type}</td>
                <td class="text-end">${px(s.price)}</td><td class="text-end">${px(s.stopLoss)}</td><td class="text-end">${px(s.takeProfit)}</td>
                <td>${s.result === 'ORDER_PLACED' ? '<span class="text-long">체결</span>' : s.result === 'SKIPPED' ? '건너뜀' : '<span class="text-short">' + s.result + '</span>'}</td>
                <td class="small text-secondary">${esc(s.message || '')}</td></tr>`).join('') : '<tr><td colspan="7" class="text-secondary">아직 신호가 없습니다 — 봉이 마감될 때마다 조건을 확인합니다</td></tr>') + '</tbody>';
    }

    function renderLogs() {
        $('bdLogs').innerHTML = bot.logs.length ? bot.logs.map(l => `<div class="bd-log bd-log-${l.level}"><span>${dt(l.createdAt)}</span><b>${l.level}</b><span>${esc(l.message)}</span></div>`).join('')
            : '<div class="text-secondary small">로그 없음</div>';
    }

    // ------------------------------------------------------------------ 차트
    function initChart() {
        chart = LWC.createChart($('bdChart'), {
            autoSize: true, layout: { background: { color: 'transparent' }, textColor: '#8a919c', attributionLogo: false },
            grid: { vertLines: { color: '#1c2027' }, horzLines: { color: '#1c2027' } }, timeScale: { timeVisible: true }, crosshair: { mode: 0 }
        });
        candles = chart.addSeries(LWC.CandlestickSeries, { upColor: '#16c784', downColor: '#ea3943', borderVisible: false, wickUpColor: '#16c784', wickDownColor: '#ea3943' });
        markers = LWC.createSeriesMarkers(candles, []);
    }

    async function loadCandles() {
        if (!bot) return;
        try {
            const d = await api('GET', `/api/v1/market/candles?symbol=${bot.symbol}&interval=${bot.interval}&limit=300`);
            const data = d.candles.map(k => ({ time: k.t / 1000, open: +k.o, high: +k.h, low: +k.l, close: +k.c }));
            candles.setData(data);
            lastPrice = data.length ? data[data.length - 1].close : null;
            const key = bot.symbol + bot.interval;
            if (key !== chartKey) { chart.timeScale().fitContent(); chartKey = key; }
            updateChartMarks();
            render();
        } catch (e) { /* 다음 주기 */ }
    }

    function updateChartMarks() {
        if (!markers || !bot) return;
        const data = candles.data();
        if (!data.length) return;
        const first = data[0].time, step = data.length > 1 ? data[1].time - data[0].time : 60;
        const snap = t => { const s = Math.floor(t / 1000); return s < first ? null : first + Math.floor((s - first) / step) * step; };
        const m = [];
        bot.trades.forEach(t => {
            const isLong = t.direction === 'LONG', a = snap(t.openedAt), b = snap(t.closedAt);
            if (a) m.push({ time: a, position: isLong ? 'belowBar' : 'aboveBar', color: isLong ? '#16c784' : '#ea3943', shape: isLong ? 'arrowUp' : 'arrowDown' });
            if (b) m.push({ time: b, position: isLong ? 'aboveBar' : 'belowBar', color: n(t.netPnl) > 0 ? '#16c784' : '#ea3943', shape: 'circle' });
        });
        const p = bot.position;
        if (p) { const a = snap(p.entryTime); if (a) m.push({ time: a, position: p.dir === 'LONG' ? 'belowBar' : 'aboveBar', color: '#f7c948', shape: p.dir === 'LONG' ? 'arrowUp' : 'arrowDown', text: '보유' }); }
        m.sort((x, y) => x.time - y.time);
        markers.setMarkers(m);
        priceLines.forEach(l => candles.removePriceLine(l));
        priceLines = [];
        if (p) {
            const line = (price, color, title) => price != null && priceLines.push(candles.createPriceLine({ price: n(price), color, lineWidth: 1, lineStyle: 2, title }));
            line(p.entry, '#f7c948', '진입');
            line(p.sl, '#ea3943', '손절');
            line(p.tp, '#16c784', '익절');
        }
    }

    $('bdActions').addEventListener('click', async e => {
        const act = e.target.closest('[data-act]')?.dataset.act;
        if (!act) return;
        try {
            if (act === 'start') {
                if (bot.mode === 'LIVE' && !confirm('실거래 봇을 시작합니다. 거래소에 실제 주문이 나갑니다. 계속할까요?')) return;
                await api('POST', `/api/v1/bots/${id}/start`);
                showToast('봇을 시작했습니다', 'success');
            } else if (act === 'pause') {
                await api('POST', `/api/v1/bots/${id}/pause`);
            } else if (act === 'stop') {
                const close = !!bot.position && confirm('보유 포지션을 시장가로 청산하고 정지할까요?\n[취소] 를 누르면 포지션은 그대로 두고 정지합니다.');
                await api('POST', `/api/v1/bots/${id}/stop?closePosition=${close}`);
            }
            load();
        } catch (err) { showError(err); load(); }
    });

    initChart();
    load().then(loadCandles);
    setInterval(load, 5000);
    setInterval(loadCandles, 15000);
})();
