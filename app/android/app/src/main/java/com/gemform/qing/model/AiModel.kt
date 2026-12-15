package com.gemform.qing.model

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * AI 模型缓存实体。
 * 同一 (providerId, modelId) 只保留一条：唯一索引 + INSERT OR REPLACE。
 * isCustom=true 为用户手动添加，重新查询时不会被覆盖。
 */
@Entity(
    tableName = "ai_models",
    indices = [Index(value = ["providerId", "modelId"], unique = true)]
)
data class AiModelEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val providerId: String,
    val modelId: String,
    val displayName: String,
    val isCustom: Boolean = false,
    val createdAt: Long = 0L
)
