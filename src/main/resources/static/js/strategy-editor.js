/* 전략 편집기 — 조건 빌더 (서버 RuleStrategy 의 JSON 형식을 그대로 편집)
 * operand = {ind:'EMA', args:[20|'$fast'], output?, offset?} | {value: 70|'$p'}
 * group   = {all:[...]} | {any:[...]}  (조건 또는 하위 그룹)
 */
(function () {
    'use strict';
    const { api, showError, showToast } = window.TV;
    const root = document.getElementById('seRoot');
    if (!root) return;
    const $ = id => document.getElementById(id);
    let strategyId = root.dataset.id ? Number(root.dataset.id) : null;

    const INTERVALS = ['1m', '3m', '5m', '15m', '30m', '1h', '2h', '4h', '6h', '12h', '1d'];
    const IND = {
        PRICE: { label: '가격', args: [], outputs: [['close', '종가'], ['open', '시가'], ['high', '고가'], ['low', '저가']] },
        SMA: { label: 'SMA', args: [['기간', 20]] },
        EMA: { label: 'EMA', args: [['기간', 20]] },
        WMA: { label: 'WMA', args: [['기간', 20]] },
        HMA: { label: 'Hull MA', args: [['기간', 55]] },
        RSI: { label: 'RSI', args: [['기간', 14]] },
        MACD: { label: 'MACD', args: [['빠른', 12], ['느린', 26], ['시그널', 9]], outputs: [['line', 'MACD선'], ['signal', '시그널'], ['hist', '히스토그램']] },
        BB: { label: '볼린저밴드', args: [['기간', 20], ['배수', 2]], outputs: [['upper', '상단'], ['middle', '중심'], ['lower', '하단']] },
        STOCH: { label: '스토캐스틱', args: [['%K', 14], ['스무딩', 1], ['%D', 3]], outputs: [['k', '%K'], ['d', '%D']] },
        ATR: { label: 'ATR', args: [['기간', 14]] },
        CCI: { label: 'CCI', args: [['기간', 20]] },
        HIGHEST: { label: '직전 N봉 최고가', args: [['N', 20]] },
        LOWEST: { label: '직전 N봉 최저가', args: [['N', 20]] },
        VOLUME: { label: '거래량', args: [] }
    };
    const OPS = [['GT', '>'], ['GTE', '≥'], ['LT', '<'], ['LTE', '≤'], ['CROSS_ABOVE', '상향 돌파'], ['CROSS_BELOW', '하향 돌파']];

    // ------------------------------------------------------------------ 템플릿
    const ind = (name, ...args) => ({ ind: name, args });
    const val = v => ({ value: v });
    const c = (left, op, right) => ({ left, op, right });
    const p = (name, def, min, max) => ({ name, default: def, min, max });
    const TEMPLATES = [
        {
            name: 'EMA 크로스', desc: '빠른 EMA 가 느린 EMA 를 위로 돌파하면 롱, 아래로 돌파하면 숏 (추세추종)', interval: '1h',
            params: [p('fast', 20, 5, 50), p('slow', 50, 20, 200)],
            def: {
                entryLong: { all: [c(ind('EMA', '$fast'), 'CROSS_ABOVE', ind('EMA', '$slow'))] },
                entryShort: { all: [c(ind('EMA', '$fast'), 'CROSS_BELOW', ind('EMA', '$slow'))] },
                exit: { mode: 'OPPOSITE_SIGNAL' }, stopLoss: { type: 'ATR', period: 14, multiplier: 2 },
                takeProfit: { type: 'NONE' }, sizing: { type: 'EQUITY_PERCENT', pct: 100 }
            }
        },
        {
            name: 'Hull 방향 전환', desc: 'Hull MA 방향이 위로 꺾이면 롱, 아래로 꺾이면 숏 (차트의 빨강/파랑 지표와 같은 원리)', interval: '15m',
            params: [p('period', 55, 20, 100)],
            def: {
                entryLong: { all: [c(ind('HMA', '$period'), 'CROSS_ABOVE', { ind: 'HMA', args: ['$period'], offset: 1 })] },
                entryShort: { all: [c(ind('HMA', '$period'), 'CROSS_BELOW', { ind: 'HMA', args: ['$period'], offset: 1 })] },
                exit: { mode: 'OPPOSITE_SIGNAL' }, stopLoss: { type: 'ATR', period: 14, multiplier: 2.5 },
                takeProfit: { type: 'NONE' }, sizing: { type: 'EQUITY_PERCENT', pct: 100 }
            }
        },
        {
            name: 'RSI 역추세', desc: 'RSI 가 과매도(30)를 벗어나면 롱, 과매수(70)를 벗어나면 숏. 반대편 도달 시 청산', interval: '15m',
            params: [p('period', 14, 7, 28), p('low', 30, 20, 40), p('high', 70, 60, 80)],
            def: {
                entryLong: { all: [c(ind('RSI', '$period'), 'CROSS_ABOVE', val('$low'))] },
                entryShort: { all: [c(ind('RSI', '$period'), 'CROSS_BELOW', val('$high'))] },
                exit: { mode: 'CONDITION', long: { all: [c(ind('RSI', '$period'), 'GTE', val('$high'))] }, short: { all: [c(ind('RSI', '$period'), 'LTE', val('$low'))] } },
                stopLoss: { type: 'PERCENT', pct: 3 }, takeProfit: { type: 'NONE' }, sizing: { type: 'EQUITY_PERCENT', pct: 100 }
            }
        },
        {
            name: '볼린저 밴드 돌파', desc: '종가가 상단 밴드를 돌파하면 롱, 하단을 이탈하면 숏. 중심선 반대 돌파 시 청산', interval: '1h',
            params: [p('period', 20, 10, 40), p('mult', 2, 1.5, 3)],
            def: {
                entryLong: { all: [c(ind('PRICE'), 'CROSS_ABOVE', { ind: 'BB', args: ['$period', '$mult'], output: 'upper' })] },
                entryShort: { all: [c(ind('PRICE'), 'CROSS_BELOW', { ind: 'BB', args: ['$period', '$mult'], output: 'lower' })] },
                exit: {
                    mode: 'CONDITION',
                    long: { all: [c(ind('PRICE'), 'CROSS_BELOW', { ind: 'BB', args: ['$period', '$mult'], output: 'middle' })] },
                    short: { all: [c(ind('PRICE'), 'CROSS_ABOVE', { ind: 'BB', args: ['$period', '$mult'], output: 'middle' })] }
                },
                stopLoss: { type: 'ATR', period: 14, multiplier: 2 }, takeProfit: { type: 'NONE' }, sizing: { type: 'EQUITY_PERCENT', pct: 100 }
            }
        },
        {
            name: '돈치안 채널 돌파', desc: '직전 20봉 최고가 돌파 시 롱, 최저가 이탈 시 숏. 직전 10봉 반대편 이탈 시 청산 (터틀 방식)', interval: '4h',
            params: [p('entry', 20, 10, 55), p('exit', 10, 5, 20)],
            def: {
                entryLong: { all: [c(ind('PRICE'), 'GT', ind('HIGHEST', '$entry'))] },
                entryShort: { all: [c(ind('PRICE'), 'LT', ind('LOWEST', '$entry'))] },
                exit: { mode: 'CONDITION', long: { all: [c(ind('PRICE'), 'LT', ind('LOWEST', '$exit'))] }, short: { all: [c(ind('PRICE'), 'GT', ind('HIGHEST', '$exit'))] } },
                stopLoss: { type: 'ATR', period: 14, multiplier: 2 }, takeProfit: { type: 'NONE' }, sizing: { type: 'RISK_PERCENT', pct: 2 }
            }
        }
    ];

    // ------------------------------------------------------------------ 상태
    const emptyDef = () => ({
        entryLong: { all: [] }, entryShort: { all: [] }, exit: { mode: 'OPPOSITE_SIGNAL', long: { all: [] }, short: { all: [] } },
        stopLoss: { type: 'NONE' }, takeProfit: { type: 'NONE' }, sizing: { type: 'EQUITY_PERCENT', pct: 100 }
    });
    let state = { name: '', description: '', defaultInterval: '1h', params: [], def: emptyDef() };
    const clone = o => JSON.parse(JSON.stringify(o));

    // ------------------------------------------------------------------ 피연산자 편집기
    function parseArg(v) {
        v = String(v).trim();
        if (v.startsWith('$')) return v;
        const n = Number(v);
        return v === '' || isNaN(n) ? v : n;
    }

    function el(tag, attrs = {}, ...children) {
        const e = document.createElement(tag);
        Object.entries(attrs).forEach(([k, v]) => {
            if (k === 'class') e.className = v;
            else if (k.startsWith('on')) e.addEventListener(k.slice(2), v);
            else if (v !== undefined && v !== null) e.setAttribute(k, v);
        });
        children.flat().forEach(ch => e.append(ch instanceof Node ? ch : document.createTextNode(ch)));
        return e;
    }

    function operandEditor(opd, onChange) {
        const box = el('span', { class: 'se-operand' });
        function render() {
            box.innerHTML = '';
            const kind = opd.value !== undefined ? 'VALUE' : opd.ind;
            const sel = el('select', { class: 'form-select form-select-sm se-kind' },
                Object.entries(IND).map(([k, m]) => el('option', { value: k }, m.label)),
                el('option', { value: 'VALUE' }, '값 (숫자 / $파라미터)'));
            sel.value = kind;
            sel.addEventListener('change', () => {
                Object.keys(opd).forEach(k => delete opd[k]);
                if (sel.value === 'VALUE') opd.value = 0;
                else { opd.ind = sel.value; opd.args = IND[sel.value].args.map(a => a[1]); if (IND[sel.value].outputs) opd.output = IND[sel.value].outputs[0][0]; }
                render(); onChange();
            });
            box.append(sel);
            if (kind === 'VALUE') {
                const inp = el('input', { class: 'form-control form-control-sm se-arg se-val', value: opd.value, title: '숫자 또는 $파라미터' });
                inp.addEventListener('input', () => { opd.value = parseArg(inp.value); onChange(); });
                box.append(inp);
                return;
            }
            const meta = IND[kind];
            opd.args = opd.args || [];
            meta.args.forEach(([label], i) => {
                if (opd.args[i] === undefined || opd.args[i] === '') opd.args[i] = meta.args[i][1]; // 기본값도 저장되게
                const inp = el('input', { class: 'form-control form-control-sm se-arg', value: opd.args[i], title: label, placeholder: label });
                inp.addEventListener('input', () => { opd.args[i] = parseArg(inp.value); onChange(); });
                box.append(inp);
            });
            if (meta.outputs) {
                const o = el('select', { class: 'form-select form-select-sm se-out' }, meta.outputs.map(([v, l]) => el('option', { value: v }, l)));
                o.value = opd.output || meta.outputs[0][0];
                o.addEventListener('change', () => { opd.output = o.value; onChange(); });
                box.append(o);
            }
            const off = el('input', { class: 'form-control form-control-sm se-off', value: opd.offset || '', placeholder: '0', title: 'N봉 전 값 (0 = 현재 봉)' });
            off.addEventListener('input', () => { const n = parseInt(off.value, 10); if (n > 0) opd.offset = n; else delete opd.offset; onChange(); });
            box.append(el('span', { class: 'se-off-wrap', title: 'N봉 전 값 (예: 1 = 직전 봉). 방향 전환 판단에 사용' }, off, el('small', {}, '봉 전')));
        }
        render();
        return box;
    }

    // ------------------------------------------------------------------ 그룹 편집기 (재귀)
    function groupEditor(container, group, depth, onChange) {
        container.innerHTML = '';
        const isAll = !group.any;
        const items = group.all || group.any || [];
        const head = el('div', { class: 'se-group-head' });
        const mode = el('select', { class: 'form-select form-select-sm se-mode' },
            el('option', { value: 'all' }, '모두 만족 (AND)'), el('option', { value: 'any' }, '하나라도 만족 (OR)'));
        mode.value = isAll ? 'all' : 'any';
        mode.addEventListener('change', () => {
            const list = group.all || group.any || [];
            delete group.all; delete group.any;
            group[mode.value] = list;
            onChange();
        });
        if (items.length > 1 || depth > 0) head.append(mode);
        container.append(head);

        items.forEach((item, idx) => {
            const remove = el('button', { type: 'button', class: 'btn btn-sm btn-link text-secondary se-del', title: '삭제', onclick: () => { items.splice(idx, 1); groupEditor(container, group, depth, onChange); onChange(); } }, '✕');
            if (item.all || item.any) {
                const sub = el('div', { class: 'se-subgroup' });
                container.append(el('div', { class: 'se-row se-row-group' }, sub, remove));
                groupEditor(sub, item, depth + 1, onChange);
            } else {
                const op = el('select', { class: 'form-select form-select-sm se-op' }, OPS.map(([v, l]) => el('option', { value: v }, l)));
                op.value = item.op;
                op.addEventListener('change', () => { item.op = op.value; onChange(); });
                container.append(el('div', { class: 'se-row' },
                    idx > 0 ? el('span', { class: 'se-join' }, isAll ? '그리고' : '또는') : el('span', { class: 'se-join' }, ''),
                    operandEditor(item.left, onChange), op, operandEditor(item.right, onChange), remove));
            }
        });
        if (!items.length) container.append(el('div', { class: 'text-secondary small mb-1' }, '조건 없음'));
        const add = el('div', { class: 'se-add' },
            el('button', { type: 'button', class: 'btn btn-sm btn-outline-secondary', onclick: () => { items.push(c(ind('EMA', 20), 'CROSS_ABOVE', ind('EMA', 50))); setItems(); } }, '+ 조건'));
        if (depth < 1) add.append(el('button', { type: 'button', class: 'btn btn-sm btn-outline-secondary', onclick: () => { items.push({ any: [c(ind('RSI', 14), 'LT', val(70))] }); setItems(); } }, '+ 묶음 (OR)'));
        container.append(add);
        function setItems() {
            if (!group.all && !group.any) group.all = items;
            groupEditor(container, group, depth, onChange);
            onChange();
        }
    }

    // ------------------------------------------------------------------ 화면 ↔ 상태
    function renderAll() {
        $('seName').value = state.name;
        $('seDesc').value = state.description || '';
        $('seInterval').value = state.defaultInterval;
        renderParams();
        const d = state.def;
        ['entryLong', 'entryShort'].forEach(k => { d[k] = d[k] || { all: [] }; });
        d.exit = d.exit || { mode: 'OPPOSITE_SIGNAL' };
        d.exit.long = d.exit.long || { all: [] };
        d.exit.short = d.exit.short || { all: [] };
        groupEditor($('seEntryLong'), d.entryLong, 0, changed);
        groupEditor($('seEntryShort'), d.entryShort, 0, changed);
        groupEditor($('seExitLong'), d.exit.long, 0, changed);
        groupEditor($('seExitShort'), d.exit.short, 0, changed);
        document.querySelectorAll('input[name=exitMode]').forEach(r => r.checked = r.value === (d.exit.mode || 'OPPOSITE_SIGNAL'));
        $('seExitConds').classList.toggle('d-none', d.exit.mode !== 'CONDITION');
        const sl = d.stopLoss || { type: 'NONE' }, tp = d.takeProfit || { type: 'NONE' }, sz = d.sizing || { type: 'EQUITY_PERCENT', pct: 100 };
        $('seSlType').value = sl.type; $('seSlVal').value = sl.type === 'PERCENT' ? sl.pct : sl.type === 'ATR' ? sl.multiplier : '';
        $('seTpType').value = tp.type; $('seTpVal').value = tp.type === 'PERCENT' ? tp.pct : tp.type === 'R_MULTIPLE' ? tp.r : '';
        $('seSizeType').value = sz.type; $('seSizeVal').value = sz.pct;
        changed();
    }

    function renderParams() {
        const tb = $('seParams');
        tb.innerHTML = '';
        state.params.forEach((pr, i) => {
            const cell = (key, attrs = {}) => {
                const inp = el('input', { class: 'form-control form-control-sm', value: pr[key] ?? '', ...attrs });
                inp.addEventListener('input', () => { pr[key] = key === 'name' ? inp.value.trim() : parseArg(inp.value); changed(); });
                return el('td', {}, inp);
            };
            tb.append(el('tr', {}, cell('name', { placeholder: '예: fast' }), cell('default'), cell('min'), cell('max'),
                el('td', {}, el('button', { type: 'button', class: 'btn btn-sm btn-link text-secondary', onclick: () => { state.params.splice(i, 1); renderParams(); changed(); } }, '✕'))));
        });
        if (!state.params.length) tb.append(el('tr', {}, el('td', { colspan: 5, class: 'text-secondary small' }, '파라미터 없음 — 조건에 숫자를 직접 써도 됩니다')));
    }

    function readStops() {
        const d = state.def;
        const n = id => { const v = parseFloat($(id).value); return isNaN(v) ? null : v; };
        const slT = $('seSlType').value, tpT = $('seTpType').value;
        d.stopLoss = slT === 'PERCENT' ? { type: slT, pct: n('seSlVal') ?? 2 } : slT === 'ATR' ? { type: slT, period: 14, multiplier: n('seSlVal') ?? 2 } : { type: 'NONE' };
        d.takeProfit = tpT === 'PERCENT' ? { type: tpT, pct: n('seTpVal') ?? 4 } : tpT === 'R_MULTIPLE' ? { type: tpT, r: n('seTpVal') ?? 2 } : { type: 'NONE' };
        d.sizing = { type: $('seSizeType').value, pct: n('seSizeVal') ?? ($('seSizeType').value === 'RISK_PERCENT' ? 1 : 100) };
        $('seSlHint').textContent = slT === 'PERCENT' ? '진입가에서 이 % 만큼 불리하면 손절' : slT === 'ATR' ? 'ATR(14) × 이 배수만큼 떨어진 곳에 손절' : '';
        $('seTpHint').textContent = tpT === 'PERCENT' ? '진입가에서 이 % 만큼 유리하면 익절' : tpT === 'R_MULTIPLE' ? '손절폭 × 이 배수 위치에 익절 (손절 필요)' : '';
        $('seSizeHint').textContent = d.sizing.type === 'RISK_PERCENT' ? '손절에 걸리면 자본의 이 % 만 잃도록 수량 계산 (손절 필요)' : '100 = 자본 전부를 증거금으로 사용';
    }

    function payload() {
        readStops();
        const d = clone(state.def);
        const nonEmpty = g => g && (g.all || g.any || []).length ? g : null;
        d.entryLong = nonEmpty(d.entryLong);
        d.entryShort = nonEmpty(d.entryShort);
        if (d.exit.mode === 'CONDITION') { d.exit.long = nonEmpty(d.exit.long); d.exit.short = nonEmpty(d.exit.short); }
        else d.exit = { mode: d.exit.mode };
        d.schemaVersion = 1;
        return {
            name: $('seName').value.trim(), description: $('seDesc').value.trim(), defaultInterval: $('seInterval').value,
            paramSchema: state.params.filter(x => x.name).map(x => ({ name: x.name, type: 'NUM', default: x.default, min: x.min, max: x.max })),
            definition: d
        };
    }

    function changed() {
        $('seJson').textContent = JSON.stringify(payload().definition, null, 2);
    }

    // ------------------------------------------------------------------ 이벤트
    $('seInterval').innerHTML = INTERVALS.map(i => `<option>${i}</option>`).join('');
    $('pvInterval').innerHTML = INTERVALS.map(i => `<option>${i}</option>`).join('');
    ['seName', 'seDesc'].forEach(id => $(id).addEventListener('input', () => { state.name = $('seName').value; state.description = $('seDesc').value; }));
    $('seInterval').addEventListener('change', () => { state.defaultInterval = $('seInterval').value; $('pvInterval').value = state.defaultInterval; });
    ['seSlType', 'seSlVal', 'seTpType', 'seTpVal', 'seSizeType', 'seSizeVal'].forEach(id => $(id).addEventListener('input', changed));
    document.querySelectorAll('input[name=exitMode]').forEach(r => r.addEventListener('change', () => {
        state.def.exit.mode = r.value;
        $('seExitConds').classList.toggle('d-none', r.value !== 'CONDITION');
        changed();
    }));
    $('seAddParam').addEventListener('click', () => { state.params.push(p('', 10, 1, 100)); renderParams(); });
    $('seJsonBtn').addEventListener('click', () => $('seJson').classList.toggle('d-none'));

    // 템플릿
    const tplBox = document.querySelector('.se-templates');
    TEMPLATES.forEach(t => tplBox.append(el('button', { type: 'button', class: 'se-tpl', title: t.desc, onclick: () => {
        if (state.def.entryLong.all?.length && !confirm('지금 편집 중인 조건을 템플릿으로 바꿀까요?')) return;
        state = { name: state.name || t.name, description: state.description || t.desc, defaultInterval: t.interval, params: clone(t.params), def: clone(t.def) };
        $('pvInterval').value = t.interval;
        renderAll();
        preview();
    } }, el('b', {}, t.name), el('span', {}, t.desc))));

    $('seSaveBtn').addEventListener('click', async () => {
        const body = payload();
        if (!body.name) { showToast('전략 이름을 입력하세요', 'warning'); $('seName').focus(); return; }
        try {
            if (strategyId) {
                const r = await api('PUT', `/api/v1/strategies/${strategyId}`, { ...body, changeNote: '' });
                showToast(`저장했습니다 (v${r.version})`, 'success');
                await loadStrategy(strategyId);
            } else {
                const r = await api('POST', '/api/v1/strategies', body);
                location.href = `/strategies/${r.id}`;
            }
        } catch (e) { showError(e); }
    });
    $('seBacktestBtn').addEventListener('click', () => { if (strategyId) location.href = `/backtests/new?strategyId=${strategyId}`; });

    // ------------------------------------------------------------------ 미리보기 차트
    let chart, candleSeries, markers;
    function initChart() {
        chart = LightweightCharts.createChart($('pvChart'), {
            autoSize: true, layout: { background: { color: 'transparent' }, textColor: '#8a919c', attributionLogo: false },
            grid: { vertLines: { color: '#1c2027' }, horzLines: { color: '#1c2027' } }, timeScale: { timeVisible: true }
        });
        candleSeries = chart.addSeries(LightweightCharts.CandlestickSeries, {
            upColor: '#16c784', downColor: '#ea3943', borderVisible: false, wickUpColor: '#16c784', wickDownColor: '#ea3943'
        });
        markers = LightweightCharts.createSeriesMarkers(candleSeries, []);
    }

    async function preview() {
        try {
            const r = await api('POST', '/api/v1/strategies/preview', { strategy: payload(), symbol: $('pvSymbol').value.trim().toUpperCase(), interval: $('pvInterval').value });
            candleSeries.setData(r.candles.map(k => ({ time: k.t / 1000, open: +k.o, high: +k.h, low: +k.l, close: +k.c })));
            markers.setMarkers(r.signals.map(s => s.type === 'LONG'
                ? { time: s.t / 1000, position: 'belowBar', color: '#16c784', shape: 'arrowUp' }
                : { time: s.t / 1000, position: 'aboveBar', color: '#ea3943', shape: 'arrowDown' }));
            chart.timeScale().fitContent();
            $('pvSummary').innerHTML = `${r.symbol} ${r.interval} · 롱 신호 <b class="text-long">${r.longSignals}</b>회 · 숏 신호 <b class="text-short">${r.shortSignals}</b>회`;
        } catch (e) { showError(e); }
    }
    $('pvBtn').addEventListener('click', preview);

    // ------------------------------------------------------------------ 불러오기
    async function loadStrategy(id, versionId) {
        const s = await api('GET', `/api/v1/strategies/${id}`);
        const v = versionId ? await api('GET', `/api/v1/strategies/versions/${versionId}`) : s.latest;
        state = {
            name: s.name, description: s.description, defaultInterval: s.defaultInterval,
            params: (v.paramSchema || []).map(x => p(x.name, x.default, x.min, x.max)),
            def: Object.assign(emptyDef(), clone(v.definition))
        };
        $('seTitle').textContent = `${s.name}`;
        $('seVersion').disabled = false;
        $('seVersion').innerHTML = s.versions.map(x => `<option value="${x.id}">v${x.version}${x.version === s.latestVersion ? ' (최신)' : ''}</option>`).join('');
        $('seVersion').value = v.id;
        $('seBacktestBtn').disabled = false;
        $('pvInterval').value = s.defaultInterval;
        renderAll();
    }
    $('seVersion').addEventListener('change', () => loadStrategy(strategyId, Number($('seVersion').value)).catch(showError));

    initChart();
    if (strategyId) {
        document.getElementById('seTemplates').classList.add('d-none');
        loadStrategy(strategyId).then(preview).catch(showError);
    } else {
        renderAll();
    }
})();
