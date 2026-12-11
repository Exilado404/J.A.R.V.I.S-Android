package com.example.data.local.entity

enum class MessageRole {
    USER,
    ASSISTANT,
    SYSTEM,
    DIAGNOSTIC,
}

enum class MessageStatus {
    SENT,
    STREAMING,
    COMPLETED,
    UNAVAILABLE_ENGINE,
    CANCELLED,
    ERROR,
}

enum class TaskStatus(val labelPtBr: String) {
    PENDING("Pendente"),
    PLANNING("Planejando"),
    RUNNING("Em execução"),
    WAITING("Aguardando"),
    VERIFYING("Verificando"),
    COMPLETED("Concluída"),
    FAILED("Falhou"),
    INTERRUPTED("Interrompida"),
}

enum class TaskStepStatus(val labelPtBr: String) {
    PENDING("Pendente"),
    IN_PROGRESS("Em andamento"),
    COMPLETED("Concluída"),
    FAILED("Falhou"),
    SKIPPED("Ignorada"),
}

enum class MemoryCategory(val labelPtBr: String) {
    PREFERENCES("Preferências"),
    KNOWLEDGE("Conhecimentos"),
    PROJECTS("Projetos"),
    DECISIONS("Decisões"),
    PERSISTENT_INSTRUCTIONS("Instruções persistentes"),
    SUMMARIES("Resumos"),
    DEVICE_LOCAL("Local do dispositivo"),
}

enum class MemoryScope(val labelPtBr: String) {
    LOCAL_ONLY("Somente local"),
    SHARED("Compartilhável"),
    PRIVATE("Privada (não sincronizar)"),
}

enum class SyncState(val labelPtBr: String) {
    LOCAL_ONLY("Local"),
    PENDING_SYNC("Pendente"),
    SYNCING("Sincronizando"),
    SYNCED("Sincronizada"),
    SYNC_ERROR("Erro de sincronização"),
    CONFLICT("Conflito"),
}

enum class ThemePreference(val labelPtBr: String) {
    DARK("Escuro"),
    LIGHT("Claro"),
    SYSTEM("Sistema"),
}

enum class LogLevel(val labelPtBr: String) {
    INFO("Info"),
    WARN("Aviso"),
    ERROR("Erro"),
}

enum class ModelImportState(val labelPtBr: String) {
    IMPORTING("Importando"),
    READY("Pronto"),
    FAILED("Falhou"),
    MISSING_FILE("Arquivo ausente"),
}

enum class DeviceRole(val labelPtBr: String) {
    OWNER("Proprietário"),
    MEMBER("Membro"),
}

enum class DevicePairingStatus(val labelPtBr: String) {
    PENDING_KEY("Aguardando chave"),
    ACTIVE("Ativo"),
    REVOKED("Revogado"),
}

enum class SyncOutboxStatus(val labelPtBr: String) {
    PENDING("Pendente"),
    PUSHED("Enviado"),
    FAILED("Erro"),
    CONFLICT("Conflito"),
}

enum class ApprovalStatus(val labelPtBr: String) {
    PENDING("Pendente"),
    EXECUTING("Em execução"),
    APPROVED("Aprovada"),
    DENIED("Negada"),
    EXPIRED("Expirada"),
}

enum class SearchProviderType(val labelPtBr: String) {
    DUCKDUCKGO("DuckDuckGo (Sem chave)"),
    SEARXNG("SearXNG configurável"),
}
