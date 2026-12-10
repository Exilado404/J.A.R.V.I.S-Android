import { handleAdminOverview } from './routes/admin.js';
import { handleListDevices, handleRevokeDevice } from './routes/devices.js';
import { handleHealth } from './routes/health.js';
import { handlePairBootstrap, handlePairConfirm } from './routes/pair.js';
import { handleSyncPull, handleSyncPush } from './routes/sync.js';
import { handleAckVaultEpoch, handleGetPendingEnvelopes, handlePostVaultEnvelopes } from './routes/vault.js';
import { Env, errorResponse } from './types.js';

export async function handleWorkerFetch(request: Request, env: Env): Promise<Response> {
  const url = new URL(request.url);
  const path = url.pathname;
  const method = request.method.toUpperCase();

  if (method === 'GET' && path === '/v1/health') {
    return handleHealth(env);
  }
  if (method === 'POST' && path === '/v1/pair/bootstrap') {
    return handlePairBootstrap(request, env);
  }
  if (method === 'POST' && path === '/v1/pair/confirm') {
    return handlePairConfirm(request, env);
  }
  if (method === 'GET' && path === '/v1/devices') {
    return handleListDevices(request, env);
  }
  if (method === 'POST' && path === '/v1/devices/revoke') {
    return handleRevokeDevice(request, env);
  }
  if (method === 'POST' && path === '/v1/vault/envelopes') {
    return handlePostVaultEnvelopes(request, env);
  }
  if (method === 'GET' && path === '/v1/vault/envelopes/pending') {
    return handleGetPendingEnvelopes(request, env);
  }
  if (method === 'POST' && path === '/v1/vault/ack') {
    return handleAckVaultEpoch(request, env);
  }
  if (method === 'POST' && path === '/v1/sync/push') {
    return handleSyncPush(request, env);
  }
  if (method === 'GET' && path === '/v1/sync/pull') {
    return handleSyncPull(request, env);
  }
  if (method === 'GET' && path === '/v1/admin/overview') {
    return handleAdminOverview(request, env);
  }

  if (path.startsWith('/v1/')) {
    return errorResponse('Rota API não encontrada.', 404, 'NOT_FOUND');
  }

  if (env.ASSETS) {
    return env.ASSETS.fetch(request);
  }

  return errorResponse('Recurso estático indisponível neste ambiente.', 404, 'ASSET_NOT_FOUND');
}

export default {
  fetch(request: Request, env: Env): Promise<Response> {
    return handleWorkerFetch(request, env);
  },
};
