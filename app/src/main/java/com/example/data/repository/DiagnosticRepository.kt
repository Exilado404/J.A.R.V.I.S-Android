package com.example.data.repository

import com.example.data.local.dao.DiagnosticLogDao
import com.example.data.local.entity.DiagnosticLogEntity
import com.example.data.local.entity.LogLevel
import kotlinx.coroutines.flow.Flow

class DiagnosticRepository(
    private val diagnosticLogDao: DiagnosticLogDao,
) {
    fun observeRecentLogs(limit: Int = 50): Flow<List<DiagnosticLogEntity>> =
        diagnosticLogDao.observeRecent(limit)

    fun observeRecentErrors(limit: Int = 20): Flow<List<DiagnosticLogEntity>> =
        diagnosticLogDao.observeRecentErrors(limit)

    suspend fun record(
        level: LogLevel,
        component: String,
        message: String,
        errorCode: String? = null,
    ) {
        diagnosticLogDao.insert(
            DiagnosticLogEntity(
                level = level,
                component = component,
                errorCode = errorCode,
                message = message,
                createdAt = System.currentTimeMillis(),
            ),
        )
    }

    suspend fun countLogs(): Int = diagnosticLogDao.countAll()

    suspend fun clearAll() {
        diagnosticLogDao.clearAll()
    }
}
