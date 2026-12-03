/* 차트 그리기 도구 (TradingView 스타일)
 * Lightweight Charts 시리즈 프리미티브(attachPrimitive)로 구현 — 차트 렌더링 주기에 함께 그려지므로
 * 팬/줌/실시간 갱신/과거 캔들 추가 로드 시에도 위치가 정확히 유지된다.
 *
 * 좌표 저장: 각 점은 {t: 시간(초, 소수 가능), p: 가격}. 인덱스가 아닌 시간 기준이라
 * 인터벌을 바꾸거나 과거 데이터가 앞에 붙어도 같은 위치에 그려진다. (심볼별 localStorage 저장)
 *
 * 조작: 도구 선택 → 차트 클릭으로 점 지정 (채널은 3점) / 커서 모드에서 도형 클릭=선택, 드래그=이동,
 *       점(핸들) 드래그=점 이동 / 선택 시 상단 설정 바(색상·굵기·선종류·채움·연장·잠금·복제·삭제)
 *       Delete=선택 삭제 / Esc=그리기 취소·선택 해제
 */
(function (global) {
    'use strict';

    const TOOLS = [
        { id: 'cursor', title: '커서 (선택/이동)', points: 0,
          icon: '<path d="M5 3l12 9-5 1 3 6-2 1-3-6-4 4z" fill="currentColor"/>' },
        { id: 'trend', title: '추세선', points: 2,
          icon: '<line x1="4" y1="18" x2="18" y2="5" stroke="currentColor" stroke-width="1.6"/><circle cx="4" cy="18" r="2" fill="currentColor"/><circle cx="18" cy="5" r="2" fill="currentColor"/>' },
        { id: 'ray', title: '레이 (한쪽 연장선)', points: 2,
          icon: '<line x1="4" y1="18" x2="21" y2="3" stroke="currentColor" stroke-width="1.6"/><circle cx="4" cy="18" r="2" fill="currentColor"/><circle cx="11" cy="12" r="2" fill="currentColor"/>' },
        { id: 'hline', title: '수평선', points: 1,
          icon: '<line x1="2" y1="11" x2="20" y2="11" stroke="currentColor" stroke-width="1.6"/><circle cx="11" cy="11" r="2" fill="currentColor"/>' },
        { id: 'vline', title: '수직선', points: 1,
          icon: '<line x1="11" y1="2" x2="11" y2="20" stroke="currentColor" stroke-width="1.6"/><circle cx="11" cy="11" r="2" fill="currentColor"/>' },
        { id: 'channel', title: '평행 채널 (3점)', points: 3,
          icon: '<line x1="3" y1="14" x2="15" y2="4" stroke="currentColor" stroke-width="1.6"/><line x1="7" y1="19" x2="19" y2="9" stroke="currentColor" stroke-width="1.6"/>' },
        { id: 'fib', title: '피보나치 되돌림', points: 2,
          icon: '<g stroke="currentColor" stroke-width="1.4"><line x1="3" y1="4" x2="19" y2="4"/><line x1="3" y1="9" x2="19" y2="9"/><line x1="3" y1="13" x2="19" y2="13"/><line x1="3" y1="18" x2="19" y2="18"/></g>' },
        { id: 'rect', title: '사각형', points: 2,
          icon: '<rect x="4" y="6" width="14" height="10" fill="none" stroke="currentColor" stroke-width="1.6"/>' }
    ];
    const POINTS_NEEDED = Object.fromEntries(TOOLS.map(t => [t.id, t.points]));
    const TOOL_NAMES = Object.fromEntries(TOOLS.map(t => [t.id, t.title.replace(/ \(.*\)/, '')]));
    const FIB_LEVELS = [0, 0.236, 0.382, 0.5, 0.618, 0.786, 1];
    const PALETTE = [
        '#2962ff', '#00bcd4', '#089981', '#4caf50', '#8bc34a', '#ffeb3b', '#ff9800', '#f44336',
        '#e91e63', '#9c27b0', '#673ab7', '#ffffff', '#b2b5be', '#787b86', '#434651', '#000000'
    ];
    const LINE_STYLES = { solid: '실선', dashed: '파선', dotted: '점선' };
    const HAS_FILL = { rect: true, channel: true, fib: true };
    const HIT_PX = 6;       // 선 선택 허용 거리
    const HANDLE_PX = 7;    // 점(핸들) 선택 허용 거리
    const DEFAULTS_KEY = 'tv.drawings.defaults';
    const ICON = svg => `<svg width="22" height="22" viewBox="0 0 22 22">${svg}</svg>`;
    const SMALL = svg => `<svg width="18" height="18" viewBox="0 0 22 22">${svg}</svg>`;

    /** 저장된 예전 도형(속성 없음)도 안전하게 읽도록 기본값 채움 */
    function normalize(d) {
        return Object.assign({
            color: '#2962ff', width: 1, style: 'solid', locked: false,
            fill: true, fillOpacity: d.type === 'fib' ? 0.06 : 0.12,
            extendLeft: false, extendRight: false, showPrice: true
        }, d);
    }

    function attach(opts) {
        const { chart, series, container, toolbar, getBars, getStep } = opts;
        let storageKey = opts.storageKey;              // 심볼 전환 시 setContext 로 교체
        let pricePrecision = opts.pricePrecision ?? 2;

        let drawings = load();
        let defaults = loadDefaults();
        let selectedId = null;
        let tool = 'cursor';
        let hidden = false;
        let pending = null;     // 그리는 중: {type, ..style, points[], hover}
        let drag = null;        // 이동 중: {id, handle, startX, startY, orig[]}
        let requestUpdate = () => {};

        // ================================================================ 좌표 변환
        // 시간(초) ↔ 논리 인덱스: 데이터 범위 안은 봉 사이 보간, 밖은 봉 간격으로 외삽
        function barTime(bars, i) { return bars[i].t / 1000; }

        function timeToLogical(t) {
            const bars = getBars();
            const n = bars.length;
            if (!n) return null;
            const step = getStep();
            if (t <= barTime(bars, 0)) return (t - barTime(bars, 0)) / step;
            if (t >= barTime(bars, n - 1)) return (n - 1) + (t - barTime(bars, n - 1)) / step;
            let lo = 0, hi = n - 1;
            while (hi - lo > 1) {
                const mid = (lo + hi) >> 1;
                if (barTime(bars, mid) <= t) lo = mid; else hi = mid;
            }
            return lo + (t - barTime(bars, lo)) / (barTime(bars, hi) - barTime(bars, lo));
        }

        function logicalToTime(l) {
            const bars = getBars();
            const n = bars.length;
            if (!n) return null;
            const step = getStep();
            if (l <= 0) return barTime(bars, 0) + l * step;
            if (l >= n - 1) return barTime(bars, n - 1) + (l - (n - 1)) * step;
            const i = Math.floor(l);
            return barTime(bars, i) + (l - i) * (barTime(bars, i + 1) - barTime(bars, i));
        }

        function xOf(t) {
            const l = timeToLogical(t);
            return l == null ? null : chart.timeScale().logicalToCoordinate(l);
        }

        function yOf(p) { return series.priceToCoordinate(p); }

        function toPx(pt) {
            const x = xOf(pt.t), y = yOf(pt.p);
            return (x == null || y == null) ? null : { x, y };
        }

        function fromPx(x, y) {
            const l = chart.timeScale().coordinateToLogical(x);
            const p = series.coordinateToPrice(y);
            if (l == null || p == null) return null;
            return { t: logicalToTime(l), p };
        }

        // ================================================================ 기하 계산
        function channelGeometry(pts) {
            // p0-p1 기준선, p2 를 지나는 평행선 (가격 오프셋 = p2 가격 - 기준선의 p2 시점 가격)
            const [a, b, c] = pts;
            const la = timeToLogical(a.t), lb = timeToLogical(b.t), lc = timeToLogical(c.t);
            const baseAtC = lb === la ? a.p : a.p + (b.p - a.p) * (lc - la) / (lb - la);
            const off = c.p - baseAtC;
            return { a, b, a2: { t: a.t, p: a.p + off }, b2: { t: b.t, p: b.p + off } };
        }

        /** p0 → p1 방향으로 화면 끝까지 연장한 점 */
        function rayEnd(p0, p1, w, h) {
            const dx = p1.x - p0.x, dy = p1.y - p0.y;
            if (dx === 0 && dy === 0) return p1;
            const ks = [];
            if (dx > 0) ks.push((w - p0.x) / dx); else if (dx < 0) ks.push(-p0.x / dx);
            if (dy > 0) ks.push((h - p0.y) / dy); else if (dy < 0) ks.push(-p0.y / dy);
            const k = Math.max(1, Math.min(...ks.filter(v => v > 0).concat([1e6])));
            return { x: p0.x + dx * k, y: p0.y + dy * k };
        }

        /** 추세선/레이의 실제 그릴 구간 (연장 옵션 반영) */
        function trendSegment(d, a, b, w, h) {
            const right = d.type === 'ray' || d.extendRight;
            const left = d.type !== 'ray' && d.extendLeft;
            return [left ? rayEnd(b, a, w, h) : a, right ? rayEnd(a, b, w, h) : b];
        }

        function fibPrice(pts, lv) { return pts[1].p + (pts[0].p - pts[1].p) * lv; }

        // ================================================================ 렌더링
        function rgba(hex, a) {
            const n = parseInt(hex.slice(1), 16);
            return `rgba(${(n >> 16) & 255},${(n >> 8) & 255},${n & 255},${a})`;
        }

        function dashOf(style, width) {
            if (style === 'dashed') return [6 * Math.max(1, width * 0.75), 4 * Math.max(1, width * 0.75)];
            if (style === 'dotted') return [Math.max(1, width), Math.max(1, width) * 2.5];
            return [];
        }

        function line(ctx, p, q, dash) {
            ctx.setLineDash(dash);
            ctx.beginPath();
            ctx.moveTo(p.x, p.y);
            ctx.lineTo(q.x, q.y);
            ctx.stroke();
        }

        /** 그리는 중인 도형은 마우스 위치(hover)를 다음 점으로 사용해 미리보기 */
        function effectivePoints(d) {
            if (d !== pending || !pending.hover) return d.points;
            return d.points.concat([pending.hover]).slice(0, POINTS_NEEDED[d.type]);
        }

        function drawOne(ctx, d, w, h) {
            const pts = effectivePoints(d);
            if (!pts.length) return;
            const dash = dashOf(d.style, d.width);
            ctx.strokeStyle = d.color;
            ctx.lineWidth = d.width;
            ctx.lineCap = d.style === 'dotted' ? 'round' : 'butt';
            const handles = [];

            switch (d.type) {
                case 'hline': {
                    const y = yOf(pts[0].p);
                    if (y == null) return;
                    line(ctx, { x: 0, y }, { x: w, y }, dash);
                    const x = xOf(pts[0].t);
                    if (x != null) handles.push({ x, y });
                    break;
                }
                case 'vline': {
                    const x = xOf(pts[0].t);
                    if (x == null) return;
                    line(ctx, { x, y: 0 }, { x, y: h }, dash);
                    const y = yOf(pts[0].p);
                    if (y != null) handles.push({ x, y });
                    break;
                }
                case 'trend':
                case 'ray': {
                    const p0 = toPx(pts[0]);
                    if (!p0) return;
                    handles.push(p0);
                    if (pts.length < 2) break;
                    const p1 = toPx(pts[1]);
                    if (!p1) return;
                    handles.push(p1);
                    const [s, e] = trendSegment(d, p0, p1, w, h);
                    line(ctx, s, e, dash);
                    break;
                }
                case 'rect': {
                    const p0 = toPx(pts[0]);
                    if (!p0) return;
                    handles.push(p0);
                    if (pts.length < 2) break;
                    const p1 = toPx(pts[1]);
                    if (!p1) return;
                    handles.push(p1);
                    const x = Math.min(p0.x, p1.x), y = Math.min(p0.y, p1.y);
                    const rw = Math.abs(p1.x - p0.x), rh = Math.abs(p1.y - p0.y);
                    if (d.fill) {
                        ctx.fillStyle = rgba(d.color, d.fillOpacity);
                        ctx.fillRect(x, y, rw, rh);
                    }
                    ctx.setLineDash(dash);
                    ctx.strokeRect(x, y, rw, rh);
                    break;
                }
                case 'channel': {
                    const p0 = toPx(pts[0]);
                    if (!p0) return;
                    handles.push(p0);
                    if (pts.length < 2) break;
                    const p1 = toPx(pts[1]);
                    if (!p1) return;
                    handles.push(p1);
                    if (pts.length < 3) { line(ctx, p0, p1, dash); break; }
                    const g = channelGeometry(pts);
                    const a2 = toPx(g.a2), b2 = toPx(g.b2), c = toPx(pts[2]);
                    if (!a2 || !b2) return;
                    if (d.fill) {
                        ctx.fillStyle = rgba(d.color, d.fillOpacity);
                        ctx.beginPath();
                        ctx.moveTo(p0.x, p0.y); ctx.lineTo(p1.x, p1.y); ctx.lineTo(b2.x, b2.y); ctx.lineTo(a2.x, a2.y);
                        ctx.closePath();
                        ctx.fill();
                    }
                    line(ctx, p0, p1, dash);
                    line(ctx, a2, b2, dash);
                    line(ctx, { x: (p0.x + a2.x) / 2, y: (p0.y + a2.y) / 2 },
                        { x: (p1.x + b2.x) / 2, y: (p1.y + b2.y) / 2 }, [4, 4]);
                    if (c) handles.push(c);
                    break;
                }
                case 'fib': {
                    const p0 = toPx(pts[0]);
                    if (!p0) return;
                    handles.push(p0);
                    if (pts.length < 2) break;
                    const p1 = toPx(pts[1]);
                    if (!p1) return;
                    handles.push(p1);
                    const x0 = Math.min(p0.x, p1.x), x1 = Math.max(p0.x, p1.x);
                    // TradingView 와 동일: 두 번째 점 = 0, 첫 번째 점 = 1
                    const ys = FIB_LEVELS.map(lv => yOf(fibPrice(pts, lv)));
                    if (d.fill) {
                        for (let i = 0; i < ys.length - 1; i++) {
                            if (ys[i] == null || ys[i + 1] == null) continue;
                            ctx.fillStyle = rgba(d.color, d.fillOpacity * (i % 2 ? 0.6 : 1));
                            ctx.fillRect(x0, Math.min(ys[i], ys[i + 1]), x1 - x0, Math.abs(ys[i + 1] - ys[i]));
                        }
                    }
                    line(ctx, p0, p1, [3, 3]);
                    ctx.font = '11px sans-serif';
                    ctx.textBaseline = 'bottom';
                    ctx.fillStyle = d.color;
                    FIB_LEVELS.forEach((lv, i) => {
                        if (ys[i] == null) return;
                        line(ctx, { x: x0, y: ys[i] }, { x: x1, y: ys[i] }, dash);
                        ctx.fillText(`${lv} (${fibPrice(pts, lv).toFixed(pricePrecision)})`, x0 + 2, ys[i] - 2);
                    });
                    break;
                }
            }

            if (d.id === selectedId || d === pending) {
                ctx.setLineDash([]);
                handles.forEach(hp => {
                    ctx.beginPath();
                    ctx.arc(hp.x, hp.y, 4, 0, Math.PI * 2);
                    ctx.fillStyle = d.locked ? d.color : '#ffffff';
                    ctx.fill();
                    ctx.lineWidth = 1.5;
                    ctx.strokeStyle = d.color;
                    ctx.stroke();
                });
            }
        }

        function render(ctx, w, h) {
            if (hidden) return;
            ctx.save();
            drawings.forEach(d => drawOne(ctx, d, w, h));
            if (pending) drawOne(ctx, pending, w, h);
            ctx.restore();
        }

        // ================================================================ 히트 테스트
        function distToSegment(px, py, a, b) {
            const dx = b.x - a.x, dy = b.y - a.y;
            const len2 = dx * dx + dy * dy;
            let t = len2 ? ((px - a.x) * dx + (py - a.y) * dy) / len2 : 0;
            t = Math.max(0, Math.min(1, t));
            return Math.hypot(px - (a.x + t * dx), py - (a.y + t * dy));
        }

        function pointInPoly(x, y, poly) {
            let inside = false;
            for (let i = 0, j = poly.length - 1; i < poly.length; j = i++) {
                const a = poly[i], b = poly[j];
                if ((a.y > y) !== (b.y > y) && x < (b.x - a.x) * (y - a.y) / (b.y - a.y) + a.x) inside = !inside;
            }
            return inside;
        }

        /** @returns {id, handle} handle = 점 인덱스(점 드래그) 또는 -1(도형 전체 이동) */
        function hitTest(x, y) {
            if (hidden) return null;
            const w = chart.timeScale().width();
            const h = mainPaneHeight();
            for (let k = drawings.length - 1; k >= 0; k--) {
                const d = drawings[k];
                const pts = d.points;
                const single = d.type === 'hline' || d.type === 'vline';
                // 1) 점 핸들
                for (let i = 0; i < pts.length; i++) {
                    const hx = xOf(pts[i].t), hy = yOf(pts[i].p);
                    if (hx != null && hy != null && Math.hypot(hx - x, hy - y) <= HANDLE_PX) {
                        return { id: d.id, handle: single ? -1 : i };
                    }
                }
                // 2) 도형 본체
                let hit = false;
                switch (d.type) {
                    case 'hline': { const yy = yOf(pts[0].p); hit = yy != null && Math.abs(yy - y) <= HIT_PX; break; }
                    case 'vline': { const xx = xOf(pts[0].t); hit = xx != null && Math.abs(xx - x) <= HIT_PX; break; }
                    case 'trend':
                    case 'ray': {
                        const a = toPx(pts[0]), b = toPx(pts[1]);
                        if (a && b) {
                            const [s, e] = trendSegment(d, a, b, w, h);
                            hit = distToSegment(x, y, s, e) <= HIT_PX;
                        }
                        break;
                    }
                    case 'rect': {
                        const a = toPx(pts[0]), b = toPx(pts[1]);
                        if (a && b) {
                            const inX = x >= Math.min(a.x, b.x) - HIT_PX && x <= Math.max(a.x, b.x) + HIT_PX;
                            const inY = y >= Math.min(a.y, b.y) - HIT_PX && y <= Math.max(a.y, b.y) + HIT_PX;
                            const nearEdge = Math.min(Math.abs(x - a.x), Math.abs(x - b.x)) <= HIT_PX
                                || Math.min(Math.abs(y - a.y), Math.abs(y - b.y)) <= HIT_PX;
                            hit = inX && inY && (d.fill || nearEdge); // 채움 없으면 테두리만 선택
                        }
                        break;
                    }
                    case 'channel': {
                        const g = channelGeometry(pts);
                        const a = toPx(g.a), b = toPx(g.b), a2 = toPx(g.a2), b2 = toPx(g.b2);
                        if (a && b && a2 && b2) hit = distToSegment(x, y, a, b) <= HIT_PX
                            || distToSegment(x, y, a2, b2) <= HIT_PX || (d.fill && pointInPoly(x, y, [a, b, b2, a2]));
                        break;
                    }
                    case 'fib': {
                        const a = toPx(pts[0]), b = toPx(pts[1]);
                        if (a && b && x >= Math.min(a.x, b.x) - HIT_PX && x <= Math.max(a.x, b.x) + HIT_PX) {
                            hit = FIB_LEVELS.some(lv => {
                                const yy = yOf(fibPrice(pts, lv));
                                return yy != null && Math.abs(yy - y) <= HIT_PX;
                            });
                        }
                        break;
                    }
                }
                if (hit) return { id: d.id, handle: -1 };
            }
            return null;
        }

        // ================================================================ 마우스/키보드
        function rel(e) {
            const r = container.getBoundingClientRect();
            return { x: e.clientX - r.left, y: e.clientY - r.top };
        }

        /** 메인(캔들) 창 높이 — 아래에 지표 창이 있으면 그만큼 작다 */
        function mainPaneHeight() {
            const pane = chart.panes ? chart.panes()[0] : null;
            if (pane && pane.getHeight) return pane.getHeight();
            return container.clientHeight - chart.timeScale().height();
        }

        function inPane(x, y) {
            // 메인 창 안에서만 그린다. 가격축/시간축/지표 창 클릭은 차트 기본 동작에 맡긴다
            return x >= 0 && x <= chart.timeScale().width() && y >= 0 && y <= mainPaneHeight();
        }

        /** 범례·지표 패널 등 차트 위에 얹힌 UI 클릭은 무시 */
        function isChartUi(target) {
            return bar.contains(target) || !!(target.closest && target.closest('[data-chart-ui]'));
        }

        // capture 단계에서 가로채면 차트(팬/스크롤)는 mousedown 을 받지 못한다
        container.addEventListener('mousedown', e => {
            if (e.button !== 0 || isChartUi(e.target)) return;
            closePopovers();
            const { x, y } = rel(e);
            if (!inPane(x, y)) return;

            if (tool !== 'cursor') {
                e.stopPropagation();
                e.preventDefault();
                const pt = fromPx(x, y);
                if (!pt) return;
                if (!pending) pending = normalize({ id: newId(), type: tool, ...defaults, points: [], hover: null });
                pending.points.push(pt);
                if (pending.points.length >= POINTS_NEEDED[pending.type]) finishPending();
                requestUpdate();
                return;
            }

            const hit = hitTest(x, y);
            if (hit) {
                e.stopPropagation();
                e.preventDefault();
                selectedId = hit.id;
                const d = byId(hit.id);
                drag = d.locked ? null : {
                    id: hit.id, handle: hit.handle, startX: x, startY: y, moved: false,
                    orig: d.points.map(p => ({ x: xOf(p.t), y: yOf(p.p), t: p.t, p: p.p }))
                };
            } else {
                selectedId = null;
            }
            updateBar();
            requestUpdate();
        }, true);

        container.addEventListener('mousemove', e => {
            if (!pending || isChartUi(e.target)) return;
            const { x, y } = rel(e);
            pending.hover = fromPx(x, y);
            requestUpdate();
        });

        window.addEventListener('mousemove', e => {
            if (!drag) return;
            const { x, y } = rel(e);
            const dx = x - drag.startX, dy = y - drag.startY;
            if (!drag.moved && Math.hypot(dx, dy) < 2) return;
            drag.moved = true;
            const d = byId(drag.id);
            if (!d) return;
            d.points = drag.orig.map((o, i) => {
                if (drag.handle !== -1 && drag.handle !== i) return { t: o.t, p: o.p };
                const nx = o.x == null ? null : o.x + dx;
                const l = nx == null ? null : chart.timeScale().coordinateToLogical(nx);
                const np = o.y == null ? null : series.coordinateToPrice(o.y + dy);
                return { t: l == null ? o.t : logicalToTime(l), p: np == null ? o.p : np };
            });
            requestUpdate();
        });

        window.addEventListener('mouseup', () => {
            if (!drag) return;
            if (drag.moved) save();
            drag = null;
        });

        document.addEventListener('keydown', e => {
            if (/INPUT|TEXTAREA|SELECT/.test(e.target.tagName)) return;
            if (e.key === 'Escape') {
                pending = null;
                setTool('cursor');
                selectedId = null;
                closePopovers();
                updateBar();
                requestUpdate();
            } else if ((e.key === 'Delete' || e.key === 'Backspace') && selectedId) {
                e.preventDefault();
                removeSelected();
            }
        });

        document.addEventListener('mousedown', e => {
            if (!bar.contains(e.target)) closePopovers();
        });

        // ================================================================ 상태/저장
        function newId() { return Date.now().toString(36) + Math.random().toString(36).slice(2, 7); }
        function byId(id) { return drawings.find(d => d.id === id); }

        function finishPending() {
            const { hover, ...d } = pending;
            drawings.push(d);
            pending = null;
            selectedId = d.id;
            setTool('cursor'); // TradingView 와 동일: 한 번 그리면 커서로 복귀
            save();
            updateBar();
        }

        function removeSelected() {
            if (!selectedId) return;
            drawings = drawings.filter(d => d.id !== selectedId);
            selectedId = null;
            save();
            updateBar();
            requestUpdate();
        }

        function cloneSelected() {
            const d = byId(selectedId);
            if (!d) return;
            const shift = getStep() * 5; // 원본과 겹치지 않게 5봉 오른쪽
            const copy = JSON.parse(JSON.stringify(d));
            copy.id = newId();
            copy.locked = false;
            copy.points = copy.points.map(p => ({ t: p.t + shift, p: p.p }));
            drawings.push(copy);
            selectedId = copy.id;
            save();
            updateBar();
            requestUpdate();
        }

        function clearAll() {
            if (!drawings.length || !confirm('이 심볼의 그림을 모두 지울까요?')) return;
            drawings = [];
            selectedId = null;
            pending = null;
            save();
            updateBar();
            requestUpdate();
        }

        /** 선택 도형 속성 변경 + 새 도형 기본값(색/굵기/선종류)도 갱신 */
        function applyToSelected(patch, live) {
            const d = byId(selectedId);
            if (!d) return;
            Object.assign(d, patch);
            ['color', 'width', 'style'].forEach(k => { if (k in patch) defaults[k] = patch[k]; });
            save();
            saveDefaults();
            if (!live) updateBar(); // live: 색상 선택기 드래그 중 — 바를 다시 만들면 선택기가 닫힘
            requestUpdate();
        }

        function load() {
            try {
                const raw = localStorage.getItem(storageKey);
                const list = raw ? JSON.parse(raw) : [];
                return Array.isArray(list)
                    ? list.filter(d => d && POINTS_NEEDED[d.type] && Array.isArray(d.points)).map(normalize)
                    : [];
            } catch (e) {
                return [];
            }
        }

        function save() {
            try { localStorage.setItem(storageKey, JSON.stringify(drawings)); } catch (e) { /* 저장 불가(사생활 모드 등) */ }
            // 같은 코인을 띄운 다른 차트 창도 다시 읽도록 알림
            global.dispatchEvent(new CustomEvent('tv-drawings-saved', { detail: { key: storageKey, source: instanceId } }));
        }
        const instanceId = Math.random().toString(36).slice(2);
        global.addEventListener('tv-drawings-saved', e => {
            if (e.detail.source === instanceId || e.detail.key !== storageKey) return;
            const keepSelected = drawings.some(d => d.id === selectedId);
            drawings = load();
            if (keepSelected && !drawings.some(d => d.id === selectedId)) { selectedId = null; updateBar(); }
            drag = null;
            requestUpdate();
        });

        function loadDefaults() {
            try {
                return Object.assign({ color: '#2962ff', width: 1, style: 'solid' },
                    JSON.parse(localStorage.getItem(DEFAULTS_KEY) || '{}'));
            } catch (e) {
                return { color: '#2962ff', width: 1, style: 'solid' };
            }
        }

        function saveDefaults() {
            try { localStorage.setItem(DEFAULTS_KEY, JSON.stringify(defaults)); } catch (e) { /* ignore */ }
        }

        // ================================================================ 왼쪽 도구 툴바
        function setTool(id) {
            tool = id;
            if (id !== 'cursor') selectedId = null;
            if (id === 'cursor') pending = null;
            toolbar.querySelectorAll('[data-tool]').forEach(b => b.classList.toggle('active', b.dataset.tool === id));
            container.classList.toggle('drawing-mode', id !== 'cursor');
            updateBar();
            requestUpdate();
        }

        function toolButton(title, svg, onClick, extraClass) {
            const b = document.createElement('button');
            b.type = 'button';
            b.className = 'draw-btn' + (extraClass ? ' ' + extraClass : '');
            b.title = title;
            b.innerHTML = ICON(svg);
            b.addEventListener('click', onClick);
            return b;
        }

        function buildToolbar() {
            toolbar.innerHTML = '';
            TOOLS.forEach(t => {
                const b = toolButton(t.title, t.icon, () => { pending = null; setTool(t.id); },
                    t.id === tool ? 'active' : '');
                b.dataset.tool = t.id;
                toolbar.appendChild(b);
            });
            const sep = document.createElement('div');
            sep.className = 'draw-sep';
            toolbar.appendChild(sep);

            const eye = toolButton('그림 숨기기/보이기',
                '<path d="M2 11s3.5-6 9-6 9 6 9 6-3.5 6-9 6-9-6-9-6z" fill="none" stroke="currentColor" stroke-width="1.5"/><circle cx="11" cy="11" r="2.5" fill="currentColor"/>',
                () => {
                    hidden = !hidden;
                    eye.classList.toggle('active', hidden);
                    eye.title = hidden ? '그림 보이기' : '그림 숨기기/보이기';
                    if (hidden) { selectedId = null; updateBar(); }
                    requestUpdate();
                });
            toolbar.appendChild(eye);

            toolbar.appendChild(toolButton('모두 지우기',
                '<path d="M6 7h10l-1 12H7z M4 7h14 M9 4h4" fill="none" stroke="currentColor" stroke-width="1.6"/>', clearAll));
        }

        // ================================================================ 선택 시 설정 바 (차트 상단)
        const bar = document.createElement('div');
        bar.className = 'draw-props';
        bar.style.display = 'none';
        container.appendChild(bar);

        function closePopovers() {
            bar.querySelectorAll('.draw-pop').forEach(p => p.remove());
        }

        function propButton(title, html, onClick, active) {
            const b = document.createElement('button');
            b.type = 'button';
            b.className = 'draw-prop-btn' + (active ? ' active' : '');
            b.title = title;
            b.innerHTML = html;
            b.addEventListener('click', e => { e.stopPropagation(); onClick(b); });
            return b;
        }

        function popover(anchor, build) {
            const open = anchor.parentElement.querySelector('.draw-pop');
            closePopovers();
            if (open) return; // 같은 버튼 다시 누르면 닫기
            const pop = document.createElement('div');
            pop.className = 'draw-pop';
            build(pop);
            anchor.parentElement.appendChild(pop);
        }

        function wrap(...els) {
            const w = document.createElement('div');
            w.className = 'draw-prop-group';
            els.forEach(el => w.appendChild(el));
            return w;
        }

        function colorPopover(pop, current, onPick) {
            const grid = document.createElement('div');
            grid.className = 'draw-swatches';
            PALETTE.forEach(c => {
                const s = document.createElement('button');
                s.type = 'button';
                s.className = 'draw-swatch' + (c.toLowerCase() === current.toLowerCase() ? ' active' : '');
                s.style.background = c;
                s.title = c;
                s.addEventListener('click', e => { e.stopPropagation(); onPick(c); });
                grid.appendChild(s);
            });
            pop.appendChild(grid);
            const custom = document.createElement('label');
            custom.className = 'draw-custom';
            custom.innerHTML = '<span>사용자 지정</span>';
            const input = document.createElement('input');
            input.type = 'color';
            input.value = current;
            input.addEventListener('input', () => {
                onPick(input.value, true);
                const chip = bar.querySelector('.draw-color-chip');
                if (chip) chip.style.background = input.value;
            });
            custom.appendChild(input);
            pop.appendChild(custom);
        }

        function updateBar() {
            const d = byId(selectedId);
            closePopovers();
            bar.innerHTML = '';
            if (!d || hidden) { bar.style.display = 'none'; return; }
            bar.style.display = 'flex';

            const name = document.createElement('span');
            name.className = 'draw-prop-name';
            name.textContent = TOOL_NAMES[d.type];
            bar.appendChild(name);

            // 선 색상
            bar.appendChild(wrap(propButton('선 색상',
                `<span class="draw-color-chip" style="background:${d.color}"></span>`,
                btn => popover(btn, pop => colorPopover(pop, d.color, (c, live) => {
                    applyToSelected({ color: c }, live);
                })))));

            // 선 굵기
            bar.appendChild(wrap(propButton('선 굵기',
                `<span class="draw-width-sample" style="height:${d.width}px"></span><small>${d.width}px</small>`,
                btn => popover(btn, pop => {
                    [1, 2, 3, 4].forEach(wd => pop.appendChild(propButton(`${wd}px`,
                        `<span class="draw-width-sample" style="height:${wd}px"></span><small>${wd}px</small>`,
                        () => applyToSelected({ width: wd }), d.width === wd)));
                }))));

            // 선 종류
            const styleSvg = s => `<svg width="28" height="10"><line x1="1" y1="5" x2="27" y2="5" stroke="currentColor" stroke-width="2" stroke-dasharray="${s === 'dashed' ? '6 4' : s === 'dotted' ? '2 3' : ''}"/></svg>`;
            bar.appendChild(wrap(propButton('선 종류', styleSvg(d.style),
                btn => popover(btn, pop => {
                    Object.entries(LINE_STYLES).forEach(([s, label]) => pop.appendChild(propButton(label,
                        `${styleSvg(s)}<small>${label}</small>`, () => applyToSelected({ style: s }), d.style === s)));
                }))));

            // 채움 (사각형/채널/피보나치)
            if (HAS_FILL[d.type]) {
                bar.appendChild(wrap(propButton('배경 채움',
                    `<span class="draw-color-chip" style="background:${d.fill ? rgba(d.color, Math.max(d.fillOpacity, 0.25)) : 'transparent'};border-style:${d.fill ? 'solid' : 'dashed'}"></span><small>채움</small>`,
                    btn => popover(btn, pop => {
                        const on = document.createElement('label');
                        on.className = 'draw-check';
                        on.innerHTML = `<input type="checkbox" ${d.fill ? 'checked' : ''}> 배경 채우기`;
                        on.querySelector('input').addEventListener('change', ev => applyToSelected({ fill: ev.target.checked }));
                        pop.appendChild(on);
                        const op = document.createElement('label');
                        op.className = 'draw-range';
                        const pct = Math.round(d.fillOpacity * 100);
                        op.innerHTML = `<span>투명도 <b>${pct}%</b></span><input type="range" min="2" max="60" value="${pct}">`;
                        op.querySelector('input').addEventListener('input', ev => {
                            d.fillOpacity = Number(ev.target.value) / 100;
                            op.querySelector('b').textContent = ev.target.value + '%';
                            save();
                            requestUpdate();
                        });
                        pop.appendChild(op);
                    }))));
            }

            // 연장 (추세선)
            if (d.type === 'trend') {
                bar.appendChild(propButton('왼쪽으로 연장', '<small>◀ 연장</small>',
                    () => applyToSelected({ extendLeft: !d.extendLeft }), d.extendLeft));
                bar.appendChild(propButton('오른쪽으로 연장', '<small>연장 ▶</small>',
                    () => applyToSelected({ extendRight: !d.extendRight }), d.extendRight));
            }

            // 가격 라벨 (수평선)
            if (d.type === 'hline') {
                bar.appendChild(propButton('가격축 라벨 표시', '<small>가격 라벨</small>',
                    () => applyToSelected({ showPrice: !d.showPrice }), d.showPrice));
            }

            const sep = document.createElement('span');
            sep.className = 'draw-prop-sep';
            bar.appendChild(sep);

            bar.appendChild(propButton('복제', SMALL('<rect x="7" y="7" width="11" height="11" fill="none" stroke="currentColor" stroke-width="1.6"/><path d="M4 15V4h11" fill="none" stroke="currentColor" stroke-width="1.6"/>'),
                cloneSelected));
            bar.appendChild(propButton(d.locked ? '잠금 해제' : '잠금 (이동 방지)',
                SMALL(d.locked
                    ? '<rect x="5" y="10" width="12" height="9" fill="currentColor"/><path d="M8 10V7a3 3 0 0 1 6 0v3" fill="none" stroke="currentColor" stroke-width="1.6"/>'
                    : '<rect x="5" y="10" width="12" height="9" fill="none" stroke="currentColor" stroke-width="1.6"/><path d="M8 10V7a3 3 0 0 1 6 0" fill="none" stroke="currentColor" stroke-width="1.6"/>'),
                () => applyToSelected({ locked: !d.locked }), d.locked));
            bar.appendChild(propButton('삭제 (Delete)',
                SMALL('<path d="M6 7h10l-1 12H7z M4 7h14 M9 4h4" fill="none" stroke="currentColor" stroke-width="1.6"/>'),
                removeSelected));
        }

        // ================================================================ 프리미티브 등록
        const paneView = {
            zOrder: () => 'top',
            renderer: () => ({
                draw: target => target.useMediaCoordinateSpace(scope =>
                    render(scope.context, scope.mediaSize.width, scope.mediaSize.height))
            })
        };

        /** 수평선은 오른쪽 가격축에 가격 라벨 표시 */
        function priceAxisViews() {
            if (hidden) return [];
            return drawings.filter(d => d.type === 'hline' && d.showPrice).map(d => ({
                coordinate: () => yOf(d.points[0].p) ?? -100,
                text: () => d.points[0].p.toFixed(pricePrecision),
                textColor: () => isLight(d.color) ? '#000000' : '#ffffff',
                backColor: () => d.color,
                visible: () => true,
                tickVisible: () => true
            }));
        }

        function isLight(hex) {
            const n = parseInt(hex.slice(1), 16);
            return (0.299 * ((n >> 16) & 255) + 0.587 * ((n >> 8) & 255) + 0.114 * (n & 255)) > 160;
        }

        series.attachPrimitive({
            attached: param => { requestUpdate = param.requestUpdate; },
            detached: () => { requestUpdate = () => {}; },
            updateAllViews: () => {},
            paneViews: () => [paneView],
            priceAxisViews
        });

        buildToolbar();

        /** 심볼 전환: 해당 심볼의 그림을 불러온다 */
        function setContext(ctx) {
            storageKey = ctx.storageKey;
            if (ctx.pricePrecision != null) pricePrecision = ctx.pricePrecision;
            drawings = load();
            selectedId = null;
            pending = null;
            drag = null;
            setTool('cursor');
        }

        return {
            refresh: () => requestUpdate(),
            setTool,
            setContext
        };
    }

    global.TVDrawings = { attach };
})(window);
