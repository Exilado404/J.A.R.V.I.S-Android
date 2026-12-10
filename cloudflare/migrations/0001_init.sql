-- J.A.R.V.I.S. E2EE Sync Schema for Cloudflare D1
-- Zero plaintext memory content stored anywhere in D1.

CREATE TABLE IF NOT EXISTS vault_state (
    vault_id TEXT PRIMARY KEY,
    current_key_epoch INTEGER NOT NULL DEFAULT 1,
    version INTEGER NOT NULL DEFAULT 1,
    next_server_seq INTEGER NOT NULL DEFAULT 0,
    created_at INTEGER NOT NULL,
    updated_at INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS devices (
    device_id TEXT PRIMARY KEY,
    vault_id TEXT NOT NULL,
    device_name TEXT NOT NULL,
    role TEXT NOT NULL CHECK (role IN ('OWNER', 'MEMBER')),
    status TEXT NOT NULL CHECK (status IN ('PENDING_KEY', 'ACTIVE', 'REVOKED')),
    ed25519_pub_b64 TEXT NOT NULL,
    x25519_pub_b64 TEXT NOT NULL,
    key_version INTEGER NOT NULL DEFAULT 1,
    paired_at INTEGER NOT NULL,
    revoked_at INTEGER,
    revoked_by TEXT,
    updated_at INTEGER NOT NULL,
    FOREIGN KEY (vault_id) REFERENCES vault_state(vault_id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_devices_vault_status ON devices(vault_id, status);

CREATE TABLE IF NOT EXISTS device_epoch_acks (
    vault_id TEXT NOT NULL,
    device_id TEXT NOT NULL,
    key_epoch INTEGER NOT NULL,
    acked_at INTEGER NOT NULL,
    PRIMARY KEY (vault_id, device_id, key_epoch),
    FOREIGN KEY (vault_id) REFERENCES vault_state(vault_id) ON DELETE CASCADE,
    FOREIGN KEY (device_id) REFERENCES devices(device_id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS key_envelopes (
    envelope_id TEXT PRIMARY KEY,
    vault_id TEXT NOT NULL,
    key_epoch INTEGER NOT NULL,
    sender_device_id TEXT NOT NULL,
    recipient_device_id TEXT NOT NULL,
    ephemeral_x25519_pub_b64 TEXT NOT NULL,
    nonce_b64 TEXT NOT NULL,
    ciphertext_b64 TEXT NOT NULL,
    consumed_at INTEGER,
    created_at INTEGER NOT NULL,
    FOREIGN KEY (vault_id) REFERENCES vault_state(vault_id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_envelopes_recipient ON key_envelopes(vault_id, recipient_device_id, consumed_at);

CREATE TABLE IF NOT EXISTS used_nonces (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    device_id TEXT NOT NULL,
    nonce TEXT NOT NULL,
    expires_at INTEGER NOT NULL,
    UNIQUE (device_id, nonce)
);

CREATE INDEX IF NOT EXISTS idx_used_nonces_expires ON used_nonces(expires_at);

CREATE TABLE IF NOT EXISTS sync_events (
    event_id TEXT PRIMARY KEY,
    vault_id TEXT NOT NULL,
    device_id TEXT NOT NULL,
    entity_id TEXT NOT NULL,
    op TEXT NOT NULL CHECK (op IN ('UPSERT', 'DELETE')),
    key_epoch INTEGER NOT NULL,
    client_seq INTEGER NOT NULL,
    server_seq INTEGER NOT NULL,
    ciphertext_b64 TEXT NOT NULL,
    nonce_b64 TEXT NOT NULL,
    ciphertext_sha256 TEXT NOT NULL,
    created_at INTEGER NOT NULL,
    UNIQUE (vault_id, server_seq),
    UNIQUE (vault_id, device_id, client_seq),
    FOREIGN KEY (vault_id) REFERENCES vault_state(vault_id) ON DELETE CASCADE,
    FOREIGN KEY (device_id) REFERENCES devices(device_id)
);

CREATE INDEX IF NOT EXISTS idx_sync_events_vault_seq ON sync_events(vault_id, server_seq);
