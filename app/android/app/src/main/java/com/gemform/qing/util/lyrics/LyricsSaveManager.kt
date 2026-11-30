package com.gemform.qing.util.lyrics

import com.gemform.qing.util.LogWriter
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import java.nio.charset.Charset

/**
 * 歌词保存工具类（SAF 实现）
 *
 * 保存目录：Download/Qing/Lyrics/
 * 使用 SAF 树 URI 授权。用户通过系统文件选择器授权 Download/Qing 目录后，
 * 通过 DocumentFile API 在树内创建 Lyrics 子目录和文件。
 *
 * 注意：树 URI 直接指向 Qing 目录（用户需在 Download 下创建 Qing 并选择它）。
 *
 * 关键约束：
 * - 必须通过 DocumentFile 在树内操作，不能直接拼接文档 URI，
 * - 否则 ExternalStorageProvider 会要求系统级 MANAGE_DOCUMENTS 权限，导致 SecurityException。
 */
object LyricsSaveManager {

    private const val LYRICS_DIR = "Lyrics"
    private const val QING_DIR = "Qing"
    private const val PREFS_NAME = "lyrics_save_prefs"
    private const val KEY_TREE_URI = "tree_uri"

    /**
     * 构建 SAF 选择器的初始 URI，定位到 Download/Qing 目录。
     * 如果目录不存在，会先通过 MediaStore API 预创建。
     */
    fun getInitialUri(context: Context): Uri {
        ensureQingDirExists(context)
        return DocumentsContract.buildDocumentUri(
            "com.android.externalstorage.documents",
            "primary:Download/Qing"
        )
    }

    /**
     * 使用 MediaStore API 预创建 Download/Qing 目录
     *
     * 通过插入一个临时文件到 Download/Qing/ 路径，系统会自动创建目录结构。
     * 创建成功后删除临时文件，目录会保留。
     *
     * @return 是否成功创建（目录已存在也视为成功）
     */
    fun ensureQingDirExists(context: Context): Boolean {
        return try {
            val downloadDir = Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS
            )
            val qingDir = java.io.File(downloadDir, QING_DIR)
            if (qingDir.exists() && qingDir.isDirectory) {
                Log.d("LyricsSave", "Download/Qing 目录已存在")
                return true
            }

            // 使用 MediaStore 创建临时文件以触发目录创建
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, ".qing_temp")
                put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
                put(MediaStore.Downloads.RELATIVE_PATH, "Download/$QING_DIR/")
            }

            val uri = context.contentResolver.insert(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                values
            )

            if (uri != null) {
                // 删除临时文件，目录会保留
                context.contentResolver.delete(uri, null, null)
                Log.d("LyricsSave", "已创建 Download/Qing 目录")
                true
            } else {
                Log.e("LyricsSave", "MediaStore 插入失败")
                false
            }
        } catch (e: Throwable) {
            LogWriter.writeError("LyricsSave", "创建 Download/Qing 目录失败: ${e.message}", e)
            false
        }
    }

    /**
     * 保存用户授权的树 URI 并获取持久权限。
     */
    fun saveTreeUri(context: Context, treeUri: Uri) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            ?.edit { putString(KEY_TREE_URI, treeUri.toString()) }
            ?: LogWriter.writeError("LyricsSave", "getSharedPreferences 返回 null", null)
        try {
            context.contentResolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        } catch (e: Throwable) {
            LogWriter.writeError("LyricsSave", "获取持久权限失败: ${e.message}", e)
        }
    }

    /**
     * 读取已保存的树 URI。
     */
    fun getSavedTreeUri(context: Context): Uri? {
        val str = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            ?.getString(KEY_TREE_URI, null) ?: return null
        return try {
            str.toUri()
        } catch (e: Throwable) {
            e.printStackTrace()
            null
        }
    }

    /**
     * 检查是否已保存树 URI（不检查权限）。
     */
    fun hasSavedTreeUri(context: Context): Boolean {
        return getSavedTreeUri(context) != null
    }

    /**
     * 检查已保存的树 URI 是否仍持有有效的读写权限。
     */
    fun isTreePermissionValid(context: Context): Boolean {
        return try {
            val uri = getSavedTreeUri(context) ?: return false
            context.contentResolver.persistedUriPermissions.any {
                it.uri == uri && it.isReadPermission && it.isWritePermission
            }
        } catch (e: Throwable) {
            e.printStackTrace()
            false
        }
    }

    /**
     * 确认 Lyrics 目录存在，不存在则创建。
     * 树 URI 指向 Qing 目录，直接在其下创建 Lyrics。
     *
     * @return 目录存在且可用返回 true，创建失败返回 false
     */
    fun ensureSaveDirExists(context: Context): Boolean {
        return try {
            val treeUri = getSavedTreeUri(context) ?: return false
            val root = DocumentFile.fromTreeUri(context, treeUri) ?: return false
            // 树根就是 Qing 目录，直接在其下查找/创建 Lyrics
            val lyrics = root.findFile(LYRICS_DIR)
                ?: root.createDirectory(LYRICS_DIR) ?: return false
            Log.d("LyricsSave", "lyrics.isDirectory=${lyrics.isDirectory}")
            lyrics.isDirectory
        } catch (e: Throwable) {
            Log.e("LyricsSave", "创建保存目录失败: ${e.message}")
            LogWriter.writeError("LyricsSave", "创建保存目录失败: ${e.message}", e)
            false
        }
    }

    /**
     * 从 Lyrics 目录读取歌词内容。
     *
     * @param fileName 文件名，如 "Artist - Title.lrc"
     * @return 文件内容；不存在或读取失败返回 null
     */
    fun readLrcFile(context: Context, fileName: String): String? {
        return try {
            val treeUri = getSavedTreeUri(context) ?: return null
            val root = DocumentFile.fromTreeUri(context, treeUri) ?: return null
            val dir = root.findFile(LYRICS_DIR) ?: return null
            val file = dir.findFile(fileName) ?: return null
            context.contentResolver.openInputStream(file.uri)?.use { input ->
                input.readBytes().toString(Charset.forName("UTF-8"))
            }
        } catch (e: Throwable) {
            LogWriter.writeError("LyricsSave", "读取保存失败: ${e.message}", e)
            null
        }
    }

    /**
     * 检查 Lyrics 目录中是否存在指定歌词文件。
     */
    fun lrcFileExists(context: Context, fileName: String): Boolean {
        return try {
            val treeUri = getSavedTreeUri(context) ?: return false
            val root = DocumentFile.fromTreeUri(context, treeUri) ?: return false
            val dir = root.findFile(LYRICS_DIR) ?: return false
            dir.findFile(fileName) != null
        } catch (e: Throwable) {
            e.printStackTrace()
            false
        }
    }

    /**
     * 将歌词内容写入 Lyrics 目录。
     *
     * @param context Android 上下文
     *
     *
     * @param fileName 文件名，如 "Artist - Title.lrc"
     * @param content 歌词文本内容
     * @return 是否写入成功
     */
    fun writeLrcFile(context: Context, fileName: String, content: String): Boolean {
        return try {
            val treeUri = getSavedTreeUri(context) ?: return false
            val root = DocumentFile.fromTreeUri(context, treeUri) ?: return false
            val dir = root.findFile(LYRICS_DIR) ?: return false
            // 删除同名旧文件（覆盖写入）
            dir.findFile(fileName)?.delete()
            // 在树内创建文件（使用 application/octet-stream 避免 ExternalStorageProvider 为 text/plain 追加 .txt 后缀）
            val file = dir.createFile("application/octet-stream", fileName) ?: return false
            // 通过 ContentResolver 写入内容
            context.contentResolver.openOutputStream(file.uri)?.use { out ->
                out.write(content.toByteArray(Charset.forName("UTF-8")))
            } ?: return false
            true
        } catch (e: Throwable) {
            LogWriter.writeError("LyricsSave", "写入保存失败: ${e.message}", e)
            false
        }
    }

    /**
     * 从 Lyrics 目录删除歌词文件。
     *
     * @param fileName 文件名，如 "Artist - Title.lrc"
     * @return 文件存在且删除成功返回 true；文件不存在或删除失败返回 false
     */
    fun deleteLrcFile(context: Context, fileName: String): Boolean {
        return try {
            val treeUri = getSavedTreeUri(context) ?: return false
            val root = DocumentFile.fromTreeUri(context, treeUri) ?: return false
            val dir = root.findFile(LYRICS_DIR) ?: return false
            dir.findFile(fileName)?.delete() ?: false
        } catch (e: Throwable) {
            LogWriter.writeError("LyricsSave", "删除歌词文件失败: ${e.message}", e)
            false
        }
    }
}

