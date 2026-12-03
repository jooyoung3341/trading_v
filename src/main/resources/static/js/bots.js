/* 봇 목록 + 생성 폼. ?fromBacktest={id} 면 백테스트 설정으로 폼을 채운다 */
(function () {
    'use strict';
    const { api, showError, showToast } = window.TV;
    const $ = x => document.getElementById(x);
    const q = new URLSearchParams(location.search);
    const esc = s => String(s ?? '').replace(/[&<>"]/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[c]));
    const n = v => v == null ? null : Number(v);
    const money = v => v == null ? '-' : Math.abs(n(v)) < 1 && n(v) !== 0 ? n(v).toFixed(4) : n(v).toLocaleString('en-US', { maximumFractionDigits: 2 }); // 1 미만은 소수 4자리
    const signed = v => v == null ? '-' : (n(v) > 0 ? '+' : '') + money(v);
    const cls = v => n(v) > 0 ? 'text-long' : n(v) < 0 ? 'text-short' : '';
    const INTERVALS = ['1m', '3m', '5m', '15m', '30m', '1h', '2h', '4h', '6h', '12h', '1d'];
    const STATUS = { RUNNING: ['실행 중', 'success'], PAUSED: ['일시정지', 'warning'], STOPPED: ['정지', 'secondary'], ERROR: ['오류', 'danger'] };
    let schema = [];
    let presetParams = null;

    // ------------------------------------------------------------------ 목록
    async function load() {
        try {
            const list = await api('GET', '/api/v1/bots');
            const tb = document.querySelector('#botTable tbody');
            if (!list.length) { tb.innerHTML = '<tr><td colspan="11" class="text-secondary py-4 text-center">봇이 없습니다. 백테스트 결과 화면의 [이 설정으로 봇 만들기] 로도 만들 수 있습니다.</td></tr>'; return; }
            tb.innerHTML = list.map(b => {
                const [label, color] = STATUS[b.status] || [b.status, 'secondary'];
                const p = b.position;
                const pos = p ? `<span class="${p.dir === 'LONG' ? 'text-long' : 'text-short'}">${p.dir === 'LONG' ? '롱' : '숏'}</span> ${Number(p.qty).toPrecision(4)} @ ${Number(p.entry).toPrecision(6)}` : '<span class="text-secondary">없음</span>';
                const wr = b.tradeCount ? ` (${(b.winCount / b.tradeCount * 100).toFixed(0)}%)` : '';
                const actions = b.status === 'RUNNING'
                    ? `<button class="btn btn-sm btn-outline-warning js-act" data-act="pause">일시정지</button><button class="btn btn-sm btn-outline-secondary js-act" data-act="stop">정지</button>`
                    : `<button class="btn btn-sm btn-outline-success js-act" data-act="start">${b.status === 'PAUSED' ? '재개' : '시작'}</button>`
                      + (b.status !== 'PAUSED' ? `<button class="btn btn-sm btn-outline-danger js-act" data-act="delete">삭제</button>` : `<button class="btn btn-sm btn-outline-secondary js-act" data-act="stop">정지</button>`);
                return `<tr data-id="${b.id}" data-mode="${b.mode}" data-has-pos="${p ? 1 : 0}">
                    <td><a href="/bots/${b.id}"><b>${esc(b.name)}</b></a>${b.statusMessage ? `<div class="small text-secondary" title="${esc(b.statusMessage)}">${esc(b.statusMessage).slice(0, 40)}</div>` : ''}</td>
                    <td>${esc(b.strategyName)} <span class="text-secondary">v${b.version}</span></td>
                    <td>${esc(b.symbol)} <span class="text-secondary">${b.interval}</span></td>
                    <td>${b.mode === 'LIVE' ? '<span class="badge text-bg-danger">실거래</span>' : '<span class="badge text-bg-info">모의</span>'}</td>
                    <td><span class="badge text-bg-${color}">${label}</span></td>
                    <td class="text-end">${money(b.mode === 'PAPER' ? b.paperEquity : b.allocatedCapital)}</td>
                    <td class="text-end ${cls(b.totalPnl)}">${signed(b.totalPnl)}</td>
                    <td class="text-end ${cls(b.todayPnl)}">${signed(b.todayPnl)}</td>
                    <td class="text-end">${b.tradeCount}${wr}</td>
                    <td class="small">${pos}</td>
                    <td class="text-end text-nowrap"><div class="btn-group">${actions}<a class="btn btn-sm btn-outline-primary" href="/bots/${b.id}">상세</a></div></td></tr>`;
            }).join('');
        } catch (e) { showError(e); }
    }

    document.querySelector('#botTable').addEventListener('click', async e => {
        const btn = e.target.closest('.js-act');
        if (!btn) return;
        const tr = btn.closest('tr');
        const id = tr.dataset.id, act = btn.dataset.act;
        try {
            if (act === 'start') {
                if (tr.dataset.mode === 'LIVE' && !confirm('실거래 봇을 시작합니다. 거래소에 실제 주문이 나갑니다. 계속할까요?')) return;
                await api('POST', `/api/v1/bots/${id}/start`);
                showToast('봇을 시작했습니다', 'success');
            } else if (act === 'pause') {
                await api('POST', `/api/v1/bots/${id}/pause`);
                showToast('일시정지했습니다 (포지션 유지)');
            } else if (act === 'stop') {
                const close = tr.dataset.hasPos === '1' && confirm('보유 포지션을 시장가로 청산하고 정지할까요?\n[취소] 를 누르면 포지션은 그대로 두고 정지합니다.');
                await api('POST', `/api/v1/bots/${id}/stop?closePosition=${close}`);
                showToast('정지했습니다');
            } else if (act === 'delete') {
                if (!confirm('이 봇을 삭제할까요? (거래 기록은 남습니다)')) return;
                await api('DELETE', `/api/v1/bots/${id}`);
            }
            load();
        } catch (err) { showError(err); load(); }
    });

    // ------------------------------------------------------------------ 생성 폼
    $('bfInterval').innerHTML = INTERVALS.map(i => `<option>${i}</option>`).join('');
    $('botNewBtn').addEventListener('click', () => openForm());
    $('botFormClose').addEventListener('click', () => $('botForm').classList.add('d-none'));
    $('bfMode').addEventListener('change', modeChanged);

    async function modeChanged() {
        const live = $('bfMode').value === 'LIVE';
        $('bfAccountWrap').classList.toggle('d-none', !live);
        $('bfLiveWarn').classList.toggle('d-none', !live);
        if (live) {
            const accs = await api('GET', '/api/v1/bots/live-accounts').catch(() => []);
            $('bfAccount').innerHTML = accs.length ? accs.map(a => `<option value="${a.id}">${esc(a.alias)} (${a.environment})</option>`).join('')
                : '<option value="">테스트넷 계정 없음 — 거래소 계정에서 등록</option>';
        }
    }

    async function loadVersions(strategyId, preferVersionId) {
        const s = await api('GET', `/api/v1/strategies/${strategyId}`);
        $('bfVersion').innerHTML = s.versions.map(v => `<option value="${v.id}">v${v.version}${v.version === s.latestVersion ? ' (최신)' : ''}</option>`).join('');
        if (preferVersionId) $('bfVersion').value = preferVersionId;
        else $('bfInterval').value = s.defaultInterval;
        await loadSchema();
    }

    async function loadSchema() {
        const v = await api('GET', `/api/v1/strategies/versions/${$('bfVersion').value}`);
        schema = v.paramSchema || [];
        $('bfParams').innerHTML = schema.length ? schema.map(p => `<label class="bf-param"><code>$${esc(p.name)}</code>
            <input class="form-control form-control-sm" data-name="${esc(p.name)}" value="${presetParams?.[p.name] ?? p.default}"></label>`).join('')
            : '<span class="small text-secondary">파라미터 없음</span>';
    }
    $('bfStrategy').addEventListener('change', () => loadVersions($('bfStrategy').value).catch(showError));
    $('bfVersion').addEventListener('change', () => loadSchema().catch(showError));

    async function openForm(fromBacktest) {
        $('botForm').classList.remove('d-none');
        try {
            const [list, tickers] = await Promise.all([api('GET', '/api/v1/strategies'), api('GET', '/api/v1/market/tickers?quoteAsset=USDT').catch(() => [])]);
            $('bfSymbols').innerHTML = tickers.slice(0, 200).map(t => `<option value="${t.symbol}">`).join('');
            if (!list.length) { $('bfForm').innerHTML = '<div class="text-center py-3">전략이 없습니다. <a href="/strategies/new">새 전략</a>을 먼저 만드세요.</div>'; return; }
            $('bfStrategy').innerHTML = list.map(s => `<option value="${s.id}">${esc(s.name)}</option>`).join('');
            let versionId = null;
            if (fromBacktest) {
                const bt = fromBacktest;
                $('bfStrategy').value = bt.strategyId;
                versionId = bt.strategyVersionId;
                presetParams = bt.params;
                $('bfSymbol').value = bt.symbol;
                $('bfLeverage').value = bt.leverage;
                $('bfName').value = `${bt.strategyName} ${bt.symbol} ${bt.interval}`.slice(0, 50);
                $('bfFromBt').textContent = `백테스트 #${bt.id} 설정을 불러왔습니다 (할당 자본은 직접 정하세요)`;
            }
            await loadVersions($('bfStrategy').value, versionId);
            if (fromBacktest) $('bfInterval').value = fromBacktest.interval;
            $('bfName').focus();
        } catch (e) { showError(e); }
    }

    $('bfForm').addEventListener('submit', async e => {
        e.preventDefault();
        const params = {};
        document.querySelectorAll('#bfParams input[data-name]').forEach(i => params[i.dataset.name] = Number(i.value));
        const body = {
            name: $('bfName').value.trim(), strategyVersionId: Number($('bfVersion').value), params,
            symbol: $('bfSymbol').value.trim().toUpperCase(), interval: $('bfInterval').value, mode: $('bfMode').value,
            accountId: $('bfMode').value === 'LIVE' && $('bfAccount').value ? Number($('bfAccount').value) : null,
            allocatedCapital: $('bfCapital').value, leverage: Number($('bfLeverage').value), marginType: $('bfMargin').value,
            dailyLossLimit: $('bfDailyLoss').value || null, sourceBacktestId: q.get('fromBacktest') ? Number(q.get('fromBacktest')) : null
        };
        try {
            const r = await api('POST', '/api/v1/bots', body);
            showToast('봇을 만들었습니다. [시작] 을 눌러 실행하세요.', 'success');
            $('botForm').classList.add('d-none');
            history.replaceState({}, '', '/bots');
            await load();
            document.querySelector(`#botTable tr[data-id="${r.id}"]`)?.classList.add('at-highlight');
        } catch (err) { showError(err); }
    });

    load();
    setInterval(load, 5000);
    if (q.get('fromBacktest')) api('GET', `/api/v1/backtests/${q.get('fromBacktest')}`).then(openForm).catch(showError);
})();
