-- J.A.R.V.I.S. D1 Hardening Migration
CREATE INDEX IF NOT EXISTS idx_sync_events_vault_entity ON sync_events(vault_id, entity_id, server_seq);
CREATE INDEX IF NOT EXISTS idx_key_envelopes_epoch ON key_envelopes(vault_id, key_epoch, recipient_device_id);
