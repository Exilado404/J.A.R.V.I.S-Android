package com.example.inference

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Debug
import android.os.PowerManager
import android.os.StatFs
import java.io.File

data class HardwareTelemetrySnapshot(
    val totalRamMb: Long?,
    val availableRamMb: Long?,
    val isLowMemory: Boolean,
    val appPssMb: Double?,
    val appRssMb: Double?,
    val internalFreeBytes: Long?,
    val internalTotalBytes: Long?,
    val thermalStatusLabel: String,
    val supportedAbis: String,
    val deviceModelLabel: String,
)

class HardwareTelemetryCollector(
    private val context: Context,
) {
    fun collect(): HardwareTelemetrySnapshot {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        var totalRamMb: Long? = null
        var availableRamMb: Long? = null
        var isLowMemory = false
        if (am != null) {
            val mi = ActivityManager.MemoryInfo()
            am.getMemoryInfo(mi)
            if (mi.totalMem > 0) totalRamMb = mi.totalMem / (1024L * 1024L)
            if (mi.availMem >= 0) availableRamMb = mi.availMem / (1024L * 1024L)
            isLowMemory = mi.lowMemory
        }

        val pssMb = runCatching {
            val dbg = Debug.MemoryInfo()
            Debug.getMemoryInfo(dbg)
            val kb = dbg.totalPss
            if (kb > 0) kb / 1024.0 else null
        }.getOrNull()

        val rssMb = readProcSelfVmRssMb()

        val statResult = runCatching {
            val stat = StatFs(context.filesDir.absolutePath)
            stat.availableBytes to stat.totalBytes
        }.getOrNull()

        val thermalLabel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            when (pm?.currentThermalStatus) {
                PowerManager.THERMAL_STATUS_NONE -> "Normal (sem estrangulamento)"
                PowerManager.THERMAL_STATUS_LIGHT -> "Aquecimento leve"
                PowerManager.THERMAL_STATUS_MODERATE -> "Aquecimento moderado"
                PowerManager.THERMAL_STATUS_SEVERE -> "Aquecimento severo"
                PowerManager.THERMAL_STATUS_CRITICAL -> "Térmico crítico"
                PowerManager.THERMAL_STATUS_EMERGENCY -> "Emergência térmica"
                PowerManager.THERMAL_STATUS_SHUTDOWN -> "Risco de desligamento"
                else -> "Não medido"
            }
        } else {
            "Não suportado nesta API (${Build.VERSION.SDK_INT})"
        }

        return HardwareTelemetrySnapshot(
            totalRamMb = totalRamMb,
            availableRamMb = availableRamMb,
            isLowMemory = isLowMemory,
            appPssMb = pssMb,
            appRssMb = rssMb,
            internalFreeBytes = statResult?.first,
            internalTotalBytes = statResult?.second,
            thermalStatusLabel = thermalLabel,
            supportedAbis = Build.SUPPORTED_ABIS.joinToString(", ").ifBlank { "Indisponível" },
            deviceModelLabel = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
        )
    }

    /**
     * Orientação heurística não bloqueante de memória para arquivos GGUF com mmap.
     * Distingue claramente tamanho do arquivo mapeado de páginas residentes + cache KV.
     */
    fun buildMemoryAdvisory(fileSizeBytes: Long, contextLength: Int): String {
        val snap = collect()
        val availMb = snap.availableRamMb
        val fileMb = fileSizeBytes / (1024L * 1024L)
        return if (availMb == null) {
            "Memória disponível não reportada pelo sistema. Com mmap ativo, apenas páginas acessadas do arquivo (${fileMb} MB) entram em RAM residente junto ao KV cache ($contextLength tokens)."
        } else if (availMb < 1200 && fileMb > 2200) {
            "Aviso orientativo: RAM livre atual (${availMb} MB) pode causar pressão de paginação para modelo de ${fileMb} MB com mmap + KV cache ($contextLength tokens). Considere fechar outros apps."
        } else {
            "RAM livre atual: ${availMb} MB. Arquivo de ${fileMb} MB mapeado via mmap; uso residente efetivo varia conforme páginas ativas e contexto ($contextLength tokens)."
        }
    }

    private fun readProcSelfVmRssMb(): Double? {
        return runCatching {
            val statusFile = File("/proc/self/status")
            if (!statusFile.exists() || !statusFile.canRead()) return@runCatching null
            val line = statusFile.useLines { lines ->
                lines.firstOrNull { it.startsWith("VmRSS:") }
            } ?: return@runCatching null
            val kb = line.removePrefix("VmRSS:").trim().split(Regex("\\s+")).firstOrNull()?.toLongOrNull()
                ?: return@runCatching null
            kb / 1024.0
        }.getOrNull()
    }
}
