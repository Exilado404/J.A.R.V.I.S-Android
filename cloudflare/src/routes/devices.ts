import { authenticateDeviceRequest, nonceInsertStatement } from '../auth.js';
import { Env, errorResponse, jsonResponse } from '../types.js';

export async function handleListDevices(request: Request, env: Env): Promise<Response> {
  const auth = await authenticateDeviceRequest(request, env, {
    allowPendingKey: false,
    consumeNonceImmediately: true,
  });
  if (!auth.ok) return auth.response;
  const { ctx } = auth;

  const url = new URL(request.url);
  const vaultId = url.searchParams.get('vaultId')?.trim() ?? ctx.device.vault_id;
  if (vaultId !== ctx.device.vault_id) {
    return errorResponse('VaultId não pertence ao dispositivo autenticado.', 403, 'FORBIDDEN_VAULT');
  }

  const rows = await env.DB.prepare(
    `SELECT d.device_id, d.device_name, d.role, d.status, d.ed25519_pub_b64, d.x25519_pub_b64, d.key_version,
            COALESCE((SELECT MAX(a.key_epoch) FROM device_epoch_acks a WHERE a.vault_id = d.vault_id AND a.device_id = d.device_id), 0) AS confirmed_epoch
     FROM devices d
     WHERE d.vault_id = ?1
     ORDER BY d.paired_at ASC`,
  )
    .bind(vaultId)
    .all<{
      device_id: string;
      device_name: string;
      role: string;
      status: string;
      ed25519_pub_b64: string;
      x25519_pub_b64: string;
      key_version: number;
      confirmed_epoch: number;
    }>();

  return jsonResponse({
    ok: true,
    vaultId,
    devices: (rows.results ?? []).map((r) => ({
      deviceId: r.device_id,
      deviceName: r.device_name,
      role: r.role,
      status: r.status,
      ed25519PubB64: r.ed25519_pub_b64,
      x25519PubB64: r.x25519_pub_b64,
      keyVersion: r.key_version,
      confirmedEpoch: r.confirmed_epoch,
    })),
  });
}

export async function handleRevokeDevice(request: Request, env: Env): Promise<Response> {
  const auth = await authenticateDeviceRequest(request, env, { allowPendingKey: false });
  if (!auth.ok) return auth.response;
  const { ctx } = auth;

  if (ctx.device.role !== 'OWNER') {
    return errorResponse('Apenas dispositivo OWNER pode revogar outros dispositivos.', 403, 'FORBIDDEN_ROLE');
  }

  let body: { vaultId?: string; targetDeviceId?: string };
  try {
    body = JSON.parse(ctx.rawBody);
  } catch {
    return errorResponse('JSON inválido.', 400);
  }

  const vaultId = body.vaultId?.trim() ?? '';
  const targetDeviceId = body.targetDeviceId?.trim() ?? '';
  if (!vaultId || vaultId !== ctx.device.vault_id || !targetDeviceId) {
    return errorResponse('vaultId e targetDeviceId obrigatórios.', 400);
  }
  if (targetDeviceId === ctx.device.device_id) {
    return errorResponse(
      'Autorrevogação direta bloqueada: transfira a propriedade OWNER antes de remover este dispositivo.',
      409,
      'SELF_REVOKE_FORBIDDEN',
    );
  }

  const now = Date.now();
  try {
    const results = await env.DB.batch([
      // 1. Consome nonce (rejeita replay imediatamente)
      nonceInsertStatement(env, ctx.device.device_id, ctx.nonce),
      // 2. Revoga exatamente 1 alvo válido ainda não revogado, garantindo OWNER ACTIVE solicitante
      env.DB.prepare(
        `UPDATE devices
         SET status = 'REVOKED', revoked_at = ?1, revoked_by = ?2, updated_at = ?1
         WHERE vault_id = ?3
           AND device_id = ?4
           AND status != 'REVOKED'
           AND device_id != ?2
           AND EXISTS (
             SELECT 1 FROM devices req
             WHERE req.device_id = ?2
               AND req.vault_id = ?3
               AND req.role = 'OWNER'
               AND req.status = 'ACTIVE'
               AND req.key_version = ?5
           )`,
      ).bind(now, ctx.device.device_id, vaultId, targetDeviceId, ctx.device.key_version),
      // 3. Aborta toda a transação via violação UNIQUE se nenhum dispositivo válido foi alterado
      env.DB.prepare(
        `INSERT INTO used_nonces (device_id, nonce, expires_at)
         SELECT ?1, ?2, 0
         WHERE NOT EXISTS (
           SELECT 1 FROM devices t
           WHERE t.vault_id = ?3 AND t.device_id = ?4 AND t.status = 'REVOKED' AND t.revoked_at = ?5 AND t.revoked_by = ?1
         )`,
      ).bind(ctx.device.device_id, ctx.nonce, vaultId, targetDeviceId, now),
      // 4. Incrementa época na mesma transação atômica
      env.DB.prepare(
        `UPDATE vault_state
         SET current_key_epoch = current_key_epoch + 1, version = version + 1, updated_at = ?1
         WHERE vault_id = ?2`,
      ).bind(now, vaultId),
    ]);

    const updateDeviceRes = results[1];
    if ((updateDeviceRes?.meta?.changes ?? 0) !== 1) {
      return errorResponse('Dispositivo alvo inexistente ou já revogado.', 409, 'REVOKE_PRECONDITION_FAILED');
    }
  } catch {
    return errorResponse(
      'Revogação rejeitada: replay de nonce, alvo inválido/já revogado ou solicitante sem permissão.',
      409,
      'REVOKE_REJECTED',
    );
  }

  const updatedVault = await env.DB.prepare(
    'SELECT current_key_epoch, version FROM vault_state WHERE vault_id = ?1 LIMIT 1',
  )
    .bind(vaultId)
    .first<{ current_key_epoch: number; version: number }>();

  return jsonResponse({
    ok: true,
    vaultId,
    revokedDeviceId: targetDeviceId,
    newKeyEpoch: updatedVault?.current_key_epoch ?? 2,
    vaultVersion: updatedVault?.version ?? 2,
  });
}
