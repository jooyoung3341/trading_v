/* 새 백테스트 폼
 * 쿼리: ?strategyId=  (전략 미리 선택)
 *       ?copy={백테스트id}&params={json}  (이전 백테스트 설정 복사 + 파라미터 덮어쓰기 — "이 값으로 다시 실행")
 */
(function () {
    'use strict';
    const { api, showError, showToast } = window.TV;
    const $ = id => document.getElementById(id);
    const q = new URLSearchParams(location.search);
    const INTERVALS = ['1m', '3m', '5m', '15m', '30m', '1h', '2h', '4h', '6h', '12h', '1d'];
    const BAR_MIN = { '1m': 1, '3m': 3, '5m': 5, '15m': 15, '30m': 30, '1h': 60, '2h': 120, '4h': 240, '6h': 360, '12h': 720, '1d': 1440 };
    let schema = [];
    let copySrc = null;

    $('btInterval').innerHTML = INTERVALS.map(i => `<option>${i}</option>`).join('');
    const iso = d => d.toISOString().slice(0, 10);
    const today = new Date();
    $('btTo').value = iso(today);
    $('btFrom').value = iso(new Date(today.getTime() - 180 * 86400000));

    function barsHint() {
        const days = (new Date($('btTo').value) - new Date($('btFrom').value)) / 86400000 + 1;
        const bars = Math.round(days * 1440 / BAR_MIN[$('btInterval').value]);
        const over = bars > 60000;
        $('btBarsHint').innerHTML = isFinite(bars) && bars > 0
            ? `약 <b class="${over ? 'text-short' : ''}">${bars.toLocaleString()}</b>봉${over ? ' — 최대 60,000봉을 넘습니다. 기간을 줄이거나 인터벌을 늘리세요' : ''}` : '';
    }
    ['btFrom', 'btTo', 'btInterval'].forEach(id => $(id).addEventListener('change', barsHint));

    function renderParams(values) {
        const tb = $('btParams');
        if (!schema.length) { tb.innerHTML = '<tr><td colspan="6" class="text-secondary small">파라미터 없음</td></tr>'; combos(); return; }
        tb.innerHTML = schema.map(p => {
            const v = values?.[p.name] ?? p.default;
            const step = p.min != null && p.max != null ? Math.max(1, Math.round((Number(p.max) - Number(p.min)) / 5)) : 1;
            return `<tr data-name="${p.name}">
                <td><code>$${p.name}</code></td>
                <td><input class="form-control form-control-sm" data-f="value" value="${v}"></td>
                <td class="text-center"><input type="checkbox" class="form-check-input" data-f="opt"></td>
                <td><input class="form-control form-control-sm" data-f="from" value="${p.min ?? v}" disabled></td>
                <td><input class="form-control form-control-sm" data-f="to" value="${p.max ?? v}" disabled></td>
                <td><input class="form-control form-control-sm" data-f="step" value="${step}" disabled></td></tr>`;
        }).join('');
        combos();
    }

    function combos() {
        let n = 1;
        document.querySelectorAll('#btParams tr[data-name]').forEach(tr => {
            const opt = tr.querySelector('[data-f=opt]').checked;
            ['from', 'to', 'step'].forEach(f => tr.querySelector(`[data-f=${f}]`).disabled = !opt);
            if (opt) {
                const a = +tr.querySelector('[data-f=from]').value, b = +tr.querySelector('[data-f=to]').value, s = +tr.querySelector('[data-f=step]').value;
                n *= s > 0 && b >= a ? Math.floor((b - a) / s + 1e-9) + 1 : 0;
            }
        });
        $('btCombos').innerHTML = n > 1 ? `최적화 조합 <b class="${n > 200 ? 'text-short' : ''}">${n}</b>개${n > 200 ? ' (최대 200)' : ''}` : '';
    }
    $('btParams').addEventListener('input', combos);
    $('btParams').addEventListener('change', combos);

    async function loadVersions(strategyId, preferVersionId) {
        const s = await api('GET', `/api/v1/strategies/${strategyId}`);
        $('btVersion').innerHTML = s.versions.map(v => `<option value="${v.id}">v${v.version}${v.version === s.latestVersion ? ' (최신)' : ''}</option>`).join('');
        if (preferVersionId) $('btVersion').value = preferVersionId;
        $('btEditLink').href = `/strategies/${strategyId}`;
        if (!copySrc) $('btInterval').value = s.defaultInterval;
        await loadSchema();
    }

    async function loadSchema() {
        const v = await api('GET', `/api/v1/strategies/versions/${$('btVersion').value}`);
        schema = v.paramSchema || [];
        let values = copySrc?.params;
        if (q.get('params')) { try { values = { ...values, ...JSON.parse(q.get('params')) }; } catch (e) { /* ignore */ } }
        renderParams(values);
        barsHint();
    }

    $('btStrategy').addEventListener('change', () => loadVersions($('btStrategy').value).catch(showError));
    $('btVersion').addEventListener('change', () => loadSchema().catch(showError));

    $('btForm').addEventListener('submit', async e => {
        e.preventDefault();
        const params = {}, optimize = {};
        document.querySelectorAll('#btParams tr[data-name]').forEach(tr => {
            const name = tr.dataset.name;
            params[name] = Number(tr.querySelector('[data-f=value]').value);
            if (tr.querySelector('[data-f=opt]').checked) {
                optimize[name] = { from: +tr.querySelector('[data-f=from]').value, to: +tr.querySelector('[data-f=to]').value, step: +tr.querySelector('[data-f=step]').value };
            }
        });
        const body = {
            strategyVersionId: Number($('btVersion').value), symbol: $('btSymbol').value.trim().toUpperCase(), interval: $('btInterval').value,
            from: $('btFrom').value, to: $('btTo').value, initialCapital: $('btCapital').value, leverage: Number($('btLeverage').value),
            takerFeePct: $('btFee').value, slippageBps: $('btSlip').value, includeFunding: $('btFunding').checked,
            params, optimize: Object.keys(optimize).length ? optimize : null
        };
        $('btRun').disabled = true;
        try {
            const r = await api('POST', '/api/v1/backtests', body);
            location.href = `/backtests/${r.id}`;
        } catch (err) {
            showError(err);
            $('btRun').disabled = false;
        }
    });

    (async () => {
        try {
            const [list, tickers] = await Promise.all([api('GET', '/api/v1/strategies'), api('GET', '/api/v1/market/tickers?quoteAsset=USDT').catch(() => [])]);
            $('btSymbols').innerHTML = tickers.slice(0, 200).map(t => `<option value="${t.symbol}">`).join('');
            if (!list.length) {
                document.querySelector('.bt-form').innerHTML = '<div class="at-card text-center py-4">전략이 없습니다. <a href="/strategies/new">새 전략</a>을 먼저 만드세요.</div>';
                return;
            }
            $('btStrategy').innerHTML = list.map(s => `<option value="${s.id}">${s.name.replace(/</g, '&lt;')}</option>`).join('');
            let versionId = null;
            if (q.get('copy')) {
                copySrc = await api('GET', `/api/v1/backtests/${q.get('copy')}`);
                $('btStrategy').value = copySrc.strategyId;
                versionId = copySrc.strategyVersionId;
                $('btSymbol').value = copySrc.symbol;
                $('btInterval').value = copySrc.interval;
                $('btFrom').value = String(copySrc.from).slice(0, 10);
                $('btTo').value = iso(new Date(new Date(copySrc.to).getTime() - 1));
                $('btCapital').value = Number(copySrc.initialCapital);
                $('btLeverage').value = copySrc.leverage;
                $('btFee').value = Number(copySrc.takerFeePct);
                $('btSlip').value = Number(copySrc.slippageBps);
                $('btFunding').checked = copySrc.includeFunding;
                showToast('이전 백테스트 설정을 불러왔습니다');
            } else if (q.get('strategyId')) {
                $('btStrategy').value = q.get('strategyId');
            }
            await loadVersions($('btStrategy').value, versionId);
        } catch (e) { showError(e); }
    })();
})();
