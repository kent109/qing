package com.gemform.qing.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.gemform.qing.model.AiModelEntity
import kotlinx.coroutines.flow.Flow

/**
 * AI 模型缓存 DAO。
 * 查询走 Flow（Room 自动在后台线程发射），写入走 suspend（调用方在 IO 线程执行）。
 *
 * 注意：Room 2.5.1 + KSP 对无返回类型的 suspend 方法（编译为 void）会抛
 * "unexpected jvm signature V"，因此所有 suspend 方法必须显式声明返回类型。
 */
@Dao
interface AiModelDao {

    @Query("SELECT * FROM ai_models WHERE providerId = :providerId ORDER BY isCustom DESC, displayName ASC")
    fun getByProvider(providerId: String): Flow<List<AiModelEntity>>

    @Query("SELECT modelId FROM ai_models WHERE providerId = :providerId")
    suspend fun getModelIds(providerId: String): List<String>

    @Query("SELECT * FROM ai_models WHERE providerId = :providerId AND modelId = :modelId LIMIT 1")
    suspend fun find(providerId: String, modelId: String): AiModelEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(models: List<AiModelEntity>): List<Long>

    /** 删除该厂商全部非自定义记录（保留用户手动添加的 isCustom=true 项） */
    @Query("DELETE FROM ai_models WHERE providerId = :providerId AND isCustom = 0")
    suspend fun deleteNonCustomByProvider(providerId: String): Int

    /** 按主键 id 删除单条模型记录 */
    @Query("DELETE FROM ai_models WHERE id = :id")
    suspend fun deleteById(id: Long): Int
}
