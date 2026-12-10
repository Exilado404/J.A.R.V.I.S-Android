package com.example.sync

enum class CloudSyncStatus(val labelPtBr: String) {
    LOCAL_ONLY_NOT_CONFIGURED("Somente local (Cloudflare não configurado)"),
    DISABLED_BY_USER("Desativado nas configurações"),
    READY_E2EE("E2EE ativo e pareado"),
    OFFLINE("Sem conexão"),
}

data class SyncSnapshot(
    val status: CloudSyncStatus,
    val pendingSharedCount: Int,
    val lastSyncTimestamp: Long?,
    val note: String,
)

interface MemorySyncPort {
    suspend fun getSnapshot(): SyncSnapshot
}

class LocalOnlyMemorySyncPort(
    private val pendingCountProvider: suspend () -> Int,
) : MemorySyncPort {
    override suspend fun getSnapshot(): SyncSnapshot {
        val pending = pendingCountProvider()
        return SyncSnapshot(
            status = CloudSyncStatus.LOCAL_ONLY_NOT_CONFIGURED,
            pendingSharedCount = pending,
            lastSyncTimestamp = null,
            note = "Armazenamento exclusivamente local. Nenhuma chave ou conexão Cloudflare configurada.",
        )
    }
}
