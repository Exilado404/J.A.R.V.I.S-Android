export interface Env {
  DB: D1Database;
  ASSETS?: Fetcher;
  JARVIS_ADMIN_TOKEN?: string;
  SERVICE_NAME?: string;
  API_VERSION?: string;
}

export type DeviceRole = 'OWNER' | 'MEMBER';
export type DeviceStatus = 'PENDING_KEY' | 'ACTIVE' | 'REVOKED';

export interface DeviceRow {
  device_id: string;
  vault_id: string;
  device_name: string;
  role: DeviceRole;
  status: DeviceStatus;
  ed25519_pub_b64: string;
  x25519_pub_b64: string;
  key_version: number;
  paired_at: number;
  revoked_at: number | null;
  revoked_by: string | null;
  updated_at: number;
}

export interface VaultStateRow {
  vault_id: string;
  current_key_epoch: number;
  version: number;
  next_server_seq: number;
  created_at: number;
  updated_at: number;
}

export interface SyncEventRow {
  event_id: string;
  vault_id: string;
  device_id: string;
  entity_id: string;
  op: 'UPSERT' | 'DELETE';
  key_epoch: number;
  client_seq: number;
  server_seq: number;
  ciphertext_b64: string;
  nonce_b64: string;
  ciphertext_sha256: string;
  created_at: number;
}

export interface AuthenticatedDeviceContext {
  device: DeviceRow;
  nonce: string;
  timestampMs: number;
  rawBody: string;
}

export function jsonResponse(data: unknown, status = 200): Response {
  return new Response(JSON.stringify(data), {
    status,
    headers: {
      'Content-Type': 'application/json; charset=utf-8',
      'Cache-Control': 'no-store',
    },
  });
}

export function errorResponse(error: string, status = 400, code?: string): Response {
  return jsonResponse({ ok: false, error, ...(code ? { code } : {}) }, status);
}
