package com.gemform.qing.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import com.gemform.qing.model.AiModelEntity
import com.gemform.qing.model.Cover
import com.gemform.qing.model.Playlist
import com.gemform.qing.model.PlaylistSong
import com.gemform.qing.model.Song

@Database(
    entities = [Song::class, Playlist::class, PlaylistSong::class, Cover::class, AiModelEntity::class],
    version = 1,
    exportSchema = false
)
abstract class MusicDatabase : RoomDatabase() {

    abstract fun songDao(): SongDao
    abstract fun playlistDao(): PlaylistDao
    abstract fun coverDao(): CoverDao
    abstract fun aiModelDao(): AiModelDao

    companion object {
        @Volatile
        private var INSTANCE: MusicDatabase? = null

        fun getDatabase(context: Context): MusicDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    MusicDatabase::class.java,
                    "music_database"
                )
                    // 仅降级时允许破坏性迁移（正常 APK 升级不会降级）。
                    // 不要用 fallbackToDestructiveMigration()：未来漏写 Migration 时
                    // 它会静默清空用户数据；保留缺失时 Room 直接抛异常，问题立刻暴露
                    .fallbackToDestructiveMigrationOnDowngrade()
                    .build()
                INSTANCE = instance
                instance
            }
        }
    }
}