import { authenticateDeviceRequest, nonceInsertStatement, requireAdminAuth } from '../auth.js';
import { decodeBase64 } from '../crypto.js';
import { Env, errorResponse, jsonResponse } from '../types.js';

export async function handlePairBootstrap(request: Request, env: Env): Promise<Response> {
  const adminErr = requireAdminAuth(request, env);
  if (adminErr) return adminErr;

  let body: {
    vaultId?: string;
    deviceId?: string;
    deviceName?: string;
    ed25519PubB64?: string;
    x25519PubB64?: string;
  };
  try {
    body = await request.json();
  } catch {
    return errorResponse('JSON inválido.', 400);
  }

  const vaultId = body.vaultId?.trim() ?? '';
  const deviceId = body.deviceId?.trim() ?? '';
  const deviceName = body.deviceName?.trim() || 'Dispositivo OWNER';
  const edPub = body.ed25519PubB64?.trim() ?? '';
  const xPub = body.x25519PubB64?.trim() ?? '';

  if (!vaultId || !deviceId || !edPub || !xPub) {
    return errorResponse('Campos obrigatórios ausentes em /v1/pair/bootstrap.', 400);
  }
  try {
    if (decodeBase64(edPub).length !== 32 || decodeBase64(xPub).length !== 32) {
      return errorResponse('Chaves públicas Ed25519/X25519 devem ter 32 bytes.', 400);
    }
  } catch {
    return errorResponse('Chaves Base64 inválidas.', 400);
  }

  const existingVault = await env.DB.prepare(
    'SELECT vault_id FROM vault_state WHERE vault_id = ?1 LIMIT 1',
  )
    .bind(vaultId)
    .first<{ vault_id: string }>();

  if (existingVault) {
    return errorResponse('Cofre já inicializado.', 409, 'VAULT_ALREADY_EXISTS');
  }

  const now = Date.now();
  await env.DB.batch([
    env.DB.prepare(
      'INSERT INTO vault_state (vault_id, current_key_epoch, version, next_server_seq, created_at, updated_at) VALUES (?1, 1, 1, 0, ?2, ?2)',
    ).bind(vaultId, now),
    env.DB.prepare(
      'INSERT INTO devices (device_id, vault_id, device_name, role, status, ed25519_pub_b64, x25519_pub_b64, key_version, paired_at, revoked_at, revoked_by, updated_at) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, 1, ?8, NULL, NULL, ?8)',
    ).bind(deviceId, vaultId, deviceName, 'OWNER', 'ACTIVE', edPub, xPub, now),
    env.DB.prepare(
      'INSERT INTO device_epoch_acks (vault_id, device_id, key_epoch, acked_at) VALUES (?1, ?2, 1, ?3)',
    ).bind(vaultId, deviceId, now),
  ]);

  return jsonResponse({
    ok: true,
    vaultId,
    deviceId,
    role: 'OWNER',
    status: 'ACTIVE',
    currentKeyEpoch: 1,
  }, 201);
}

export async function handlePairConfirm(request: Request, env: Env): Promise<Response> {
  const auth = await authenticateDeviceRequest(request, env, { allowPendingKey: false });
  if (!auth.ok) return auth.response;
  const { ctx } = auth;

  if (ctx.device.role !== 'OWNER') {
    return errorResponse('Apenas dispositivo OWNER pode aprovar pareamento.', 403, 'FORBIDDEN_ROLE');
  }

  let body: {
    vaultId?: string;
    deviceId?: string;
    deviceName?: string;
    ed25519PubB64?: string;
    x25519PubB64?: string;
    role?: string;
  };
  try {
    body = JSON.parse(ctx.rawBody);
  } catch {
    return errorResponse('JSON inválido.', 400);
  }

  const vaultId = body.vaultId?.trim() ?? '';
  const newDeviceId = body.deviceId?.trim() ?? '';
  const newName = body.deviceName?.trim() || 'Dispositivo Membro';
  const edPub = body.ed25519PubB64?.trim() ?? '';
  const xPub = body.x25519PubB64?.trim() ?? '';
  const role = body.role === 'OWNER' ? 'OWNER' : 'MEMBER';

  if (!vaultId || vaultId !== ctx.device.vault_id || !newDeviceId || !edPub || !xPub) {
    return errorResponse('Dados de pareamento inválidos.', 400);
  }
  try {
    if (decodeBase64(edPub).length !== 32 || decodeBase64(xPub).length !== 32) {
      return errorResponse('Chaves públicas Ed25519/X25519 devem ter 32 bytes.', 400);
    }
  } catch {
    return errorResponse('Chaves Base64 inválidas.', 400);
  }

  const now = Date.now();
  try {
    await env.DB.batch([
      env.DB.prepare('DELETE FROM used_nonces WHERE expires_at > 0 AND expires_at < ?1').bind(now),
      nonceInsertStatement(env, ctx.device.device_id, ctx.nonce),
      // Revalida atomicamente que o solicitante segue OWNER ACTIVE
      env.DB.prepare(
        'INSERT INTO used_nonces (device_id, nonce, expires_at) SELECT ?1, ?2, 0 WHERE NOT EXISTS (SELECT 1 FROM devices WHERE device_id = ?1 AND vault_id = ?3 AND role = ?4 AND status = ?5 AND key_version = ?6)',
      ).bind(ctx.device.device_id, ctx.nonce, vaultId, 'OWNER', 'ACTIVE', ctx.device.key_version),
      env.DB.prepare(
        'INSERT INTO devices (device_id, vault_id, device_name, role, status, ed25519_pub_b64, x25519_pub_b64, key_version, paired_at, revoked_at, revoked_by, updated_at) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, 1, ?8, NULL, NULL, ?8)',
      ).bind(newDeviceId, vaultId, newName, role, 'PENDING_KEY', edPub, xPub, now),
    ]);
  } catch (err) {
    const msg = err instanceof Error ? err.message : String(err);
    if (msg.includes('used_nonces')) {
      return errorResponse('Nonce reutilizado ou solicitante sem autorização ativa.', 409, 'NONCE_REPLAY');
    }
    return errorResponse('Dispositivo já existe ou falha transacional ao parear.', 409, 'PAIR_CONFLICT');
  }

  return jsonResponse({
    ok: true,
    vaultId,
    deviceId: newDeviceId,
    role,
    status: 'PENDING_KEY',
  }, 201);
}
