import { requireAdminAuth } from '../auth.js';
import { Env, jsonResponse } from '../types.js';

export async function handleAdminOverview(request: Request, env: Env): Promise<Response> {
  const adminErr = requireAdminAuth(request, env);
  if (adminErr) return adminErr;

  const vaults = await env.DB.prepare(
    'SELECT vault_id, current_key_epoch, version, next_server_seq, created_at, updated_at FROM vault_state ORDER BY created_at DESC',
  ).all<{
    vault_id: string;
    current_key_epoch: number;
    version: number;
    next_server_seq: number;
    created_at: number;
    updated_at: number;
  }>();

  const devices = await env.DB.prepare(
    `SELECT d.device_id, d.vault_id, d.device_name, d.role, d.status, d.key_version, d.paired_at, d.revoked_at,
            COALESCE((SELECT MAX(a.key_epoch) FROM device_epoch_acks a WHERE a.vault_id = d.vault_id AND a.device_id = d.device_id), 0) AS confirmed_epoch
     FROM devices d
     ORDER BY d.paired_at DESC`,
  ).all<{
    device_id: string;
    vault_id: string;
    device_name: string;
    role: string;
    status: string;
    key_version: number;
    paired_at: number;
    revoked_at: number | null;
    confirmed_epoch: number;
  }>();

  const recentEvents = await env.DB.prepare(
    'SELECT event_id, vault_id, device_id, entity_id, op, key_epoch, client_seq, server_seq, ciphertext_sha256, created_at FROM sync_events ORDER BY server_seq DESC LIMIT 40',
  ).all<{
    event_id: string;
    vault_id: string;
    device_id: string;
    entity_id: string;
    op: string;
    key_epoch: number;
    client_seq: number;
    server_seq: number;
    ciphertext_sha256: string;
    created_at: number;
  }>();

  return jsonResponse({
    ok: true,
    zeroPlaintextGuaranteed: true,
    vaults: vaults.results ?? [],
    devices: devices.results ?? [],
    recentEncryptedEvents: recentEvents.results ?? [],
  });
}
