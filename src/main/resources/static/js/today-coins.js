/* 오늘의 코인 — GET /api/v1/today-coins (서버 10초 캐시), 15초마다 갱신
 * - BTC·ETH 는 정렬과 관계없이 항상 맨 위 고정
 * - 탭(거래대금/종합 HOT/상승률/하락률/변동폭) 또는 열 제목 클릭으로 정렬
 */
(function () {
    'use strict';
    const { api, showError, showToast, fmt } = window.TV;
    const $ = id => document.getElementById(id);
    const REFRESH_MS = 15000;

    let data = null;
    let sortKey = 'volumeKrw', sortDir = 'desc';

    const esc = s => String(s ?? '').replace(/[&<>"]/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[c]));
    const signCls = v => v > 0 ? 'text-long' : v < 0 ? 'text-short' : '';
    const pct = (v, d = 2) => v == null ? '-' : `${v > 0 ? '+' : ''}${v.toFixed(d)}%`;
    const hhmmss = t => { const d = new Date(t); return [d.getHours(), d.getMinutes(), d.getSeconds()].map(x => String(x).padStart(2, '0')).join(':'); };

    /** 원화 금액: 1조 이상 "13.1조" (100조 이상은 정수), 그 아래 "6,867억" */
    function krw(v) {
        if (v == null) return '-';
        if (v >= 1e14) return Math.round(v / 1e12).toLocaleString() + '조';
        if (v >= 1e12) return (v / 1e12).toFixed(1) + '조';
        if (v >= 1e8) return Math.round(v / 1e8).toLocaleString() + '억';
        return Math.round(v).toLocaleString() + '원';
    }
    /** 가격: 심볼 자릿수로 표시하되 끝의 0 은 제거 (최소 소수 2자리) */
    function price(v, digits) {
        const s = fmt(v, digits);
        if (!s.includes(".")) return s;
        const [i, d] = s.split(".");
        const t = d.replace(/0+$/, "");
        return i + "." + (t.length >= 2 ? t : d.slice(0, 2));
    }
    function usd(v) {
        if (v == null) return '';
        if (v >= 1e9) return '$' + (v / 1e9).toFixed(2) + 'B';
        if (v >= 1e6) return '$' + (v / 1e6).toFixed(1) + 'M';
        return '$' + Math.round(v).toLocaleString();
    }

    // ------------------------------------------------------------------ 요약
    function renderSummary() {
        const s = data.summary;
        $('tcCount').textContent = `${s.count}개`;
        $('tcUpDown').innerHTML = `<span class="text-long">${s.up}</span> <span class="text-secondary">/</span> <span class="text-short">${s.down}</span>`;
        const total = Math.max(1, s.up + s.down);
        $('tcUpBar').style.width = (s.up / total * 100) + '%';
        $('tcDownBar').style.width = (s.down / total * 100) + '%';
        $('tcAvg').textContent = pct(s.weightedChangePct);
        $('tcAvg').className = 'tc-sum-value ' + signCls(s.weightedChangePct);
        $('tcVol').textContent = krw(s.volumeKrw);
        $('tcVolUsd').textContent = usd(s.volumeUsdt);
        $('tcFx').textContent = `1 USDT = ${Math.round(data.usdtKrw).toLocaleString()}원`;
        $('tcMcapTime').textContent = `시가총액 갱신 ${hhmmss(data.mcapTime)} · 30분 주기`;
        $('tcUpdated').textContent = `${hhmmss(data.time)} 갱신`;
    }

    function renderDominance() {
        const d = data.dominance || {};
        if (d.btc == null) { $('tcDom').innerHTML = '<div class="text-secondary small">도미넌스 데이터 없음</div>'; return; }
        const delta = v => v == null ? '' : `<span class="${signCls(v)}">24h ${v > 0 ? '+' : ''}${v.toFixed(2)}%p</span>`;
        const card = (color, label, value, sub) => `<div class="tc-dom-item">
            <div class="tc-dom-label">${color ? `<i style="background:${color}"></i>` : ''}${label}</div>
            <div class="tc-dom-value">${value}</div><div class="tc-dom-sub">${sub}</div></div>`;
        $('tcDom').innerHTML =
            card('#f7931a', 'BTC 도미넌스', d.btc.toFixed(2) + '%', delta(d.btcChange)) +
            card('#7b88ff', 'ETH 도미넌스', d.eth.toFixed(2) + '%', delta(d.ethChange)) +
            card('#26c6b0', '알트코인 도미넌스', d.alt.toFixed(2) + '%',
                delta(d.altChange) + ` <span class="text-secondary">· 스테이블 제외 ${d.altExStable.toFixed(2)}%</span>`) +
            card(null, '전체 시가총액', krw(d.totalKrw),
                d.totalChangePct == null ? '' : `<span class="${signCls(d.totalChangePct)}">24h ${pct(d.totalChangePct)} (달러 기준)</span>`);
        $('tcDomBar').innerHTML = [['#f7931a', d.btc], ['#7b88ff', d.eth], ['#26c6b0', d.altExStable], ['#5d6470', d.stable]]
            .map(([c, w]) => `<span style="background:${c};width:${Math.max(0, w)}%"></span>`).join('');
        $('tcDomTime').textContent = `CoinGecko · ${hhmmss(data.mcapTime)} 갱신`;
    }

    // ------------------------------------------------------------------ 목록
    function spark(values) {
        if (!values || values.length < 2) return '<span class="text-secondary small">-</span>';
        const w = 110, h = 30, min = Math.min(...values), max = Math.max(...values), span = max - min || 1;
        const pts = values.map((v, i) => [i / (values.length - 1) * w, h - 2 - (v - min) / span * (h - 4)]);
        const up = values[values.length - 1] >= values[0];
        const color = up ? 'var(--tv-long)' : 'var(--tv-short)';
        const line = pts.map(p => p[0].toFixed(1) + ',' + p[1].toFixed(1)).join(' ');
        return `<svg class="tc-spark" width="${w}" height="${h}" viewBox="0 0 ${w} ${h}">
            <polygon points="0,${h} ${line} ${w},${h}" fill="${color}" opacity=".15"/>
            <polyline points="${line}" fill="none" stroke="${color}" stroke-width="1.5"/></svg>`;
    }

    const TAG_CLS = { base: 'tc-tag-base', up: 'tc-tag-up', down: 'tc-tag-down', warn: 'tc-tag-warn', info: '' };

    function row(c, rank) {
        const hotW = Math.max(0, Math.min(100, c.hot));
        return `<tr class="${c.pinned ? 'tc-pinned' : ''}" data-symbol="${esc(c.symbol)}">
            <td class="tc-rank">${c.pinned ? '<span title="고정">📌</span>' : rank}</td>
            <td class="tc-coin"><a href="/trade/${encodeURIComponent(c.symbol)}" class="tc-sym">${esc(c.asset || c.base)}</a>
                <button type="button" class="tc-icon js-copy" title="심볼 복사 (${esc(c.symbol)})">⧉</button>
                <span class="tc-name">${esc(c.name)}</span></td>
            <td>${spark(c.spark)}</td>
            <td class="text-end">${price(c.price, c.pricePrecision)}</td>
            <td class="text-end ${signCls(c.changePct)}">${pct(c.changePct)}</td>
            <td class="text-end">${c.rangePct.toFixed(1)}%</td>
            <td class="text-end">${krw(c.volumeKrw)}</td>
            <td class="text-end">${krw(c.mcapKrw)} <span class="text-secondary small">#${c.mcapRank}</span></td>
            <td class="text-end">${c.turnoverPct.toFixed(1)}%</td>
            <td class="text-end ${signCls(c.fundingPct)}">${c.fundingPct == null ? '-' : pct(c.fundingPct, 4)}</td>
            <td class="text-end ${signCls(c.oi24hPct)}">${c.oi24hPct == null ? '-' : pct(c.oi24hPct)}</td>
            <td><div class="tc-hot"><b>${c.hot}</b><span class="tc-hotbar"><i style="width:${hotW}%"></i></span></div></td>
            <td class="tc-tags">${(c.tags || []).map(([k, t]) => `<span class="tc-tag ${TAG_CLS[k] || ''}">${esc(t)}</span>`).join('')}</td>
        </tr>`;
    }

    function sorted(list) {
        const k = sortKey, m = sortDir === 'asc' ? 1 : -1;
        return [...list].sort((a, b) => {
            const av = a[k], bv = b[k];
            if (k === 'base') return av.localeCompare(bv) * m;
            if (av == null && bv == null) return 0;
            if (av == null) return 1;           // 값 없는 행은 항상 아래
            if (bv == null) return -1;
            return (av - bv) * m;
        });
    }

    function renderTable() {
        const rows = data.pinned.map(c => row(c, '')).join('') + sorted(data.coins).map((c, i) => row(c, i + 1)).join('');
        document.querySelector('#tcTable tbody').innerHTML = rows
            || '<tr><td colspan="13" class="text-secondary py-4 text-center">대상 코인이 없습니다</td></tr>';
        document.querySelectorAll('#tcTable th[data-col]').forEach(th => {
            th.classList.toggle('sorted', th.dataset.col === sortKey);
            th.dataset.dir = th.dataset.col === sortKey ? (sortDir === 'asc' ? '▲' : '▼') : '';
        });
        document.querySelectorAll('#tcTabs [data-sort]').forEach(b => b.classList.toggle('active',
            b.dataset.sort === sortKey && (b.dataset.dir || 'desc') === sortDir));
    }

    function render() {
        renderSummary();
        renderDominance();
        renderTable();
    }

    // ------------------------------------------------------------------ 이벤트
    $('tcTabs').addEventListener('click', e => {
        const b = e.target.closest('[data-sort]');
        if (!b) return;
        sortKey = b.dataset.sort;
        sortDir = b.dataset.dir || 'desc';
        if (data) renderTable();
    });
    document.querySelector('#tcTable thead').addEventListener('click', e => {
        const th = e.target.closest('th[data-col]');
        if (!th) return;
        if (sortKey === th.dataset.col) sortDir = sortDir === 'asc' ? 'desc' : 'asc';
        else { sortKey = th.dataset.col; sortDir = sortKey === 'base' ? 'asc' : 'desc'; }
        if (data) renderTable();
    });
    document.querySelector('#tcTable tbody').addEventListener('click', async e => {
        const btn = e.target.closest('.js-copy');
        if (btn) {
            const sym = btn.closest('tr').dataset.symbol;
            try { await navigator.clipboard.writeText(sym); showToast(`${sym} 복사됨`); } catch (err) { /* 클립보드 권한 없음 */ }
            return;
        }
        const tr = e.target.closest('tr[data-symbol]');
        if (tr && !e.target.closest('a')) location.href = '/trade/' + encodeURIComponent(tr.dataset.symbol);
    });

    async function load() {
        try {
            data = await api('GET', '/api/v1/today-coins');
            render();
        } catch (e) {
            if (!data) document.querySelector('#tcTable tbody').innerHTML =
                `<tr><td colspan="13" class="text-danger py-4 text-center">${esc(e.message || '불러오지 못했습니다')}</td></tr>`;
            else showError(e);
        }
    }

    load();
    setInterval(() => { if (!document.hidden) load(); }, REFRESH_MS);
})();
