package com.example.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "paired_devices",
    indices = [
        Index(value = ["status"]),
    ],
)
data class PairedDeviceEntity(
    @PrimaryKey val deviceId: String,
    val deviceName: String,
    val role: DeviceRole,
    val status: DevicePairingStatus,
    val ed25519PubB64: String,
    val x25519PubB64: String,
    val keyVersion: Int,
    val confirmedEpoch: Int,
    val sasCode: String,
    val isLocalDevice: Boolean,
    val pairedAt: Long,
    val revokedAt: Long?,
    val updatedAt: Long,
)
