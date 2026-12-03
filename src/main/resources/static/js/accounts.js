/* SCR-ACC-001 거래소 계정 */
(function () {
    'use strict';
    const { api, showToast, showError } = window.TV;

    document.getElementById('registerForm')?.addEventListener('submit', async e => {
        e.preventDefault();
        const f = e.target;
        const submit = f.querySelector('button[type="submit"]');
        submit.disabled = true;
        try {
            await api('POST', '/api/v1/accounts', {
                alias: f.alias.value.trim(),
                exchange: f.exchange.value,
                environment: f.environment.value,
                apiKey: f.apiKey.value.trim(),
                apiSecret: f.apiSecret.value.trim()
            });
            f.apiSecret.value = '';
            showToast('계정이 등록되었습니다', 'success');
            setTimeout(() => location.reload(), 600);
        } catch (err) {
            showError(err);
        } finally {
            submit.disabled = false;
        }
    });

    document.querySelectorAll('tr[data-id]').forEach(row => {
        const id = row.dataset.id;
        row.querySelector('.js-test')?.addEventListener('click', async () => {
            try {
                const r = await api('POST', `/api/v1/accounts/${id}/test`);
                showToast(r.ok ? `연결 성공 (${r.latencyMs}ms)` : `연결 실패: ${r.error}`, r.ok ? 'success' : 'danger');
            } catch (err) { showError(err); }
        });
        row.querySelector('.js-delete')?.addEventListener('click', async () => {
            if (!confirm('이 계정을 삭제하시겠습니까? 저장된 API 키가 함께 삭제됩니다.')) return;
            try {
                await api('DELETE', `/api/v1/accounts/${id}`);
                location.reload();
            } catch (err) { showError(err); }
        });
    });
})();
