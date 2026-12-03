/* 차트 상단 코인 목록 (심볼 선택기)
 * - GET /api/v1/market/tickers : 무기한 선물 심볼 + 24h 현재가/등락률/거래대금 (거래대금 내림차순)
 * - 검색(심볼/기초자산), 컬럼 클릭 정렬, ↑↓ 이동 · Enter 선택 · Esc 닫기
 * - 목록이 열려 있는 동안 5초마다 시세 갱신
 */
(function (global) {
    'use strict';

    const REFRESH_MS = 5000;

    function attach(opts) {
        const { button, panel, search, list, onSelect } = opts;
        const { api, fmt } = global.TV;

        let tickers = [];
        let filtered = [];
        let current = opts.current;
        let sortKey = 'quoteVolume';
        let sortDir = -1;
        let active = 0;        // 키보드 커서 위치
        let timer = null;
        let onTicker = () => {};

        async function fetchTickers() {
            try {
                tickers = await api('GET', '/api/v1/market/tickers?quoteAsset=USDT');
                const mine = tickers.find(t => t.symbol === current);
                if (mine) onTicker(mine);
                if (!panel.hidden) render();
            } catch (e) { /* 다음 주기에 재시도 */ }
        }

        function compactVolume(v) {
            const n = Number(v);
            if (!isFinite(n)) return '-';
            if (n >= 1e9) return (n / 1e9).toFixed(2) + 'B';
            if (n >= 1e6) return (n / 1e6).toFixed(1) + 'M';
            if (n >= 1e3) return (n / 1e3).toFixed(1) + 'K';
            return n.toFixed(0);
        }

        function render() {
            const q = search.value.trim().toUpperCase();
            filtered = tickers.filter(t => !q || t.symbol.includes(q) || t.baseAsset.includes(q));
            filtered.sort((a, b) => {
                const av = sortKey === 'symbol' ? a.symbol : Number(a[sortKey] ?? -Infinity);
                const bv = sortKey === 'symbol' ? b.symbol : Number(b[sortKey] ?? -Infinity);
                return (av > bv ? 1 : av < bv ? -1 : 0) * sortDir;
            });
            active = Math.min(active, Math.max(filtered.length - 1, 0));
            if (!filtered.length) {
                list.innerHTML = '<div class="symbol-empty">검색 결과가 없습니다</div>';
                return;
            }
            list.innerHTML = filtered.map((t, i) => {
                const ch = Number(t.changePercent);
                const cls = ch > 0 ? 'text-long' : ch < 0 ? 'text-short' : '';
                return `<div class="symbol-row${t.symbol === current ? ' current' : ''}${i === active ? ' active' : ''}" data-symbol="${t.symbol}" data-i="${i}">
                    <span class="c-sym"><b>${t.baseAsset}</b><small>${t.quoteAsset}</small></span>
                    <span class="c-num">${t.lastPrice != null ? fmt(t.lastPrice, t.pricePrecision) : '-'}</span>
                    <span class="c-num ${cls}">${t.changePercent != null ? (ch > 0 ? '+' : '') + ch.toFixed(2) + '%' : '-'}</span>
                    <span class="c-num text-secondary">${compactVolume(t.quoteVolume)}</span>
                </div>`;
            }).join('');
            panel.querySelectorAll('[data-sort]').forEach(h => {
                h.classList.toggle('sorted', h.dataset.sort === sortKey);
                h.dataset.dir = h.dataset.sort === sortKey ? (sortDir > 0 ? '▲' : '▼') : '';
            });
        }

        function scrollActiveIntoView() {
            list.querySelector('.symbol-row.active')?.scrollIntoView({ block: 'nearest' });
        }

        function open() {
            panel.hidden = false;
            button.classList.add('open');
            search.value = '';
            active = 0;
            render();
            search.focus();
            fetchTickers();
            clearInterval(timer);
            timer = setInterval(fetchTickers, REFRESH_MS);
        }

        function close() {
            panel.hidden = true;
            button.classList.remove('open');
            clearInterval(timer);
            timer = null;
        }

        function choose(sym) {
            const t = tickers.find(x => x.symbol === sym);
            close();
            if (!t || sym === current) return;
            current = sym;
            onSelect(t);
        }

        button.addEventListener('click', () => (panel.hidden ? open() : close()));
        search.addEventListener('input', () => { active = 0; render(); });
        list.addEventListener('click', e => {
            const row = e.target.closest('.symbol-row');
            if (row) choose(row.dataset.symbol);
        });
        panel.querySelectorAll('[data-sort]').forEach(h => h.addEventListener('click', () => {
            if (sortKey === h.dataset.sort) sortDir = -sortDir;
            else { sortKey = h.dataset.sort; sortDir = h.dataset.sort === 'symbol' ? 1 : -1; }
            render();
        }));
        search.addEventListener('keydown', e => {
            if (e.key === 'ArrowDown') { active = Math.min(active + 1, filtered.length - 1); render(); scrollActiveIntoView(); e.preventDefault(); }
            else if (e.key === 'ArrowUp') { active = Math.max(active - 1, 0); render(); scrollActiveIntoView(); e.preventDefault(); }
            else if (e.key === 'Enter' && filtered[active]) choose(filtered[active].symbol);
            else if (e.key === 'Escape') close();
        });
        document.addEventListener('mousedown', e => {
            if (!panel.hidden && !panel.contains(e.target) && !button.contains(e.target)) close();
        });

        fetchTickers(); // 헤더 24h 등락률 표시용 최초 1회

        return {
            /** 현재 심볼의 24h 시세가 갱신될 때 호출 */
            onTicker: fn => { onTicker = fn; const mine = tickers.find(t => t.symbol === current); if (mine) fn(mine); },
            setCurrent: sym => { current = sym; const mine = tickers.find(t => t.symbol === sym); if (mine) onTicker(mine); },
            find: sym => tickers.find(t => t.symbol === sym),
            refresh: fetchTickers
        };
    }

    global.TVSymbolList = { attach };
})(window);
