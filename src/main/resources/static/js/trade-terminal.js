/* SCR-TRD-001 트레이딩 터미널 — 차트 좌우 2분할
 * - 창마다 코인·인터벌·지표 구성이 따로. 창 구성(코인/인터벌)은 브라우저에 저장
 * - 왼쪽 창의 코인 = 주소(/trade/{symbol}). 오른쪽 창은 주소와 무관
 * - 초기 로드: 최근 3000봉 (Binance 1회 최대 1500봉 × 2회)
 * - 과거 캔들: 차트를 왼쪽 끝 근처로 스크롤하면 1500봉씩 추가 로드 (상장일까지)
 * - 실시간: STOMP 연결 하나를 두 창이 공유, 창마다 /topic/market.{SYMBOL}.kline.{interval} 구독
 */
(function () {
    'use strict';
    const { api, showError, fmt } = window.TV;

    const root = document.getElementById('terminal');
    const tpl = document.getElementById('chartPaneTpl');
    if (!root || !tpl) return;

    const PAGE = 1500;               // Binance klines 1회 최대
    const LOAD_MORE_THRESHOLD = 100; // 왼쪽 끝에서 이 봉 수 이내로 오면 과거 로드
    const LAYOUT_KEY = 'tv.terminal.layout.v1';
    const DEFAULT_LAYOUT = [
        { symbol: null, interval: '15m' },      // 왼쪽: 주소의 코인
        { symbol: 'ETHUSDT', interval: '15m' }
    ];
    const INTERVAL_SEC = { '1m': 60, '3m': 180, '5m': 300, '15m': 900, '30m': 1800, '1h': 3600,
        '2h': 7200, '4h': 14400, '6h': 21600, '8h': 28800, '12h': 43200, '1d': 86400, '1w': 604800 };

    // ------------------------------------------------------------------ 창 구성 저장
    function loadLayout() {
        try {
            const saved = JSON.parse(localStorage.getItem(LAYOUT_KEY) || 'null');
            // 이전 3분할 저장값이어도 앞의 창 수만큼만 사용
            if (Array.isArray(saved) && saved.length >= DEFAULT_LAYOUT.length) {
                return DEFAULT_LAYOUT.map((d, i) => ({ ...d, ...saved[i] }));
            }
        } catch (e) { /* 기본값 */ }
        return DEFAULT_LAYOUT.map(x => ({ ...x }));
    }
    const layout = loadLayout();
    layout[0].symbol = root.dataset.symbol;   // 왼쪽은 항상 주소의 코인
    function saveLayout() {
        try { localStorage.setItem(LAYOUT_KEY, JSON.stringify(panes.map(p => ({ symbol: p.symbol(), interval: p.interval() })))); } catch (e) { /* ignore */ }
    }

    // ------------------------------------------------------------------ 실시간 연결 (공유)
    let stomp = null;
    const panes = [];

    function setConn(state) {
        const dot = document.getElementById('connState');
        if (!dot) return;
        dot.classList.remove('ok', 'retry', 'down');
        dot.classList.add(state);
        dot.title = { ok: '실시간 연결됨', retry: '재연결 중', down: '연결 끊김' }[state];
    }

    function connectStomp() {
        if (!window.StompJs) { setConn('down'); return; }
        const proto = location.protocol === 'https:' ? 'wss' : 'ws';
        stomp = new StompJs.Client({
            brokerURL: `${proto}://${location.host}/ws`,
            reconnectDelay: 2000,
            heartbeatIncoming: 10000,
            heartbeatOutgoing: 10000
        });
        stomp.onConnect = () => {
            setConn('ok');
            panes.forEach(p => p.onReconnect());
        };
        stomp.onWebSocketClose = () => setConn('retry');
        stomp.onStompError = () => setConn('down');
        stomp.activate();
    }

    // ------------------------------------------------------------------ 차트 창 하나
    function createPane(cell, index, init) {
        cell.appendChild(tpl.content.cloneNode(true));
        const $ = sel => cell.querySelector(sel);
        const isMain = index === 0;

        let symbol = init.symbol;
        let interval = INTERVAL_SEC[init.interval] ? init.interval : '15m';
        let pricePrecision = init.pricePrecision ?? 2;
        let chart, candleSeries, volumeSeries, drawings, indicators, symbolList;
        let candles = [];            // 오름차순 [{t,o,h,l,c,v}]
        let loaded = false;          // 초기 로드 완료 전 실시간 메시지는 무시
        let loadingMore = false;
        let historyExhausted = false;
        let loadToken = 0;           // 전환 시 이전 요청 응답 무시용
        let klineSub = null;

        $('.js-symbol-name').textContent = symbol;
        markInterval();

        // ---------------- chart
        const el = $('.js-chart');
        if (window.LightweightCharts) {
            chart = LightweightCharts.createChart(el, {
                autoSize: true,
                layout: {
                    background: { color: 'transparent' }, textColor: '#8a919c',
                    // v5 창(pane) 분할선 — 드래그로 지표 창 높이 조절 가능
                    panes: { separatorColor: '#262b33', separatorHoverColor: 'rgba(91,140,255,.35)', enableResize: true }
                },
                grid: { vertLines: { color: '#1f242b' }, horzLines: { color: '#1f242b' } },
                timeScale: { timeVisible: true, secondsVisible: false },
                rightPriceScale: { borderColor: '#262b33' },
                crosshair: { mode: 0 }
            });
            const css = getComputedStyle(document.documentElement);
            const up = css.getPropertyValue('--tv-long').trim();
            const down = css.getPropertyValue('--tv-short').trim();
            candleSeries = chart.addSeries(LightweightCharts.CandlestickSeries, {
                upColor: up, downColor: down, borderVisible: false, wickUpColor: up, wickDownColor: down,
                priceFormat: priceFormat()
            });
            volumeSeries = chart.addSeries(LightweightCharts.HistogramSeries,
                { priceScaleId: 'vol', priceFormat: { type: 'volume' }, lastValueVisible: false, priceLineVisible: false });
            volumeSeries.priceScale().applyOptions({ scaleMargins: { top: 0.82, bottom: 0 } });

            chart.timeScale().subscribeVisibleLogicalRangeChange(range => {
                if (range && range.from < LOAD_MORE_THRESHOLD) loadOlder();
            });

            if (window.TVIndicators) {
                indicators = TVIndicators.attach({
                    chart, container: el, getBars: () => candles,
                    button: $('.js-ind-btn'),
                    // 왼쪽 창은 기존 저장 키 그대로, 오른쪽 창은 창별 키
                    storageKey: isMain ? undefined : `tv.indicators.v1.pane${index}`,
                    getPricePrecision: () => pricePrecision
                });
            }
            if (window.TVDrawings) {
                drawings = TVDrawings.attach({
                    chart, series: candleSeries, container: el,
                    toolbar: $('.js-draw-toolbar'),
                    storageKey: `tv.drawings.${symbol}`,   // 코인별 저장 (같은 코인이면 창끼리 공유)
                    getBars: () => candles,
                    getStep: () => INTERVAL_SEC[interval] || 60,
                    pricePrecision
                });
            }
        }

        function priceFormat() {
            return { type: 'price', precision: pricePrecision, minMove: Math.pow(10, -pricePrecision) };
        }

        const toBar = c => ({ time: Math.floor(c.t / 1000), open: +c.o, high: +c.h, low: +c.l, close: +c.c });
        const toVol = c => ({
            time: Math.floor(c.t / 1000), value: +c.v,
            color: (+c.c >= +c.o) ? 'rgba(22,199,132,.35)' : 'rgba(234,57,67,.35)'
        });

        function render() {
            if (!chart) return;
            candleSeries.setData(candles.map(toBar));
            volumeSeries.setData(candles.map(toVol));
            indicators?.setData();
            drawings?.refresh();
            $('.js-candle-count').textContent = `${candles.length.toLocaleString()}봉`;
        }

        function updateLastPrice(p) {
            $('.js-last-price').textContent = fmt(p, pricePrecision);
            if (isMain) document.title = `${fmt(p, pricePrecision)} ${symbol} · trading_v`;
        }

        async function loadInitial() {
            const token = ++loadToken;
            loaded = false;
            historyExhausted = false;
            try {
                const data = await api('GET', `/api/v1/market/candles?symbol=${symbol}&interval=${interval}&limit=${PAGE}`);
                if (token !== loadToken) return;
                candles = data.candles;
                historyExhausted = candles.length < PAGE;
                // 상위 봉 기준 지표(구름대 등)가 화면 구간에서 완성되도록 처음에 한 페이지 더 (총 3000봉)
                if (!historyExhausted) {
                    const more = await api('GET', `/api/v1/market/candles?symbol=${symbol}&interval=${interval}&endTime=${candles[0].t - 1}&limit=${PAGE}`)
                        .catch(() => ({ candles: [] }));
                    if (token !== loadToken) return;
                    const older = more.candles.filter(c => c.t < candles[0].t);
                    if (older.length < PAGE) historyExhausted = true;
                    candles = older.concat(candles);
                }
                render();
                chart?.timeScale().scrollToRealTime();
                if (candles.length) updateLastPrice(candles[candles.length - 1].c);
                loaded = true;
            } catch (e) { showError(e); }
        }

        /** 가장 오래된 봉 이전 구간을 1500봉 추가 (스크롤 위치 유지) */
        async function loadOlder() {
            if (!loaded || loadingMore || historyExhausted || !candles.length) return;
            loadingMore = true;
            const token = loadToken;
            try {
                const endTime = candles[0].t - 1;
                const data = await api('GET',
                    `/api/v1/market/candles?symbol=${symbol}&interval=${interval}&endTime=${endTime}&limit=${PAGE}`);
                if (token !== loadToken) return;
                const older = data.candles.filter(c => c.t < candles[0].t);
                if (older.length < PAGE) historyExhausted = true;
                if (older.length) {
                    const range = chart.timeScale().getVisibleLogicalRange();
                    candles = older.concat(candles);
                    render();
                    if (range) chart.timeScale().setVisibleLogicalRange({ from: range.from + older.length, to: range.to + older.length });
                }
            } catch (e) {
                showError(e);
            } finally {
                loadingMore = false;
            }
        }

        // ---------------- realtime
        function onKline(c) {
            if (!loaded || !candles.length || !chart) return;
            const last = candles[candles.length - 1];
            if (c.t < last.t) return;                 // 재연결 직후 늦게 온 과거 봉
            if (c.t === last.t) candles[candles.length - 1] = c;
            else candles.push(c);
            candleSeries.update(toBar(c));
            volumeSeries.update(toVol(c));
            indicators?.update();
            updateLastPrice(c.c);
            if (c.t !== last.t) $('.js-candle-count').textContent = `${candles.length.toLocaleString()}봉`;
        }

        function subscribeKline() {
            if (klineSub) { try { klineSub.unsubscribe(); } catch (e) { /* 연결 끊김 */ } klineSub = null; }
            if (!stomp || !stomp.connected) return;
            const subSymbol = symbol, subInterval = interval;
            klineSub = stomp.subscribe(`/topic/market.${symbol}.kline.${interval}`, msg => {
                // 전환 직후 이전 심볼/인터벌의 늦게 도착한 메시지는 무시
                if (subSymbol === symbol && subInterval === interval) onKline(JSON.parse(msg.body));
            });
        }

        /** 재연결 시: 다시 구독 + 끊겨 있던 동안의 최근 봉 보정 */
        async function onReconnect() {
            klineSub = null; // 이전 연결의 구독은 이미 사라짐
            subscribeKline();
            if (!loaded) return;
            try {
                const data = await api('GET', `/api/v1/market/candles?symbol=${symbol}&interval=${interval}&limit=10`);
                data.candles.forEach(onKline);
            } catch (e) { /* 다음 실시간 메시지로 보정됨 */ }
        }

        // ---------------- 인터벌 전환
        function markInterval() {
            cell.querySelectorAll('.js-interval-group [data-interval]')
                .forEach(b => b.classList.toggle('active', b.dataset.interval === interval));
        }
        $('.js-interval-group').addEventListener('click', e => {
            const btn = e.target.closest('[data-interval]');
            if (!btn || btn.dataset.interval === interval) return;
            interval = btn.dataset.interval;
            markInterval();
            saveLayout();
            candles = [];
            subscribeKline();
            loadInitial();
        });

        // ---------------- 코인 전환
        function showDayChange(t) {
            const dc = $('.js-day-change');
            if (t.changePercent == null) return;
            const ch = Number(t.changePercent);
            dc.textContent = `${ch > 0 ? '+' : ''}${ch.toFixed(2)}%`;
            dc.className = `small me-2 js-day-change ${ch > 0 ? 'text-long' : ch < 0 ? 'text-short' : ''}`;
        }

        /** 페이지 새로고침 없이 창의 코인 교체 (실시간 구독·그림 함께 교체) */
        function switchSymbol(sym, precision, pushHistory) {
            if (!sym || sym === symbol) return;
            symbol = sym;
            pricePrecision = precision ?? pricePrecision;
            $('.js-symbol-name').textContent = sym;
            $('.js-last-price').textContent = '-';
            $('.js-day-change').textContent = '';
            candleSeries?.applyOptions({ priceFormat: priceFormat() });
            drawings?.setContext({ storageKey: `tv.drawings.${sym}`, pricePrecision });
            symbolList?.setCurrent(sym);
            if (isMain) {
                root.dataset.symbol = sym;
                if (pushHistory) history.pushState({ symbol: sym }, '', `/trade/${sym}`);
            }
            saveLayout();
            candles = [];
            subscribeKline();
            loadInitial();
        }

        if (window.TVSymbolList) {
            symbolList = TVSymbolList.attach({
                button: $('.js-symbol-btn'),
                panel: $('.js-symbol-panel'),
                search: $('.js-symbol-search'),
                list: $('.js-symbol-list'),
                current: symbol,
                onSelect: t => switchSymbol(t.symbol, t.pricePrecision, true)
            });
            symbolList.onTicker(showDayChange);
        }

        return {
            symbol: () => symbol,
            interval: () => interval,
            start: loadInitial,
            onReconnect,
            switchSymbol,
            findPrecision: sym => symbolList?.find(sym)?.pricePrecision
        };
    }

    // ------------------------------------------------------------------ 가격 자릿수 (오른쪽 창 코인)
    async function precisionOf(sym) {
        try { return (await api('GET', `/api/v1/market/symbols/${sym}`)).pricePrecision; } catch (e) { return 2; }
    }

    // 브라우저 뒤로/앞으로 가기 → 왼쪽 창
    window.addEventListener('popstate', async () => {
        const sym = decodeURIComponent(location.pathname.split('/').pop() || '').toUpperCase();
        const main = panes[0];
        if (!main || !sym || sym === main.symbol()) return;
        const precision = main.findPrecision(sym) ?? await precisionOf(sym);
        main.switchSymbol(sym, precision, false);
    });

    // ------------------------------------------------------------------ boot
    (async () => {
        const cells = [...root.querySelectorAll('.chart-cell')];
        const precisions = await Promise.all(layout.map((l, i) =>
            i === 0 ? Number(root.dataset.pricePrecision || 2) : precisionOf(l.symbol)));
        cells.forEach((cell, i) => panes.push(createPane(cell, i, { ...layout[i], pricePrecision: precisions[i] })));
        saveLayout();
        panes.forEach(p => p.start());
        connectStomp();
    })();
})();
