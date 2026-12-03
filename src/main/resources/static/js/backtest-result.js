/* 백테스트 결과 — 실행 중이면 진행률을 1초마다 갱신, 완료되면 지표·차트·표 표시 */
(function () {
    'use strict';
    const { api, showError, showToast, fmt } = window.TV;
    const root = document.getElementById('brRoot');
    if (!root) return;
    const id = root.dataset.id;
    const $ = x => document.getElementById(x);
    const LWC = window.LightweightCharts;

    const esc = s => String(s ?? '').replace(/[&<>"]/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[c]));
    const n = v => v == null ? null : Number(v);
    const pct = (v, d = 2) => v == null ? '-' : (n(v) > 0 ? '+' : '') + n(v).toFixed(d) + '%';
    const cls = v => n(v) > 0 ? 'text-long' : n(v) < 0 ? 'text-short' : '';
    const money = v => v == null ? '-' : n(v).toLocaleString('en-US', { maximumFractionDigits: 2 });
    const dt = t => { const d = new Date(t); const p = x => String(x).padStart(2, '0'); return `${String(d.getFullYear()).slice(2)}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`; };
    const REASON = { SIGNAL: '신호', SL: '손절', TP: '익절', LIQUIDATION: '강제청산', END: '기간 종료' };

    let job;

    async function poll() {
        try {
            job = await api('GET', `/api/v1/backtests/${id}`);
            header();
            if (job.status === 'QUEUED' || job.status === 'RUNNING') {
                $('brProgress').classList.remove('d-none');
                $('brCancel').classList.remove('d-none');
                $('brProgressText').textContent = job.status === 'QUEUED' ? '대기 중…' : `실행 중… ${job.progress}% ${job.progress < 10 ? '(과거 데이터 수집 중)' : job.optimize ? '(최적화 조합 계산 중)' : ''}`;
                $('brProgressBar').style.width = Math.max(3, job.progress) + '%';
                setTimeout(poll, 1000);
                return;
            }
            $('brProgress').classList.add('d-none');
            $('brCancel').classList.add('d-none');
            if (job.status === 'FAILED' || job.status === 'CANCELED') {
                $('brError').classList.remove('d-none');
                $('brError').textContent = job.status === 'CANCELED' ? '취소된 백테스트입니다.' : '실패: ' + (job.error || '알 수 없는 오류');
                return;
            }
            await render();
        } catch (e) { showError(e); }
    }

    function header() {
        $('brTitle').textContent = `#${job.id} ${job.strategyName} v${job.version}`;
        $('brSub').textContent = `${job.symbol} · ${job.interval} · ${String(job.from).slice(0, 10)} ~ ${new Date(new Date(job.to).getTime() - 1).toISOString().slice(0, 10)} · 레버리지 ${job.leverage}x`;
        $('brRerun').href = `/backtests/new?copy=${job.id}`;
        $('brBot').href = `/bots?fromBacktest=${job.id}`;
    }

    async function render() {
        const [trades, equity] = await Promise.all([api('GET', `/api/v1/backtests/${id}/trades`), api('GET', `/api/v1/backtests/${id}/equity`)]);
        const r = job.result || {}, m = r.metrics || {};
        $('brBody').classList.remove('d-none');
        $('brBot').classList.remove('d-none');

        const card = (label, value, sub, c = '') => `<div class="br-metric"><div class="br-m-label">${label}</div><div class="br-m-value ${c}">${value}</div>${sub ? `<div class="br-m-sub">${sub}</div>` : ''}</div>`;
        const hrs = h => h == null ? '-' : h >= 48 ? (h / 24).toFixed(1) + '일' : h.toFixed(1) + '시간';
        $('brMetrics').innerHTML = [
            card('총 수익률', pct(m.totalReturnPct), `${money(m.initialCapital)} → ${money(m.finalEquity)} USDT`, cls(m.totalReturnPct)),
            card('단순 보유 대비', pct(n(m.totalReturnPct) - n(m.buyHoldReturnPct)), `단순 보유 ${pct(m.buyHoldReturnPct)}`, cls(n(m.totalReturnPct) - n(m.buyHoldReturnPct))),
            card('최대 낙폭 (MDD)', pct(m.maxDrawdownPct), '고점 대비 최대 하락', 'text-short'),
            card('연환산 수익률', pct(m.cagrPct), 'CAGR'),
            card('샤프 / 소르티노', `${m.sharpe != null ? n(m.sharpe).toFixed(2) : '-'} / ${m.sortino != null ? n(m.sortino).toFixed(2) : '-'}`, '위험 대비 수익 (1↑ 양호)'),
            card('승률', m.winRatePct != null ? n(m.winRatePct).toFixed(1) + '%' : '-', `거래 ${m.tradeCount}회 (롱 ${m.longTrades} / 숏 ${m.shortTrades})`),
            card('손익비 (PF)', m.profitFactor != null ? n(m.profitFactor).toFixed(2) : (m.tradeCount ? '∞' : '-'), `평균 이익/손실 ${m.avgWinLossRatio != null ? n(m.avgWinLossRatio).toFixed(2) : '-'}`),
            card('거래당 기대값', money(m.expectancy) + ' USDT', `평균 보유 ${hrs(n(m.avgHoldingHours))}`, cls(m.expectancy)),
            card('수수료 / 펀딩', `${money(m.totalFees)} / ${money(m.totalFunding)}`, 'USDT (음수 = 지불)'),
            card('강제청산 / 최대 연속손실', `${m.liquidations} / ${m.maxConsecutiveLosses}`, '', n(m.liquidations) > 0 ? 'text-short' : '')
        ].join('');

        renderEquity(equity);
        renderPrice(r.priceSeries || [], trades);
        renderMonthly(r.monthlyReturns || {});
        renderTrades(trades);
        renderOptimization(r.optimization || []);
        $('brConfig').innerHTML = `
            <div class="br-kv"><span>전략</span><a href="/strategies/${job.strategyId}">${esc(job.strategyName)} v${job.version}</a></div>
            <div class="br-kv"><span>파라미터</span><b>${Object.entries(job.params || {}).map(([k, v]) => `${esc(k)}=${v}`).join(', ') || '-'}</b></div>
            <div class="br-kv"><span>초기 자본 · 레버리지</span><b>${money(job.initialCapital)} USDT · ${job.leverage}x (격리 기준 청산 계산)</b></div>
            <div class="br-kv"><span>수수료 · 슬리피지</span><b>${n(job.takerFeePct).toFixed(3)}% · ${n(job.slippageBps)}bp</b></div>
            <div class="br-kv"><span>펀딩비</span><b>${job.includeFunding ? '반영' : '미반영'}</b></div>
            <div class="br-kv"><span>소요 시간</span><b>${job.startedAt && job.finishedAt ? ((new Date(job.finishedAt) - new Date(job.startedAt)) / 1000).toFixed(1) + '초' : '-'}</b></div>
            <div class="text-secondary mt-2">체결: 신호 다음 봉 시가 · 손절/익절은 봉 고가·저가로 판정(같은 봉에서 둘 다 닿으면 손절 우선)</div>`;
    }

    function chartOpts() {
        return {
            autoSize: true, layout: { background: { color: 'transparent' }, textColor: '#8a919c', attributionLogo: false,
                panes: { separatorColor: '#262b33' } },
            grid: { vertLines: { color: '#1c2027' }, horzLines: { color: '#1c2027' } },
            timeScale: { timeVisible: true }, rightPriceScale: { borderColor: '#262b33' }, crosshair: { mode: 0 }
        };
    }

    function renderEquity(points) {
        const chart = LWC.createChart($('brEquity'), chartOpts());
        const eq = chart.addSeries(LWC.LineSeries, { color: '#5b8cff', lineWidth: 2, priceLineVisible: false });
        const bench = chart.addSeries(LWC.LineSeries, { color: '#787b86', lineWidth: 1, lineStyle: 2, priceLineVisible: false, lastValueVisible: false });
        const dd = chart.addSeries(LWC.AreaSeries, { lineColor: '#ea3943', topColor: 'rgba(234,57,67,.05)', bottomColor: 'rgba(234,57,67,.4)',
            lineWidth: 1, priceLineVisible: false, invertFilledArea: true, priceFormat: { type: 'custom', formatter: v => v.toFixed(1) + '%' } }, 1);
        const t = p => Math.floor(p.t / 1000);
        eq.setData(points.map(p => ({ time: t(p), value: n(p.equity) })));
        bench.setData(points.map(p => ({ time: t(p), value: n(p.bench) })));
        dd.setData(points.map(p => ({ time: t(p), value: n(p.dd) })));
        chart.panes()[0].setStretchFactor(3);
        chart.timeScale().fitContent();
    }

    function renderPrice(series, trades) {
        const chart = LWC.createChart($('brPrice'), chartOpts());
        const line = chart.addSeries(LWC.LineSeries, { color: '#d6d9de', lineWidth: 1, priceLineVisible: false });
        const data = series.map(([t, c]) => ({ time: Math.floor(t / 1000), value: c }));
        line.setData(data);
        // 마커는 가격선의 시각에 맞춰야 표시되므로, 거래 시각과 가장 가까운 점에 붙인다
        const times = data.map(d => d.time);
        const near = t => {
            let lo = 0, hi = times.length - 1;
            while (hi - lo > 1) { const mid = (lo + hi) >> 1; if (times[mid] <= t) lo = mid; else hi = mid; }
            return Math.abs(times[lo] - t) <= Math.abs(times[hi] - t) ? times[lo] : times[hi];
        };
        const marks = [];
        const shown = trades.length > 400 ? trades.slice(-400) : trades; // 너무 많으면 최근 400건만
        shown.forEach(tr => {
            const isLong = tr.direction === 'LONG', win = n(tr.netPnl) > 0;
            marks.push({ time: near(tr.entryTime / 1000), position: isLong ? 'belowBar' : 'aboveBar', color: isLong ? '#16c784' : '#ea3943', shape: isLong ? 'arrowUp' : 'arrowDown' });
            marks.push({ time: near(tr.exitTime / 1000), position: isLong ? 'aboveBar' : 'belowBar', color: win ? '#16c784' : '#ea3943', shape: 'circle', size: 0.6 });
        });
        marks.sort((a, b) => a.time - b.time);
        if (times.length) LWC.createSeriesMarkers(line, marks);
        chart.timeScale().fitContent();
    }

    function renderMonthly(mr) {
        const byYear = {};
        Object.entries(mr).forEach(([ym, v]) => { const [y, mo] = ym.split('-'); (byYear[y] = byYear[y] || {})[+mo] = v; });
        const years = Object.keys(byYear).sort();
        const cell = v => {
            if (v == null) return '<td></td>';
            const a = Math.min(1, Math.abs(v) / 20);
            const bg = v >= 0 ? `rgba(22,199,132,${0.12 + a * 0.5})` : `rgba(234,57,67,${0.12 + a * 0.5})`;
            return `<td style="background:${bg}">${v > 0 ? '+' : ''}${v.toFixed(1)}</td>`;
        };
        $('brMonthly').innerHTML = `<thead><tr><th>연도</th>${[...Array(12)].map((_, i) => `<th>${i + 1}월</th>`).join('')}<th>연간</th></tr></thead><tbody>`
            + years.map(y => {
                const yr = Object.values(byYear[y]).reduce((acc, v) => acc * (1 + v / 100), 1);
                return `<tr><th>${y}</th>${[...Array(12)].map((_, i) => cell(byYear[y][i + 1])).join('')}<td class="${cls(yr - 1)}"><b>${pct((yr - 1) * 100, 1)}</b></td></tr>`;
            }).join('') + '</tbody>';
    }

    function renderTrades(trades) {
        $('brTradeCount').textContent = `${trades.length}건`;
        const pp = v => n(v) == null ? '-' : fmt(v, Math.min(8, Math.max(2, (String(n(v)).split('.')[1] || '').length)));
        $('brTrades').innerHTML = `<thead><tr><th>#</th><th>방향</th><th>진입</th><th class="text-end">진입가</th><th>청산</th><th class="text-end">청산가</th>
            <th class="text-end">수량</th><th class="text-end">손익 (USDT)</th><th class="text-end">수익률</th><th>사유</th><th class="text-end" title="보유 중 최대 역행 / 최대 순행">MAE / MFE</th></tr></thead><tbody>`
            + (trades.length ? [...trades].reverse().map(t => `<tr>
                <td class="text-secondary">${t.seq}</td>
                <td class="${t.direction === 'LONG' ? 'text-long' : 'text-short'}">${t.direction === 'LONG' ? '롱' : '숏'}</td>
                <td class="small">${dt(t.entryTime)}</td><td class="text-end">${pp(t.entryPrice)}</td>
                <td class="small">${dt(t.exitTime)}</td><td class="text-end">${pp(t.exitPrice)}</td>
                <td class="text-end">${n(t.quantity).toPrecision(4)}</td>
                <td class="text-end ${cls(t.netPnl)}">${money(t.netPnl)}</td>
                <td class="text-end ${cls(t.returnPct)}">${pct(t.returnPct)}</td>
                <td><span class="badge text-bg-${t.exitReason === 'TP' ? 'success' : t.exitReason === 'SL' || t.exitReason === 'LIQUIDATION' ? 'danger' : 'secondary'}">${REASON[t.exitReason] || t.exitReason}</span></td>
                <td class="text-end small"><span class="text-short">${pct(t.maePct, 1)}</span> / <span class="text-long">${pct(t.mfePct, 1)}</span></td></tr>`).join('')
                : '<tr><td colspan="11" class="text-secondary">거래가 없습니다 — 조건이 한 번도 성립하지 않았습니다</td></tr>') + '</tbody>';
    }

    function renderOptimization(rows) {
        if (!rows.length) return;
        $('brOptCard').classList.remove('d-none');
        const keys = Object.keys(rows[0].params);
        $('brOpt').innerHTML = `<thead><tr><th>순위</th>${keys.map(k => `<th>$${esc(k)}</th>`).join('')}<th class="text-end">수익률</th><th class="text-end">MDD</th>
            <th class="text-end">샤프</th><th class="text-end">승률</th><th class="text-end">PF</th><th class="text-end">거래</th><th></th></tr></thead><tbody>`
            + rows.map((r, i) => `<tr>
                <td class="text-secondary">${i + 1}</td>${keys.map(k => `<td>${r.params[k]}</td>`).join('')}
                <td class="text-end ${cls(r.totalReturnPct)}">${pct(r.totalReturnPct)}</td>
                <td class="text-end text-short">${pct(r.maxDrawdownPct)}</td>
                <td class="text-end">${r.sharpe != null ? n(r.sharpe).toFixed(2) : '-'}</td>
                <td class="text-end">${r.winRatePct != null ? n(r.winRatePct).toFixed(1) + '%' : '-'}</td>
                <td class="text-end">${r.profitFactor != null ? n(r.profitFactor).toFixed(2) : '-'}</td>
                <td class="text-end">${r.tradeCount}</td>
                <td class="text-end"><a class="btn btn-sm btn-outline-primary py-0" href="/backtests/new?copy=${job.id}&params=${encodeURIComponent(JSON.stringify(r.params))}">이 값으로 실행</a></td></tr>`).join('') + '</tbody>';
    }

    $('brCancel').addEventListener('click', async () => {
        try { await api('POST', `/api/v1/backtests/${id}/cancel`); showToast('취소를 요청했습니다'); } catch (e) { showError(e); }
    });
    $('brDelete').addEventListener('click', async () => {
        if (!confirm('이 백테스트 결과를 삭제할까요?')) return;
        try { await api('DELETE', `/api/v1/backtests/${id}`); location.href = '/backtests'; } catch (e) { showError(e); }
    });

    poll();
})();
