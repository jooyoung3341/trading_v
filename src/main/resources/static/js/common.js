/* trading_v 공통 JS: fetch 래퍼, 토스트, 숫자 포맷 */
(function (global) {
    'use strict';

    /**
     * REST 호출. 성공 시 data 반환, 실패 시 ApiError throw
     * (응답 포맷: docs/design/05-api-spec.md §1.1)
     */
    async function api(method, url, body) {
        const headers = { 'Accept': 'application/json' };
        if (body !== undefined) headers['Content-Type'] = 'application/json';

        const res = await fetch(url, {
            method, headers, credentials: 'same-origin',
            body: body !== undefined ? JSON.stringify(body) : undefined
        });
        let json = null;
        try { json = await res.json(); } catch (e) { /* empty body */ }
        if (!res.ok || !json || json.success === false) {
            const err = json?.error || {};
            throw new ApiError(err.code || ('HTTP_' + res.status), err.message || res.statusText, err);
        }
        return json.data;
    }

    class ApiError extends Error {
        constructor(code, message, detail) {
            super(message);
            this.code = code;
            this.detail = detail;
        }
    }

    function showToast(message, level = 'secondary', autohide = level !== 'danger') {
        const area = document.getElementById('toastArea');
        if (!area || !global.bootstrap) { console.log(message); return; }
        const el = document.createElement('div');
        el.className = `toast align-items-center text-bg-${level} border-0`;
        el.setAttribute('role', 'alert');
        el.innerHTML = '<div class="d-flex"><div class="toast-body"></div>'
            + '<button type="button" class="btn-close btn-close-white me-2 m-auto" data-bs-dismiss="toast"></button></div>';
        el.querySelector('.toast-body').textContent = message;
        area.appendChild(el);
        const t = new bootstrap.Toast(el, { autohide, delay: 5000 });
        el.addEventListener('hidden.bs.toast', () => el.remove());
        t.show();
    }

    /** API 오류를 토스트로 표시 (거래소 원문 코드 포함) */
    function showError(e) {
        const ex = e?.detail?.exchangeError;
        const fields = e?.detail?.fieldErrors;
        let msg = e.message || '오류가 발생했습니다';
        if (fields && fields.length) msg += ' - ' + fields.map(f => `${f.field}: ${f.message}`).join(', ');
        if (ex && ex.code != null) msg = `[${ex.exchange} ${ex.code}] ${ex.msg}`;
        showToast(msg, 'danger');
    }

    /** 문자열 decimal 포맷 (천단위 콤마, 고정 소수) — 계산이 아닌 표시용 */
    function fmt(value, digits) {
        if (value === null || value === undefined || value === '') return '-';
        const n = Number(value);
        if (!isFinite(n)) return String(value);
        return n.toLocaleString('en-US', { minimumFractionDigits: digits ?? 2, maximumFractionDigits: digits ?? 2 });
    }

    function signClass(value) {
        const n = Number(value);
        return n > 0 ? 'text-long' : n < 0 ? 'text-short' : '';
    }

    // GNB 계정 선택
    document.addEventListener('DOMContentLoaded', () => {
        const sel = document.getElementById('accountSelect');
        if (sel) {
            sel.addEventListener('change', async () => {
                try {
                    await api('POST', '/api/v1/session/account', { accountId: Number(sel.value) });
                    location.reload();
                } catch (e) { showError(e); }
            });
        }
    });

    global.TV = { api, ApiError, showToast, showError, fmt, signClass };
})(window);
