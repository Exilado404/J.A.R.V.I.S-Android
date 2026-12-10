const STORAGE_KEY = 'jarvis_admin_token_session';

const healthPill = document.getElementById('health-pill');
const tokenInput = document.getElementById('admin-token-input');
const connectBtn = document.getElementById('connect-btn');
const clearBtn = document.getElementById('clear-btn');
const errorBanner = document.getElementById('error-banner');
const vaultsContainer = document.getElementById('vaults-container');
const devicesContainer = document.getElementById('devices-container');
const eventsContainer = document.getElementById('events-container');

function escapeHtml(value) {
  return String(value ?? '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;');
}

function fmtTime(ms) {
  if (!ms) return '—';
  return new Date(Number(ms)).toLocaleString('pt-BR');
}

function showError(msg) {
  if (!msg) {
    errorBanner.textContent = '';
    errorBanner.classList.add('hidden');
    return;
  }
  errorBanner.textContent = msg;
  errorBanner.classList.remove('hidden');
}

async function checkHealth() {
  try {
    const res = await fetch('/v1/health');
    const data = await res.json();
    if (res.ok && data.ok) {
      healthPill.textContent = `Worker online • D1 ${data.dbOk ? 'OK' : 'INDISPONÍVEL'}`;
      healthPill.className = data.dbOk ? 'pill pill-ok' : 'pill pill-err';
    } else {
      healthPill.textContent = 'Worker com erro';
      healthPill.className = 'pill pill-err';
    }
  } catch (err) {
    healthPill.textContent = 'Worker offline';
    healthPill.className = 'pill pill-err';
  }
}

function renderVaults(vaults) {
  if (!vaults.length) {
    vaultsContainer.innerHTML = '<p class="muted">Nenhum cofre inicializado no D1.</p>';
    return;
  }
  const rows = vaults
    .map(
      (v) => `<tr>
        <td><code>${escapeHtml(v.vault_id.slice(0, 12))}…</code></td>
        <td><strong>${escapeHtml(v.current_key_epoch)}</strong></td>
        <td>v${escapeHtml(v.version)}</td>
        <td>${escapeHtml(v.next_server_seq)}</td>
        <td>${escapeHtml(fmtTime(v.updated_at))}</td>
      </tr>`,
    )
    .join('');
  vaultsContainer.innerHTML = `<table>
    <thead><tr><th>Cofre</th><th>Época</th><th>Versão</th><th>Seq</th><th>Atualizado</th></tr></thead>
    <tbody>${rows}</tbody>
  </table>`;
}

function renderDevices(devices) {
  if (!devices.length) {
    devicesContainer.innerHTML = '<p class="muted">Nenhum dispositivo pareado.</p>';
    return;
  }
  const rows = devices
    .map(
      (d) => `<tr>
        <td>${escapeHtml(d.device_name)}</td>
        <td><code>${escapeHtml(d.role)}</code></td>
        <td><span class="status-badge status-${escapeHtml(d.status)}">${escapeHtml(d.status)}</span></td>
        <td>ep ${escapeHtml(d.confirmed_epoch)} (k${escapeHtml(d.key_version)})</td>
        <td><code>${escapeHtml(d.device_id.slice(0, 10))}…</code></td>
      </tr>`,
    )
    .join('');
  devicesContainer.innerHTML = `<table>
    <thead><tr><th>Nome</th><th>Papel</th><th>Estado</th><th>Época Ack</th><th>ID</th></tr></thead>
    <tbody>${rows}</tbody>
  </table>`;
}

function renderEvents(events) {
  if (!events.length) {
    eventsContainer.innerHTML = '<p class="muted">Nenhum evento cifrado registrado.</p>';
    return;
  }
  const rows = events
    .map(
      (e) => `<tr>
        <td>${escapeHtml(e.server_seq)}</td>
        <td><code>${escapeHtml(e.op)}</code></td>
        <td>ep ${escapeHtml(e.key_epoch)}</td>
        <td><code>${escapeHtml(e.entity_id.slice(0, 12))}…</code></td>
        <td><code>${escapeHtml(e.device_id.slice(0, 10))}…</code></td>
        <td><code>${escapeHtml(e.ciphertext_sha256.slice(0, 16))}…</code></td>
        <td>${escapeHtml(fmtTime(e.created_at))}</td>
      </tr>`,
    )
    .join('');
  eventsContainer.innerHTML = `<table>
    <thead><tr><th>ServerSeq</th><th>Operação</th><th>Época</th><th>Entidade</th><th>Origem</th><th>SHA-256 (Ciphertext)</th><th>Recebido</th></tr></thead>
    <tbody>${rows}</tbody>
  </table>`;
}

async function loadOverview() {
  showError('');
  const token = tokenInput.value.trim();
  if (!token) {
    showError('Informe o JARVIS_ADMIN_TOKEN para consultar os dados.');
    return;
  }
  sessionStorage.setItem(STORAGE_KEY, token);
  try {
    const res = await fetch('/v1/admin/overview', {
      headers: { 'X-Admin-Token': token },
    });
    const data = await res.json();
    if (!res.ok || !data.ok) {
      showError(data.error || `Falha HTTP ${res.status}`);
      return;
    }
    renderVaults(data.vaults || []);
    renderDevices(data.devices || []);
    renderEvents(data.recentEncryptedEvents || []);
  } catch (err) {
    showError(`Erro de rede ao consultar /v1/admin/overview: ${err.message}`);
  }
}

connectBtn.addEventListener('click', loadOverview);
clearBtn.addEventListener('click', () => {
  sessionStorage.removeItem(STORAGE_KEY);
  tokenInput.value = '';
  showError('');
  vaultsContainer.innerHTML = '<p class="muted">Sessão limpa.</p>';
  devicesContainer.innerHTML = '<p class="muted">Sessão limpa.</p>';
  eventsContainer.innerHTML = '<p class="muted">Sessão limpa.</p>';
});

const saved = sessionStorage.getItem(STORAGE_KEY);
if (saved) {
  tokenInput.value = saved;
  loadOverview();
}
checkHealth();
