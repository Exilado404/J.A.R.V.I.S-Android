import { Env, jsonResponse } from '../types.js';

export async function handleHealth(env: Env): Promise<Response> {
  let vaultCount = 0;
  let currentKeyEpoch: number | null = null;
  try {
    const agg = await env.DB.prepare(
      'SELECT COUNT(*) AS cnt, MAX(current_key_epoch) AS max_epoch FROM vault_state',
    ).first<{ cnt: number; max_epoch: number | null }>();
    vaultCount = agg?.cnt ?? 0;
    currentKeyEpoch = agg?.max_epoch ?? null;
  } catch {
    return jsonResponse(
      {
        ok: false,
        service: 'jarvis',
        apiVersion: 1,
        error: 'Banco D1 indisponível ou migrações pendentes.',
      },
      503,
    );
  }

  return jsonResponse({
    ok: true,
    dbOk: true,
    service: env.SERVICE_NAME ?? 'jarvis',
    apiVersion: Number(env.API_VERSION ?? '1'),
    vaultCount,
    currentKeyEpoch,
    zeroPlaintext: true,
    timestamp: Date.now(),
  });
}
