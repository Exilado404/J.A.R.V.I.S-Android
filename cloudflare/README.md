# J.A.R.V.I.S. — Backend Cloudflare Workers + D1 + Painel Web E2EE

Este diretório contém o backend independente do J.A.R.V.I.S. para sincronização cifrada ponta a ponta (E2EE) de memórias compartilhadas (`scope == SHARED`) entre dispositivos pareados, além do painel web estático para inspeção administrativa sem acesso a texto claro.

## Garantias de Arquitetura

- **Zero Plaintext no D1:** O servidor recebe apenas chaves públicas Ed25519/X25519, envelopes de chave cifrados (X25519 + HKDF-SHA256 + XChaCha20-Poly1305) e eventos cifrados com metadados.
- **Anti-replay Atômico:** Cada requisição de dispositivo assina `METHOD\nPATH+QUERY\nTIMESTAMP\nNONCE\nSHA256(BODY)` com Ed25519 e consome `(device_id, nonce)` dentro de `D1.batch()`.
- **Controle de Época Criptográfica:** `vault_state.current_key_epoch` e `device_epoch_acks` validam atomicamente que dispositivos revogados ou sem confirmação da época vigente não conseguem enviar eventos.
- **Revogação Transacional:** Apenas `OWNER` pode revogar `MEMBER` (com prova de exatamente 1 linha atualizada e incremento atômico de `current_key_epoch`).

## Passo a passo para implantação

1. Instale as dependências:
   ```bash
   cd cloudflare
   npm install
   ```

2. Execute a verificação de tipos e os testes automatizados localmente:
   ```bash
   npm run typecheck
   npm test
   ```

3. Autentique no Wrangler e crie o banco D1:
   ```bash
   npx wrangler login
   npx wrangler d1 create jarvis_sync_db
   ```

4. Copie o `database_id` retornado pelo comando acima e substitua `"REPLACE_WITH_YOUR_D1_DATABASE_ID"` em `cloudflare/wrangler.jsonc`.

5. Aplique as migrações no D1 (local e remoto):
   ```bash
   npm run d1:migrate:local
   npm run d1:migrate:remote
   ```

6. Defina o segredo administrativo do Worker (nunca armazene o token real no código-fonte):
   ```bash
   npx wrangler secret put JARVIS_ADMIN_TOKEN
   ```

7. Publique o Worker e o painel estático (`public/`):
   ```bash
   npm run deploy
   ```

8. No aplicativo Android J.A.R.V.I.S., abra **Sincronização**, informe a URL HTTPS do Worker publicado, toque em **Testar Conexão** (`/v1/health`) e inicialize o cofre como `OWNER` informando o mesmo `JARVIS_ADMIN_TOKEN`.
