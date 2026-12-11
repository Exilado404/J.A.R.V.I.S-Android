import { buildHttpSigningInput, constantTimeEqual, decodeBase64, verifyEd25519 } from './crypto.js';
import { AuthenticatedDeviceContext, DeviceRow, Env, errorResponse } from './types.js';

const MAX_CLOCK_SKEW_MS = 120_000;
const NONCE_TTL_MS = 300_000;
const MAX_BODY_BYTES = 512_000;

export function requireAdminAuth(request: Request, env: Env): Response | null {
  const configured = env.JARVIS_ADMIN_TOKEN?.trim();
  if (!configured) {
    return errorResponse('JARVIS_ADMIN_TOKEN não configurado no ambiente do Worker.', 503, 'ADMIN_NOT_CONFIGURED');
  }
  const provided = request.headers.get('X-Admin-Token')?.trim() ?? '';
  if (!provided || !constantTimeEqual(provided, configured)) {
    return errorResponse('Token administrativo inválido ou ausente.', 401, 'UNAUTHORIZED');
  }
  return null;
}

export async function authenticateDeviceRequest(
  request: Request,
  env: Env,
  options: { allowPendingKey?: boolean; consumeNonceImmediately?: boolean } = {},
): Promise<{ ok: true; ctx: AuthenticatedDeviceContext } | { ok: false; response: Response }> {
  const deviceId = request.headers.get('X-Jarvis-Device-Id')?.trim() ?? '';
  const timestampStr = request.headers.get('X-Jarvis-Timestamp')?.trim() ?? '';
  const nonce = request.headers.get('X-Jarvis-Nonce')?.trim() ?? '';
  const sigB64 = request.headers.get('X-Jarvis-Signature')?.trim() ?? '';

  if (!deviceId || !timestampStr || !nonce || !sigB64) {
    return {
      ok: false,
      response: errorResponse('Cabeçalhos de autenticação X-Jarvis-* obrigatórios ausentes.', 401, 'MISSING_AUTH_HEADERS'),
    };
  }
  if (nonce.length < 16 || nonce.length > 128) {
    return {
      ok: false,
      response: errorResponse('Nonce inválido (16 a 128 caracteres).', 401, 'INVALID_NONCE'),
    };
  }

  const ts = Number(timestampStr);
  const now = Date.now();
  if (!Number.isFinite(ts) || Math.abs(now - ts) > MAX_CLOCK_SKEW_MS) {
    return {
      ok: false,
      response: errorResponse('Timestamp fora da janela permitida (±120s).', 401, 'TIMESTAMP_EXPIRED'),
    };
  }

  const device = await env.DB.prepare(
    'SELECT device_id, vault_id, device_name, role, status, ed25519_pub_b64, x25519_pub_b64, key_version, paired_at, revoked_at, revoked_by, updated_at FROM devices WHERE device_id = ?1 LIMIT 1',
  )
    .bind(deviceId)
    .first<DeviceRow>();

  if (!device) {
    return {
      ok: false,
      response: errorResponse('Dispositivo não registrado.', 401, 'UNKNOWN_DEVICE'),
    };
  }

  if (device.status === 'REVOKED') {
    return {
      ok: false,
      response: errorResponse('Dispositivo revogado.', 403, 'DEVICE_REVOKED'),
    };
  }

  if (device.status === 'PENDING_KEY' && !options.allowPendingKey) {
    return {
      ok: false,
      response: errorResponse('Dispositivo ainda aguardando confirmação da chave do cofre (PENDING_KEY).', 403, 'DEVICE_PENDING_KEY'),
    };
  }

  const rawBody = request.method === 'GET' || request.method === 'HEAD' ? '' : await request.text();
  if (new TextEncoder().encode(rawBody).length > MAX_BODY_BYTES) {
    return {
      ok: false,
      response: errorResponse('Corpo da requisição excede o limite de 512 KB.', 413, 'PAYLOAD_TOO_LARGE'),
    };
  }

  const url = new URL(request.url);
  const pathAndQuery = url.pathname + url.search;
  const signingInput = await buildHttpSigningInput(
    request.method,
    pathAndQuery,
    timestampStr,
    nonce,
    new TextEncoder().encode(rawBody),
  );

  let validSig = false;
  try {
    validSig = await verifyEd25519(
      decodeBase64(device.ed25519_pub_b64),
      new TextEncoder().encode(signingInput),
      decodeBase64(sigB64),
    );
  } catch {
    validSig = false;
  }

  if (!validSig) {
    return {
      ok: false,
      response: errorResponse('Assinatura Ed25519 inválida.', 401, 'INVALID_SIGNATURE'),
    };
  }

  if (options.consumeNonceImmediately) {
    try {
      await env.DB.batch([
        env.DB.prepare('DELETE FROM used_nonces WHERE expires_at > 0 AND expires_at < ?1').bind(now),
        env.DB.prepare(
          'INSERT INTO used_nonces (device_id, nonce, expires_at) VALUES (?1, ?2, ?3)',
        ).bind(device.device_id, nonce, now + NONCE_TTL_MS),
      ]);
    } catch {
      return {
        ok: false,
        response: errorResponse('Replay de nonce detectado.', 409, 'NONCE_REPLAY'),
      };
    }
  }

  return {
    ok: true,
    ctx: {
      device,
      nonce,
      timestampMs: ts,
      rawBody,
    },
  };
}

export function pruneExpiredNoncesStatement(env: Env, nowMs: number = Date.now()): D1PreparedStatement {
  return env.DB.prepare('DELETE FROM used_nonces WHERE expires_at > 0 AND expires_at < ?1').bind(nowMs);
}

export function nonceInsertStatement(env: Env, deviceId: string, nonce: string): D1PreparedStatement {
  const expiresAt = Date.now() + NONCE_TTL_MS;
  return env.DB.prepare(
    'INSERT INTO used_nonces (device_id, nonce, expires_at) VALUES (?1, ?2, ?3)',
  ).bind(deviceId, nonce, expiresAt);
}
