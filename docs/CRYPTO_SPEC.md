# J.A.R.V.I.S. — Especificação Criptográfica e Protocolo de Sincronização E2EE (v1)

## 1. Objetivos e Modelo de Ameaça

Esta especificação define o protocolo de criptografia ponta a ponta (E2EE), pareamento de dispositivos, autenticação de requisições HTTP, controle de replay e rotação de chaves compartilhadas entre o aplicativo Android **J.A.R.V.I.S.** e o backend independente **Cloudflare Workers + D1**.

### Invariantes de Segurança
1. **Zero plaintext no servidor:** O Worker e o banco D1 armazenam somente metadados operacionais necessários para roteamento/auditoria e envelopes cifrados (`ciphertext_b64`, `nonce_b64`). Nenhum texto em claro de memória, conversa, tarefa ou arquivo é enviado ou persistido no servidor.
2. **Escopo estrito:** Apenas registros com `scope == "SHARED"` são elegíveis para sincronização. Registros `LOCAL_ONLY` e `PRIVATE` jamais geram eventos de sincronização.
3. **Confiança zero no transporte único:** Além de TLS (HTTPS obrigatório em produção; HTTP permitido apenas para `localhost`/`127.0.0.1`/`10.0.2.2` em builds de depuração), todo evento é autenticado e cifrado no cliente com `XChaCha20-Poly1305` e toda requisição mutável/privada é assinada com `Ed25519`.
4. **Identidade criptográfica do dispositivo protegida localmente:** As chaves privadas locais (`Ed25519` e `X25519`) são cifradas em repouso com uma chave mestra `AES-256-GCM` armazenada no **Android Keystore** (`KeyGenParameterSpec` sem exportação da chave mestra).
5. **Autoridade de época e revogação atômica:** O D1 mantém a época vigente da chave do cofre (`vault_state.current_key_epoch`). Pushes só são aceitos se o dispositivo estiver `ACTIVE`, tiver confirmação de recebimento da época atual (`device_epoch_acks`) e `key_epoch == current_key_epoch`.

---

## 2. Primitivas Criptográficas

| Finalidade | Algoritmo / Padrão | Tamanho | Implementação Android | Implementação Worker |
| :--- | :--- | :--- | :--- | :--- |
| Assinatura de dispositivo | **Ed25519** (RFC 8032) | Privada: 32 B seed / Pública: 32 B / Assinatura: 64 B | BouncyCastle `1.87` (`Ed25519`) | WebCrypto (`NODE-ED25519` / Noble / Ed25519 nativo Node 22 / Workers) |
| Acordo de chaves (envelope de `VaultKey`) | **X25519** (RFC 7748) | Privada: 32 B / Pública: 32 B / Segredo: 32 B | BouncyCastle `1.87` (`X25519`) | WebCrypto / X25519 |
| Derivação de chaves | **HKDF-SHA256** (RFC 5869) | Saída: 32 B | BouncyCastle `1.87` (`HKDFBytesGenerator(SHA256Digest())`) | WebCrypto (`HKDF` + `SHA-256`) |
| Cifra AEAD | **XChaCha20-Poly1305** (draft-irtf-cfrg-xchacha) | Chave: 32 B / Nonce: 24 B / Tag: 16 B | BouncyCastle `1.87` (`ChaCha7539Engine` + `HChaCha20` + `Poly1305` AEAD) | Primitiva equivalente (`HChaCha20` + `ChaCha20-Poly1305`) nos testes e cliente |
| Hash criptográfico | **SHA-256** | 32 B | `MessageDigest.getInstance("SHA-256")` | WebCrypto `crypto.subtle.digest("SHA-256", ...)` |
| Serialização determinística | **RFC 8785 (JCS)** | UTF-8 sem BOM | `Rfc8785CanonicalJson` | `canonicalizeJson()` |
| Código de verificação humana (SAS) | Truncamento SHA-256 | 6 dígitos numéricos (`000000`–`999999`) ou 3 grupos de 2 dígitos | `computeSasCode()` | N/A (calculado apenas nos dispositivos pareados) |

> **Observação sobre Base64:** Todos os campos `*_b64` no protocolo JSON usam **Base64 padrão (RFC 4648 §4) sem quebras de linha** ou **Base64URL sem padding** explicitamente indicado. Salvo menção contrária (`*_b64u`), os payloads JSON usam Base64 padrão sem quebras de linha (`NO_WRAP`).

---

## 3. Formato Binário do Envelope AEAD (`XChaCha20-Poly1305`)

Para cada objeto JSON canônico (UTF-8) cifrado com uma chave de 32 bytes (`VaultKey` para eventos ou `WrapKey` para envelopes de chave):

1. Gera-se um `nonce` aleatório criptograficamente seguro (`SecureRandom`) de **24 bytes**.
2. Deriva-se ou utiliza-se a chave de 32 bytes:
   - Para **eventos de memória** (`vault_event`):
     - `subkey = HKDF-SHA256(ikm = VaultKey, salt = UTF8("jarvis-vault-event-v1"), info = UTF8(vault_id || ":" || key_epoch || ":" || event_id), length = 32)`
   - Para **envelopes de `VaultKey`** enviados ao novo dispositivo (via X25519):
     - Gera-se chave efêmera X25519 do remetente `(ephPriv, ephPub)`.
     - `shared = X25519(ephPriv, recipientX25519Pub)`
     - Verifica-se que `shared != 0x00...00` (rejeita pontos de pequena ordem).
     - `salt = SHA256(ephPub || recipientX25519Pub)`
     - `info = UTF8("jarvis-vault-wrap-v1:" || vault_id || ":" || key_epoch || ":" || recipient_device_id)`
     - `wrapKey = HKDF-SHA256(ikm = shared, salt = salt, info = info, length = 32)`
3. **Cifragem `XChaCha20-Poly1305`:**
   - `subkey_chacha = HChaCha20(key = encKey, nonce16 = nonce[0..16))` (32 bytes)
   - `nonce12 = 0x00000000 || nonce[16..24)` (12 bytes)
   - `ciphertext_and_tag = ChaCha20-Poly1305-Seal(key = subkey_chacha, nonce = nonce12, plaintext = plaintextBytes, aad = aadBytes)`
   - Saída concatenada: `ciphertext || tag16` (16 bytes finais = tag Poly1305).
4. **AAD (Additional Authenticated Data):**
   - Para eventos de sincronização:
     `UTF8("jarvis-event-v1|" + vault_id + "|" + key_epoch + "|" + event_id + "|" + entity_id + "|" + seq + "|" + op)`
   - Para envelopes de `VaultKey`:
     `UTF8("jarvis-wrap-v1|" + vault_id + "|" + key_epoch + "|" + sender_device_id + "|" + recipient_device_id)`

---

## 4. Schema do Payload de Evento de Memória (Plaintext Antes de Cifrar)

Serializado conforme **RFC 8785 (JCS)** antes da cifragem:

```json
{
  "schema": 1,
  "globalId": "uuid-da-memoria",
  "category": "PROJECTS",
  "title": "Título",
  "content": "Conteúdo da memória compartilhável",
  "scope": "SHARED",
  "tags": "tag1,tag2",
  "importance": 4,
  "version": 3,
  "deleted": false,
  "updatedAt": 1765350000000,
  "originDeviceId": "dev-uuid"
}
```

---

## 5. Autenticação de Requisições HTTP (Assinatura Ed25519 + Anti-Replay)

Toda requisição autenticada enviada ao Cloudflare Worker inclui os seguintes cabeçalhos HTTP:

- `X-Jarvis-Device-Id`: UUID do dispositivo remetente (`device_id`).
- `X-Jarvis-Timestamp`: Epoch em **milissegundos** (string decimal) no momento do envio.
- `X-Jarvis-Nonce`: String aleatória única por requisição (mínimo 16 bytes hex/base64url, ex.: 32 hex chars).
- `X-Jarvis-Signature`: Assinatura Ed25519 em Base64 padrão sobre a string canônica abaixo.

### Mensagem Canônica Assinada (`signingInput`)
```text
METHOD + "\n" + PATH_AND_QUERY + "\n" + TIMESTAMP + "\n" + NONCE + "\n" + SHA256_HEX(RAW_BODY)
```
Onde:
- `METHOD` está em maiúsculas (`GET`, `POST`, `DELETE`).
- `PATH_AND_QUERY` começa com `/` (ex.: `/v1/sync/push` ou `/v1/sync/pull?afterSeq=10&limit=100`).
- `SHA256_HEX(RAW_BODY)` é o digest SHA-256 em hex minúsculo do corpo UTF-8 exato enviado (`e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855` para corpo vazio).

### Validação no Servidor (Worker + D1)
1. Rejeita se `|nowMs - timestamp| > 120_000` (janela máxima de ±120 segundos).
2. Revalida dentro da transação `D1.batch`:
   - Dispositivo existe, possui `status == 'ACTIVE'` e `key_version == expected_key_version`.
   - Assinatura Ed25519 válida sobre `signingInput` com `ed25519_pub_b64`.
   - `INSERT INTO used_nonces (device_id, nonce, expires_at) VALUES (?1, ?2, ?3)` com restrição `UNIQUE(device_id, nonce)` **sem** `ON CONFLICT DO NOTHING`. Se o nonce já existir, a instrução falha e **todo o `D1.batch` sofre rollback**.

---

## 6. Fluxo de Pareamento QR + Verificação SAS + Papéis

1. **Bootstrap do Dispositivo Proprietário (`OWNER`):**
   - Primeiro dispositivo gera `vault_id`, `vault_key` (32 bytes aleatórios) na época `1`, e suas chaves `Ed25519` e `X25519`.
   - Registra o cofre no Worker (autenticado via token administrativo `X-Admin-Token` para criação inicial ou pareamento de bootstrap) recebendo `status = 'ACTIVE'` e `role = 'OWNER'`.
2. **Novo Dispositivo (`MEMBER`):**
   - Gera localmente seu par `Ed25519`, seu par `X25519` e exibe um **QR Code** contendo JSON:
     ```json
     {
       "v": 1,
       "deviceId": "dev-b",
       "deviceName": "Tablet",
       "ed25519PubB64": "...",
       "x25519PubB64": "..."
     }
     ```
   - Um dispositivo `OWNER` já `ACTIVE` lê o QR Code (ou cola o JSON/código), calcula o **SAS de 6 dígitos**:
     - `pairHash = SHA256(sortLex(pubA, pubB)[0] || "|" || sortLex(pubA, pubB)[1])`, onde `pubX = ed25519PubB64 + ":" + x25519PubB64`
     - `sas = String.format("%06d", uint32_be(pairHash[0..4]) % 1_000_000)`
   - Ambos os dispositivos exibem o mesmo SAS de 6 dígitos para confirmação visual pelo usuário.
   - Após confirmação humana:
     1. O `OWNER` registra o novo dispositivo em `POST /v1/pair/confirm` com `status = 'PENDING_KEY'`, `role = 'MEMBER'` (ou conforme autorizado).
     2. O `OWNER` cifra a `VaultKey` da época atual (`current_key_epoch`) para o `x25519PubB64` do novo dispositivo usando o formato de envelope da Seção 3 e envia via `POST /v1/vault/envelopes`.
     3. O novo dispositivo baixa o envelope (`GET /v1/vault/envelopes/pending`), decifra a `VaultKey` localmente, armazena protegida via Keystore e confirma recebimento em `POST /v1/vault/ack`, promovendo seu status atomicamente no D1 para `ACTIVE` com `device_epoch_acks(device_id, key_epoch)` gravado.

---

## 7. Revogação Atômica de Dispositivo e Rotação de Época (`key_epoch`)

### Regras de Autorização
- Apenas um dispositivo com `role == 'OWNER'` e `status == 'ACTIVE'` pode revogar outro dispositivo.
- **Autorrevogação proibida diretamente:** O `OWNER` não pode revogar a si próprio enquanto houver outros dispositivos sem antes transferir `OWNER` para outro dispositivo `ACTIVE`, garantindo que nunca exista um cofre órfão de propriedade sem recuperação explícita.
- **Execução transacional (`D1.batch`):**
  1. Valida solicitante (`role == 'OWNER'`, `status == 'ACTIVE'`, `nonce` inédito).
  2. Atualiza o dispositivo-alvo apenas com:
     `UPDATE devices SET status = 'REVOKED', revoked_at = ?1, revoked_by = ?2 WHERE device_id = ?3 AND status != 'REVOKED' AND device_id != ?2`
     e verifica `meta.changes === 1`. Se `changes !== 1` (não existe, já revogado ou autorrevogação), aborta e **não** incrementa `key_epoch`.
  3. Incrementa `vault_state.current_key_epoch = current_key_epoch + 1` e `version = version + 1`.
  4. O `OWNER` gera localmente nova `VaultKey_{epoch+1}` (32 bytes aleatórios), confirma sua própria época e distribui novos envelopes X25519 **apenas** para os dispositivos restantes `ACTIVE`.

---

## 8. Idempotência de Push e Conflitos

- Para reenvio legítimo após falha de rede, o cliente gera **novo `X-Jarvis-Nonce` e nova assinatura HTTP**, mantendo o mesmo `event_id` e `client_seq` (ou `seq`).
- O Worker verifica `event_id`:
  - Se já existir com mesmo `device_id`, `ciphertext_sha256` e `client_seq`: retorna sucesso idempotente com o `server_seq` original.
  - Se `event_id` já existir com `ciphertext_sha256` ou `client_seq` divergente: rejeita com HTTP `409 Conflict`.
- **Conflito de memória:** Quando um pull traz versão remota para um `globalId` que também possui alterações pendentes locais não sincronizadas (`syncState == PENDING_SYNC`), o cliente marca o registro local como `SyncState.CONFLICT`, preserva a cópia remota em campo/log de conflito sem sobrescrever silenciosamente os dados do usuário e exige resolução manual na UI (`Manter local` ou `Usar versão remota`).

---

## 9. Vetores de Teste Determinísticos (Cross-Platform Android ↔ Cloudflare)

Os testes unitários em **Android (Kotlin/BouncyCastle)** e **Cloudflare (`node:test`)** validam os mesmos vetores exatos definidos abaixo:

### Vetor 1 — RFC 8785 Canonical JSON
- Entrada: `{"b":2,"a":"olá","nested":{"z":true,"a":1}}`
- Saída UTF-8 canônica exata:
  `{"a":"olá","b":2,"nested":{"a":1,"z":true}}`

### Vetor 2 — Assinatura HTTP Canônica (`signingInput`)
- `method = "POST"`, `path = "/v1/sync/push"`, `timestamp = "1765350000000"`, `nonce = "00112233445566778899aabbccddeeff"`, `body = "{\"hello\":\"jarvis\"}"`
- `SHA256(body) hex = "83b10c2ba93f01b2f31434f9a1e57e2bd7d99f0f8bb7970add51ad16e88955d4"` (verificado automaticamente em ambos os testes)
- `signingInput`:
  `POST\n/v1/sync/push\n1765350000000\n00112233445566778899aabbccddeeff\n<sha256_hex>`

### Vetor 3 — HChaCha20 + XChaCha20-Poly1305 (RFC / draft-irtf-cfrg-xchacha §A.3.1)
- `key` (32 bytes): `80 81 82 83 84 85 86 87 88 89 8a 8b 8c 8d 8e 8f 90 91 92 93 94 95 96 97 98 99 9a 9b 9c 9d 9e 9f`
- `nonce` (24 bytes): `40 41 42 43 44 45 46 47 48 49 4a 4b 4c 4d 4e 4f 50 51 52 53 54 55 56 57`
- `aad` (12 bytes): `50 51 52 53 c0 c1 c2 c3 c4 c5 c6 c7`
- `plaintext`: `"Ladies and Gentlemen of the class of '99: If I could offer you only one tip for the future, sunscreen would be it."`
- `ciphertext` esperado (114 bytes) + `tag` (16 bytes):
  - `ciphertext = bd6d179d3e83d43b9576579493c0e939572a1700252bfaccbed2902c21396cbb731c7f1b0b4aa6440bf3a82f4eda7e39ae64c6708c54c216cb96b72e1213b4522f8c9ba40db5d945b11b69b982c1bb9e3f3fac2bc369488f76b2383565d3fff921f9664c97637da9768812f615c68b13b52e`
  - `tag = c0875924c1c7987947deafd8780acf49`
