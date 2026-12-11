import { authenticateDeviceRequest, nonceInsertStatement, pruneExpiredNoncesStatement } from '../auth.js';
import { decodeBase64, sha256Hex } from '../crypto.js';
import { Env, errorResponse, jsonResponse, SyncEventRow } from '../types.js';

const MAX_PUSH_EVENTS = 100;
const MAX_CIPHERTEXT_BYTES = 65_536;

interface PushEventDto {
  eventId: string;
  entityId: string;
  op: 'UPSERT' | 'DELETE';
  keyEpoch: number;
  clientSeq: number;
  ciphertextB64: string;
  nonceB64: string;
  ciphertextSha256: string;
}

export async function handleSyncPush(request: Request, env: Env): Promise<Response> {
  const auth = await authenticateDeviceRequest(request, env, { allowPendingKey: false });
  if (!auth.ok) return auth.response;
  const { ctx } = auth;

  let body: { vaultId?: string; events?: PushEventDto[] };
  try {
    body = JSON.parse(ctx.rawBody);
  } catch {
    return errorResponse('JSON inválido.', 400);
  }

  const vaultId = body.vaultId?.trim() ?? '';
  const events = body.events ?? [];
  if (!vaultId || vaultId !== ctx.device.vault_id || !Array.isArray(events)) {
    return errorResponse('vaultId ou events inválidos.', 400);
  }
  if (events.length > MAX_PUSH_EVENTS) {
    return errorResponse(`Máximo de ${MAX_PUSH_EVENTS} eventos por push.`, 400, 'TOO_MANY_EVENTS');
  }
  if (events.length === 0) {
    return jsonResponse({ ok: true, accepted: [] });
  }

  const vaultState = await env.DB.prepare(
    'SELECT vault_id, current_key_epoch, version, next_server_seq FROM vault_state WHERE vault_id = ?1 LIMIT 1',
  )
    .bind(vaultId)
    .first<{ vault_id: string; current_key_epoch: number; version: number; next_server_seq: number }>();

  if (!vaultState) {
    return errorResponse('Cofre não encontrado.', 404, 'VAULT_NOT_FOUND');
  }

  const accepted: Array<{ eventId: string; serverSeq: number; idempotent: boolean }> = [];
  const toInsert: PushEventDto[] = [];
  const seenIdsInBatch = new Set<string>();
  const seenSeqInBatch = new Set<number>();

  for (const ev of events) {
    if (
      !ev.eventId ||
      !ev.entityId ||
      (ev.op !== 'UPSERT' && ev.op !== 'DELETE') ||
      !Number.isInteger(ev.keyEpoch) ||
      !Number.isInteger(ev.clientSeq) ||
      ev.clientSeq < 1 ||
      !ev.ciphertextB64 ||
      !ev.nonceB64 ||
      !ev.ciphertextSha256
    ) {
      return errorResponse('Evento com campos obrigatórios inválidos.', 400, 'INVALID_EVENT_PAYLOAD');
    }

    if (seenIdsInBatch.has(ev.eventId) || seenSeqInBatch.has(ev.clientSeq)) {
      return errorResponse('Evento ou clientSeq duplicado dentro do mesmo lote.', 409, 'BATCH_DUPLICATE');
    }
    seenIdsInBatch.add(ev.eventId);
    seenSeqInBatch.add(ev.clientSeq);

    let ctBytes: Uint8Array;
    let nonceBytes: Uint8Array;
    try {
      ctBytes = decodeBase64(ev.ciphertextB64);
      nonceBytes = decodeBase64(ev.nonceB64);
    } catch {
      return errorResponse('Base64 inválido em ciphertextB64 ou nonceB64.', 400, 'INVALID_BASE64');
    }
    if (nonceBytes.length !== 24) {
      return errorResponse('Nonce XChaCha20 deve possuir exatamente 24 bytes.', 400, 'INVALID_NONCE_LENGTH');
    }
    if (ctBytes.length === 0 || ctBytes.length > MAX_CIPHERTEXT_BYTES) {
      return errorResponse('Ciphertext vazio ou excede limite de 64 KB por evento.', 413, 'EVENT_TOO_LARGE');
    }
    const computedSha = await sha256Hex(ctBytes);
    if (computedSha !== ev.ciphertextSha256.trim().toLowerCase()) {
      return errorResponse(
        `SHA-256 do ciphertext divergente para eventId '${ev.eventId}'.`,
        400,
        'SHA256_MISMATCH',
      );
    }

    // Verifica idempotência completa (todos os campos imutáveis) ou conflito antes de inserir
    const existingById = await env.DB.prepare(
      'SELECT event_id, vault_id, device_id, entity_id, op, key_epoch, client_seq, server_seq, nonce_b64, ciphertext_sha256 FROM sync_events WHERE event_id = ?1 LIMIT 1',
    )
      .bind(ev.eventId)
      .first<{
        event_id: string;
        vault_id: string;
        device_id: string;
        entity_id: string;
        op: string;
        key_epoch: number;
        client_seq: number;
        server_seq: number;
        nonce_b64: string;
        ciphertext_sha256: string;
      }>();

    if (existingById) {
      if (
        existingById.vault_id === vaultId &&
        existingById.device_id === ctx.device.device_id &&
        existingById.entity_id === ev.entityId &&
        existingById.op === ev.op &&
        existingById.key_epoch === ev.keyEpoch &&
        existingById.client_seq === ev.clientSeq &&
        existingById.nonce_b64 === ev.nonceB64 &&
        existingById.ciphertext_sha256.toLowerCase() === ev.ciphertextSha256.trim().toLowerCase()
      ) {
        accepted.push({ eventId: ev.eventId, serverSeq: existingById.server_seq, idempotent: true });
        continue;
      }
      return errorResponse(
        `Conflito de idempotência no eventId '${ev.eventId}': campos imutáveis ou hash divergentes.`,
        409,
        'EVENT_ID_CONFLICT',
      );
    }

    const existingBySeq = await env.DB.prepare(
      'SELECT event_id FROM sync_events WHERE vault_id = ?1 AND device_id = ?2 AND client_seq = ?3 LIMIT 1',
    )
      .bind(vaultId, ctx.device.device_id, ev.clientSeq)
      .first<{ event_id: string }>();

    if (existingBySeq && existingBySeq.event_id !== ev.eventId) {
      return errorResponse(
        `Conflito de sequência clientSeq=${ev.clientSeq} já associado a '${existingBySeq.event_id}'.`,
        409,
        'SEQUENCE_CONFLICT',
      );
    }

    if (ev.keyEpoch !== vaultState.current_key_epoch) {
      return errorResponse(
        `Época criptográfica inválida (${ev.keyEpoch}); época vigente do cofre é ${vaultState.current_key_epoch}.`,
        409,
        'STALE_KEY_EPOCH',
      );
    }

    toInsert.push(ev);
  }

  const now = Date.now();
  if (toInsert.length === 0) {
    // Ainda consome o nonce da requisição HTTP idempotente para manter anti-replay
    try {
      await env.DB.batch([
        pruneExpiredNoncesStatement(env, now),
        nonceInsertStatement(env, ctx.device.device_id, ctx.nonce),
      ]);
    } catch {
      return errorResponse('Replay de nonce detectado.', 409, 'NONCE_REPLAY');
    }
    return jsonResponse({ ok: true, accepted });
  }

  const baseSeq = vaultState.next_server_seq;
  const stmts: D1PreparedStatement[] = [
    pruneExpiredNoncesStatement(env, now),
    // 1. Consome nonce (falha com rollback total em caso de replay)
    nonceInsertStatement(env, ctx.device.device_id, ctx.nonce),
    // 2. Assegura atomicamente dentro da transação que o dispositivo segue ACTIVE, key_version atual, época vigente, CAS de next_server_seq e ack da época
    env.DB.prepare(
      `INSERT INTO used_nonces (device_id, nonce, expires_at)
       SELECT ?1, ?2, 0
       WHERE NOT EXISTS (
         SELECT 1
         FROM devices d
         JOIN vault_state v ON v.vault_id = d.vault_id
         JOIN device_epoch_acks a ON a.vault_id = v.vault_id AND a.device_id = d.device_id AND a.key_epoch = v.current_key_epoch
         WHERE d.device_id = ?1
           AND d.vault_id = ?3
           AND d.status = 'ACTIVE'
           AND d.key_version = ?4
           AND v.current_key_epoch = ?5
           AND v.next_server_seq = ?6
       )`,
    ).bind(
      ctx.device.device_id,
      ctx.nonce,
      vaultId,
      ctx.device.key_version,
      vaultState.current_key_epoch,
      baseSeq,
    ),
    // 3. Reserva sequência no vault_state com CAS
    env.DB.prepare(
      `UPDATE vault_state
       SET next_server_seq = next_server_seq + ?1, updated_at = ?2
       WHERE vault_id = ?3 AND current_key_epoch = ?4 AND next_server_seq = ?5`,
    ).bind(toInsert.length, now, vaultId, vaultState.current_key_epoch, baseSeq),
  ];

  toInsert.forEach((ev, idx) => {
    const serverSeq = baseSeq + idx + 1;
    stmts.push(
      env.DB.prepare(
        `INSERT INTO sync_events (event_id, vault_id, device_id, entity_id, op, key_epoch, client_seq, server_seq, ciphertext_b64, nonce_b64, ciphertext_sha256, created_at)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12)`,
      ).bind(
        ev.eventId,
        vaultId,
        ctx.device.device_id,
        ev.entityId,
        ev.op,
        ev.keyEpoch,
        ev.clientSeq,
        serverSeq,
        ev.ciphertextB64,
        ev.nonceB64,
        ev.ciphertextSha256.trim().toLowerCase(),
        now,
      ),
    );
    accepted.push({ eventId: ev.eventId, serverSeq, idempotent: false });
  });

  try {
    await env.DB.batch(stmts);
  } catch {
    return errorResponse(
      'Push rejeitado atomicamente: replay de nonce, dispositivo revogado/não confirmado, corrida de sequência ou época desatualizada.',
      409,
      'PUSH_ATOMIC_REJECTED',
    );
  }

  return jsonResponse({ ok: true, accepted });
}

export async function handleSyncPull(request: Request, env: Env): Promise<Response> {
  const auth = await authenticateDeviceRequest(request, env, {
    allowPendingKey: false,
    consumeNonceImmediately: true,
  });
  if (!auth.ok) return auth.response;
  const { ctx } = auth;

  const url = new URL(request.url);
  const vaultId = url.searchParams.get('vaultId')?.trim() ?? ctx.device.vault_id;
  if (vaultId !== ctx.device.vault_id) {
    return errorResponse('VaultId não pertence ao dispositivo.', 403);
  }
  const afterSeq = Math.max(0, Number(url.searchParams.get('afterSeq') ?? '0') || 0);
  const limit = Math.min(200, Math.max(1, Number(url.searchParams.get('limit') ?? '100') || 100));

  const rows = await env.DB.prepare(
    `SELECT event_id, vault_id, device_id, entity_id, op, key_epoch, client_seq, server_seq, ciphertext_b64, nonce_b64, ciphertext_sha256, created_at
     FROM sync_events
     WHERE vault_id = ?1 AND server_seq > ?2
     ORDER BY server_seq ASC
     LIMIT ?3`,
  )
    .bind(vaultId, afterSeq, limit)
    .all<SyncEventRow>();

  return jsonResponse({
    ok: true,
    vaultId,
    events: (rows.results ?? []).map((r) => ({
      eventId: r.event_id,
      vaultId: r.vault_id,
      deviceId: r.device_id,
      entityId: r.entity_id,
      op: r.op,
      keyEpoch: r.key_epoch,
      clientSeq: r.client_seq,
      serverSeq: r.server_seq,
      ciphertextB64: r.ciphertext_b64,
      nonceB64: r.nonce_b64,
      ciphertextSha256: r.ciphertext_sha256,
      createdAt: r.created_at,
    })),
  });
}
