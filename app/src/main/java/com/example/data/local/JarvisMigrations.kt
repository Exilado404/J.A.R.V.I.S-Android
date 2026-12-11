package com.example.data.local

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

object JarvisMigrations {
    val MIGRATION_1_2: Migration = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                UPDATE memory_entries
                SET scope = 'SHARED', syncState = 'PENDING_SYNC'
                WHERE scope = 'SHARED_PENDING'
                """.trimIndent(),
            )
            db.execSQL(
                """
                UPDATE memory_entries
                SET scope = 'LOCAL_ONLY', syncState = 'LOCAL_ONLY'
                WHERE scope NOT IN ('LOCAL_ONLY', 'SHARED', 'PRIVATE')
                """.trimIndent(),
            )
            db.execSQL(
                """
                UPDATE memory_entries
                SET syncState = 'LOCAL_ONLY'
                WHERE scope IN ('LOCAL_ONLY', 'PRIVATE') OR syncState = 'SYNC_DISABLED'
                """.trimIndent(),
            )
            db.execSQL(
                """
                UPDATE memory_entries
                SET syncState = 'PENDING_SYNC'
                WHERE scope = 'SHARED'
                  AND syncState NOT IN ('PENDING_SYNC', 'SYNCING', 'SYNCED', 'SYNC_ERROR', 'CONFLICT')
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE INDEX IF NOT EXISTS `index_memory_entries_scope_syncState`
                ON `memory_entries` (`scope`, `syncState`)
                """.trimIndent(),
            )
        }
    }

    val MIGRATION_2_3: Migration = object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            // 1. Expandir app_settings preservando todas as preferências existentes
            db.execSQL("ALTER TABLE `app_settings` ADD COLUMN `activeModelId` TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE `app_settings` ADD COLUMN `cloudflareWorkerUrl` TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE `app_settings` ADD COLUMN `vaultId` TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE `app_settings` ADD COLUMN `localDeviceId` TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE `app_settings` ADD COLUMN `searchProvider` TEXT NOT NULL DEFAULT 'DUCKDUCKGO'")
            db.execSQL("ALTER TABLE `app_settings` ADD COLUMN `searxngBaseUrl` TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE `app_settings` ADD COLUMN `maxToolIterations` INTEGER NOT NULL DEFAULT 6")
            db.execSQL("ALTER TABLE `app_settings` ADD COLUMN `toolTimeoutMs` INTEGER NOT NULL DEFAULT 20000")
            db.execSQL("ALTER TABLE `app_settings` ADD COLUMN `allowInternetSearch` INTEGER NOT NULL DEFAULT 1")

            // 2. Modelos locais GGUF gerenciados
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `local_models` (
                    `id` TEXT NOT NULL,
                    `displayName` TEXT NOT NULL,
                    `sourceFileName` TEXT NOT NULL,
                    `managedFilePath` TEXT NOT NULL,
                    `sizeBytes` INTEGER NOT NULL,
                    `sha256` TEXT NOT NULL,
                    `architecture` TEXT NOT NULL,
                    `quantizationLabel` TEXT NOT NULL,
                    `ggufFileType` INTEGER,
                    `ggufVersion` INTEGER NOT NULL,
                    `tensorCount` INTEGER NOT NULL,
                    `kvCount` INTEGER NOT NULL,
                    `contextLengthHint` INTEGER,
                    `hasChatTemplate` INTEGER NOT NULL,
                    `supportsThinkingHint` INTEGER NOT NULL,
                    `isStructurallyValid` INTEGER NOT NULL,
                    `isRuntimeCompatible` INTEGER NOT NULL,
                    `compatibilityNote` TEXT NOT NULL,
                    `importState` TEXT NOT NULL,
                    `isActiveDefault` INTEGER NOT NULL,
                    `createdAt` INTEGER NOT NULL,
                    `updatedAt` INTEGER NOT NULL,
                    PRIMARY KEY(`id`)
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_local_models_isActiveDefault` ON `local_models` (`isActiveDefault`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_local_models_sha256` ON `local_models` (`sha256`)")

            // 3. Dispositivos pareados E2EE
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `paired_devices` (
                    `deviceId` TEXT NOT NULL,
                    `deviceName` TEXT NOT NULL,
                    `role` TEXT NOT NULL,
                    `status` TEXT NOT NULL,
                    `ed25519PubB64` TEXT NOT NULL,
                    `x25519PubB64` TEXT NOT NULL,
                    `keyVersion` INTEGER NOT NULL,
                    `confirmedEpoch` INTEGER NOT NULL,
                    `sasCode` TEXT NOT NULL,
                    `isLocalDevice` INTEGER NOT NULL,
                    `pairedAt` INTEGER NOT NULL,
                    `revokedAt` INTEGER,
                    `updatedAt` INTEGER NOT NULL,
                    PRIMARY KEY(`deviceId`)
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_paired_devices_status` ON `paired_devices` (`status`)")

            // 4. Fila / histórico de eventos de sincronização E2EE
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `sync_events` (
                    `eventId` TEXT NOT NULL,
                    `entityId` TEXT NOT NULL,
                    `op` TEXT NOT NULL,
                    `keyEpoch` INTEGER NOT NULL,
                    `clientSeq` INTEGER NOT NULL,
                    `serverSeq` INTEGER,
                    `ciphertextB64` TEXT NOT NULL,
                    `nonceB64` TEXT NOT NULL,
                    `ciphertextSha256` TEXT NOT NULL,
                    `status` TEXT NOT NULL,
                    `errorMessage` TEXT,
                    `createdAt` INTEGER NOT NULL,
                    `updatedAt` INTEGER NOT NULL,
                    PRIMARY KEY(`eventId`)
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_sync_events_status_clientSeq` ON `sync_events` (`status`, `clientSeq`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_sync_events_entityId` ON `sync_events` (`entityId`)")

            // 5. Log de auditoria de operações/ferramentas
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `operation_logs` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `operationId` TEXT NOT NULL,
                    `toolName` TEXT NOT NULL,
                    `riskLevel` TEXT NOT NULL,
                    `decision` TEXT NOT NULL,
                    `targetSummary` TEXT NOT NULL,
                    `outcome` TEXT NOT NULL,
                    `verified` INTEGER NOT NULL,
                    `durationMs` INTEGER NOT NULL,
                    `detailsJson` TEXT NOT NULL,
                    `createdAt` INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_operation_logs_createdAt` ON `operation_logs` (`createdAt`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_operation_logs_toolName_createdAt` ON `operation_logs` (`toolName`, `createdAt`)")

            // 6. Fila persistente de aprovações pendentes
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `pending_approvals` (
                    `id` TEXT NOT NULL,
                    `taskId` TEXT,
                    `conversationId` TEXT,
                    `toolName` TEXT NOT NULL,
                    `riskLevel` TEXT NOT NULL,
                    `argumentsJson` TEXT NOT NULL,
                    `summaryPtBr` TEXT NOT NULL,
                    `status` TEXT NOT NULL,
                    `createdAt` INTEGER NOT NULL,
                    `resolvedAt` INTEGER,
                    PRIMARY KEY(`id`)
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_pending_approvals_status_createdAt` ON `pending_approvals` (`status`, `createdAt`)")

            // 7. Histórico versionado de memória (deduplicação/compactação sem exclusão automática)
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `memory_history` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `memoryId` INTEGER NOT NULL,
                    `globalId` TEXT NOT NULL,
                    `version` INTEGER NOT NULL,
                    `title` TEXT NOT NULL,
                    `content` TEXT NOT NULL,
                    `scope` TEXT NOT NULL,
                    `changeReason` TEXT NOT NULL,
                    `createdAt` INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_memory_history_memoryId_version` ON `memory_history` (`memoryId`, `version`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_memory_history_globalId` ON `memory_history` (`globalId`)")

            // 8. Conflitos de sincronização aguardando resolução explícita
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `memory_conflicts` (
                    `globalId` TEXT NOT NULL,
                    `localMemoryId` INTEGER NOT NULL,
                    `localTitle` TEXT NOT NULL,
                    `localContent` TEXT NOT NULL,
                    `remoteTitle` TEXT NOT NULL,
                    `remoteContent` TEXT NOT NULL,
                    `remoteCategory` TEXT NOT NULL,
                    `remoteScope` TEXT NOT NULL,
                    `remoteTags` TEXT NOT NULL,
                    `remoteImportance` INTEGER NOT NULL,
                    `remoteVersion` INTEGER NOT NULL,
                    `remoteUpdatedAt` INTEGER NOT NULL,
                    `detectedAt` INTEGER NOT NULL,
                    PRIMARY KEY(`globalId`)
                )
                """.trimIndent(),
            )

            // 9. Permissões SAF persistidas
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `saf_grants` (
                    `uri` TEXT NOT NULL,
                    `displayName` TEXT NOT NULL,
                    `canRead` INTEGER NOT NULL,
                    `canWrite` INTEGER NOT NULL,
                    `grantedAt` INTEGER NOT NULL,
                    PRIMARY KEY(`uri`)
                )
                """.trimIndent(),
            )
        }
    }

    val MIGRATION_3_4: Migration = object : Migration(3, 4) {
        override fun migrate(db: SupportSQLiteDatabase) {
            // 1. Campos de integridade, expiração e resumo em pending_approvals
            db.execSQL("ALTER TABLE `pending_approvals` ADD COLUMN `argsHash` TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE `pending_approvals` ADD COLUMN `expiresAt` INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE `pending_approvals` ADD COLUMN `executionSummary` TEXT NOT NULL DEFAULT ''")

            // 2. Tombstones de exclusão para sincronização E2EE
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `sync_tombstones` (
                    `globalId` TEXT NOT NULL,
                    `memoryVersion` INTEGER NOT NULL,
                    `deletedAt` INTEGER NOT NULL,
                    `syncState` TEXT NOT NULL,
                    PRIMARY KEY(`globalId`)
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_sync_tombstones_syncState_deletedAt` ON `sync_tombstones` (`syncState`, `deletedAt`)",
            )

            // 3. Índice local de documentos com chunks e FTS4
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `document_sources` (
                    `documentUri` TEXT NOT NULL,
                    `treeUri` TEXT NOT NULL,
                    `displayName` TEXT NOT NULL,
                    `formatLabel` TEXT NOT NULL,
                    `sizeBytes` INTEGER NOT NULL,
                    `contentSha256` TEXT NOT NULL,
                    `totalChunks` INTEGER NOT NULL,
                    `ocrApplied` INTEGER NOT NULL,
                    `indexedAt` INTEGER NOT NULL,
                    `updatedAt` INTEGER NOT NULL,
                    PRIMARY KEY(`documentUri`)
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_document_sources_treeUri_updatedAt` ON `document_sources` (`treeUri`, `updatedAt`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_document_sources_contentSha256` ON `document_sources` (`contentSha256`)",
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `document_chunks` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `documentUri` TEXT NOT NULL,
                    `documentName` TEXT NOT NULL,
                    `chunkIndex` INTEGER NOT NULL,
                    `citationLabel` TEXT NOT NULL,
                    `content` TEXT NOT NULL,
                    `createdAt` INTEGER NOT NULL,
                    FOREIGN KEY(`documentUri`) REFERENCES `document_sources`(`documentUri`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_document_chunks_documentUri_chunkIndex` ON `document_chunks` (`documentUri`, `chunkIndex`)",
            )

            db.execSQL(
                "CREATE VIRTUAL TABLE IF NOT EXISTS `document_chunks_fts` USING FTS4(`documentName` TEXT NOT NULL, `citationLabel` TEXT NOT NULL, `content` TEXT NOT NULL, tokenize=unicode61, content=`document_chunks`)",
            )
            db.execSQL(
                "CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_document_chunks_fts_BEFORE_UPDATE BEFORE UPDATE ON `document_chunks` BEGIN DELETE FROM `document_chunks_fts` WHERE `docid`=OLD.`rowid`; END",
            )
            db.execSQL(
                "CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_document_chunks_fts_BEFORE_DELETE BEFORE DELETE ON `document_chunks` BEGIN DELETE FROM `document_chunks_fts` WHERE `docid`=OLD.`rowid`; END",
            )
            db.execSQL(
                "CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_document_chunks_fts_AFTER_UPDATE AFTER UPDATE ON `document_chunks` BEGIN INSERT INTO `document_chunks_fts`(`docid`, `documentName`, `citationLabel`, `content`) VALUES (NEW.`rowid`, NEW.`documentName`, NEW.`citationLabel`, NEW.`content`); END",
            )
            db.execSQL(
                "CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_document_chunks_fts_AFTER_INSERT AFTER INSERT ON `document_chunks` BEGIN INSERT INTO `document_chunks_fts`(`docid`, `documentName`, `citationLabel`, `content`) VALUES (NEW.`rowid`, NEW.`documentName`, NEW.`citationLabel`, NEW.`content`); END",
            )
        }
    }

    val ALL_MIGRATIONS: Array<Migration> = arrayOf(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
}
