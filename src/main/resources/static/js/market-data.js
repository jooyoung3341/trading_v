/* 시장 데이터 화면
 * - 요약: GET /api/v1/derivatives/{symbol}/summary (15초마다)
 * - 차트 카드 5개(가격 / 미결제약정 / 롱숏 비율 / 테이커 / 펀딩): GET .../history?period= (60초마다)
 *   카드끼리 시간축(확대·이동)과 마우스 위치(십자선)를 연동한다
 * - 비교표: GET /api/v1/derivatives/overview (60초마다, 서버 3분 캐시)
 */
(function () {
    'use strict';
    const { api, fmt } = window.TV;
    const LWC = window.LightweightCharts;

    const root = document.getElementById('mdRoot');
    if (!root) return;

    let symbol = root.dataset.symbol;
    let period = '1h';
    let overviewRows = [];
    let sortKey = 'quoteVolume24h', sortDir = -1;
    const PERIOD_SEC = { '5m': 300, '15m': 900, '1h': 3600, '4h': 14400, '1d': 86400 };
    const COLORS = { price: '#d6d9de', oi: '#f7c948', topAcc: '#ff9800', topPos: '#2962ff', global: '#ab47bc',
        buy: 'rgba(22,199,132,.75)', sell: 'rgba(234,57,67,.75)' };

    // ================================================================ 포맷
    const n = v => (v === null || v === undefined || v === '') ? null : Number(v);
    function compact(v, prefix = '') {
        v = n(v);
        if (v == null || !isFinite(v)) return '-';
        const a = Math.abs(v), sign = v < 0 ? '-' : '';
        const s = a >= 1e9 ? (a / 1e9).toFixed(2) + 'B' : a >= 1e6 ? (a / 1e6).toFixed(2) + 'M' : a >= 1e3 ? (a / 1e3).toFixed(1) + 'K' : a.toFixed(a < 10 ? 2 : 0);
        return sign + prefix + s;
    }
    function pct(v, digits = 2, plus = true) {
        v = n(v);
        if (v == null || !isFinite(v)) return '-';
        return (plus && v > 0 ? '+' : '') + v.toFixed(digits) + '%';
    }
    const signCls = v => n(v) > 0 ? 'text-long' : n(v) < 0 ? 'text-short' : '';
    const esc = s => String(s ?? '').replace(/[&<>"]/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[c]));
    const pad = x => String(x).padStart(2, '0');
    const timeOf = t => { const d = new Date(t); return `${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}`; };
    function hms(ms) {
        if (ms <= 0) return '00:00:00';
        const s = Math.floor(ms / 1000);
        return `${pad(Math.floor(s / 3600))}:${pad(Math.floor(s % 3600 / 60))}:${pad(s % 60)}`;
    }

    // ================================================================ 요약
    async function loadSummary() {
        try {
            renderSummary(await api('GET', `/api/v1/derivatives/${symbol}/summary`));
        } catch (e) {
            document.getElementById('mdSummary').innerHTML = `<div class="text-short small p-2">${esc(e.message)}</div>`;
        }
    }

    /** 롱숏 비율 카드 (비율 + 롱/숏 비중 막대) */
    function lsCard(title, hint, r) {
        const long = n(r?.longPct), short = n(r?.shortPct);
        const ratio = n(r?.ratio);
        return `<div class="md-card" title="${esc(hint)}">
            <div class="md-card-title">${title}</div>
            <div class="md-card-value ${ratio > 1 ? 'text-long' : ratio < 1 ? 'text-short' : ''}">${ratio != null ? ratio.toFixed(2) : '-'}</div>
            <div class="md-lsbar"><span class="l" style="width:${long ?? 50}%"></span><span class="s" style="width:${short ?? 50}%"></span></div>
            <div class="md-ls-sub"><span class="text-long">롱 ${long != null ? long.toFixed(1) : '-'}%</span><span class="text-short">숏 ${short != null ? short.toFixed(1) : '-'}%</span></div>
        </div>`;
    }

    function renderSummary(d) {
        const pp = Math.max(2, (String(d.lastPrice || '').split('.')[1] || '').length);
        document.getElementById('mdPrice').textContent = d.lastPrice != null ? fmt(d.lastPrice, pp) : '-';
        const ch = document.getElementById('mdChange');
        ch.textContent = pct(d.priceChange24hPct);
        ch.className = 'small ' + signCls(d.priceChange24hPct);
        document.getElementById('mdUpdated').textContent = `갱신 ${timeOf(d.time)}`;

        const ip = d.interpretation || {};
        const ipCls = { NEW_LONGS: 'md-good', SHORT_COVERING: 'md-good', NEW_SHORTS: 'md-bad', LONG_LIQUIDATION: 'md-bad' }[ip.code] || '';
        const oi = d.openInterest || {}, f = d.funding || {}, tk = d.taker || {}, bs = d.basis || {};
        const base = symbol.replace(/USDT$/, '');
        const buy = n(tk.buyVol) || 0, sell = n(tk.sellVol) || 0;
        const buyPct = buy + sell > 0 ? buy / (buy + sell) * 100 : 50;

        document.getElementById('mdSummary').innerHTML = `
            <div class="md-card md-card-interp ${ipCls}">
                <div class="md-card-title">시장 해석 (최근 1시간)</div>
                <div class="md-card-value">${esc(ip.label || '-')}</div>
                <div class="md-card-desc">${esc(ip.description || '')}</div>
                <div class="md-kv"><span>가격 <b class="${signCls(ip.priceChangePct)}">${pct(ip.priceChangePct)}</b></span><span>미결제약정 <b class="${signCls(ip.oiChangePct)}">${pct(ip.oiChangePct)}</b></span></div>
            </div>
            <div class="md-card">
                <div class="md-card-title" title="아직 청산되지 않은 선물 계약 총액">미결제약정 (OI)</div>
                <div class="md-card-value">${compact(oi.value, '$')}</div>
                <div class="md-kv"><span>수량</span><b>${compact(oi.qty)} ${esc(base)}</b></div>
                <div class="md-kv"><span>1시간</span><b class="${signCls(oi.change1hPct)}">${pct(oi.change1hPct)}</b></div>
                <div class="md-kv"><span>24시간</span><b class="${signCls(oi.change24hPct)}">${pct(oi.change24hPct)}</b></div>
            </div>
            <div class="md-card">
                <div class="md-card-title" title="${f.intervalHours || 8}시간마다 정산. 양수: 롱이 숏에게 지불">펀딩비 (${f.intervalHours || 8}h)</div>
                <div class="md-card-value ${signCls(f.ratePct)}">${f.ratePct != null ? Number(f.ratePct).toFixed(4) + '%' : '-'}</div>
                <div class="md-kv"><span>연환산</span><b>${pct(f.annualizedPct)}</b></div>
                <div class="md-kv"><span>다음 정산</span><b id="mdCountdown" data-next="${f.nextFundingTime || 0}">-</b></div>
            </div>
            ${lsCard('탑 계정 L/S', '상위 20% 트레이더 중 롱 계정 수 ÷ 숏 계정 수', d.topAccount)}
            ${lsCard('탑 포지션 L/S', '상위 20% 트레이더의 롱 포지션 규모 ÷ 숏 포지션 규모 — 고래의 실제 물량', d.topPosition)}
            ${lsCard('전체 계정 L/S', '전체 계정 기준 롱 계정 수 ÷ 숏 계정 수 — 개인 투자자 심리', d.globalAccount)}
            <div class="md-card">
                <div class="md-card-title" title="최근 5분 시장가 매수량 ÷ 매도량">테이커 (5분)</div>
                <div class="md-card-value ${n(tk.ratio) > 1 ? 'text-long' : n(tk.ratio) < 1 ? 'text-short' : ''}">${tk.ratio != null ? Number(tk.ratio).toFixed(3) : '-'}</div>
                <div class="md-lsbar"><span class="l" style="width:${buyPct}%"></span><span class="s" style="width:${100 - buyPct}%"></span></div>
                <div class="md-ls-sub"><span class="text-long">매수 ${compact(buy)}</span><span class="text-short">매도 ${compact(sell)}</span></div>
            </div>
            <div class="md-card">
                <div class="md-card-title" title="선물 가격 − 현물 지수 가격">베이시스</div>
                <div class="md-card-value ${signCls(bs.basis)}">${bs.basis != null ? Number(bs.basis).toFixed(2) : '-'}</div>
                <div class="md-kv"><span>괴리율</span><b>${pct(bs.basisRatePct, 4)}</b></div>
                <div class="md-card-desc">${n(bs.basis) >= 0 ? '프리미엄 (선물 > 현물)' : '디스카운트 (선물 < 현물)'}</div>
            </div>`;
        tickCountdown();
    }

    function tickCountdown() {
        const el = document.getElementById('mdCountdown');
        if (el) el.textContent = Number(el.dataset.next) ? hms(Number(el.dataset.next) - Date.now()) : '-';
    }

    // ================================================================ 차트 카드 (5개, 연동)
    const cards = {};   // id → { chart, series: {key: api}, main, data: {key: Map(time→value)}, head }
    let syncing = false;

    function makeChart(id, valueFormatter) {
        const card = document.querySelector(`.md-cc[data-chart="${id}"]`);
        const chart = LWC.createChart(card.querySelector('.md-cc-body'), {
            autoSize: true,
            layout: { background: { color: 'transparent' }, textColor: '#8a919c', fontSize: 11, attributionLogo: false },
            grid: { vertLines: { color: '#1c2027' }, horzLines: { color: '#1c2027' } },
            timeScale: { timeVisible: true, secondsVisible: false, borderColor: '#262b33' },
            rightPriceScale: { borderColor: '#262b33', minimumWidth: 72 },   // 카드끼리 세로 정렬
            crosshair: { mode: 0 },
            localization: valueFormatter ? { priceFormatter: valueFormatter } : {}
        });
        cards[id] = { chart, series: {}, data: {}, head: card.querySelector('.md-cc-vals') };
        return cards[id];
    }

    function addLine(c, key, color, opts = {}) {
        c.series[key] = c.chart.addSeries(LWC.LineSeries, { color, lineWidth: 2, priceLineVisible: false,
            lastValueVisible: true, crosshairMarkerVisible: true, crosshairMarkerRadius: 3, ...opts });
        c.main = c.main || c.series[key];
        return c.series[key];
    }

    function initCharts() {
        // 1) 가격
        addLine(makeChart('price'), 'price', COLORS.price);

        // 2) 미결제약정 — 축 라벨을 $6.27B 처럼 표시
        const oi = makeChart('oi', v => compact(v, '$'));
        oi.series.oi = oi.chart.addSeries(LWC.AreaSeries, {
            lineColor: COLORS.oi, topColor: 'rgba(247,201,72,.35)', bottomColor: 'rgba(247,201,72,.02)',
            lineWidth: 2, priceLineVisible: false, crosshairMarkerRadius: 3
        });
        oi.main = oi.series.oi;

        // 3) 롱숏 비율 3종 + 1.0 기준선
        const ls = makeChart('ls', v => v.toFixed(2));
        addLine(ls, 'topAcc', COLORS.topAcc);
        addLine(ls, 'topPos', COLORS.topPos);
        addLine(ls, 'global', COLORS.global);
        ls.series.topAcc.createPriceLine({ price: 1, color: '#787b86', lineWidth: 1, lineStyle: 2, axisLabelVisible: true, title: '1.0' });

        // 4) 테이커 매수(+) / 매도(−)
        const tk = makeChart('taker', v => compact(Math.abs(v)));
        tk.series.buy = tk.chart.addSeries(LWC.HistogramSeries, { color: COLORS.buy, priceLineVisible: false, lastValueVisible: false });
        tk.series.sell = tk.chart.addSeries(LWC.HistogramSeries, { color: COLORS.sell, priceLineVisible: false, lastValueVisible: false });
        tk.main = tk.series.buy;

        // 5) 펀딩비 (%)
        const fd = makeChart('funding', v => v.toFixed(4) + '%');
        fd.series.funding = fd.chart.addSeries(LWC.HistogramSeries, { priceLineVisible: false });
        fd.main = fd.series.funding;

        // 연동: 한 카드를 확대·이동하면 나머지도 같은 시간 범위로
        Object.values(cards).forEach(c => {
            c.chart.timeScale().subscribeVisibleTimeRangeChange(range => {
                if (syncing || !range) return;
                syncing = true;
                Object.values(cards).forEach(o => { if (o !== c) { try { o.chart.timeScale().setVisibleRange(range); } catch (e) { /* 데이터 없음 */ } } });
                syncing = false;
            });
            // 연동: 마우스 위치(십자선)와 카드 제목 옆 값
            c.chart.subscribeCrosshairMove(param => {
                const t = param && param.time ? param.time : null;
                Object.values(cards).forEach(o => {
                    if (o !== c) {
                        const v = t != null ? o.data.main?.get(t) : undefined;
                        if (v != null) o.chart.setCrosshairPosition(v, t, o.main);
                        else o.chart.clearCrosshairPosition();
                    }
                });
                renderHeads(t);
            });
        });
    }

    const sec = t => Math.floor(t / 1000);

    function setSeries(c, key, rows, field, { sign = 1, color } = {}) {
        const pts = rows.filter(r => r[field] != null).map(r => {
            const p = { time: sec(r.t), value: sign * Number(r[field]) };
            if (color) p.color = color(Number(r[field]));
            return p;
        });
        c.series[key].setData(pts);
        c.data[key] = new Map(pts.map(p => [p.time, p.value]));
        if (c.series[key] === c.main) c.data.main = c.data[key];
    }

    let hist = null;

    async function loadHistory() {
        const maxBars = Math.min(500, Math.floor(30 * 86400 / PERIOD_SEC[period]));
        try {
            hist = await api('GET', `/api/v1/derivatives/${symbol}/history?period=${period}&limit=${maxBars}`);
            const pp = Math.max(2, ...hist.price.slice(-20).map(r => (String(r.close).split('.')[1] || '').length));
            cards.price.series.price.applyOptions({ priceFormat: { type: 'price', precision: pp, minMove: Math.pow(10, -pp) } });
            setSeries(cards.price, 'price', hist.price, 'close');
            setSeries(cards.oi, 'oi', hist.openInterest, 'value');
            setSeries(cards.ls, 'topAcc', hist.topAccount, 'ratio');
            setSeries(cards.ls, 'topPos', hist.topPosition, 'ratio');
            setSeries(cards.ls, 'global', hist.globalAccount, 'ratio');
            setSeries(cards.taker, 'buy', hist.taker, 'buyVol');
            setSeries(cards.taker, 'sell', hist.taker, 'sellVol', { sign: -1 });
            setSeries(cards.funding, 'funding', hist.funding, 'ratePct',
                { color: v => v >= 0 ? 'rgba(22,199,132,.85)' : 'rgba(234,57,67,.85)' });
            syncing = true;
            Object.values(cards).forEach(c => c.chart.timeScale().fitContent());
            syncing = false;
            renderHeads(null);
        } catch (e) {
            window.TV.showError(e);
        }
    }

    /** 카드 제목 옆 값: 마우스 위치(t) 값, 없으면 최신 값 + 기간 변화 */
    function renderHeads(t) {
        if (!hist) return;
        const at = (c, key) => {
            const m = c.data[key];
            if (!m || !m.size) return null;
            if (t != null) return m.get(t) ?? null;
            return [...m.values()].pop();
        };
        const first = (c, key) => c.data[key]?.values().next().value;
        const span = (c, key) => {
            const a = first(c, key), b = at(c, key);
            return a && b != null ? `<span class="${signCls(b - a)}">${pct((b - a) / Math.abs(a) * 100)}</span>` : '';
        };
        const pp = Math.max(2, ...hist.price.slice(-5).map(r => (String(r.close).split('.')[1] || '').length));
        const p = at(cards.price, 'price');
        cards.price.head.innerHTML = `<b>${p != null ? fmt(p, pp) : '-'}</b>${t == null ? ` <small>기간 ${span(cards.price, 'price')}</small>` : ''}`;

        const oi = at(cards.oi, 'oi');
        cards.oi.head.innerHTML = `<b style="color:${COLORS.oi}">${compact(oi, '$')}</b>${t == null ? ` <small>기간 ${span(cards.oi, 'oi')}</small>` : ''}`;

        const v = k => { const x = at(cards.ls, k); return x != null ? x.toFixed(2) : '-'; };
        cards.ls.head.innerHTML = `<span style="color:${COLORS.topAcc}">탑 계정 <b>${v('topAcc')}</b></span>`
            + `<span style="color:${COLORS.topPos}">탑 포지션 <b>${v('topPos')}</b></span>`
            + `<span style="color:${COLORS.global}">전체 <b>${v('global')}</b></span>`;

        const b = at(cards.taker, 'buy'), s = at(cards.taker, 'sell');
        cards.taker.head.innerHTML = `<span class="text-long">매수 <b>${compact(b)}</b></span><span class="text-short">매도 <b>${compact(s != null ? -s : null)}</b></span>`
            + (b != null && s ? `<span>비율 <b>${(b / -s).toFixed(2)}</b></span>` : '');

        const f = at(cards.funding, 'funding');
        cards.funding.head.innerHTML = `<b class="${signCls(f)}">${f != null ? f.toFixed(4) + '%' : (t != null ? '정산 시점 아님' : '-')}</b>`;
    }

    // ================================================================ 코인 비교표
    async function loadOverview() {
        try {
            overviewRows = (await api('GET', '/api/v1/derivatives/overview?top=30')).rows;
            renderTable();
        } catch (e) { /* 다음 주기에 재시도 */ }
    }

    function renderTable() {
        const rows = [...overviewRows].sort((a, b) => {
            const av = sortKey === 'symbol' ? a.symbol : n(a[sortKey]) ?? -Infinity;
            const bv = sortKey === 'symbol' ? b.symbol : n(b[sortKey]) ?? -Infinity;
            return (av > bv ? 1 : av < bv ? -1 : 0) * sortDir;
        });
        const ratioCell = v => v == null ? '<td>-</td>' : `<td class="${n(v) >= 1 ? 'text-long' : 'text-short'}">${Number(v).toFixed(2)}</td>`;
        const fundingCls = v => n(v) >= 0.05 ? 'md-hot' : n(v) <= -0.05 ? 'md-cold' : signCls(v);
        document.querySelector('#mdTable tbody').innerHTML = rows.map(r => `
            <tr data-symbol="${r.symbol}" class="${r.symbol === symbol ? 'md-current' : ''}">
                <td><b>${esc(r.baseAsset)}</b></td>
                <td>${r.lastPrice != null ? fmt(r.lastPrice, r.pricePrecision) : '-'}</td>
                <td class="${signCls(r.priceChange24hPct)}">${pct(r.priceChange24hPct)}</td>
                <td>${compact(r.quoteVolume24h, '$')}</td>
                <td>${compact(r.oiValue, '$')}</td>
                <td class="${Math.abs(n(r.oiChange24hPct)) >= 10 ? 'md-hot ' : ''}${signCls(r.oiChange24hPct)}">${pct(r.oiChange24hPct)}</td>
                <td class="${fundingCls(r.fundingRatePct)}">${r.fundingRatePct != null ? Number(r.fundingRatePct).toFixed(4) + '%' : '-'}</td>
                ${ratioCell(r.topAccountRatio)}${ratioCell(r.topPositionRatio)}${ratioCell(r.globalAccountRatio)}${ratioCell(r.takerRatio)}
            </tr>`).join('') || '<tr><td colspan="11" class="text-secondary">데이터 없음</td></tr>';
        document.querySelectorAll('#mdTable th[data-sort]').forEach(th => {
            th.classList.toggle('sorted', th.dataset.sort === sortKey);
            th.dataset.dir = th.dataset.sort === sortKey ? (sortDir > 0 ? '▲' : '▼') : '';
        });
    }

    document.querySelectorAll('#mdTable th[data-sort]').forEach(th => th.addEventListener('click', () => {
        if (sortKey === th.dataset.sort) sortDir = -sortDir;
        else { sortKey = th.dataset.sort; sortDir = sortKey === 'symbol' ? 1 : -1; }
        renderTable();
    }));
    document.querySelector('#mdTable tbody').addEventListener('click', e => {
        const tr = e.target.closest('tr[data-symbol]');
        if (tr) setSymbol(tr.dataset.symbol, true);
    });

    // ================================================================ 코인/기간 전환
    function setSymbol(sym, push) {
        if (!sym || sym === symbol) return;
        symbol = sym;
        document.getElementById('symbolName').textContent = sym;
        document.getElementById('mdPrice').textContent = '-';
        document.getElementById('mdChange').textContent = '';
        symbolList?.setCurrent(sym);
        if (push) history.pushState({}, '', `/market-data/${sym}`);
        renderTable();
        loadSummary();
        loadHistory();
    }

    document.getElementById('mdPeriod').addEventListener('click', e => {
        const b = e.target.closest('[data-period]');
        if (!b || b.dataset.period === period) return;
        period = b.dataset.period;
        document.querySelectorAll('#mdPeriod .btn').forEach(x => x.classList.toggle('active', x === b));
        loadHistory();
    });

    window.addEventListener('popstate', () => {
        const sym = decodeURIComponent(location.pathname.split('/').pop() || '').toUpperCase();
        if (sym) setSymbol(sym, false);
    });

    let symbolList;
    if (window.TVSymbolList) {
        symbolList = TVSymbolList.attach({
            button: document.getElementById('symbolBtn'),
            panel: document.getElementById('symbolPanel'),
            search: document.getElementById('symbolSearch'),
            list: document.getElementById('symbolList'),
            current: symbol,
            onSelect: t => setSymbol(t.symbol, true)
        });
    }

    // ================================================================ 시작
    initCharts();
    loadSummary();
    loadHistory();
    loadOverview();
    setInterval(loadSummary, 15000);
    setInterval(loadHistory, 60000);
    setInterval(loadOverview, 60000);
    setInterval(tickCountdown, 1000);
})();
