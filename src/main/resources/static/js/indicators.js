/* 차트 지표 (TradingView 스타일 "지표 추가")
 * - 기본 제공 지표를 목록에서 골라 추가. 같은 지표를 여러 개(예: 이동평균 20/60/120) 추가 가능
 * - 가격 위 지표(이동평균·볼린저밴드·VWAP 등)는 메인 창, 오실레이터(RSI·MACD 등)는 아래 별도 창(pane)
 * - 각 지표: 설정(기간·색·굵기) / 숨김 / 삭제. 차트 좌상단 범례에 이름과 값 표시
 * - 계산: 데이터 교체 시 전체 계산, 실시간 갱신 시 재계산 후 마지막 점만 차트에 반영(250ms 스로틀)
 * - 구성은 브라우저(localStorage)에 저장 — 모든 코인 공통
 * Lightweight Charts v5 (pane API) 필요
 */
(function (global) {
    'use strict';

    const LWC = global.LightweightCharts;
    const STORE_KEY = 'tv.indicators.v1';
    const LEGACY_KEY = 'tv.indicator.directionalMa';
    const THROTTLE_MS = 250;

    // ================================================================ 계산 함수 (모두 bars 와 같은 길이 배열, 워밍업 구간 null)
    const N = len => new Array(len).fill(null);

    function sma(src, n) {
        const out = N(src.length);
        let sum = 0, run = 0;
        for (let i = 0; i < src.length; i++) {
            const v = src[i];
            if (v == null) { sum = 0; run = 0; continue; }
            sum += v; run++;
            if (run > n) { sum -= src[i - n]; run = n; }
            if (run === n) out[i] = sum / n;
        }
        return out;
    }

    /** SMA 로 시작값을 잡는 지수 이동평균. alpha 미지정 시 2/(n+1) (EMA), 1/n 이면 Wilder RMA */
    function ema(src, n, alpha) {
        const out = N(src.length);
        const k = alpha ?? 2 / (n + 1);
        let prev = null, sum = 0, run = 0;
        for (let i = 0; i < src.length; i++) {
            const v = src[i];
            if (v == null) { prev = null; sum = 0; run = 0; continue; }
            if (prev == null) {
                sum += v; run++;
                if (run === n) { prev = sum / n; out[i] = prev; }
            } else {
                prev = v * k + prev * (1 - k);
                out[i] = prev;
            }
        }
        return out;
    }

    const rma = (src, n) => ema(src, n, 1 / n);

    function wma(src, n) {
        const out = N(src.length);
        const den = n * (n + 1) / 2;
        outer:
        for (let i = n - 1; i < src.length; i++) {
            let num = 0;
            for (let k = 0; k < n; k++) {
                const v = src[i - k];
                if (v == null) continue outer;
                num += v * (n - k);
            }
            out[i] = num / den;
        }
        return out;
    }

    function hma(src, n) {
        const half = wma(src, Math.max(1, Math.floor(n / 2)));
        const full = wma(src, n);
        const raw = half.map((h, i) => (h == null || full[i] == null) ? null : 2 * h - full[i]);
        return wma(raw, Math.max(1, Math.floor(Math.sqrt(n))));
    }

    function stdev(src, n) {
        const out = N(src.length);
        let sum = 0, sq = 0;
        for (let i = 0; i < src.length; i++) {
            sum += src[i]; sq += src[i] * src[i];
            if (i >= n) { sum -= src[i - n]; sq -= src[i - n] * src[i - n]; }
            if (i >= n - 1) {
                const mean = sum / n;
                out[i] = Math.sqrt(Math.max(0, sq / n - mean * mean));
            }
        }
        return out;
    }

    function rolling(src, n, fn) {
        const out = N(src.length);
        for (let i = n - 1; i < src.length; i++) {
            let r = src[i];
            for (let k = 1; k < n; k++) r = fn(r, src[i - k]);
            out[i] = r;
        }
        return out;
    }

    function maOf(type, src, n) {
        switch (type) {
            case 'EMA': return ema(src, n);
            case 'WMA': return wma(src, n);
            case 'HMA': return hma(src, n);
            case 'RMA': return rma(src, n);
            default: return sma(src, n);
        }
    }

    function sourceOf(bars, src) {
        switch (src) {
            case 'open': return bars.map(b => +b.o);
            case 'high': return bars.map(b => +b.h);
            case 'low': return bars.map(b => +b.l);
            case 'hl2': return bars.map(b => (+b.h + +b.l) / 2);
            case 'hlc3': return bars.map(b => (+b.h + +b.l + +b.c) / 3);
            default: return bars.map(b => +b.c);
        }
    }

    /**
     * 고가/저가 이동평균 밴드. tfMin 이 차트 봉보다 크면 상위 봉(예: 5분)으로 묶어 계산하고,
     * 진행 중인 상위 봉은 현재까지의 고가/저가로 매 봉 갱신한다(TradingView 상위 타임프레임 실시간 값과 같은 방식).
     * type: SMA | EMA | RMA
     */
    function chartStepMs(bars) {
        let ms = Infinity;
        for (let i = 1; i < Math.min(bars.length, 50); i++) ms = Math.min(ms, bars[i].t - bars[i - 1].t);
        return ms;
    }

    function trueRange(bars) {
        return bars.map((b, i) => i === 0 ? +b.h - +b.l
            : Math.max(+b.h - +b.l, Math.abs(+b.h - +bars[i - 1].c), Math.abs(+b.l - +bars[i - 1].c)));
    }

    /** 상태(1 롱 / -1 숏 / 0 중립) → 색. 상태 배열은 compute 결과의 _state */
    const stateColor = (st, p) => st === 1 ? p.upColor : st === -1 ? p.downColor : p.flatColor;

    function hlBand(bars, type, n, tfMin) {
        const len = bars.length, hi = N(len), lo = N(len);
        if (len < 2) return { hi, lo };
        const chartMs = chartStepMs(bars);
        const tfMs = tfMin * 60000;
        if (!tfMin || tfMs <= chartMs) {
            // 기준 봉이 차트 봉보다 짧으면 같은 시간 길이로 환산 (예: 1분 270 → 5분 차트에서 54)
            const len = tfMin && tfMs < chartMs ? Math.max(2, Math.round(n * tfMs / chartMs)) : n;
            return { hi: maOf(type, bars.map(b => +b.h), len), lo: maOf(type, bars.map(b => +b.l), len) };
        }
        const k = type === 'RMA' ? 1 / n : 2 / (n + 1);
        const doneH = [], doneL = [];
        let eh = null, el = null, sumH = 0, sumL = 0; // sum = 직전 완성봉 n-1 개 합 (SMA 용)
        let cur = null, ph = 0, pl = 0;
        const complete = (h, l) => {
            doneH.push(h); doneL.push(l);
            const d = doneH.length;
            sumH += h; sumL += l;
            if (d > n - 1) { sumH -= doneH[d - n]; sumL -= doneL[d - n]; }
            if (type === 'SMA') return;
            if (eh == null) {
                if (d === n) { // 첫 n 개 평균으로 시작 (ema() 와 동일)
                    eh = doneH.reduce((a, b) => a + b, 0) / n;
                    el = doneL.reduce((a, b) => a + b, 0) / n;
                }
            } else {
                eh = h * k + eh * (1 - k);
                el = l * k + el * (1 - k);
            }
        };
        for (let i = 0; i < len; i++) {
            const b = Math.floor(bars[i].t / tfMs);
            if (b !== cur) {
                if (cur !== null) complete(ph, pl);
                cur = b; ph = +bars[i].h; pl = +bars[i].l;
            } else {
                ph = Math.max(ph, +bars[i].h); pl = Math.min(pl, +bars[i].l);
            }
            if (type === 'SMA') {
                if (doneH.length >= n - 1) { hi[i] = (sumH + ph) / n; lo[i] = (sumL + pl) / n; }
            } else if (eh != null) {
                hi[i] = ph * k + eh * (1 - k);
                lo[i] = pl * k + el * (1 - k);
            } else if (doneH.length === n - 1) { // n 번째 상위봉 진행 중: 시작값(평균) 미리보기
                hi[i] = (sumH + ph) / n;
                lo[i] = (sumL + pl) / n;
            }
        }
        return { hi, lo };
    }

    // ================================================================ 지표 정의
    const MA_TYPES = [['SMA', '단순 (SMA)'], ['EMA', '지수 (EMA)'], ['WMA', '가중 (WMA)'], ['HMA', 'Hull (HMA)']];
    const SOURCES = [['close', '종가'], ['open', '시가'], ['high', '고가'], ['low', '저가'], ['hl2', '(고+저)/2'], ['hlc3', '(고+저+종)/3']];
    const int = (key, label, def, min = 1, max = 500) => ({ key, label, type: 'int', def, min, max });
    const num = (key, label, def, min, max, step) => ({ key, label, type: 'num', def, min, max, step });
    const sel = (key, label, def, options) => ({ key, label, type: 'select', def, options });
    const color = (key, label, def) => ({ key, label, type: 'color', def });
    // 구름대 기준 봉: 'xN' = 차트 봉의 N배 (1분봉 차트에서 x5 = 5분, 5분봉 차트에서 x5 = 25분) → 분봉마다 다르게 그려짐
    // 숫자 = 고정 분봉 (어느 차트에서든 같은 가격). 차트 봉보다 짧은 고정 분봉은 같은 시간 길이로 환산. '0' 은 구버전 값(= 차트 봉)
    const CLOUD_TF = [['x1', '차트 봉'], ['x3', '차트 ×3'], ['x5', '차트 ×5'], ['x15', '차트 ×15'], ['x60', '차트 ×60'],
        ['1', '고정 1분'], ['3', '고정 3분'], ['5', '고정 5분'], ['15', '고정 15분'], ['30', '고정 30분'],
        ['60', '고정 1시간'], ['240', '고정 4시간'], ['off', '끄기']];
    const CLOUD_MA = [['EMA', '지수 (EMA)'], ['SMA', '단순 (SMA)'], ['RMA', 'Wilder (RMA)']];
    const tfLabel = v => /^x\d+$/.test(v) ? (v === 'x1' ? '차트' : '차트' + v.replace('x', '×')) : ({ '1': '1m', '0': '차트', '3': '3m', '5': '5m', '15': '15m', '30': '30m', '60': '1h', '240': '4h' }[v] || v);

    const DEFS = [
        {
            id: 'ma', name: '이동평균선', overlay: true,
            params: [sel('type', '종류', 'EMA', MA_TYPES), int('period', '기간', 20), sel('source', '소스', 'close', SOURCES)],
            plots: [{ key: 'ma', label: 'MA', color: '#f7c948', width: 2 }],
            title: p => `${p.type} ${p.period}`,
            compute: (bars, p) => ({ ma: maOf(p.type, sourceOf(bars, p.source), p.period) })
        },
        {
            id: 'dirma', name: '방향 색상 이동평균', overlay: true,
            params: [sel('type', '종류', 'HMA', MA_TYPES), int('period', '기간', 55),
                color('upColor', '상승 색', '#00b7ff'), color('downColor', '하락 색', '#ff1a5e')],
            plots: [{ key: 'ma', label: 'MA', color: '#00b7ff', width: 3, noColor: true }],
            title: p => `방향 ${p.type} ${p.period}`,
            compute: (bars, p) => ({ ma: maOf(p.type, sourceOf(bars, 'close'), p.period) }),
            // 직전 값보다 내려가면 하락색
            pointColor: (key, vals, i, p) => (vals[i - 1] != null && vals[i] < vals[i - 1]) ? p.downColor : p.upColor
        },
        {
            id: 'bb', name: '볼린저 밴드', overlay: true,
            params: [int('period', '기간', 20), num('mult', '표준편차 배수', 2, 0.1, 10, 0.1), sel('source', '소스', 'close', SOURCES)],
            plots: [
                { key: 'basis', label: '중심', color: '#ff6d00', width: 1 },
                { key: 'upper', label: '상단', color: '#2962ff', width: 1 },
                { key: 'lower', label: '하단', color: '#2962ff', width: 1 }
            ],
            fill: [{ upper: 'upper', lower: 'lower', color: '#2962ff', opacity: 0.06 }],
            title: p => `BB ${p.period} ${p.mult}`,
            compute: (bars, p) => {
                const src = sourceOf(bars, p.source);
                const basis = sma(src, p.period);
                const sd = stdev(src, p.period);
                return {
                    basis,
                    upper: basis.map((b, i) => b == null ? null : b + p.mult * sd[i]),
                    lower: basis.map((b, i) => b == null ? null : b - p.mult * sd[i])
                };
            }
        },
        {
            // 3겹 구름대: 밴드마다 (기준 봉, 기간) 의 고가 평균 / 저가 평균 두 선 (채우기 없음)
            id: 'cloud', name: '구름대 (3겹 고가/저가 밴드)', overlay: true, axisLabels: false,
            params: [
                sel('type', '평균 종류', 'EMA', CLOUD_MA),
                sel('tf1', '흰색 · 기준 봉', 'x1', CLOUD_TF), int('n1', '흰색 · 기간', 200, 2, 1000),
                sel('tf2', '초록 · 기준 봉', 'x5', CLOUD_TF), int('n2', '초록 · 기간', 100, 2, 1000),
                sel('tf3', '노랑 · 기준 봉', 'x15', CLOUD_TF), int('n3', '노랑 · 기간', 100, 2, 1000)
            ],
            plots: [
                { key: 'u1', label: '흰색 상단', color: '#d1d4dc', width: 1 },
                { key: 'l1', label: '흰색 하단', color: '#d1d4dc', width: 1 },
                { key: 'u2', label: '초록 상단', color: '#2e9e6a', width: 1 },
                { key: 'l2', label: '초록 하단', color: '#2e9e6a', width: 1 },
                { key: 'u3', label: '노랑 상단', color: '#f0a92e', width: 1 },
                { key: 'l3', label: '노랑 하단', color: '#f0a92e', width: 1 }
            ],
            title: p => '구름대 ' + [1, 2, 3].filter(k => p['tf' + k] !== 'off')
                .map(k => `${tfLabel(p['tf' + k])}·${p['n' + k]}`).join(' / '),
            compute: (bars, p) => {
                const out = {};
                const chartMin = chartStepMs(bars) / 60000;
                [1, 2, 3].forEach(k => {
                    const tf = p['tf' + k];
                    // 차트 배수: x1 = 차트 봉 그대로, xN = (차트 분봉 × N) 봉으로 묶어서 계산
                    const mult = /^x\d+$/.test(tf) ? Number(tf.slice(1)) : 0;
                    const tfMin = mult ? (mult === 1 || !isFinite(chartMin) ? 0 : chartMin * mult) : Number(tf);
                    const band = tf === 'off' ? { hi: N(bars.length), lo: N(bars.length) } : hlBand(bars, p.type, p['n' + k], tfMin);
                    out['u' + k] = band.hi;
                    out['l' + k] = band.lo;
                });
                return out;
            }
        },
        {
            // 백테스트 N13 (균형형): 흰 띠 중심선 ± k×ATR 을 종가가 벗어나면 방향 전환, 안쪽이면 이전 방향 유지
            id: 'atrcloud', name: 'ATR 적응형 구름 (균형형)', overlay: true,
            params: [
                int('n', '중심선 기간 (고가/저가 EMA)', 200, 2, 1000), int('atr', 'ATR 기간', 50, 2, 500),
                num('mult', 'ATR 배수', 1.5, 0.1, 10, 0.1),
                color('upColor', '상승 색', '#26a69a'), color('downColor', '하락 색', '#ef5350'), color('flatColor', '대기 색', '#787b86')
            ],
            plots: [
                { key: 'upper', label: '상단', color: '#787b86', width: 1, noColor: true },
                { key: 'mid', label: '중심', color: '#787b86', width: 2, noColor: true },
                { key: 'lower', label: '하단', color: '#787b86', width: 1, noColor: true }
            ],
            title: p => `ATR 적응형 구름 ${p.n} · ATR${p.atr}×${p.mult}`,
            compute: (bars, p) => {
                const band = hlBand(bars, 'EMA', p.n, 0);
                const atr = rma(trueRange(bars), p.atr);
                const mid = band.hi.map((h, i) => h == null || band.lo[i] == null ? null : (h + band.lo[i]) / 2);
                const upper = mid.map((m, i) => m == null || atr[i] == null ? null : m + p.mult * atr[i]);
                const lower = mid.map((m, i) => m == null || atr[i] == null ? null : m - p.mult * atr[i]);
                const _state = N(bars.length);
                let s = 0;
                for (let i = 0; i < bars.length; i++) {
                    const c = +bars[i].c;
                    if (upper[i] != null) s = c > upper[i] ? 1 : c < lower[i] ? -1 : s;
                    _state[i] = s;
                }
                return { upper, mid, lower, _state };
            },
            pointColor: (key, vals, i, p, all) => stateColor(all._state[i], p)
        },
        {
            // 백테스트 N16 (안정형): 구름 추세(초록 중심 vs 노랑 중심) 방향으로만 돈치안 돌파 진입,
            // 진입 후 최고(최저) 종가에서 k×ATR 추적 손절 또는 구름 추세가 바뀌면 청산
            id: 'donchcloud', name: '돈치안 + 구름 + ATR 손절 (안정형)', overlay: true,
            params: [
                int('don', '돈치안 기간', 20, 2, 500), int('atr', 'ATR 기간', 14, 2, 500), num('mult', '손절 ATR 배수', 3, 0.1, 10, 0.1),
                int('trend', '추세 기간 (초록 ×5 / 노랑 ×15)', 100, 2, 1000),
                color('upColor', '롱 색', '#26a69a'), color('downColor', '숏 색', '#ef5350'), color('flatColor', '채널 색', '#5d6b85')
            ],
            plots: [
                { key: 'dhi', label: '채널 상단', color: '#5d6b85', width: 1, noColor: true },
                { key: 'dlo', label: '채널 하단', color: '#5d6b85', width: 1, noColor: true },
                { key: 'stop', label: '손절선', color: '#26a69a', width: 2, noColor: true, gaps: true, dots: true } // 점으로 표시 (선은 빈 구간도 이어버림)
            ],
            title: p => `돈치안 ${p.don} + 구름 + ATR${p.atr}×${p.mult} 손절`,
            compute: (bars, p) => {
                const len = bars.length, c = bars.map(b => +b.c), h = bars.map(b => +b.h), l = bars.map(b => +b.l);
                const chartMin = chartStepMs(bars) / 60000;
                const mids = mult => {
                    const b = hlBand(bars, 'EMA', p.trend, isFinite(chartMin) ? chartMin * mult : 0);
                    return b.hi.map((x, i) => x == null || b.lo[i] == null ? null : (x + b.lo[i]) / 2);
                };
                const g = mids(5), y = mids(15);
                const atr = rma(trueRange(bars), p.atr);
                // 채널 = 직전 n 봉의 최고가/최저가 (현재 봉 제외 → 종가가 넘으면 돌파)
                const dhi = N(len), dlo = N(len);
                for (let i = p.don; i < len; i++) {
                    let mx = -Infinity, mn = Infinity;
                    for (let j = i - p.don; j < i; j++) { mx = Math.max(mx, h[j]); mn = Math.min(mn, l[j]); }
                    dhi[i] = mx; dlo[i] = mn;
                }
                const stop = N(len), _state = N(len);
                let s = 0, ext = 0;
                for (let i = 0; i < len; i++) {
                    const t = g[i] == null || y[i] == null ? 0 : g[i] > y[i] ? 1 : -1;
                    const e = dhi[i] == null ? 0 : c[i] > dhi[i] ? 1 : c[i] < dlo[i] ? -1 : 0;
                    if (e && e === t && e !== s) { s = e; ext = c[i]; }
                    else if (s === 1) { ext = Math.max(ext, c[i]); if ((atr[i] != null && c[i] < ext - p.mult * atr[i]) || t !== 1) s = 0; }
                    else if (s === -1) { ext = Math.min(ext, c[i]); if ((atr[i] != null && c[i] > ext + p.mult * atr[i]) || t !== -1) s = 0; }
                    _state[i] = s;
                    if (s && atr[i] != null) stop[i] = s === 1 ? ext - p.mult * atr[i] : ext + p.mult * atr[i];
                }
                return { dhi, dlo, stop, _state };
            },
            pointColor: (key, vals, i, p, all) => key === 'stop' ? stateColor(all._state[i], p) : p.flatColor
        },
        {
            id: 'vwap', name: 'VWAP (일간)', overlay: true,
            params: [],
            plots: [{ key: 'vwap', label: 'VWAP', color: '#e040fb', width: 2 }],
            title: () => 'VWAP',
            compute: bars => {
                const out = N(bars.length);
                let day = null, pv = 0, vol = 0;
                bars.forEach((b, i) => {
                    const d = Math.floor(b.t / 86400000); // UTC 00:00 기준 리셋
                    if (d !== day) { day = d; pv = 0; vol = 0; }
                    const v = +b.v;
                    pv += ((+b.h + +b.l + +b.c) / 3) * v;
                    vol += v;
                    out[i] = vol > 0 ? pv / vol : null;
                });
                return { vwap: out };
            }
        },
        {
            id: 'rsi', name: 'RSI', overlay: false,
            params: [int('period', '기간', 14, 2)],
            plots: [{ key: 'rsi', label: 'RSI', color: '#7e57c2', width: 1.5 }],
            levels: [70, 50, 30], decimals: 2,
            title: p => `RSI ${p.period}`,
            compute: (bars, p) => {
                const c = bars.map(b => +b.c);
                const gain = c.map((v, i) => i === 0 ? null : Math.max(v - c[i - 1], 0));
                const loss = c.map((v, i) => i === 0 ? null : Math.max(c[i - 1] - v, 0));
                const ag = rma(gain, p.period), al = rma(loss, p.period);
                return { rsi: ag.map((g, i) => g == null ? null : al[i] === 0 ? 100 : 100 - 100 / (1 + g / al[i])) };
            }
        },
        {
            id: 'macd', name: 'MACD', overlay: false,
            params: [int('fast', '빠른 기간', 12), int('slow', '느린 기간', 26), int('signal', '시그널', 9)],
            plots: [
                { key: 'hist', label: '히스토그램', type: 'histogram', color: '#26a69a', width: 1, noColor: true },
                { key: 'macd', label: 'MACD', color: '#2962ff', width: 1.5 },
                { key: 'signal', label: '시그널', color: '#ff6d00', width: 1.5 }
            ],
            decimals: 'price',
            title: p => `MACD ${p.fast} ${p.slow} ${p.signal}`,
            compute: (bars, p) => {
                const c = bars.map(b => +b.c);
                const f = ema(c, p.fast), s = ema(c, p.slow);
                const macd = f.map((v, i) => v == null || s[i] == null ? null : v - s[i]);
                const signal = ema(macd, p.signal);
                return { macd, signal, hist: macd.map((m, i) => m == null || signal[i] == null ? null : m - signal[i]) };
            },
            // TradingView 와 같은 4색 히스토그램 (양수/음수 × 증가/감소)
            pointColor: (key, vals, i) => {
                const v = vals[i], prev = vals[i - 1] ?? v;
                if (v >= 0) return v >= prev ? '#26a69a' : '#b2dfdb';
                return v <= prev ? '#ff5252' : '#ffcdd2';
            }
        },
        {
            id: 'stoch', name: '스토캐스틱', overlay: false,
            params: [int('k', '%K 기간', 14), int('smoothK', '%K 스무딩', 1), int('d', '%D 기간', 3)],
            plots: [
                { key: 'k', label: '%K', color: '#2962ff', width: 1.5 },
                { key: 'd', label: '%D', color: '#ff6d00', width: 1.5 }
            ],
            levels: [80, 50, 20], decimals: 2,
            title: p => `Stoch ${p.k} ${p.smoothK} ${p.d}`,
            compute: (bars, p) => {
                const hh = rolling(bars.map(b => +b.h), p.k, Math.max);
                const ll = rolling(bars.map(b => +b.l), p.k, Math.min);
                const raw = bars.map((b, i) => hh[i] == null ? null
                    : hh[i] === ll[i] ? 50 : 100 * (+b.c - ll[i]) / (hh[i] - ll[i]));
                const k = sma(raw, p.smoothK);
                return { k, d: sma(k, p.d) };
            }
        },
        {
            id: 'atr', name: 'ATR', overlay: false,
            params: [int('period', '기간', 14)],
            plots: [{ key: 'atr', label: 'ATR', color: '#e91e63', width: 1.5 }],
            decimals: 'price',
            title: p => `ATR ${p.period}`,
            compute: (bars, p) => {
                const tr = bars.map((b, i) => i === 0 ? +b.h - +b.l
                    : Math.max(+b.h - +b.l, Math.abs(+b.h - +bars[i - 1].c), Math.abs(+b.l - +bars[i - 1].c)));
                return { atr: rma(tr, p.period) };
            }
        },
        {
            id: 'cci', name: 'CCI', overlay: false,
            params: [int('period', '기간', 20)],
            plots: [{ key: 'cci', label: 'CCI', color: '#00bcd4', width: 1.5 }],
            levels: [100, 0, -100], decimals: 2,
            title: p => `CCI ${p.period}`,
            compute: (bars, p) => {
                const tp = bars.map(b => (+b.h + +b.l + +b.c) / 3);
                const m = sma(tp, p.period);
                return {
                    cci: tp.map((v, i) => {
                        if (m[i] == null) return null;
                        let md = 0;
                        for (let k = 0; k < p.period; k++) md += Math.abs(tp[i - k] - m[i]);
                        md /= p.period;
                        return md === 0 ? 0 : (v - m[i]) / (0.015 * md);
                    })
                };
            }
        },
        {
            id: 'obv', name: 'OBV (거래량 누적)', overlay: false,
            params: [],
            plots: [{ key: 'obv', label: 'OBV', color: '#26a69a', width: 1.5 }],
            decimals: 'volume',
            title: () => 'OBV',
            compute: bars => {
                let acc = 0;
                return {
                    obv: bars.map((b, i) => {
                        if (i > 0) acc += +b.c > +bars[i - 1].c ? +b.v : +b.c < +bars[i - 1].c ? -b.v : 0;
                        return acc;
                    })
                };
            }
        },
        {
            // 백테스트 N9 (상승장 공격형): 최근 n 봉 로그 종가 회귀 기울기의 t 값.
            // t > 진입 기준 → 롱, t < -진입 기준 → 숏, |t| < 청산 기준 → 중립, 그 사이는 이전 상태 유지
            id: 'regt', name: '회귀기울기 t값 (상승장 공격형)', overlay: false,
            params: [
                int('period', '기간', 50, 5, 500), num('enter', '진입 기준', 3, 0.1, 20, 0.1), num('exit', '청산 기준', 1, 0.1, 20, 0.1),
                color('upColor', '롱 색', '#26a69a'), color('downColor', '숏 색', '#ef5350'), color('flatColor', '중립 색', '#787b86')
            ],
            plots: [{ key: 't', label: 't', type: 'histogram', color: '#787b86', width: 1, noColor: true }],
            levels: p => [p.enter, p.exit, 0, -p.exit, -p.enter], decimals: 2,
            title: p => `회귀기울기 t ${p.period} (진입 ±${p.enter} / 청산 ±${p.exit})`,
            compute: (bars, p) => {
                const len = bars.length, L = p.period, lc = bars.map(b => Math.log(+b.c));
                const t = N(len), _state = N(len);
                const xm = (L - 1) / 2;
                let sxx = 0;
                for (let j = 0; j < L; j++) sxx += (j - xm) ** 2;
                let s = 0;
                for (let i = L - 1; i < len; i++) {
                    let ym = 0;
                    for (let j = 0; j < L; j++) ym += lc[i - L + 1 + j];
                    ym /= L;
                    let sxy = 0;
                    for (let j = 0; j < L; j++) sxy += (j - xm) * (lc[i - L + 1 + j] - ym);
                    const beta = sxy / sxx;
                    let se = 0;
                    for (let j = 0; j < L; j++) { const e = lc[i - L + 1 + j] - ym - beta * (j - xm); se += e * e; }
                    const v = se > 0 ? beta / Math.sqrt(se / (L - 2) / sxx) : 0;
                    t[i] = v;
                    s = v > p.enter ? 1 : v < -p.enter ? -1 : Math.abs(v) < p.exit ? 0 : s;
                    _state[i] = s;
                }
                return { t, _state };
            },
            pointColor: (key, vals, i, p, all) => stateColor(all._state[i], p)
        },
        {
            // 변동성 상태: 지금 ATR(가격 대비 %) 이 직전 n 봉 중 몇 % 보다 큰지 (0~100).
            // 백테스트: 70↑ 판정 후 20봉 동안 평소보다 크게 움직인 비율 69%, 30↓ 판정 후 조용했던 비율 68% (방향은 알려주지 않음)
            id: 'volstate', name: '변동성 상태 (ATR 백분위)', overlay: false,
            params: [
                int('atr', 'ATR 기간', 14, 2, 500), int('lookback', '비교 봉 수', 200, 20, 1000),
                int('hi', '높음 기준', 70, 50, 100), int('lo', '낮음 기준', 30, 0, 50),
                color('hiColor', '높음 색', '#ff9800'), color('loColor', '낮음 색', '#2962ff'), color('midColor', '보통 색', '#787b86')
            ],
            plots: [{ key: 'pct', label: '백분위', type: 'histogram', color: '#787b86', width: 1, noColor: true }],
            levels: p => [p.hi, 50, p.lo], decimals: 0,
            title: p => `변동성 상태 ATR${p.atr} / ${p.lookback}봉`,
            compute: (bars, p) => {
                const atr = rma(trueRange(bars), p.atr);
                const ap = atr.map((v, i) => v == null ? null : v / +bars[i].c);
                const pct = N(bars.length);
                for (let i = p.atr + p.lookback; i < bars.length; i++) {
                    let k = 0;
                    for (let j = i - p.lookback; j < i; j++) if (ap[j] < ap[i]) k++;
                    pct[i] = 100 * k / p.lookback;
                }
                return { pct };
            },
            pointColor: (key, vals, i, p) => vals[i] >= p.hi ? p.hiColor : vals[i] <= p.lo ? p.loColor : p.midColor
        }
    ];
    const DEF = Object.fromEntries(DEFS.map(d => [d.id, d]));

    // ================================================================ 저장
    function defaultParams(def) { return Object.fromEntries(def.params.map(p => [p.key, p.def])); }
    function defaultStyles(def) { return Object.fromEntries(def.plots.map(p => [p.key, { color: p.color, width: p.width }])); }
    function newUid() { return Date.now().toString(36) + Math.random().toString(36).slice(2, 6); }
    function newInstance(defId) {
        const def = DEF[defId];
        const params = defaultParams(def);
        if (defId === 'cloud') { params.v2 = true; params.v3 = true; params.v4 = true; } // 새로 추가한 구름대는 이전(migration) 대상 아님
        return { uid: newUid(), def: defId, params, styles: defaultStyles(def), hidden: false };
    }

    function loadInstances(key) {
        try {
            // 차트 창별 키에 저장된 게 없으면 기본(첫 화면) 구성을 복사해 시작
            const raw = localStorage.getItem(key) || localStorage.getItem(STORE_KEY);
            if (raw) {
                return JSON.parse(raw).filter(x => DEF[x.def]).map(x => {
                    const params = { ...defaultParams(DEF[x.def]), ...x.params };
                    // 구름대 초기 버전: 흰색 기준이 '차트 봉' 이라 차트를 바꾸면 선 순서가 뒤집힘 → 1분 기준으로 이전
                    if (x.def === 'cloud' && !params.v2) { if (params.tf1 === '0') params.tf1 = '1'; params.v2 = true; }
                    // v3: 이전 기본값(고정 1/5/15분)을 차트 배수(×1/×5/×15)로 → 분봉마다 다르게 표시. 직접 바꾼 설정은 유지
                    if (x.def === 'cloud' && !params.v3) {
                        if (params.tf1 === '1' && params.tf2 === '5' && params.tf3 === '15') {
                            params.tf1 = 'x1'; params.tf2 = 'x5'; params.tf3 = 'x15';
                        }
                        params.v3 = true;
                    }
                    // v4: 흰색 기본 기간 270 → 200 (BTC/ETH 1·5·15분봉 비교 테스트 결과). 직접 바꾼 값은 유지
                    if (x.def === 'cloud' && !params.v4) {
                        if (Number(params.n1) === 270) params.n1 = 200;
                        params.v4 = true;
                    }
                    return { ...x, params, styles: { ...defaultStyles(DEF[x.def]), ...x.styles } };
                });
            }
            // 이전 버전(방향 색상 이동평균 단일 지표) 설정 이전
            const legacy = JSON.parse(localStorage.getItem(LEGACY_KEY) || 'null');
            const inst = newInstance('dirma');
            if (legacy) {
                Object.assign(inst.params, { type: legacy.type, period: legacy.period, upColor: legacy.upColor, downColor: legacy.downColor });
                inst.styles.ma.width = legacy.width;
                inst.hidden = legacy.enabled === false;
            }
            return [inst];
        } catch (e) {
            return [newInstance('dirma')];
        }
    }

    // ================================================================ 볼린저 밴드 채우기 (시리즈 프리미티브)
    function bandFill(chart, series, getBand) {
        return {
            paneViews: () => [{
                zOrder: () => 'bottom',
                renderer: () => ({
                    draw: target => target.useMediaCoordinateSpace(({ context: ctx }) => {
                        const band = getBand();
                        if (!band || band.hidden) return;
                        const range = chart.timeScale().getVisibleLogicalRange();
                        if (!range) return;
                        const from = Math.max(0, Math.floor(range.from) - 1);
                        const to = Math.min(band.upper.length - 1, Math.ceil(range.to) + 1);
                        const top = [], bottom = [];
                        for (let i = from; i <= to; i++) {
                            if (band.upper[i] == null || band.lower[i] == null) continue;
                            const x = chart.timeScale().logicalToCoordinate(i);
                            const yu = series.priceToCoordinate(band.upper[i]);
                            const yl = series.priceToCoordinate(band.lower[i]);
                            if (x == null || yu == null || yl == null) continue;
                            top.push([x, yu]);
                            bottom.push([x, yl]);
                        }
                        if (top.length < 2) return;
                        ctx.beginPath();
                        top.forEach(([x, y], k) => k ? ctx.lineTo(x, y) : ctx.moveTo(x, y));
                        for (let k = bottom.length - 1; k >= 0; k--) ctx.lineTo(bottom[k][0], bottom[k][1]);
                        ctx.closePath();
                        ctx.fillStyle = band.color;
                        ctx.fill();
                    })
                })
            }]
        };
    }

    function rgba(hex, a) {
        const n = parseInt(hex.slice(1), 16);
        return `rgba(${(n >> 16) & 255},${(n >> 8) & 255},${n & 255},${a})`;
    }

    // ================================================================ 매니저
    function attach(opts) {
        const { chart, container, button, getBars } = opts;
        const getPricePrecision = opts.getPricePrecision || (() => 2);
        const storeKey = opts.storageKey || STORE_KEY;   // 차트 창마다 다른 지표 구성
        let instances = loadInstances(storeKey);
        const runtime = new Map();      // uid → { series: {key: api}, values: {key: []}, priceLines: [], band }
        let throttleTimer = null, lastUpdate = 0;

        function save() {
            try { localStorage.setItem(storeKey, JSON.stringify(instances)); } catch (e) { /* ignore */ }
        }

        function formatOf(def) {
            const pp = getPricePrecision();
            if (def.decimals === 'volume') return { type: 'volume' };
            const precision = def.decimals === 'price' || def.overlay ? pp : (def.decimals ?? 2);
            return { type: 'price', precision, minMove: Math.pow(10, -precision) };
        }

        // ---------------- 시리즈 생성/제거
        function create(inst) {
            const def = DEF[inst.def];
            const rt = { series: {}, values: {}, priceLines: [], bands: [] };
            let paneIndex = def.overlay ? 0 : chart.panes().length; // 오실레이터는 새 창
            def.plots.forEach(plot => {
                const st = inst.styles[plot.key];
                const base = {
                    color: st.color, priceFormat: formatOf(def), visible: !inst.hidden,
                    priceLineVisible: false, lastValueVisible: def.axisLabels !== false, title: ''
                };
                const s = plot.type === 'histogram'
                    ? chart.addSeries(LWC.HistogramSeries, base, paneIndex)
                    : chart.addSeries(LWC.LineSeries, {
                        ...base, lineWidth: st.width, crosshairMarkerVisible: false,
                        ...(plot.dots ? { lineVisible: false, pointMarkersVisible: true, pointMarkersRadius: 1.5 } : {})
                    }, paneIndex);
                paneIndex = s.getPane().paneIndex(); // 같은 지표의 다른 선은 같은 창에
                rt.series[plot.key] = s;
            });
            makeLevels(inst, rt);
            rt.bands = (def.fill || []).map(f => {
                const band = { upper: [], lower: [], color: 'transparent', hidden: inst.hidden };
                rt.series[f.lower].attachPrimitive(bandFill(chart, rt.series[f.lower], () => band));
                return band;
            });
            runtime.set(inst.uid, rt);
            layoutPanes();
        }

        /** 기준선 (levels 가 함수면 설정값에 따라 다시 그림) */
        function makeLevels(inst, rt) {
            const def = DEF[inst.def];
            const first = rt.series[def.plots.find(p => p.type !== 'histogram')?.key ?? def.plots[0].key];
            rt.priceLines.forEach(pl => first.removePriceLine(pl));
            rt.priceLines = [];
            const levels = typeof def.levels === 'function' ? def.levels(inst.params) : (def.levels || []);
            levels.forEach(lv => rt.priceLines.push(first.createPriceLine({
                price: lv, color: '#787b86', lineWidth: 1, lineStyle: lv === 50 || lv === 0 ? 3 : 2,
                axisLabelVisible: false, title: ''
            })));
        }

        function destroy(inst) {
            const rt = runtime.get(inst.uid);
            if (!rt) return;
            const def = DEF[inst.def];
            const paneIdx = Object.values(rt.series)[0]?.getPane().paneIndex();
            const paneCount = chart.panes().length;
            Object.values(rt.series).forEach(s => chart.removeSeries(s));
            // v5 는 마지막 시리즈가 빠진 창을 자동 제거하기도 한다 → 창 수가 그대로이고 비어 있을 때만 직접 제거
            if (!def.overlay && paneIdx > 0 && chart.panes().length === paneCount) {
                const pane = chart.panes()[paneIdx];
                if (pane && pane.getSeries().length === 0) chart.removePane(paneIdx);
            }
            runtime.delete(inst.uid);
            layoutPanes();
        }

        /** 메인 차트 3 : 지표 창 1 비율 */
        function layoutPanes() {
            const panes = chart.panes();
            panes.forEach((p, i) => p.setStretchFactor(i === 0 ? 3 : 1));
        }

        // ---------------- 데이터 계산/반영
        function computeInst(inst, bars) {
            const def = DEF[inst.def];
            const rt = runtime.get(inst.uid);
            rt.values = def.compute(bars, inst.params);
            (def.fill || []).forEach((f, k) => {
                const band = rt.bands[k];
                band.upper = rt.values[f.upper];
                band.lower = rt.values[f.lower];
                band.hidden = inst.hidden;
                // 색: 고정색 또는 상단 선 색 / 진하기: 고정값 또는 파라미터
                const opacity = typeof f.opacity === 'string' ? Number(inst.params[f.opacity]) : f.opacity;
                band.color = rgba(f.color || inst.styles[f.upper].color, opacity);
            });
            return rt;
        }

        function pointOf(def, inst, plot, vals, bars, i) {
            const pt = { time: Math.floor(bars[i].t / 1000), value: vals[i] };
            if (def.pointColor && plot.noColor) pt.color = def.pointColor(plot.key, vals, i, inst.params, runtime.get(inst.uid).values);
            return pt;
        }

        function fillInst(inst, bars) {
            const def = DEF[inst.def];
            const rt = computeInst(inst, bars);
            def.plots.forEach(plot => {
                const vals = rt.values[plot.key];
                const data = [];
                for (let i = 0; i < bars.length; i++) {
                    if (vals[i] != null && isFinite(vals[i])) data.push(pointOf(def, inst, plot, vals, bars, i));
                    else if (plot.gaps && data.length) data.push({ time: Math.floor(bars[i].t / 1000) }); // 빈 점 → 선 끊김
                }
                rt.series[plot.key].applyOptions({ priceFormat: formatOf(def) });
                rt.series[plot.key].setData(data);
            });
        }

        function setData() {
            const bars = getBars();
            instances.forEach(inst => fillInst(inst, bars));
            renderLegend();
        }

        /** 실시간: 재계산 후 마지막 점만 반영 (이전 봉 값은 확정되어 변하지 않음) */
        function update() {
            const now = Date.now();
            if (now - lastUpdate < THROTTLE_MS) {
                if (!throttleTimer) throttleTimer = setTimeout(() => { throttleTimer = null; update(); }, THROTTLE_MS);
                return;
            }
            lastUpdate = now;
            const bars = getBars();
            const i = bars.length - 1;
            if (i < 0) return;
            instances.forEach(inst => {
                const def = DEF[inst.def];
                const rt = computeInst(inst, bars);
                def.plots.forEach(plot => {
                    const vals = rt.values[plot.key];
                    if (vals[i] == null || !isFinite(vals[i])) {
                        if (plot.gaps) try { rt.series[plot.key].update({ time: Math.floor(bars[i].t / 1000) }); } catch (e) { /* ignore */ }
                        return;
                    }
                    try { rt.series[plot.key].update(pointOf(def, inst, plot, vals, bars, i)); } catch (e) { fillInst(inst, bars); }
                });
            });
            if (!lastCrosshair) renderLegendValues(null);
        }

        // ---------------- 지표 추가/변경/삭제
        function add(defId) {
            const inst = newInstance(defId);
            instances.push(inst);
            create(inst);
            fillInst(inst, getBars());
            save();
            renderLegend();
            return inst;
        }

        function remove(uid) {
            const inst = instances.find(x => x.uid === uid);
            if (!inst) return;
            destroy(inst);
            instances = instances.filter(x => x.uid !== uid);
            save();
            renderLegend();
        }

        function toggleHidden(uid) {
            const inst = instances.find(x => x.uid === uid);
            if (!inst) return;
            inst.hidden = !inst.hidden;
            const rt = runtime.get(uid);
            Object.values(rt.series).forEach(s => s.applyOptions({ visible: !inst.hidden }));
            rt.bands.forEach(b => { b.hidden = inst.hidden; });
            save();
            renderLegend();
        }

        function change(uid, patch) {
            const inst = instances.find(x => x.uid === uid);
            if (!inst) return;
            if (patch.params) Object.assign(inst.params, patch.params);
            if (patch.styles) Object.entries(patch.styles).forEach(([k, v]) => Object.assign(inst.styles[k], v));
            const rt = runtime.get(uid);
            DEF[inst.def].plots.forEach(plot => {
                const st = inst.styles[plot.key];
                rt.series[plot.key].applyOptions(plot.type === 'histogram' ? { color: st.color } : { color: st.color, lineWidth: st.width });
            });
            if (typeof DEF[inst.def].levels === 'function') makeLevels(inst, rt);
            fillInst(inst, getBars());
            save();
            renderLegend();
        }

        // ================================================================ 범례 (각 창 좌상단)
        const legendRoot = document.createElement('div');
        legendRoot.className = 'ind-legends';
        legendRoot.dataset.chartUi = '1';   // 그리기 도구가 이 영역 클릭을 가로채지 않도록
        container.appendChild(legendRoot);
        let lastCrosshair = null;

        function fmtValue(def, v) {
            if (v == null || !isFinite(v)) return '';
            if (def.decimals === 'volume') {
                const a = Math.abs(v);
                return a >= 1e9 ? (v / 1e9).toFixed(2) + 'B' : a >= 1e6 ? (v / 1e6).toFixed(2) + 'M' : a >= 1e3 ? (v / 1e3).toFixed(2) + 'K' : v.toFixed(0);
            }
            const p = def.decimals === 'price' || def.overlay ? getPricePrecision() : (def.decimals ?? 2);
            return v.toFixed(p);
        }

        /** 창 추가/삭제 직후에는 차트가 다음 프레임에 레이아웃을 다시 잡으므로 그 뒤에 한 번 더 그린다 */
        function renderLegend() {
            renderLegendNow();
            requestAnimationFrame(() => requestAnimationFrame(renderLegendNow));
        }

        function renderLegendNow() {
            legendRoot.innerHTML = '';
            const cRect = container.getBoundingClientRect();
            const groups = new Map(); // paneIndex → element
            chart.panes().forEach((pane, idx) => {
                const el = pane.getHTMLElement();
                const top = el ? el.getBoundingClientRect().top - cRect.top : 0;
                const g = document.createElement('div');
                g.className = 'ind-legend-group';
                g.style.top = (top + 4) + 'px';
                legendRoot.appendChild(g);
                groups.set(idx, g);
            });
            instances.forEach(inst => {
                const rt = runtime.get(inst.uid);
                const def = DEF[inst.def];
                const pane = Object.values(rt.series)[0].getPane().paneIndex();
                const row = document.createElement('div');
                row.className = 'ind-legend' + (inst.hidden ? ' is-hidden' : '');
                row.dataset.uid = inst.uid;
                const chip = inst.params.upColor && inst.params.downColor
                    ? `linear-gradient(90deg,${inst.params.upColor} 50%,${inst.params.downColor} 50%)`
                    : inst.styles[def.plots.find(p => !p.noColor)?.key ?? def.plots[0].key].color;
                row.innerHTML = `<span class="ind-legend-chip" style="background:${chip}"></span>`
                    + `<span class="ind-legend-name">${def.title(inst.params)}</span>`
                    + `<span class="ind-legend-vals"></span>`
                    + `<span class="ind-legend-btns">`
                    + `<button type="button" data-act="settings" title="설정">⚙</button>`
                    + `<button type="button" data-act="hide" title="${inst.hidden ? '보이기' : '숨기기'}">${inst.hidden ? '◌' : '●'}</button>`
                    + `<button type="button" data-act="remove" title="삭제">✕</button></span>`;
                (groups.get(pane) || legendRoot).appendChild(row);
            });
            renderLegendValues(lastCrosshair);
        }

        function renderLegendValues(param) {
            const bars = getBars();
            instances.forEach(inst => {
                const rt = runtime.get(inst.uid);
                const def = DEF[inst.def];
                const row = legendRoot.querySelector(`.ind-legend[data-uid="${inst.uid}"] .ind-legend-vals`);
                if (!row || !rt) return;
                let idx = bars.length - 1;
                if (param && param.logical != null) idx = Math.min(Math.max(Math.round(param.logical), 0), bars.length - 1);
                if (idx < 0) { row.innerHTML = ''; return; } // 데이터 로드 전
                row.innerHTML = def.plots.map(plot => {
                    const vals = rt.values[plot.key];
                    if (!vals) return '';
                    const v = vals[idx];
                    const c = def.pointColor && plot.noColor
                        ? def.pointColor(plot.key, vals, idx, inst.params, rt.values) : inst.styles[plot.key].color;
                    return `<span style="color:${c}">${fmtValue(def, v)}</span>`;
                }).join(' ');
            });
        }

        chart.subscribeCrosshairMove(param => {
            lastCrosshair = param && param.time ? param : null;
            renderLegendValues(lastCrosshair);
        });
        // 창 크기/분할선 이동 시 범례 위치 재계산
        new ResizeObserver(() => renderLegend()).observe(container);
        container.addEventListener('mouseup', () => setTimeout(renderLegend, 0));

        legendRoot.addEventListener('click', e => {
            const btn = e.target.closest('button[data-act]');
            const row = e.target.closest('.ind-legend');
            if (!row) return;
            const uid = row.dataset.uid;
            const act = btn ? btn.dataset.act : 'settings';
            if (act === 'remove') remove(uid);
            else if (act === 'hide') toggleHidden(uid);
            else openPanel(uid);
        });

        // ================================================================ 지표 패널 (추가 목록 / 적용된 지표 / 설정)
        let panel = null;

        function closePanel() { panel?.remove(); panel = null; }

        function openPanel(editUid) {
            closePanel();
            panel = document.createElement('div');
            panel.className = 'ind-panel';
            panel.dataset.chartUi = '1';
            button.parentElement.appendChild(panel);
            editUid ? renderSettings(editUid) : renderList();
        }

        function renderList(query = '') {
            const q = query.trim().toLowerCase();
            const match = d => !q || d.name.toLowerCase().includes(q) || d.id.includes(q);
            const section = (title, list) => list.length
                ? `<div class="ind-section">${title}</div>` + list.map(d =>
                    `<div class="ind-def" data-def="${d.id}"><span>${d.name}</span><span class="ind-add">+ 추가</span></div>`).join('')
                : '';
            panel.innerHTML = `
                <input type="search" class="form-control form-control-sm ind-search" placeholder="지표 검색 (예: RSI, 볼린저)" value="${query.replace(/"/g, '&quot;')}">
                <div class="ind-scroll">
                    ${section('가격 위에 표시', DEFS.filter(d => d.overlay && match(d)))}
                    ${section('아래 별도 창', DEFS.filter(d => !d.overlay && match(d)))}
                    <div class="ind-section">적용된 지표 (${instances.length})</div>
                    ${instances.length ? instances.map(inst => `
                        <div class="ind-applied${inst.hidden ? ' is-hidden' : ''}" data-uid="${inst.uid}">
                            <span>${DEF[inst.def].title(inst.params)}</span>
                            <span class="ind-applied-btns">
                                <button type="button" data-act="settings" title="설정">⚙</button>
                                <button type="button" data-act="hide" title="${inst.hidden ? '보이기' : '숨기기'}">${inst.hidden ? '◌' : '●'}</button>
                                <button type="button" data-act="remove" title="삭제">✕</button>
                            </span>
                        </div>`).join('') : '<div class="ind-empty">없음</div>'}
                </div>`;
            const search = panel.querySelector('.ind-search');
            search.addEventListener('input', () => {
                const pos = search.selectionStart;
                renderList(search.value);
                const s2 = panel.querySelector('.ind-search');
                s2.focus();
                s2.setSelectionRange(pos, pos);
            });
            panel.querySelectorAll('.ind-def').forEach(el => el.addEventListener('click', () => {
                add(el.dataset.def);
                renderList(panel.querySelector('.ind-search').value);
            }));
            panel.querySelectorAll('.ind-applied').forEach(el => el.addEventListener('click', e => {
                const act = e.target.closest('button[data-act]')?.dataset.act || 'settings';
                const uid = el.dataset.uid;
                if (act === 'remove') { remove(uid); renderList(panel.querySelector('.ind-search').value); }
                else if (act === 'hide') { toggleHidden(uid); renderList(panel.querySelector('.ind-search').value); }
                else renderSettings(uid);
            }));
        }

        function renderSettings(uid) {
            const inst = instances.find(x => x.uid === uid);
            if (!inst) { renderList(); return; }
            const def = DEF[inst.def];
            const field = p => {
                const v = inst.params[p.key];
                if (p.type === 'select') {
                    return `<select class="form-select form-select-sm" data-param="${p.key}">${p.options.map(([val, label]) =>
                        `<option value="${val}" ${v === val ? 'selected' : ''}>${label}</option>`).join('')}</select>`;
                }
                if (p.type === 'color') return `<input type="color" data-param="${p.key}" value="${v}">`;
                return `<input type="number" class="form-control form-control-sm" data-param="${p.key}" value="${v}"
                            min="${p.min}" max="${p.max}" step="${p.step || 1}">`;
            };
            panel.innerHTML = `
                <div class="ind-settings-head">
                    <button type="button" class="ind-back" title="목록으로">←</button>
                    <b>${def.name}</b>
                </div>
                ${def.params.length ? '<div class="ind-section">입력값</div>' : ''}
                ${def.params.map(p => `<label class="ind-row">${p.label} ${field(p)}</label>`).join('')}
                ${def.plots.some(p => !p.noColor) ? '<div class="ind-section">스타일</div>' : ''}
                ${def.plots.filter(p => !p.noColor).map(p => `
                    <label class="ind-row">${p.label}
                        <span class="ind-style">
                            <input type="color" data-style="${p.key}" data-prop="color" value="${inst.styles[p.key].color}">
                            ${p.type === 'histogram' ? '' : `<select class="form-select form-select-sm" data-style="${p.key}" data-prop="width">
                                ${[1, 1.5, 2, 3, 4].map(w => `<option value="${w}" ${inst.styles[p.key].width === w ? 'selected' : ''}>${w}px</option>`).join('')}
                            </select>`}
                        </span>
                    </label>`).join('')}
                ${def.plots.some(p => p.noColor && p.type !== 'histogram') ? `
                    <label class="ind-row">굵기
                        <select class="form-select form-select-sm" data-style="${def.plots[0].key}" data-prop="width">
                            ${[1, 2, 3, 4].map(w => `<option value="${w}" ${inst.styles[def.plots[0].key].width === w ? 'selected' : ''}>${w}px</option>`).join('')}
                        </select></label>` : ''}
                <div class="ind-actions">
                    <button type="button" class="btn btn-sm btn-outline-secondary" data-reset>기본값</button>
                    <button type="button" class="btn btn-sm btn-outline-danger" data-remove>삭제</button>
                    <button type="button" class="btn btn-sm btn-primary" data-close>닫기</button>
                </div>`;
            panel.querySelector('.ind-back').addEventListener('click', () => renderList());
            panel.querySelector('[data-close]').addEventListener('click', closePanel);
            panel.querySelector('[data-remove]').addEventListener('click', () => { remove(uid); renderList(); });
            panel.querySelector('[data-reset]').addEventListener('click', () => {
                change(uid, { params: defaultParams(def), styles: defaultStyles(def) });
                renderSettings(uid);
            });
            panel.addEventListener('change', e => {
                const t = e.target;
                if (t.dataset.param) {
                    const p = def.params.find(x => x.key === t.dataset.param);
                    let v = t.value;
                    if (p.type === 'int') v = Math.min(p.max, Math.max(p.min, parseInt(v, 10) || p.def));
                    if (p.type === 'num') v = Math.min(p.max, Math.max(p.min, parseFloat(v) || p.def));
                    t.value = v;
                    change(uid, { params: { [p.key]: v } });
                } else if (t.dataset.style) {
                    const v = t.dataset.prop === 'width' ? Number(t.value) : t.value;
                    change(uid, { styles: { [t.dataset.style]: { [t.dataset.prop]: v } } });
                }
            });
        }

        button.addEventListener('click', e => { e.stopPropagation(); panel ? closePanel() : openPanel(); });
        document.addEventListener('mousedown', e => {
            if (panel && !panel.contains(e.target) && !button.contains(e.target) && !legendRoot.contains(e.target)) closePanel();
        });

        // ================================================================ 초기화
        instances.forEach(create);

        return {
            setData,
            update,
            add,
            remove,
            list: () => instances.map(i => ({ uid: i.uid, def: i.def, params: { ...i.params }, hidden: i.hidden })),
            values: uid => runtime.get(uid)?.values
        };
    }

    global.TVIndicators = {
        attach,
        defs: DEFS.map(d => ({ id: d.id, name: d.name, overlay: d.overlay })),
        // 검증/테스트용: 같은 데이터로 계산 결과를 확인할 수 있게 노출
        _compute: (defId, bars, params) => DEF[defId].compute(bars, { ...defaultParams(DEF[defId]), ...params })
    };
})(window);
