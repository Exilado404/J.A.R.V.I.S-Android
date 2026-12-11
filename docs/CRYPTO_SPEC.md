# J.A.R.V.I.S. — Especificação Criptográfica e Protocolo de Sincronização E2EE (v2)

## 1. Objetivos e Modelo de Ameaça

Esta especificação define o protocolo de criptografia ponta a ponta (E2EE), pareamento de dispositivos, autenticação de requisições HTTP, controle de replay, exclusão propagada por tombstones e rotação de chaves compartilhadas entre o aplicativo Android **J.A.R.V.I.S.** e o backend independente **Cloudflare Workers + D1**.

### Invariantes de Segurança
1. **Zero plaintext no servidor:** O Worker e o banco D1 armazenam somente metadados operacionais necessários para roteamento/auditoria e envelopes cifrados (`ciphertext_b64`, `nonce_b64`). Nenhum texto em claro de memória, conversa, tarefa ou arquivo é enviado ou persistido no servidor.
2. **Escopo estrito:** Apenas registros com `scope == "SHARED"` e tombstones originados de exclusões/compactações de registros `SHARED` geram eventos de sincronização. Registros `LOCAL_ONLY` e `PRIVATE` jamais são enviados ao servidor, e ferramentas invocadas pelo LLM são bloqueadas (`SHARED_SCOPE_BLOCKED`) de criar ou promover memórias para `SHARED`.
3. **Confiança zero no transporte único:** Além de TLS (HTTPS obrigatório em produção; HTTP permitido apenas para `localhost`/`127.0.0.1`/`10.0.2.2` em depuração), todo evento é cifrado e autenticado no cliente com `XChaCha20-Poly1305` e toda requisição mutável/privada é assinada com `Ed25519`.
4. **Identidade protegida em AndroidKeyStore (fail-closed):** As chaves privadas locais (`Ed25519` e `X25519`) e `VaultKeys` por época são cifradas em repouso com chave mestra `AES-256-GCM` no **Android Keystore**. Em caso de indisponibilidade do Keystore ou chave corrompida, o armazenamento falha de modo fechado (`SecretStorageException`) sem fallback efêmero nem substituição silenciosa da identidade.
5. **Autoridade de época e revogação atômica:** O D1 mantém a época vigente da chave do cofre (`vault_state.current_key_epoch`) e o contador monotônico `next_server_seq`. Pushes só são aceitos se o dispositivo estiver `ACTIVE`, tiver confirmação de recebimento da época atual (`device_epoch_acks`), `key_epoch == current_key_epoch`, tamanho de payload dentro do limite (`<= 64 KB` decodificado) e SHA-256 do ciphertext conferido pelo servidor.

---

## 2. Primitivas Criptográficas

| Finalidade | Algoritmo / Padrão | Tamanho | Implementação Android | Implementação Worker |
| :--- | :--- | :--- | :--- | :--- |
| Assinatura de dispositivo | **Ed25519** (RFC 8032) | Privada: 32 B seed / Pública: 32 B / Assinatura: 64 B | BouncyCastle `1.87` (`Ed25519`) | WebCrypto (`Ed25519` nativo Workers / Node) |
| Acordo de chaves (envelope de `VaultKey`) | **X25519** (RFC 7748) | Privada: 32 B / Pública: 32 B / Segredo: 32 B | BouncyCastle `1.87` (`X25519`) | Validação estrutural de chaves 32 B |
| Derivação de chaves | **HKDF-SHA256** (RFC 5869) | Saída: 32 B | BouncyCastle `1.87` (`HKDFBytesGenerator`) | WebCrypto (`HKDF` + `SHA-256`) |
| Cifra AEAD | **XChaCha20-Poly1305** (draft-irtf-cfrg-xchacha) | Chave: 32 B / Nonce: 24 B / Tag: 16 B | BouncyCastle `1.87` (`HChaCha20` + `ChaCha7539Engine` + `Poly1305`) | Primitiva equivalente nos testes e cliente |
| Hash criptográfico | **SHA-256** | 32 B | `MessageDigest.getInstance("SHA-256")` | `crypto.subtle.digest("SHA-256", ...)` |
| Serialização determinística | **RFC 8785 (JCS)** | UTF-8 sem BOM | `Rfc8785CanonicalJson` | `canonicalizeJson()` |
| Código de verificação humana (SAS) | Truncamento SHA-256 | 6 dígitos numéricos (`000000`–`999999`) | `computeSasCode()` | N/A (calculado nos pares) |

> **Codificação Base64:** Campos `*_b64` usam Base64 padrão sem quebras de linha (`NO_WRAP`).

---

## 3. Formato Binário do Envelope AEAD (`XChaCha20-Poly1305`)

1. Gera-se um `nonce` aleatório (`SecureRandom`) de **24 bytes**.
2. Derivação da chave de 32 bytes:
   - **Eventos de memória (`UPSERT` / `DELETE`):**
     `subkey = HKDF-SHA256(ikm = VaultKey, salt = UTF8("jarvis-vault-event-v1"), info = UTF8(vault_id || ":" || key_epoch || ":" || event_id), length = 32)`
   - **Envelopes de `VaultKey` (X25519):**
     - `(ephPriv, ephPub)` efêmero X25519; `shared = X25519(ephPriv, recipientX25519Pub)` (rejeitando segredo nulo de pequena ordem);
     - `salt = SHA256(ephPub || recipientX25519Pub)`;
     - `info = UTF8("jarvis-vault-wrap-v1:" || vault_id || ":" || key_epoch || ":" || recipient_device_id)`;
     - `wrapKey = HKDF-SHA256(ikm = shared, salt = salt, info = info, length = 32)`.
3. **AAD (Additional Authenticated Data):**
   - Eventos (`UPSERT` ou `DELETE`): `UTF8("jarvis-event-v1|" + vault_id + "|" + key_epoch + "|" + event_id + "|" + entity_id + "|" + seq + "|" + op)`
   - Envelopes de chave: `UTF8("jarvis-wrap-v1|" + vault_id + "|" + key_epoch + "|" + sender_device_id + "|" + recipient_device_id)`

---

## 4. Schema do Payload de Evento (`UPSERT` e `DELETE`)

Serializado conforme **RFC 8785 (JCS)** antes da cifragem:

- **UPSERT:**
```json
{
  "schema": 1,
  "globalId": "uuid-da-memoria",
  "category": "PROJECTS",
  "title": "Título",
  "content": "Conteúdo compartilhável",
  "scope": "SHARED",
  "tags": "tag1,tag2",
  "importance": 4,
  "version": 3,
  "deleted": false,
  "updatedAt": 1765350000000,
  "originDeviceId": "dev-uuid"
}
```

- **DELETE (tombstone sincronizável):**
```json
{
  "schema": 1,
  "globalId": "uuid-da-memoria",
  "version": 4,
  "deleted": true,
  "deletedAt": 1765350005000,
  "originDeviceId": "dev-uuid"
}
```

---

## 5. Autenticação HTTP, Limites e Anti-Replay no Worker (`0002_hardening.sql`)

Cabeçalhos obrigatórios: `X-Jarvis-Device-Id`, `X-Jarvis-Timestamp` (janela máxima `±120_000 ms`), `X-Jarvis-Nonce` (entre 16 e 128 chars), `X-Jarvis-Signature` (Ed25519 Base64 sobre `METHOD\nPATH_AND_QUERY\nTIMESTAMP\nNONCE\nSHA256_HEX(RAW_BODY)`).

Hardening aplicado nas rotas do Worker + D1:
- **Limite de corpo:** `MAX_BODY_BYTES = 512_000`; rejeição de eventos `> 100` por push e envelopes `> 100` por lote.
- **Validação binária no servidor:** chaves públicas `Ed25519` e `X25519` decodificadas devem ter exatamente 32 bytes; `nonceB64` exatamente 24 bytes; `ciphertextB64` decodificado `<= 64 KB`; e em `/v1/sync/push` o servidor recalcula `SHA256(ciphertextBytes)` e exige igualdade com `ciphertextSha256`.
- **Anti-replay e poda oportunista:** `INSERT INTO used_nonces (device_id, nonce, expires_at)` sem `ON CONFLICT DO NOTHING` dentro do `D1.batch()`, acompanhado de `DELETE FROM used_nonces WHERE expires_at > 0 AND expires_at < ?1`.
- **Integridade de sequenciamento e CAS:** `vault_state` valida `v.next_server_seq = ?6` (CAS) e rejeita IDs/sequências duplicadas dentro do mesmo lote; `handleAckVaultEpoch` exige `v.current_key_epoch >= ?5`.

---

## 6. Pareamento QR Assinado + SAS + Papéis

1. **Bootstrap `OWNER`:** gera `vault_id`, `vault_key` (época 1), registra via `POST /v1/vault/bootstrap` (`role = 'OWNER'`, `status = 'ACTIVE'`).
2. **QR de Pareamento Assinado (`QrPairingCodec`):**
   ```json
   {
     "v": 1,
     "deviceId": "dev-b",
     "deviceName": "Infinix HOT 50",
     "ed25519PubB64": "...",
     "x25519PubB64": "...",
     "workerUrl": "https://...",
     "vaultId": "...",
     "challengeId": "uuid",
     "issuedAt": 1765350000000,
     "expiresAt": 1765350300000,
     "signatureB64": "assinatura Ed25519 sobre JSON canônico sem signatureB64"
   }
   ```
   - `QrPairingCodec.decodePayload()` rejeita payloads assinados expirados (`expiresAt < now`) ou com assinatura Ed25519 inválida.
   - O scanner integrado (`QrCameraScannerDialog`) usa CameraX + ZXing `QRCodeReader` (com permissão `CAMERA` em runtime).
3. **Verificação SAS e Entrega de Chave:**
   - Após conferência visual do SAS de 6 dígitos pelo usuário, o `OWNER` chama `POST /v1/pair/confirm` (`PENDING_KEY`, `MEMBER`) e envia o envelope X25519 em `POST /v1/vault/envelopes`.
   - O `MEMBER` baixa o envelope (`GET /v1/vault/envelopes/pending`), decifra a `VaultKey` e envia `POST /v1/vault/ack`, promovendo seu status para `ACTIVE`.

---

## 7. Revogação Atômica, Confirmação de Push e Conflitos

- **Revogação atômica (`POST /v1/vault/revoke`):** somente `OWNER` `ACTIVE` pode revogar outro dispositivo (`changes === 1`, sem autorrevogação), incrementando `vault_state.current_key_epoch` na mesma transação `D1.batch()`. Envelopes X25519 da nova época são enviados apenas para dispositivos `ACTIVE` não revogados (com rejeição atômica no D1 caso algum destinatário tenha sido revogado concorrentemente).
- **Idempotência de push e confirmação estrita no cliente:**
  - Duplicatas em `sync_events` só retornam sucesso idempotente se **todos** os campos imutáveis coincidirem (`vault_id`, `device_id`, `entity_id`, `op`, `key_epoch`, `client_seq`, `nonce_b64`, `ciphertext_sha256`); divergência retorna `409 Conflict`.
  - No `SyncEngine`, apenas `eventId in acceptedIds` marca a memória local ou o tombstone `DELETE` como `SYNCED`; eventos não aceitos permanecem `FAILED` para reenvio seguro.
- **Conflitos:** alterações concorrentes contra itens `PENDING_SYNC` locais movem a memória para `SyncState.CONFLICT` com preservação em `memory_conflicts` até escolha explícita (`Manter local` ou `Usar versão remota`).

---

## 8. Vetores de Teste Determinísticos (Cross-Platform Android ↔ Cloudflare)

Os testes unitários em **Android (`CryptoSpecTest.kt`)** e **Cloudflare (`cloudflare/test/worker.test.ts`)** validam os mesmos vetores exatos:
1. **Vetor 1 — RFC 8785 Canonical JSON:** `{"b":2,"a":"olá","nested":{"z":true,"a":1}}` -> `{"a":"olá","b":2,"nested":{"a":1,"z":true}}`.
2. **Vetor 2 — HTTP `signingInput`:** `POST\n/v1/sync/push\n1765350000000\n00112233445566778899aabbccddeeff\n83b10c2ba93f01b2f31434f9a1e57e2bd7d99f0f8bb7970add51ad16e88955d4`.
3. **Vetor 3 — HChaCha20 + XChaCha20-Poly1305 (`draft-irtf-cfrg-xchacha` §A.3.1):** `bd6d179d...13b52e` + tag `c0875924c1c7987947deafd8780acf49`.
