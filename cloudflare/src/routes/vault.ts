import { authenticateDeviceRequest, nonceInsertStatement, pruneExpiredNoncesStatement } from '../auth.js';
import { decodeBase64 } from '../crypto.js';
import { Env, errorResponse, jsonResponse } from '../types.js';

interface IncomingEnvelope {
  envelopeId: string;
  vaultId: string;
  keyEpoch: number;
  senderDeviceId: string;
  recipientDeviceId: string;
  ephemeralX25519PubB64: string;
  nonceB64: string;
  ciphertextB64: string;
}

export async function handlePostVaultEnvelopes(request: Request, env: Env): Promise<Response> {
  const auth = await authenticateDeviceRequest(request, env, { allowPendingKey: false });
  if (!auth.ok) return auth.response;
  const { ctx } = auth;

  if (ctx.device.role !== 'OWNER') {
    return errorResponse('Apenas OWNER pode distribuir envelopes de chave.', 403, 'FORBIDDEN_ROLE');
  }

  let body: { envelopes?: IncomingEnvelope[] };
  try {
    body = JSON.parse(ctx.rawBody);
  } catch {
    return errorResponse('JSON inválido.', 400);
  }

  const envelopes = body.envelopes ?? [];
  if (!Array.isArray(envelopes) || envelopes.length === 0 || envelopes.length > 100) {
    return errorResponse('Lista de envelopes vazia ou excede limite de 100 itens.', 400);
  }

  const now = Date.now();
  const stmts: D1PreparedStatement[] = [
    pruneExpiredNoncesStatement(env, now),
    nonceInsertStatement(env, ctx.device.device_id, ctx.nonce),
  ];

  for (const e of envelopes) {
    if (
      !e.envelopeId ||
      e.vaultId !== ctx.device.vault_id ||
      e.senderDeviceId !== ctx.device.device_id ||
      !e.recipientDeviceId ||
      !Number.isInteger(e.keyEpoch) ||
      e.keyEpoch < 1
    ) {
      return errorResponse('Envelope com campos inválidos ou inconsistentes.', 400);
    }
    try {
      const ephLen = decodeBase64(e.ephemeralX25519PubB64).length;
      const nonceLen = decodeBase64(e.nonceB64).length;
      const ctLen = decodeBase64(e.ciphertextB64).length;
      if (ephLen !== 32 || nonceLen !== 24 || ctLen < 16 || ctLen > 4096) {
        return errorResponse('Tamanho inválido de chave efêmera, nonce (24B) ou ciphertext no envelope.', 400);
      }
    } catch {
      return errorResponse('Base64 inválido nos campos do envelope.', 400);
    }

    // Sentinela atômica: aborta o batch inteiro se remetente perdeu status OWNER ACTIVE ou se destinatário não existir / estiver REVOKED
    stmts.push(
      env.DB.prepare(
        `INSERT INTO used_nonces (device_id, nonce, expires_at)
         SELECT ?1, ?2, 0
         WHERE NOT EXISTS (
           SELECT 1 FROM devices s
           WHERE s.device_id = ?1 AND s.vault_id = ?3 AND s.role = 'OWNER' AND s.status = 'ACTIVE' AND s.key_version = ?4
         ) OR NOT EXISTS (
           SELECT 1 FROM devices r
           WHERE r.device_id = ?5 AND r.vault_id = ?3 AND r.status != 'REVOKED'
         )`,
      ).bind(ctx.device.device_id, ctx.nonce, ctx.device.vault_id, ctx.device.key_version, e.recipientDeviceId),
    );

    stmts.push(
      env.DB.prepare(
        `INSERT INTO key_envelopes (envelope_id, vault_id, key_epoch, sender_device_id, recipient_device_id, ephemeral_x25519_pub_b64, nonce_b64, ciphertext_b64, consumed_at, created_at)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, NULL, ?9)`,
      ).bind(
        e.envelopeId,
        e.vaultId,
        e.keyEpoch,
        e.senderDeviceId,
        e.recipientDeviceId,
        e.ephemeralX25519PubB64,
        e.nonceB64,
        e.ciphertextB64,
        now,
      ),
    );
  }

  try {
    await env.DB.batch(stmts);
  } catch {
    return errorResponse('Falha ao gravar envelopes: destinatário revogado/inexistente ou replay.', 409, 'ENVELOPE_CONFLICT');
  }

  return jsonResponse({ ok: true, stored: envelopes.length }, 201);
}

export async function handleGetPendingEnvelopes(request: Request, env: Env): Promise<Response> {
  const auth = await authenticateDeviceRequest(request, env, {
    allowPendingKey: true,
    consumeNonceImmediately: true,
  });
  if (!auth.ok) return auth.response;
  const { ctx } = auth;

  const url = new URL(request.url);
  const vaultId = url.searchParams.get('vaultId')?.trim() ?? ctx.device.vault_id;
  if (vaultId !== ctx.device.vault_id) {
    return errorResponse('VaultId não pertence ao dispositivo.', 403);
  }

  const rows = await env.DB.prepare(
    `SELECT envelope_id, vault_id, key_epoch, sender_device_id, recipient_device_id, ephemeral_x25519_pub_b64, nonce_b64, ciphertext_b64
     FROM key_envelopes
     WHERE vault_id = ?1 AND recipient_device_id = ?2 AND consumed_at IS NULL
     ORDER BY key_epoch ASC, created_at ASC`,
  )
    .bind(vaultId, ctx.device.device_id)
    .all<{
      envelope_id: string;
      vault_id: string;
      key_epoch: number;
      sender_device_id: string;
      recipient_device_id: string;
      ephemeral_x25519_pub_b64: string;
      nonce_b64: string;
      ciphertext_b64: string;
    }>();

  return jsonResponse({
    ok: true,
    envelopes: (rows.results ?? []).map((r) => ({
      envelopeId: r.envelope_id,
      vaultId: r.vault_id,
      keyEpoch: r.key_epoch,
      senderDeviceId: r.sender_device_id,
      recipientDeviceId: r.recipient_device_id,
      ephemeralX25519PubB64: r.ephemeral_x25519_pub_b64,
      nonceB64: r.nonce_b64,
      ciphertextB64: r.ciphertext_b64,
    })),
  });
}

export async function handleAckVaultEpoch(request: Request, env: Env): Promise<Response> {
  const auth = await authenticateDeviceRequest(request, env, { allowPendingKey: true });
  if (!auth.ok) return auth.response;
  const { ctx } = auth;

  let body: { vaultId?: string; keyEpoch?: number };
  try {
    body = JSON.parse(ctx.rawBody);
  } catch {
    return errorResponse('JSON inválido.', 400);
  }

  const vaultId = body.vaultId?.trim() ?? '';
  const keyEpoch = Number(body.keyEpoch);
  if (!vaultId || vaultId !== ctx.device.vault_id || !Number.isInteger(keyEpoch) || keyEpoch < 1) {
    return errorResponse('vaultId ou keyEpoch inválido.', 400);
  }

  const now = Date.now();
  try {
    await env.DB.batch([
      pruneExpiredNoncesStatement(env, now),
      nonceInsertStatement(env, ctx.device.device_id, ctx.nonce),
      env.DB.prepare(
        `INSERT INTO used_nonces (device_id, nonce, expires_at)
         SELECT ?1, ?2, 0
         WHERE NOT EXISTS (
           SELECT 1
           FROM devices d
           JOIN vault_state v ON v.vault_id = d.vault_id
           WHERE d.device_id = ?1
             AND d.vault_id = ?3
             AND d.status != 'REVOKED'
             AND d.key_version = ?4
             AND v.current_key_epoch >= ?5
         )`,
      ).bind(ctx.device.device_id, ctx.nonce, vaultId, ctx.device.key_version, keyEpoch),
      env.DB.prepare(
        `INSERT INTO device_epoch_acks (vault_id, device_id, key_epoch, acked_at)
         VALUES (?1, ?2, ?3, ?4)
         ON CONFLICT (vault_id, device_id, key_epoch) DO UPDATE SET acked_at = excluded.acked_at`,
      ).bind(vaultId, ctx.device.device_id, keyEpoch, now),
      env.DB.prepare(
        `UPDATE devices
         SET status = 'ACTIVE', updated_at = ?1
         WHERE device_id = ?2 AND vault_id = ?3 AND status = 'PENDING_KEY'`,
      ).bind(now, ctx.device.device_id, vaultId),
      env.DB.prepare(
        `UPDATE key_envelopes
         SET consumed_at = ?1
         WHERE vault_id = ?2 AND recipient_device_id = ?3 AND key_epoch = ?4 AND consumed_at IS NULL`,
      ).bind(now, vaultId, ctx.device.device_id, keyEpoch),
    ]);
  } catch {
    return errorResponse('Falha ao confirmar recebimento da época (replay, época inválida ou dispositivo revogado).', 409);
  }

  return jsonResponse({ ok: true, vaultId, deviceId: ctx.device.device_id, keyEpoch, status: 'ACTIVE' });
}
