# Guia de Atualização Segura do APK — J.A.R.V.I.S. (v2.0)

Este guia descreve como atualizar o aplicativo **J.A.R.V.I.S.** já instalado no aparelho físico (**Infinix HOT 50 — X6882**, Helio G100, `arm64-v8a`, 6 GB RAM) **sem perder conversas, memórias, tarefas, histórico versionado ou configurações existentes**.

---

## 1. Identidade, Versão e Preservação de Dados

O novo build mantém estritamente a identidade do aplicativo e as regras de assinatura da base anterior:

- **`applicationId`**: `com.aistudio.jarvis.k7m2px` (inalterado)
- **`namespace`**: `com.example` (inalterado)
- **`versionCode`**: `2`
- **`versionName`**: `2.0`
- **Banco de dados local (`jarvis_local.db`)**:
  - Schema atualizado para a **versão 4** do Room (`2.7.0`).
  - Migrações explícitas preservadas sem `fallbackToDestructiveMigration()`:
    - `MIGRATION_1_2` (`1 -> 2`): normaliza escopos e estados de sincronização em `memory_entries`.
    - `MIGRATION_2_3` (`2 -> 3`): expande `app_settings` e cria `local_models`, `paired_devices`, `sync_events`, `operation_logs`, `pending_approvals`, `memory_history`, `memory_conflicts` e `saf_grants`.
    - `MIGRATION_3_4` (`3 -> 4`): adiciona `argsHash`, `expiresAt` e `executionSummary` em `pending_approvals`, cria `sync_tombstones` para exclusões E2EE e cria `document_sources`, `document_chunks` e `document_chunks_fts` (FTS4) para pesquisa com citações.

> **Regra crítica para não perder dados:** **NÃO desinstale** o aplicativo existente antes de instalar o novo APK. Instale **por cima** da versão atual para disparar as migrações preservando o banco Room.

---

## 2. Como Gerar e Instalar o APK (Atualização Direta)

Caminho do APK Debug gerado pelo Gradle:
```text
app/build/outputs/apk/debug/app-debug.apk
```

1. **Via `adb` (USB Debugging no computador do usuário):**
   ```bash
   adb install -r -d app/build/outputs/apk/debug/app-debug.apk
   ```
2. **Via transferência direta para o aparelho:**
   - Copie `app-debug.apk` para `Download` no Infinix HOT 50 e confirme **Atualizar** (sem desinstalar antes).

### Atenção sobre conflito de assinatura (`INSTALL_FAILED_UPDATE_INCOMPATIBLE`)
- O Android exige a mesma chave de assinatura (`debug.keystore` para Debug ou o mesmo `release` keystore). Caso o APK instalado anteriormente tenha sido assinado com outra chave local, faça backup manual antes de reinstalar.

---

## 3. Passos Pós-Atualização no Infinix HOT 50 (X6882)

1. **Verifique a migração em `Diagnóstico`:**
   - Confirme `Banco SQLite/Room: Operacional`, `Versão do app: 2.0 (2)` e registros anteriores preservados.
2. **Aplique o perfil conservador de RAM (6 GB RAM / Helio G100):**
   - Em **Config.**, toque em **"Aplicar Perfil Conservador (Helio G100: 2048 ctx / 4 threads / 512 tokens)"**.
   - O `EngineResourceCoordinator` descarrega automaticamente sessões ociosas de `Whisper`/`Piper` quando a RAM livre cai abaixo do limite recomendado antes de carregar o **Qwen3.5-4B Q4_K_M**.
3. **Importe os modelos locais na aba `Modelos`:**
   - **LLM Principal (GGUF):** importe `Qwen3.5-4B-Q4_K_M.gguf` via SAF; o `ModelImportWorker` calcula SHA-256 real em disco e valida cabeçalho, tensores e alinhamento.
   - **Voz STT (`whisper-android`):** importe o arquivo GGML `.bin` e use o microfone na aba **Conversa** (`RECORD_AUDIO`).
   - **Voz Neural TTS (`Piper`):** importe em conjunto os arquivos `.onnx` e `.onnx.json` da voz PT-BR e ative **Ouvir/Falar** no chat.
4. **Autorize a pasta de trabalho SAF e indexe documentos:**
   - Em **Arquivos**, autorize uma pasta via SAF (`takePersistableUriPermission`) e toque em **Indexar (FTS4)** nos documentos `.pdf`, `.doc`/`.xls`/`.ppt`, `.docx`/`.xlsx`/`.pptx` ou imagens (OCR ML Kit) para buscas com citações (`search_documents`, `compare_documents`, `summarize_document`).
5. **Sincronização E2EE opcional (Cloudflare Workers + D1):**
   - Aplique as migrações `0001_init.sql` e `0002_hardening.sql` no D1 conforme `/cloudflare/README.md`.
   - Na tela **Sincronização**, use **Bootstrap OWNER** ou leia o QR Code assinado com o botão **Escanear QR** (CameraX) e confirme o SAS de 6 dígitos.

---

## 4. Limitações Verificadas Neste Ambiente

- O APK Debug e a suíte Robolectric/JVM + `node:test` do Worker foram verificados no ambiente Linux, sem execução em emulador Android nem aparelho físico (`adb` indisponível no container).
- O desempenho real de tokens/s do **Qwen3.5-4B Q4_K_M**, gravação de microfone, áudio `AudioTrack` do Piper TTS, OCR de câmera e leitura QR pela câmera dependem da execução no Infinix HOT 50 físico.
