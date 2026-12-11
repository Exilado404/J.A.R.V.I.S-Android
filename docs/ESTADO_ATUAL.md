# ESTADO ATUAL DO PROJETO J.A.R.V.I.S. (v2.0 — Room v4)

Data de atualização: 2026-12-10

## 1. Identidade, Pacotes e Assinatura
- **Módulo Gradle:** `:app` (estrutura single-module) + backend independente `/cloudflare`.
- **Namespace:** `com.example` (`app/build.gradle.kts`).
- **applicationId:** `com.aistudio.jarvis.k7m2px` (`app/build.gradle.kts`).
- **Versão:** `versionCode = 2`, `versionName = "2.0"`.
- **Activity principal:** `com.example.MainActivity` com `JarvisApplication` (`enableEdgeToEdge()`, `android:allowBackup="false"`, permissão `CAMERA` + `RECORD_AUDIO` em runtime, sem `MANAGE_EXTERNAL_STORAGE`).
- **Assinatura:** `signingConfigs` configurados (`release` via `KEYSTORE_PATH`/`my-upload-key.jks` e `debugConfig` via `debug.keystore`). Preservados integralmente.

## 2. Versões de Toolchain e Bibliotecas
- **Gradle Wrapper:** `9.3.1` | **AGP:** `9.1.1` | **Kotlin / Compose:** `2.4.21` | **KSP:** `2.3.14`.
- **SDK:** `compileSdk = 36` (`minorApiLevel = 1`), `minSdk = 24`, `targetSdk = 36`.
- **Room:** `2.7.0` (`room-runtime`, `room-ktx`, `room-compiler`, `room-testing`), `exportSchema = true`.
- **Motores locais & Mídia:**
  - `llamacpp-kotlin` (inferência local GGUF, ex.: **Qwen3.5-4B Q4_K_M**).
  - `whisper-android` + `AudioRecord` PCM16 WAV offline.
  - `onnxruntime-android` (modelos ONNX e síntese neural **Piper TTS** `.onnx` + `.onnx.json` via `AudioTrack`).
  - `pdfbox-android`, `poi` (HSSF/HWPF/HSLF), OOXML (`docx`/`xlsx`/`pptx`), ML Kit Text Recognition (OCR offline).
  - CameraX (`camera2`, `core`, `lifecycle`, `view`) + ZXing (`QrCameraScannerDialog`) para leitura de QR Code de pareamento.
- **Criptografia:** BouncyCastle `1.87` (`Ed25519`, `X25519`, `HKDF-SHA256`, `HChaCha20` + `XChaCha20-Poly1305`) + `AndroidKeyStore` (`AES-256-GCM`).

## 3. Banco de Dados Room (`jarvis_local.db`, versão 4)
- **Migrações explícitas (sem `fallbackToDestructiveMigration()`):** `MIGRATION_1_2`, `MIGRATION_2_3`, `MIGRATION_3_4`.
- **Entidades (20):**
  - Núcleo: `conversations`, `messages`, `tasks`, `task_steps`, `memory_entries`, `memory_fts` (FTS4 `unicode61`), `app_settings`, `diagnostic_logs`.
  - Governança & Modelos (v3): `local_models`, `paired_devices`, `sync_events`, `operation_logs`, `pending_approvals` (`argsHash`, `expiresAt`, `executionSummary`), `memory_history`, `memory_conflicts`, `saf_grants`.
  - Tombstones & Índice de Documentos (v4): `sync_tombstones`, `document_sources`, `document_chunks`, `document_chunks_fts` (FTS4 `unicode61` com triggers).

## 4. Inferência, Voz, TTS e Gestão de RAM
- **`LlamaCppInferenceEngine`** + **`GgufParser`** (validação rigorosa de cabeçalho, pares KV, descritores de tensores, alinhamento e bounds).
- **`ModelManager`** + `ModelImportWorker` (cópia por streaming SAF -> `filesDir/models/`, SHA-256 real em disco, bloqueio de exclusão se modelo ativo estiver carregado).
- **`WhisperVoiceManager`** (gravação PCM16 + transcrição local GGML) e **`PiperTtsManager`** (G2P PT-BR + sessão Piper ONNX + `AudioTrack`, erro explícito sem voz configurada).
- **`EngineResourceCoordinator`**: monitora RAM disponível (`ActivityManager.MemoryInfo`) e descarrega sessões secundárias ociosas (`Whisper` / `Piper`) antes de carregar o **Qwen3.5** em aparelhos de 6 GB RAM (Infinix HOT 50).

## 5. Runtime Agêntico, Ferramentas e Segurança
- **21 ferramentas em `ToolFactory` (`ToolRegistry`):** leitura/criação/edição/cópia/movimentação/exclusão SAF, busca web com proteção anti-SSRF IPv4/IPv6 + redirecionamentos verificados (`InternetSearchManager`), memória (`SHARED_SCOPE_BLOCKED` para criação/promoção pelo LLM), tarefas, e indexação/busca/comparação/resumo de documentos (`index_saf_document`, `search_documents`, `compare_documents`, `summarize_document`).
- **`PermissionManager`:** claim atômico CAS (single-use) em `pending_approvals`, validação de integridade `argsHash` (RFC 8785 + SHA-256) e expiração (`expiresAt`).
- **`AuditLogger`:** redação recursiva de chaves e padrões inline sensíveis antes de persistir em `operation_logs` e `operations.jsonl`.

## 6. Sincronização E2EE (`Cloudflare Workers + D1`)
- Worker em `/cloudflare` com migrações `0001_init.sql` e `0002_hardening.sql`.
- Identidade protegida por `AndroidKeyStore` sem fallback efêmero silencioso em produção (`SecretStorageException`).
- Pareamento com QR assinado em `Ed25519` e janela de expiração (`challengeId`, `issuedAt`, `expiresAt`, `signatureB64`) + SAS de 6 dígitos + tombstones `DELETE` e confirmação estrita por `accepted` no push.
