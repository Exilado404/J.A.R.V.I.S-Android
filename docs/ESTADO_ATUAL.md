# ESTADO ATUAL DO PROJETO J.A.R.V.I.S. (AUDITORIA INICIAL)

Data da auditoria: 2026-12-09

## 1. Identidade, Pacotes e Assinatura
- **Módulo Gradle:** `:app` (estrutura single-module).
- **Namespace:** `com.example` (`app/build.gradle.kts`).
- **applicationId:** `com.aistudio.jarvis.k7m2px` (`app/build.gradle.kts`).
- **Activity principal:** `com.example.MainActivity` com `JarvisApplication` configurada no `AndroidManifest.xml`.
- **Assinatura:** `signingConfigs` configurados (`release` via `KEYSTORE_PATH`/`my-upload-key.jks` e `debugConfig` via `debug.keystore`). Preservados integralmente.
- **Backup:** `android:allowBackup="false"` no `AndroidManifest.xml`.

## 2. Versões de Toolchain e Bibliotecas (`gradle/libs.versions.toml` e `gradle-wrapper.properties`)
- **Gradle Wrapper:** `9.3.1`
- **Android Gradle Plugin (AGP):** `9.1.1`
- **Kotlin / Compose Compiler Plugin:** `2.4.21`
- **KSP:** `2.3.14`
- **Room:** `2.7.0` (`room-runtime`, `room-ktx`, `room-compiler` via KSP). `room-testing` ainda não configurado.
- **SDK:** `compileSdk = 36` (`minorApiLevel = 1`), `minSdk = 24`, `targetSdk = 36`.
- **Navigation Compose:** `2.8.9`
- **Coroutines:** `1.10.2`
- **Robolectric:** `4.16.1`

## 3. Banco de Dados Room (`app/src/main/java/com/example/data/local/`)
- **Classe do banco:** `JarvisDatabase`
- **Versão atual:** `1`
- **exportSchema:** `false` (não havia configuração de `room.schemaLocation` nem pasta `app/schemas/`).
- **Entidades:**
  - `ConversationEntity` (`conversations`)
  - `MessageEntity` (`messages`, FK `CASCADE` para `conversations`)
  - `TaskEntity` (`tasks`)
  - `TaskStepEntity` (`task_steps`, FK `CASCADE` para `tasks`)
  - `MemoryEntity` (`memory_entries`) e `MemoryFtsEntity` (`memory_fts`, `@Fts4`, tokenizer `unicode61`)
  - `AppSettingsEntity` (`app_settings`)
  - `DiagnosticLogEntity` (`diagnostic_logs`)
- **Diagnóstico de evolução necessária na Memória:**
  - `MemoryScope` atual mistura estado de sincronização com política de escopo: `LOCAL_ONLY`, `SHARED_PENDING`, `PRIVATE`.
  - `SyncState` atual possui apenas: `LOCAL_ONLY`, `PENDING_SYNC`, `SYNC_DISABLED`.
  - `MemoryDao.countPendingShared()` filtra por `scope = 'SHARED_PENDING'`.
  - `JarvisTypeConverters` utiliza `Enum.valueOf()` direto sem fallback defensivo para valores desconhecidos.

## 4. Inferência e Injeção de Dependências
- **Contrato atual:** `InferenceEngine` (`state: StateFlow<EngineState>`, `diagnostics: StateFlow<EngineDiagnostics>`, `checkAvailability()`, `loadModel(config)`, `generateStream(request)`, `cancelGeneration()`, `unloadModel()`, `getDiagnostics()`).
- **Lacunas identificadas:**
  - Não existe `InferenceEngineFactory` nem catálogo/seleção intercambiável de motores (`EngineType` / backend nativo vs indisponível).
  - `JarvisContainer` instancia `UnavailableInferenceEngine()` diretamente como default fixo.
  - `EngineState` não possui `NOT_LOADED` e `LOADING` explícitos conforme o ciclo padronizado (`UNAVAILABLE`, `NOT_LOADED`, `LOADING`, `READY`, `GENERATING`, `ERROR`, etc.).
  - `InferenceErrorCode` usa `NATIVE_ENGINE_NOT_INTEGRATED` em vez de `NATIVE_RUNTIME_NOT_AVAILABLE`.
  - Faltam métodos padronizados esperados pela evolução (`load(model)`, `generate(messages, parameters)`, `unload()`, mantendo compatibilidade com os chamadores existentes).

## 5. `AgentRuntime` (`app/src/main/java/com/example/agent/AgentRuntime.kt`)
- **Lacunas identificadas:**
  - Ausência de `Mutex` ou trava de exclusividade: duas chamadas concorrentes a `submitUserMessage()` podem executar em paralelo e corromper o estado `_processingState`.
  - Não há retorno/estado identificável `BUSY` quando uma geração já está em andamento.
  - O bloco `catch (t: Throwable)` captura `CancellationException` junto com erros comuns, gravando mensagem como `MessageStatus.ERROR` e impedindo o cancelamento estruturado de corrotinas.
  - Faltam garantias explícitas de limpeza em `finally`.

## 6. Dependências Gradle e Metadados
- **Plugins ativos em `app/build.gradle.kts`:** `android.application`, `kotlin.compose`, `google.devtools.ksp`, `secrets`, `google.services`.
- **Observação crítica:** Nenhuma classe Kotlin em `app/src/main` usa Firebase, Gemini API, Google Services ou campos de `BuildConfig` vindos de `.env`. As dependências Firebase/Retrofit/OkHttp já estavam comentadas no `app/build.gradle.kts`, mas os plugins `google-services` e `secrets` ainda estavam aplicados sem uso (gerando warning de `google-services.json` ausente no build).
- **Metadados (`metadata.json`):** contém `majorCapabilities: ["MAJOR_CAPABILITY_SERVER_SIDE_GEMINI_API"]` exigido pela plataforma host do AI Studio para funcionamento do ambiente do applet.

## 7. Testes Existentes (`app/src/test/java/com/example/`)
- `ExampleUnitTest.kt` (1 teste unitário simples).
- `ExampleRobolectricTest.kt` (1 teste Robolectric de recurso `app_name`).
- `JarvisFoundationTest.kt` (6 testes Robolectric/Compose/Room cobrindo navegação, chat sem simulação de IA, tarefas, memórias FTS4, diagnóstico e persistência após reabertura do banco).
- **Ausências:** não há testes de migration do Room, conversão de `SHARED_PENDING` -> `SHARED` + `PENDING_SYNC`, cancelamento de geração com relançamento de `CancellationException`, nem bloqueio concorrente (`BUSY`).
