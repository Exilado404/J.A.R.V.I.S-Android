import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import { DatabaseSync } from 'node:sqlite';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import {
  buildHttpSigningInput,
  canonicalizeJson,
  encodeBase64,
  fromHex,
  hChaCha20,
  sha256Hex,
  signEd25519WithSeed,
} from '../src/crypto.js';
import { handleWorkerFetch } from '../src/index.js';
import { Env } from '../src/types.js';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const MIGRATION_SQL = [
  fs.readFileSync(path.resolve(__dirname, '../../migrations/0001_init.sql'), 'utf-8'),
  fs.readFileSync(path.resolve(__dirname, '../../migrations/0002_hardening.sql'), 'utf-8'),
].join('\n');

class SqliteD1Statement {
  constructor(
    private readonly db: DatabaseSync,
    private readonly sql: string,
    private readonly params: unknown[] = [],
  ) {}

  bind(...values: unknown[]): D1PreparedStatement {
    return new SqliteD1Statement(this.db, this.sql, values) as unknown as D1PreparedStatement;
  }

  private execAll(): Record<string, unknown>[] {
    const stmt = this.db.prepare(this.sql);
    return stmt.all(...(this.params as any[])) as Record<string, unknown>[];
  }

  async first<T = unknown>(colName?: string): Promise<T | null> {
    const stmt = this.db.prepare(this.sql);
    const row = stmt.get(...(this.params as any[])) as Record<string, unknown> | undefined;
    if (!row) return null;
    if (colName) return (row[colName] as T) ?? null;
    return row as T;
  }

  async run<T = unknown>(): Promise<D1Result<T>> {
    const stmt = this.db.prepare(this.sql);
    const res = stmt.run(...(this.params as any[]));
    return {
      success: true,
      results: [],
      meta: {
        duration: 0,
        size_after: 0,
        rows_read: 0,
        rows_written: Number(res.changes),
        last_row_id: Number(res.lastInsertRowid),
        changed_db: Number(res.changes) > 0,
        changes: Number(res.changes),
      },
    } as D1Result<T>;
  }

  async all<T = unknown>(): Promise<D1Result<T>> {
    const rows = this.execAll();
    return {
      success: true,
      results: rows as T[],
      meta: {
        duration: 0,
        size_after: 0,
        rows_read: rows.length,
        rows_written: 0,
        last_row_id: 0,
        changed_db: false,
        changes: 0,
      },
    } as D1Result<T>;
  }

  async raw<T = unknown[]>(): Promise<T[]> {
    const rows = this.execAll();
    return rows.map((r) => Object.values(r) as T);
  }
}

class SqliteD1Database {
  public readonly sqlite = new DatabaseSync(':memory:');

  constructor() {
    this.sqlite.exec('PRAGMA foreign_keys = ON;');
    this.sqlite.exec(MIGRATION_SQL);
  }

  prepare(query: string): D1PreparedStatement {
    return new SqliteD1Statement(this.sqlite, query) as unknown as D1PreparedStatement;
  }

  async batch<T = unknown>(statements: D1PreparedStatement[]): Promise<D1Result<T>[]> {
    this.sqlite.exec('BEGIN IMMEDIATE');
    try {
      const results: D1Result<T>[] = [];
      for (const stmt of statements) {
        results.push(await stmt.run<T>());
      }
      this.sqlite.exec('COMMIT');
      return results;
    } catch (err) {
      this.sqlite.exec('ROLLBACK');
      throw err;
    }
  }

  async exec(query: string): Promise<D1ExecResult> {
    this.sqlite.exec(query);
    return { count: 1, duration: 0 };
  }

  async dump(): Promise<ArrayBuffer> {
    return new ArrayBuffer(0);
  }
}

async function createEd25519DeviceKeys(seedByte: number) {
  const seed = new Uint8Array(32).fill(seedByte);
  const pkcs8Prefix = new Uint8Array([
    0x30, 0x2e, 0x02, 0x01, 0x00, 0x30, 0x05, 0x06,
    0x03, 0x2b, 0x65, 0x70, 0x04, 0x22, 0x04, 0x20,
  ]);
  const pkcs8 = new Uint8Array(pkcs8Prefix.length + 32);
  pkcs8.set(pkcs8Prefix, 0);
  pkcs8.set(seed, pkcs8Prefix.length);
  const privKeyObj = crypto.createPrivateKey({ key: Buffer.from(pkcs8), format: 'der', type: 'pkcs8' });
  const spki = crypto.createPublicKey(privKeyObj).export({ format: 'der', type: 'spki' });
  const pub32 = new Uint8Array(spki.subarray(spki.length - 32));
  return {
    seed,
    edPubB64: encodeBase64(pub32),
    xPubB64: encodeBase64(new Uint8Array(32).fill(seedByte + 10)),
  };
}

async function signedRequest(
  method: string,
  pathAndQuery: string,
  deviceId: string,
  seed: Uint8Array,
  bodyObj?: unknown,
  nonce = `nonce-${crypto.randomUUID()}`,
  timestampMs = String(Date.now()),
): Promise<Request> {
  const bodyStr = bodyObj === undefined ? '' : JSON.stringify(bodyObj);
  const signingInput = await buildHttpSigningInput(
    method,
    pathAndQuery,
    timestampMs,
    nonce,
    new TextEncoder().encode(bodyStr),
  );
  const sig = await signEd25519WithSeed(seed, new TextEncoder().encode(signingInput));
  return new Request(`https://jarvis-sync.example${pathAndQuery}`, {
    method,
    headers: {
      'Content-Type': 'application/json',
      'X-Jarvis-Device-Id': deviceId,
      'X-Jarvis-Timestamp': timestampMs,
      'X-Jarvis-Nonce': nonce,
      'X-Jarvis-Signature': encodeBase64(sig),
    },
    ...(method === 'GET' ? {} : { body: bodyStr }),
  });
}

function makeEnv(): { env: Env; db: SqliteD1Database } {
  const db = new SqliteD1Database();
  const env: Env = {
    DB: db as unknown as D1Database,
    JARVIS_ADMIN_TOKEN: 'super-secret-admin-token-for-tests',
    SERVICE_NAME: 'jarvis',
    API_VERSION: '1',
  };
  return { env, db };
}

test('docs/CRYPTO_SPEC.md Vetor 1, 2 e 3 batem exatamente', async () => {
  // Vetor 1: RFC 8785 Canonical JSON
  const canonical = canonicalizeJson({ b: 2, a: 'olá', nested: { z: true, a: 1 } });
  assert.equal(canonical, '{"a":"olá","b":2,"nested":{"a":1,"z":true}}');

  // Vetor 2: Assinatura HTTP
  const bodyStr = '{"hello":"jarvis"}';
  const expectedSha = await sha256Hex(new TextEncoder().encode(bodyStr));
  assert.equal(expectedSha, '83b10c2ba93f01b2f31434f9a1e57e2bd7d99f0f8bb7970add51ad16e88955d4');
  const signingInput = await buildHttpSigningInput(
    'POST',
    '/v1/sync/push',
    '1765350000000',
    '00112233445566778899aabbccddeeff',
    new TextEncoder().encode(bodyStr),
  );
  assert.equal(
    signingInput,
    `POST\n/v1/sync/push\n1765350000000\n00112233445566778899aabbccddeeff\n${expectedSha}`,
  );

  // Vetor 3: XChaCha20-Poly1305 (draft-irtf-cfrg-xchacha §A.3.1)
  const key = fromHex('808182838485868788898a8b8c8d8e8f909192939495969798999a9b9c9d9e9f');
  const nonce24 = fromHex('404142434445464748494a4b4c4d4e4f5051525354555657');
  const aad = fromHex('50515253c0c1c2c3c4c5c6c7');
  const pt = Buffer.from(
    "Ladies and Gentlemen of the class of '99: If I could offer you only one tip for the future, sunscreen would be it.",
    'utf-8',
  );

  const subkey = hChaCha20(key, nonce24.subarray(0, 16));
  const chachaNonce = new Uint8Array(12);
  chachaNonce.set(nonce24.subarray(16, 24), 4);

  const cipher = crypto.createCipheriv('chacha20-poly1305', subkey, chachaNonce, {
    authTagLength: 16,
  });
  cipher.setAAD(aad, { plaintextLength: pt.length });
  const ct = Buffer.concat([cipher.update(pt), cipher.final()]);
  const tag = cipher.getAuthTag();

  assert.equal(
    ct.toString('hex'),
    'bd6d179d3e83d43b9576579493c0e939572a1700252bfaccbed2902c21396cbb731c7f1b0b4aa6440bf3a82f4eda7e39ae64c6708c54c216cb96b72e1213b4522f8c9ba40db5d945b11b69b982c1bb9e3f3fac2bc369488f76b2383565d3fff921f9664c97637da9768812f615c68b13b52e',
  );
  assert.equal(tag.toString('hex'), 'c0875924c1c7987947deafd8780acf49');
});

test('health, bootstrap OWNER, pareamento MEMBER, anti-replay, idempotência e revogação com rotação de época', async () => {
  const { env, db } = makeEnv();
  const ownerKeys = await createEd25519DeviceKeys(1);
  const memberKeys = await createEd25519DeviceKeys(2);
  const vaultId = 'vault-test-001';
  const ownerId = 'dev-owner-01';
  const memberId = 'dev-member-02';

  // 1. Health
  const healthRes = await handleWorkerFetch(new Request('https://jarvis-sync.example/v1/health'), env);
  assert.equal(healthRes.status, 200);
  const healthJson = (await healthRes.json()) as any;
  assert.equal(healthJson.ok, true);
  assert.equal(healthJson.dbOk, true);

  // 2. Bootstrap sem token deve falhar com 401
  const badBoot = await handleWorkerFetch(
    new Request('https://jarvis-sync.example/v1/pair/bootstrap', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ vaultId, deviceId: ownerId, deviceName: 'Hot 50', ed25519PubB64: ownerKeys.edPubB64, x25519PubB64: ownerKeys.xPubB64 }),
    }),
    env,
  );
  assert.equal(badBoot.status, 401);

  // 3. Bootstrap OWNER válido
  const bootRes = await handleWorkerFetch(
    new Request('https://jarvis-sync.example/v1/pair/bootstrap', {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'X-Admin-Token': env.JARVIS_ADMIN_TOKEN!,
      },
      body: JSON.stringify({
        vaultId,
        deviceId: ownerId,
        deviceName: 'Infinix HOT 50',
        ed25519PubB64: ownerKeys.edPubB64,
        x25519PubB64: ownerKeys.xPubB64,
      }),
    }),
    env,
  );
  assert.equal(bootRes.status, 201);
  const bootJson = (await bootRes.json()) as any;
  assert.equal(bootJson.currentKeyEpoch, 1);

  // 4. OWNER confirma membro e envia envelope de chave
  const pairReq = await signedRequest('POST', '/v1/pair/confirm', ownerId, ownerKeys.seed, {
    vaultId,
    deviceId: memberId,
    deviceName: 'Tablet Secundário',
    ed25519PubB64: memberKeys.edPubB64,
    x25519PubB64: memberKeys.xPubB64,
  });
  const pairRes = await handleWorkerFetch(pairReq, env);
  assert.equal(pairRes.status, 201);

  // MEMBER ainda em PENDING_KEY NÃO consegue dar push
  const pendingPushReq = await signedRequest('POST', '/v1/sync/push', memberId, memberKeys.seed, {
    vaultId,
    events: [],
  });
  const pendingPushRes = await handleWorkerFetch(pendingPushReq, env);
  assert.equal(pendingPushRes.status, 403);

  // Envia envelope e MEMBER busca + confirma época 1
  const envReq = await signedRequest('POST', '/v1/vault/envelopes', ownerId, ownerKeys.seed, {
    envelopes: [
      {
        envelopeId: 'env-1',
        vaultId,
        keyEpoch: 1,
        senderDeviceId: ownerId,
        recipientDeviceId: memberId,
        ephemeralX25519PubB64: ownerKeys.xPubB64,
        nonceB64: encodeBase64(new Uint8Array(24).fill(7)),
        ciphertextB64: encodeBase64(new Uint8Array(48).fill(9)),
      },
    ],
  });
  assert.equal((await handleWorkerFetch(envReq, env)).status, 201);

  const fetchEnvReq = await signedRequest(
    'GET',
    `/v1/vault/envelopes/pending?vaultId=${vaultId}`,
    memberId,
    memberKeys.seed,
  );
  const fetchEnvRes = await handleWorkerFetch(fetchEnvReq, env);
  assert.equal(fetchEnvRes.status, 200);
  const fetchedJson = (await fetchEnvRes.json()) as any;
  assert.equal(fetchedJson.envelopes.length, 1);

  const ackReq = await signedRequest('POST', '/v1/vault/ack', memberId, memberKeys.seed, {
    vaultId,
    keyEpoch: 1,
  });
  assert.equal((await handleWorkerFetch(ackReq, env)).status, 200);

  // 5. Push cifrado do OWNER + teste de replay atômico + idempotência + conflito de sequência
  const ctB64 = encodeBase64(new TextEncoder().encode('opaque-ciphertext-blob'));
  const shaHex = await sha256Hex(new TextEncoder().encode('opaque-ciphertext-blob'));
  const pushBody = {
    vaultId,
    events: [
      {
        eventId: 'ev-001',
        entityId: 'mem-global-1',
        op: 'UPSERT',
        keyEpoch: 1,
        clientSeq: 1,
        ciphertextB64: ctB64,
        nonceB64: encodeBase64(new Uint8Array(24).fill(3)),
        ciphertextSha256: shaHex,
      },
    ],
  };

  const fixedNonce = 'fixed-replay-nonce-123456';
  const fixedTs = String(Date.now());
  const push1 = await signedRequest('POST', '/v1/sync/push', ownerId, ownerKeys.seed, pushBody, fixedNonce, fixedTs);
  const push1Res = await handleWorkerFetch(push1, env);
  assert.equal(push1Res.status, 200);
  const push1Json = (await push1Res.json()) as any;
  assert.equal(push1Json.accepted[0].serverSeq, 1);

  // Replay exato com mesmo nonce + evento diferente deve falhar e manter exatamente 1 evento
  const replayBody = {
    vaultId,
    events: [{ ...pushBody.events[0], eventId: 'ev-002', clientSeq: 2 }],
  };
  const pushReplay = await signedRequest('POST', '/v1/sync/push', ownerId, ownerKeys.seed, replayBody, fixedNonce, fixedTs);
  const pushReplayRes = await handleWorkerFetch(pushReplay, env);
  assert.equal(pushReplayRes.status, 409);
  const totalEventsRow = db.sqlite.prepare('SELECT COUNT(*) AS cnt FROM sync_events').get() as { cnt: number };
  assert.equal(totalEventsRow.cnt, 1);

  // Reenvio idempotente legítimo (novo nonce, mesmo eventId + sha + clientSeq)
  const retryReq = await signedRequest('POST', '/v1/sync/push', ownerId, ownerKeys.seed, pushBody);
  const retryRes = await handleWorkerFetch(retryReq, env);
  assert.equal(retryRes.status, 200);
  const retryJson = (await retryRes.json()) as any;
  assert.equal(retryJson.accepted[0].idempotent, true);
  assert.equal(retryJson.accepted[0].serverSeq, 1);

  // Conflito de hash no mesmo eventId -> 409
  const differentCtBytes = new TextEncoder().encode('tampered-ciphertext-blob');
  const hashConflictReq = await signedRequest('POST', '/v1/sync/push', ownerId, ownerKeys.seed, {
    vaultId,
    events: [
      {
        ...pushBody.events[0],
        ciphertextB64: encodeBase64(differentCtBytes),
        ciphertextSha256: await sha256Hex(differentCtBytes),
      },
    ],
  });
  assert.equal((await handleWorkerFetch(hashConflictReq, env)).status, 409);

  // Conflito de clientSeq em eventId diferente -> 409
  const seqConflictReq = await signedRequest('POST', '/v1/sync/push', ownerId, ownerKeys.seed, {
    vaultId,
    events: [{ ...pushBody.events[0], eventId: 'ev-999' }],
  });
  assert.equal((await handleWorkerFetch(seqConflictReq, env)).status, 409);

  // MEMBER faz pull do evento
  const pullReq = await signedRequest('GET', `/v1/sync/pull?vaultId=${vaultId}&afterSeq=0`, memberId, memberKeys.seed);
  const pullRes = await handleWorkerFetch(pullReq, env);
  assert.equal(pullRes.status, 200);
  const pullJson = (await pullRes.json()) as any;
  assert.equal(pullJson.events.length, 1);
  assert.equal(pullJson.events[0].eventId, 'ev-001');

  // 6. Autorrevogação bloqueada & MEMBER não pode revogar OWNER
  const memberRevokeReq = await signedRequest('POST', '/v1/devices/revoke', memberId, memberKeys.seed, {
    vaultId,
    targetDeviceId: ownerId,
  });
  assert.equal((await handleWorkerFetch(memberRevokeReq, env)).status, 403);

  const selfRevokeReq = await signedRequest('POST', '/v1/devices/revoke', ownerId, ownerKeys.seed, {
    vaultId,
    targetDeviceId: ownerId,
  });
  assert.equal((await handleWorkerFetch(selfRevokeReq, env)).status, 409);

  // OWNER revoga MEMBER -> sobe época para 2 atomicamente
  const revokeReq = await signedRequest('POST', '/v1/devices/revoke', ownerId, ownerKeys.seed, {
    vaultId,
    targetDeviceId: memberId,
  });
  const revokeRes = await handleWorkerFetch(revokeReq, env);
  assert.equal(revokeRes.status, 200);
  const revokeJson = (await revokeRes.json()) as any;
  assert.equal(revokeJson.newKeyEpoch, 2);

  // Revogar novamente o mesmo alvo falha (changes !== 1, época continua 2!)
  const doubleRevokeReq = await signedRequest('POST', '/v1/devices/revoke', ownerId, ownerKeys.seed, {
    vaultId,
    targetDeviceId: memberId,
  });
  assert.equal((await handleWorkerFetch(doubleRevokeReq, env)).status, 409);
  const vaultRow = db.sqlite.prepare('SELECT current_key_epoch FROM vault_state WHERE vault_id = ?').get(vaultId) as {
    current_key_epoch: number;
  };
  assert.equal(vaultRow.current_key_epoch, 2);

  // Dispositivo revogado é rejeitado imediatamente
  const revokedPull = await signedRequest('GET', `/v1/sync/pull?vaultId=${vaultId}&afterSeq=0`, memberId, memberKeys.seed);
  assert.equal((await handleWorkerFetch(revokedPull, env)).status, 403);

  // OWNER sem ack na época 2 não consegue publicar evento na época 1 nem 2 até confirmar ack da época 2
  const stalePush = await signedRequest('POST', '/v1/sync/push', ownerId, ownerKeys.seed, {
    vaultId,
    events: [{ ...pushBody.events[0], eventId: 'ev-epoch-1-stale', clientSeq: 2, keyEpoch: 1 }],
  });
  assert.equal((await handleWorkerFetch(stalePush, env)).status, 409);

  const ownerAck2 = await signedRequest('POST', '/v1/vault/ack', ownerId, ownerKeys.seed, {
    vaultId,
    keyEpoch: 2,
  });
  assert.equal((await handleWorkerFetch(ownerAck2, env)).status, 200);

  const epoch2Push = await signedRequest('POST', '/v1/sync/push', ownerId, ownerKeys.seed, {
    vaultId,
    events: [{ ...pushBody.events[0], eventId: 'ev-epoch-2-ok', clientSeq: 2, keyEpoch: 2 }],
  });
  assert.equal((await handleWorkerFetch(epoch2Push, env)).status, 200);

  // 7. Admin overview requer X-Admin-Token e nunca expõe texto claro
  const noAdmin = await handleWorkerFetch(new Request('https://jarvis-sync.example/v1/admin/overview'), env);
  assert.equal(noAdmin.status, 401);

  const adminRes = await handleWorkerFetch(
    new Request('https://jarvis-sync.example/v1/admin/overview', {
      headers: { 'X-Admin-Token': env.JARVIS_ADMIN_TOKEN! },
    }),
    env,
  );
  assert.equal(adminRes.status, 200);
  const adminJson = (await adminRes.json()) as any;
  assert.equal(adminJson.zeroPlaintextGuaranteed, true);
  assert.equal(adminJson.devices.length, 2);
  assert.equal(adminJson.recentEncryptedEvents.length, 2);
});

test('Worker rejeita nonce != 24B, SHA-256 divergente, payload > 64KB, conflito parcial de idempotência, envelope para revogado e ack futuro', async () => {
  const { env } = makeEnv();
  const ownerKeys = await createEd25519DeviceKeys(11);
  const memberKeys = await createEd25519DeviceKeys(12);
  const vaultId = 'vault-sec-002';
  const ownerId = 'owner-sec-1';
  const memberId = 'member-sec-2';

  await handleWorkerFetch(
    new Request('https://jarvis-sync.example/v1/pair/bootstrap', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'X-Admin-Token': env.JARVIS_ADMIN_TOKEN! },
      body: JSON.stringify({
        vaultId,
        deviceId: ownerId,
        deviceName: 'Owner',
        ed25519PubB64: ownerKeys.edPubB64,
        x25519PubB64: ownerKeys.xPubB64,
      }),
    }),
    env,
  );

  // Pair member and immediately revoke it
  await handleWorkerFetch(
    await signedRequest('POST', '/v1/pair/confirm', ownerId, ownerKeys.seed, {
      vaultId,
      deviceId: memberId,
      deviceName: 'Member',
      ed25519PubB64: memberKeys.edPubB64,
      x25519PubB64: memberKeys.xPubB64,
    }),
    env,
  );
  await handleWorkerFetch(
    await signedRequest('POST', '/v1/devices/revoke', ownerId, ownerKeys.seed, {
      vaultId,
      targetDeviceId: memberId,
    }),
    env,
  );
  await handleWorkerFetch(
    await signedRequest('POST', '/v1/vault/ack', ownerId, ownerKeys.seed, { vaultId, keyEpoch: 2 }),
    env,
  );

  // 1. Envelope destinado a dispositivo REVOGADO deve abortar com 409
  const badEnv = await signedRequest('POST', '/v1/vault/envelopes', ownerId, ownerKeys.seed, {
    envelopes: [
      {
        envelopeId: 'env-revoked',
        vaultId,
        keyEpoch: 2,
        senderDeviceId: ownerId,
        recipientDeviceId: memberId,
        ephemeralX25519PubB64: ownerKeys.xPubB64,
        nonceB64: encodeBase64(new Uint8Array(24).fill(1)),
        ciphertextB64: encodeBase64(new Uint8Array(48).fill(2)),
      },
    ],
  });
  assert.equal((await handleWorkerFetch(badEnv, env)).status, 409);

  // 2. Ack de época futura (epoch=99) deve ser rejeitado
  const futureAck = await signedRequest('POST', '/v1/vault/ack', ownerId, ownerKeys.seed, {
    vaultId,
    keyEpoch: 99,
  });
  assert.equal((await handleWorkerFetch(futureAck, env)).status, 409);

  // 3. Push com nonce != 24 bytes deve falhar com 400
  const ct = new TextEncoder().encode('cipher-valid');
  const ctB64 = encodeBase64(ct);
  const ctSha = await sha256Hex(ct);
  const badNoncePush = await signedRequest('POST', '/v1/sync/push', ownerId, ownerKeys.seed, {
    vaultId,
    events: [
      {
        eventId: 'ev-bad-nonce',
        entityId: 'ent-1',
        op: 'UPSERT',
        keyEpoch: 2,
        clientSeq: 1,
        ciphertextB64: ctB64,
        nonceB64: encodeBase64(new Uint8Array(12).fill(5)),
        ciphertextSha256: ctSha,
      },
    ],
  });
  assert.equal((await handleWorkerFetch(badNoncePush, env)).status, 400);

  // 4. Push com SHA-256 divergente do ciphertextB64 deve falhar com 400
  const badShaPush = await signedRequest('POST', '/v1/sync/push', ownerId, ownerKeys.seed, {
    vaultId,
    events: [
      {
        eventId: 'ev-bad-sha',
        entityId: 'ent-1',
        op: 'UPSERT',
        keyEpoch: 2,
        clientSeq: 1,
        ciphertextB64: ctB64,
        nonceB64: encodeBase64(new Uint8Array(24).fill(5)),
        ciphertextSha256: '0'.repeat(64),
      },
    ],
  });
  assert.equal((await handleWorkerFetch(badShaPush, env)).status, 400);

  // 5. Push com ciphertext > 64KB deve falhar com 413
  const bigBytes = new Uint8Array(65_537).fill(7);
  const bigPush = await signedRequest('POST', '/v1/sync/push', ownerId, ownerKeys.seed, {
    vaultId,
    events: [
      {
        eventId: 'ev-too-big',
        entityId: 'ent-1',
        op: 'UPSERT',
        keyEpoch: 2,
        clientSeq: 1,
        ciphertextB64: encodeBase64(bigBytes),
        nonceB64: encodeBase64(new Uint8Array(24).fill(5)),
        ciphertextSha256: await sha256Hex(bigBytes),
      },
    ],
  });
  assert.equal((await handleWorkerFetch(bigPush, env)).status, 413);

  // 6. Push válido + tentativa de reenvio idempotente alterando op ('DELETE') com mesmo eventId e mesmo sha -> 409
  const validPush = await signedRequest('POST', '/v1/sync/push', ownerId, ownerKeys.seed, {
    vaultId,
    events: [
      {
        eventId: 'ev-immutable-1',
        entityId: 'ent-1',
        op: 'UPSERT',
        keyEpoch: 2,
        clientSeq: 1,
        ciphertextB64: ctB64,
        nonceB64: encodeBase64(new Uint8Array(24).fill(6)),
        ciphertextSha256: ctSha,
      },
    ],
  });
  assert.equal((await handleWorkerFetch(validPush, env)).status, 200);

  const tamperedOpRetry = await signedRequest('POST', '/v1/sync/push', ownerId, ownerKeys.seed, {
    vaultId,
    events: [
      {
        eventId: 'ev-immutable-1',
        entityId: 'ent-1',
        op: 'DELETE',
        keyEpoch: 2,
        clientSeq: 1,
        ciphertextB64: ctB64,
        nonceB64: encodeBase64(new Uint8Array(24).fill(6)),
        ciphertextSha256: ctSha,
      },
    ],
  });
  assert.equal((await handleWorkerFetch(tamperedOpRetry, env)).status, 409);
});
