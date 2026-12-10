# Guia de Atualização Segura do APK — J.A.R.V.I.S. (v2.0)

Este guia descreve como atualizar o aplicativo **J.A.R.V.I.S.** já instalado no aparelho físico (**Infinix HOT 50 — X6882**, Android) **sem perder conversas, memórias, tarefas, histórico versionado ou configurações existentes**.

---

## 1. Identidade, Versão e Preservação de Dados

O novo build mantém estritamente a identidade do aplicativo e as regras de assinatura da base anterior:

- **`applicationId`**: `com.aistudio.jarvis.k7m2px` (inalterado)
- **`namespace`**: `com.example` (inalterado)
- **`versionCode`**: `2` (incrementado de `1` para `2`, permitindo atualização direta sobre o APK anterior)
- **`versionName`**: `2.0`
- **Banco de dados local (`jarvis_local.db`)**:
  - Schema atualizado para a **versão 3** do Room (`2.7.0`).
  - Migrações explícitas preservadas sem `fallbackToDestructiveMigration()`:
    - `MIGRATION_1_2` (`1 -> 2`): preserva conversas, mensagens, tarefas, etapas, logs e normaliza escopos/estados de sincronização em `memory_entries`.
    - `MIGRATION_2_3` (`2 -> 3`): expande `app_settings` com os novos parâmetros de ferramentas/Cloudflare/busca e cria as novas tabelas (`local_models`, `paired_devices`, `sync_events`, `operation_logs`, `pending_approvals`, `memory_history`, `memory_conflicts`, `saf_grants`).

> **Regra crítica para não perder dados:** **NÃO desinstale** o aplicativo existente antes de instalar o novo APK. A desinstalação remove o diretório privado `/data/user/0/com.aistudio.jarvis.k7m2px/` e o banco Room. Instale **por cima** da versão atual.

---

## 2. Como Gerar e Instalar o APK (Atualização Direta)

### Opção A — Usando o APK de Debug gerado neste workspace
Caminho gerado pelo Gradle:
```text
app/build/outputs/apk/debug/app-debug.apk
```

1. **Via `adb` (USB Debugging no computador do usuário):**
   ```bash
   adb install -r -d app/build/outputs/apk/debug/app-debug.apk
   ```
   *(Se o aparelho já possuir a mesma assinatura `debug.keystore` deste projeto AI Studio, o Android atualizará mantendo o banco Room e acionará `MIGRATION_1_2` / `MIGRATION_2_3` na primeira abertura.)*

2. **Via transferência direta para o aparelho:**
   - Copie `app-debug.apk` para a pasta `Download` do Infinix HOT 50.
   - Toque no arquivo pelo gerenciador de arquivos e confirme **Atualizar** (não desinstale o app atual).

### Atenção sobre conflito de assinatura (`INSTALL_FAILED_UPDATE_INCOMPATIBLE`)
- O Android só permite atualização por cima quando a **chave de assinatura** do novo APK é idêntica à do APK instalado (`debug.keystore` para builds Debug do mesmo projeto AI Studio, ou o mesmo `release` keystore).
- Se o APK anterior tiver sido compilado localmente em outro computador com um `debug.keystore` diferente:
  1. Antes de desinstalar, faça backup manual ou exporte suas anotações críticas (o banco privado Android não fica acessível sem `adb backup`/root em builds não-debugáveis).
  2. Somente após conferir, remova a instalação antiga e instale o novo APK assinado com o keystore que você passará a manter fixo.

---

## 3. Passos Pós-Atualização no Infinix HOT 50 (X6882)

1. **Verifique a migração na tela `Diagnóstico`:**
   - Confirme `Banco Operacional: true`, versão do app `2.0 (2)` e confira na tela `Conversa`, `Memória` e `Tarefas` que os registros anteriores continuam intactos.
2. **Aplique o perfil conservador de RAM (6 GB RAM / Helio G100):**
   - Em **Config.**, toque em **"Aplicar Perfil Helio G100 (6 GB RAM)"** (`n_ctx = 2048`, `threads = 4`, `maxTokens = 512`, temperatura conservadora).
3. **Importe o modelo local GGUF (ex.: `Qwen3.5-4B-Q4_K_M.gguf`):**
   - Em **Modelos**, toque em **Importar GGUF** e selecione o arquivo via seletor SAF do Android.
   - O `ModelImportWorker` copiará por streaming para o diretório privado gerenciado calculando `SHA-256` e validando cabeçalho/arquitetura/quantização.
   - Toque em **Carregar modelo ativo** e teste uma conversa offline simples antes de ativar autonomia com ferramentas.
4. **Autorize a pasta de trabalho segura (SAF):**
   - Em **Arquivos**, toque em **Autorizar Pasta** e selecione apenas a subpasta desejada (ex.: `Download/JARVIS`).
   - O aplicativo solicita permissão persistente por árvore SAF (`takePersistableUriPermission`) e **não** usa `MANAGE_EXTERNAL_STORAGE`.
5. **Documentos ricos, OCR e Voz Offline (opcional):**
   - **Anexos e Arquivos SAF:** Suporte nativo offline para leitura de `.pdf` (PDFBox), `.doc`/`.xls`/`.ppt` (Apache POI), `.docx`/`.xlsx`/`.pptx` (OOXML) e extração de texto em imagens via **ML Kit OCR** (seletor Photo Picker na barra de chat ou preview na aba Arquivos).
   - **Voz Offline (`whisper-android`):** Na aba **Modelos**, importe um arquivo Whisper GGML (`.bin`, ex.: `ggml-tiny-q5_1.bin`) e toque no microfone na aba **Conversa** (com permissão `RECORD_AUDIO`) para ditar instruções totalmente offline.
   - **ONNX Runtime (`.onnx`):** Na aba **Modelos**, você também pode importar e validar sessões `.onnx` locais (entradas/saídas reais).
6. **Sincronização E2EE opcional (Cloudflare Workers + D1):**
   - Siga `/cloudflare/README.md` para provisionar o D1 e publicar seu Worker HTTPS.
   - Na tela **Sincronização**, informe a URL `https://...` do Worker, realize o bootstrap `OWNER` ou pareamento `MEMBER` via QR + verificação SAS de 6 dígitos.

---

## 4. Limitações Verificadas Neste Ambiente

- O pacote Gradle **APK Debug** é compilado e verificado em host Linux, porém **não** foi executado em um aparelho físico **Infinix HOT 50** dentro do ambiente de build (sem emulador nem `adb` disponíveis no container).
- O carregamento nativo real de pesos `Qwen3.5-4B Q4_K_M` via JNI (`llamacpp-kotlin:0.4.0`), transcrição real com `whisper-android`, OCR em câmera/galeria ML Kit e execução ONNX nativa `arm64-v8a` dependem do dispositivo físico e dos arquivos importados pelo usuário.
