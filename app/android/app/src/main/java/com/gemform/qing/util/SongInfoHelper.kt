package com.gemform.qing.util

import com.gemform.qing.R
import aman.taglib.TagLib
import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.LayoutInflater
import android.view.View
import android.view.Window
import android.view.inputmethod.InputMethodManager
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.gemform.qing.databinding.DialogSongInfo2Binding
import com.gemform.qing.databinding.ItemSongInfoBinding
import com.gemform.qing.model.Song
import com.gemform.qing.util.AudioTagEditor
import com.gemform.qing.util.LogWriter
import com.gemform.qing.util.ScreenCornerUtil
import com.gemform.qing.util.ViewUtil
import java.io.File
import java.util.Locale
import com.gemform.qing.activity.GenreSelectActivity
import com.gemform.qing.activity.ThemeSettingActivity

/**
 * 歌曲信息对话框帮助类
 * 负责显示歌曲详细信息、分享和删除功能
 */
class SongInfoHelper(private val context: Context) {

    companion object {
        private const val TAG = "SongInfoHelper"
    }

    private val audioTagEditor = AudioTagEditor(context)

    // 待重试的弹窗 binding 引用，重试成功后用于更新 UI
    private var pendingDialogBinding: DialogSongInfo2Binding? = null
    private var pendingArtistItemBinding: ItemSongInfoBinding? = null
    private var pendingAlbumItemBinding: ItemSongInfoBinding? = null
    private var pendingGenreItemBinding: ItemSongInfoBinding? = null
    private var pendingNewTitle: String? = null
    private var pendingNewArtist: String? = null
    private var pendingNewAlbum: String? = null
    private var pendingNewGenre: String? = null

    /**
     * 设置写入权限回调，委托给 AudioTagEditor
     */
    var writePermissionCallback: AudioTagEditor.WritePermissionCallback?
        get() = audioTagEditor.writePermissionCallback
        set(value) {
            audioTagEditor.writePermissionCallback = value
        }

    /**
     * 显示歌曲信息的 BottomSheetDialog
     * @param showDeleteOption 是否显示"删除"选项。歌手/专辑等聚合视图传 false
     * @param showAddToPlaylist 是否显示"添加到歌单"选项。当前存在歌单时传 true
     */
    fun showSongInfoDialog(
        song: Song,
        showDeleteOption: Boolean = true,
        showAddToPlaylist: Boolean = false
    ) {
        val bottomSheetDialog = BottomSheetDialog(context, R.style.BottomSheetDialogTheme)
        val dialogBinding = DialogSongInfo2Binding.inflate(LayoutInflater.from(context))
        bottomSheetDialog.setContentView(dialogBinding.root)

        // 设置歌曲标题
        dialogBinding.tvSongTitle.text = song.title
        dialogBinding.tvSongTitle.isSelected = true // 激活跑马灯效果

        // 锁定标题区域高度，避免切换编辑状态时布局抖动
        dialogBinding.root.post {
            val titleHeight = dialogBinding.tvSongTitle.height
            if (titleHeight > 0) {
                dialogBinding.etSongTitle.layoutParams.height = titleHeight
            }
            val titleArea = dialogBinding.tvSongTitle.parent as View
            titleArea.minimumHeight = titleArea.height
        }

        // 获取文件大小
        val fileSize = getFileSize(song.path)

        // 格式化时长
        val durationText = formatDuration(song.duration)

        // 音质显示
        val qualityText = getQualityText(song.quality)

        // 文件路径显示：将主存储前缀替换为"主存储卡"
        val pathText = song.path.replaceFirst("^/storage/emulated/0/".toRegex(), context.getString(R.string.main_storage) + "/")

        // 歌手、专辑为可编辑字段，单独保留 binding 引用
        val artistItemBinding = ItemSongInfoBinding.inflate(LayoutInflater.from(context)).apply {
            tvLabel.text = context.getString(R.string.info_artist)
            tvValue.text = song.artist
            root.background = null
            setIconForLabel(ivIcon, R.drawable.ic_artist_s)
        }
        val albumItemBinding = ItemSongInfoBinding.inflate(LayoutInflater.from(context)).apply {
            tvLabel.text = context.getString(R.string.info_album)
            tvValue.text = song.album
            root.background = null
            setIconForLabel(ivIcon, R.drawable.ic_album_s)
        }
        // 流派：初始值以曲库记录为准，缺失时回退到直接读取音频文件的 GENRE 标签
        val initialGenre = resolveInitialGenre(song)
        val genreItemBinding = ItemSongInfoBinding.inflate(LayoutInflater.from(context)).apply {
            tvLabel.text = context.getString(R.string.info_genre)
            tvValue.text = initialGenre
            root.background = null
            setIconForLabel(ivIcon, R.drawable.ic_genre)
        }
        dialogBinding.infoContainer.addView(artistItemBinding.root)
        dialogBinding.infoContainer.addView(albumItemBinding.root)
        dialogBinding.infoContainer.addView(genreItemBinding.root)

        // 其余不可编辑的信息项
        val infoItems = listOf(
            Triple(context.getString(R.string.info_duration), durationText, R.drawable.ic_duration_s),
            Triple(context.getString(R.string.info_quality), qualityText, R.drawable.ic_quality_s),
            Triple(context.getString(R.string.info_file_size), fileSize, R.drawable.ic_filesize_s),
            Triple(context.getString(R.string.info_file_path), pathText, R.drawable.ic_filepath_s)
        )

        infoItems.forEach { (label, value, iconRes) ->
            val itemBinding = ItemSongInfoBinding.inflate(LayoutInflater.from(context))
            itemBinding.tvLabel.text = label
            itemBinding.tvValue.text = value
            if (label == context.getString(R.string.info_file_path)) {
                // 路径长且关键信息在中间：中间截断、放宽到两行
                itemBinding.tvValue.ellipsize = TextUtils.TruncateAt.MIDDLE
                itemBinding.tvValue.maxLines = 2
            }
            itemBinding.root.background = null
            setIconForLabel(itemBinding.ivIcon, iconRes)
            dialogBinding.infoContainer.addView(itemBinding.root)
        }

        // 记录编辑前的原始值
        var originalTitle = song.title
        var originalArtist = song.artist
        var originalAlbum = song.album
        var originalGenre = initialGenre
        // 当前选择的流派（点流派值跳转 GenreSelectActivity 后实时刷新，未点完成不落库）
        var currentGenre = initialGenre

        // 编辑按钮：进入编辑状态
        dialogBinding.btnEdit.setOnClickListener {
            originalTitle = dialogBinding.tvSongTitle.text.toString()
            originalArtist = artistItemBinding.tvValue.text.toString()
            originalAlbum = albumItemBinding.tvValue.text.toString()
            originalGenre = genreItemBinding.tvValue.text.toString()
            currentGenre = originalGenre

            dialogBinding.btnEdit.visibility = View.GONE
            dialogBinding.btnDone.visibility = View.VISIBLE
            dialogBinding.tvSongTitle.visibility = View.GONE
            dialogBinding.etSongTitle.visibility = View.VISIBLE
            dialogBinding.tvTitleAsterisk.visibility = View.VISIBLE
            dialogBinding.etSongTitle.setText(originalTitle)
            artistItemBinding.tvValue.visibility = View.GONE
            artistItemBinding.etValue.visibility = View.VISIBLE
            artistItemBinding.tvAsterisk.visibility = View.VISIBLE
            artistItemBinding.etValue.setText(originalArtist)
            albumItemBinding.tvValue.visibility = View.GONE
            albumItemBinding.etValue.visibility = View.VISIBLE
            albumItemBinding.tvAsterisk.visibility = View.VISIBLE
            albumItemBinding.etValue.setText(originalAlbum)

            // 流派不就地输入：保留 tvValue 展示，编辑态显示星号并允许点击跳转选择页
            genreItemBinding.tvAsterisk.visibility = View.VISIBLE
        }

        // 完成按钮：比较修改并执行
        dialogBinding.btnDone.setOnClickListener {
            val rawTitle = dialogBinding.etSongTitle.text.toString().trim()
            val rawArtist = artistItemBinding.etValue.text.toString().trim()
            val rawAlbum = albumItemBinding.etValue.text.toString().trim()
            // 流派："<unknown>" 等价于空标签（写文件时删除 GENRE）
            val rawGenre = if (currentGenre == "<unknown>") "" else currentGenre

            // 空字符串和 "<unknown>" 视为等价，避免无意义的修改
            fun normalize(v: String) = if (v.isEmpty() || v == "<unknown>") "<unknown>" else v
            val normOrigTitle = normalize(originalTitle)
            val normOrigArtist = normalize(originalArtist)
            val normOrigAlbum = normalize(originalAlbum)
            val normNewTitle = normalize(rawTitle)
            val normNewArtist = normalize(rawArtist)
            val normNewAlbum = normalize(rawAlbum)
            val normOrigGenre = normalize(originalGenre)
            val normNewGenre = normalize(currentGenre)

            // 四个值均未修改（忽略空/<unknown>差异），退出编辑状态且不做任何操作
            if (normNewTitle == normOrigTitle &&
                normNewArtist == normOrigArtist &&
                normNewAlbum == normOrigAlbum &&
                normNewGenre == normOrigGenre
            ) {
                exitEditMode(dialogBinding, artistItemBinding, albumItemBinding, genreItemBinding)
                return@setOnClickListener
            }

            // 展示值：标题为空取文件名（去后缀），歌手/专辑/流派为空取 "<unknown>"
            val fileName = song.path.substringAfterLast('/').substringBeforeLast('.')
            val displayTitle = rawTitle.ifEmpty { fileName }
            val displayArtist = normNewArtist
            val displayAlbum = normNewAlbum
            val displayGenre = normNewGenre

            // 有修改，在后台线程执行标签修改（传原始值，空值由 AudioTagEditor 删除标签）
            Thread {
                val result = audioTagEditor.modifyAudioTags(
                    song, rawTitle, rawArtist, rawAlbum, rawGenre
                )
                Handler(Looper.getMainLooper()).post {
                    when (result) {
                        AudioTagEditor.TagEditResult.SUCCESS -> {
                            // 更新展示值并退出编辑状态
                            dialogBinding.tvSongTitle.text = displayTitle
                            artistItemBinding.tvValue.text = displayArtist
                            albumItemBinding.tvValue.text = displayAlbum
                            genreItemBinding.tvValue.text = displayGenre
                            exitEditMode(
                                dialogBinding,
                                artistItemBinding,
                                albumItemBinding,
                                genreItemBinding
                            )
                            Toast.makeText(
                                context,
                                R.string.tag_edit_success,
                                Toast.LENGTH_SHORT
                            ).show()
                        }

                        AudioTagEditor.TagEditResult.PENDING_PERMISSION -> {
                            // 等待用户授权，保存弹窗引用以便重试后更新 UI
                            pendingDialogBinding = dialogBinding
                            pendingArtistItemBinding = artistItemBinding
                            pendingAlbumItemBinding = albumItemBinding
                            pendingGenreItemBinding = genreItemBinding
                            pendingNewTitle = displayTitle
                            pendingNewArtist = displayArtist
                            pendingNewAlbum = displayAlbum
                            pendingNewGenre = displayGenre
                            // 保持编辑状态不变
                            Toast.makeText(
                                context,
                                R.string.tag_edit_permission_pending,
                                Toast.LENGTH_SHORT
                            ).show()
                        }

                        AudioTagEditor.TagEditResult.FAILURE -> {
                            exitEditMode(
                                dialogBinding,
                                artistItemBinding,
                                albumItemBinding,
                                genreItemBinding
                            )
                            Toast.makeText(
                                context,
                                R.string.tag_edit_failed,
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
            }.start()
        }

        // 点击星号时聚焦对应 EditText，光标置于末尾
        dialogBinding.rlSongTitle.setOnClickListener {
            dialogBinding.etSongTitle.requestFocus()
            dialogBinding.etSongTitle.setSelection(dialogBinding.etSongTitle.text.length)
            showKeyboard(dialogBinding.etSongTitle)
        }
        artistItemBinding.llInfo.setOnClickListener {
            artistItemBinding.etValue.requestFocus()
            artistItemBinding.etValue.setSelection(artistItemBinding.etValue.text.length)
            showKeyboard(artistItemBinding.etValue)
        }
        albumItemBinding.llInfo.setOnClickListener {
            albumItemBinding.etValue.requestFocus()
            albumItemBinding.etValue.setSelection(albumItemBinding.etValue.text.length)
            showKeyboard(albumItemBinding.etValue)
        }

        artistItemBinding.tvAsterisk.setOnClickListener {
            artistItemBinding.etValue.requestFocus()
            artistItemBinding.etValue.setSelection(artistItemBinding.etValue.text.length)
            showKeyboard(artistItemBinding.etValue)
        }
        albumItemBinding.tvAsterisk.setOnClickListener {
            albumItemBinding.etValue.requestFocus()
            albumItemBinding.etValue.setSelection(albumItemBinding.etValue.text.length)
            showKeyboard(albumItemBinding.etValue)
        }

        // 流派：编辑态下点击值或星号跳转选择页；选择后实时刷新展示值（点完成才落库）
        val openGenrePicker = {
            GenreSelectActivity.onGenreSelected = { picked ->
                currentGenre = picked
                genreItemBinding.tvValue.text = picked
            }
            context.startActivity(
                Intent(context, GenreSelectActivity::class.java)
                    .putExtra(GenreSelectActivity.EXTRA_CURRENT_GENRE, currentGenre)
            )
        }
        genreItemBinding.llInfo.setOnClickListener {
            if (genreItemBinding.tvAsterisk.visibility == View.VISIBLE) openGenrePicker()
        }
        genreItemBinding.tvAsterisk.setOnClickListener {
            if (genreItemBinding.tvAsterisk.visibility == View.VISIBLE) openGenrePicker()
        }

        // 增大点击区域
        val expandPx = (48 * context.resources.displayMetrics.density).toInt()
        ViewUtil.expandTouchTarget(dialogBinding.rlSongTitle, expandPx)
        ViewUtil.expandTouchTarget(artistItemBinding.llInfo, expandPx)
        ViewUtil.expandTouchTarget(albumItemBinding.llInfo, expandPx)
        ViewUtil.expandTouchTarget(genreItemBinding.llInfo, expandPx)

        // 添加到歌单（在"文件路径"后面，"分享本地文件"前面，仅当存在歌单时显示）
        if (showAddToPlaylist) {
            addClickableItem(
                dialogBinding.infoContainer,
                context.getString(R.string.info_add_to_playlist),
                R.color.disc_playing_color_4,
                iconRes = R.drawable.ic_add_to_play
            ) {
                bottomSheetDialog.dismiss()
                onAddToPlaylistListener?.onAddToPlaylist(song)
            }
        }

        // 添加可点击的操作项（分享本地文件使用默认颜色）
        addClickableItem(
            dialogBinding.infoContainer,
            context.getString(R.string.info_share_local_file),
            R.color.quality_sq,
            iconRes = R.drawable.ic_share
        ) {
            bottomSheetDialog.dismiss()
            shareLocalFile(song)
        }

        // 删除使用红色（仅在 showDeleteOption 为 true 时显示）
        if (showDeleteOption) {
            addClickableItem(
                dialogBinding.infoContainer,
                context.getString(R.string.delete),
                R.color.danger_text,
                iconRes = R.drawable.ic_delete
            ) {
                bottomSheetDialog.dismiss()
                showDeleteConfirmDialog(song)
            }
        }

        // 设置窗口动画
        bottomSheetDialog.setOnDismissListener {
            // 弹窗关闭时清除流派选择回调，避免引用泄漏
            GenreSelectActivity.onGenreSelected = null
        }
        bottomSheetDialog.show()

        // 用 GradientDrawable 替代 MaterialShapeDrawable，防止拖拽时圆角被动画化为 0
        val designBottomSheet = bottomSheetDialog.findViewById<android.view.ViewGroup>(com.google.android.material.R.id.design_bottom_sheet)
        designBottomSheet?.post {
            // 设置完全展开，下滑时跳过折叠状态直接消失
            val behavior = com.google.android.material.bottomsheet.BottomSheetBehavior.from(designBottomSheet)
            behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
            behavior.isHideable = true
            behavior.skipCollapsed = true

            val cornerRadius =
                ScreenCornerUtil.getCornerRadiusPx(
                    designBottomSheet.context,
                    ScreenCornerUtil.SHEET_FALLBACK_CORNER_DP
                )
            val drawable = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(ThemeSettingActivity.resolveDialogPanelColor(context))
                cornerRadii = floatArrayOf(cornerRadius, cornerRadius, cornerRadius, cornerRadius, 0f, 0f, 0f, 0f)
            }
            designBottomSheet.background = drawable
            designBottomSheet.clipToOutline = true
            designBottomSheet.outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
        }

        val window: Window? = bottomSheetDialog.window
        window?.let {
            val layoutParams = it.attributes
            layoutParams.windowAnimations = R.style.BottomSheetDialogTheme
            it.attributes = layoutParams
        }
    }

    /**
     * 退出编辑状态：隐藏完成按钮与 EditText，恢复编辑按钮与 TextView
     */
    private fun exitEditMode(
        dialogBinding: DialogSongInfo2Binding,
        artistItemBinding: ItemSongInfoBinding,
        albumItemBinding: ItemSongInfoBinding,
        genreItemBinding: ItemSongInfoBinding
    ) {
        hideKeyboard(dialogBinding.etSongTitle)
        hideKeyboard(artistItemBinding.etValue)
        hideKeyboard(albumItemBinding.etValue)
        dialogBinding.btnEdit.visibility = View.VISIBLE
        dialogBinding.btnDone.visibility = View.GONE
        dialogBinding.tvSongTitle.visibility = View.VISIBLE
        dialogBinding.etSongTitle.visibility = View.GONE
        dialogBinding.tvTitleAsterisk.visibility = View.INVISIBLE
        artistItemBinding.tvValue.visibility = View.VISIBLE
        artistItemBinding.etValue.visibility = View.GONE
        artistItemBinding.tvAsterisk.visibility = View.GONE
        albumItemBinding.tvValue.visibility = View.VISIBLE
        albumItemBinding.etValue.visibility = View.GONE
        albumItemBinding.tvAsterisk.visibility = View.GONE
        // 流派：隐藏星号，退出编辑态后点击不再跳转选择页
        genreItemBinding.tvAsterisk.visibility = View.GONE
    }

    /**
     * 隐藏输入法键盘
     */
    private fun hideKeyboard(view: View) {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(view.windowToken, 0)
    }

    /**
     * 显示输入法键盘
     */
    private fun showKeyboard(view: View) {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT)
    }

    /**
     * 在用户授予写入权限后，重试将修改后的临时文件写回原文件
     * @return 是否写入成功
     */
    fun retryPendingWrite(): Boolean {
        val result = audioTagEditor.retryPendingWrite()
        val dlgBinding = pendingDialogBinding
        val artistBinding = pendingArtistItemBinding
        val albumBinding = pendingAlbumItemBinding
        val genreBinding = pendingGenreItemBinding
        val newTitle = pendingNewTitle
        val newArtist = pendingNewArtist
        val newAlbum = pendingNewAlbum
        val newGenre = pendingNewGenre

        // 清除待重试状态
        pendingDialogBinding = null
        pendingArtistItemBinding = null
        pendingAlbumItemBinding = null
        pendingGenreItemBinding = null
        pendingNewTitle = null
        pendingNewArtist = null
        pendingNewAlbum = null
        pendingNewGenre = null

        // 更新弹窗 UI 并退出编辑状态
        Handler(Looper.getMainLooper()).post {
            if (result.success && dlgBinding != null && artistBinding != null && albumBinding != null
                && genreBinding != null
                && newTitle != null && newArtist != null && newAlbum != null && newGenre != null
            ) {
                dlgBinding.tvSongTitle.text = newTitle
                artistBinding.tvValue.text = newArtist
                albumBinding.tvValue.text = newAlbum
                genreBinding.tvValue.text = newGenre
                exitEditMode(dlgBinding, artistBinding, albumBinding, genreBinding)
                Toast.makeText(context, R.string.tag_edit_success, Toast.LENGTH_SHORT).show()
            } else if (!result.success) {
                if (dlgBinding != null && artistBinding != null && albumBinding != null
                    && genreBinding != null
                ) {
                    exitEditMode(dlgBinding, artistBinding, albumBinding, genreBinding)
                }
                Toast.makeText(context, R.string.tag_edit_failed, Toast.LENGTH_SHORT).show()
            }
        }
        return result.success
    }

    /**
     * 清除待重试的写入状态（用户拒绝授权时调用）
     */
    fun clearPendingWrite() {
        audioTagEditor.clearPendingWrite()
    }

    /**
     * 获取文件大小
     */
    private fun getFileSize(path: String): String {
        return try {
            val file = File(path)
            if (file.exists()) {
                val sizeInBytes = file.length()
                when {
                    sizeInBytes >= 1024 * 1024 * 1024 -> String.format(
                        Locale.getDefault(),
                        "%.2f GB",
                        sizeInBytes / (1024.0 * 1024.0 * 1024.0)
                    )

                    sizeInBytes >= 1024 * 1024 -> String.format(
                        Locale.getDefault(),
                        "%.2f MB",
                        sizeInBytes / (1024.0 * 1024.0)
                    )

                    sizeInBytes >= 1024 -> String.format(
                        Locale.getDefault(),
                        "%.2f KB",
                        sizeInBytes / 1024.0
                    )

                    else -> "$sizeInBytes B"
                }
            } else {
                context.getString(R.string.file_size_unknown)
            }
        } catch (e: Exception) {
            e.printStackTrace()
            context.getString(R.string.file_size_unknown)
        }
    }

    /**
     * 格式化时长（毫秒转换为 mm:ss 格式）
     */
    private fun formatDuration(durationMs: Long): String {
        val totalSeconds = durationMs / 1000
        val minutes = totalSeconds / 60
        val seconds = totalSeconds % 60
        return String.format(Locale.getDefault(), "%02d:%02d", minutes, seconds)
    }

    /**
     * 获取音质显示文本
     */
    private fun getQualityText(quality: String): String {
        return when (quality) {
            "SQ" -> context.getString(R.string.quality_sq_full)
            "HQ" -> context.getString(R.string.quality_hq_full)
            "STD" -> context.getString(R.string.quality_std_full)
            "ORD" -> context.getString(R.string.quality_ord_full)
            else -> context.getString(R.string.quality_unk_full)
        }
    }

    /**
     * 解析弹窗初始显示的流派值。
     * 曲库记录已有有效流派时直接使用；否则回退到直接读取音频文件的 GENRE 标签
     * （覆盖播放页传入的、未经重扫的 Song 对象），两者都缺失时返回 "<unknown>"。
     */
    private fun resolveInitialGenre(song: Song): String {
        if (song.genre.isNotBlank() && song.genre != "<unknown>") {
            return song.genre
        }
        return try {
            TagLib.getMetadata(song.path)["GENRE"]?.takeIf { it.isNotBlank() } ?: "<unknown>"
        } catch (e: Exception) {
            LogWriter.writeError(TAG, "读取流派标签失败: ${e.message}", e)
            "<unknown>"
        }
    }

    /**
     * 添加可点击的信息项
     * @param textColor 文字颜色
     * @param iconRes 左侧图标资源 ID，0 表示不显示
     */
    private fun addClickableItem(
        container: android.view.ViewGroup,
        text: String,
        textColor: Int?,
        iconRes: Int = 0,
        onClick: () -> Unit
    ) {
        val itemBinding = ItemSongInfoBinding.inflate(LayoutInflater.from(context))
        itemBinding.tvLabel.visibility = android.view.View.GONE
        itemBinding.tvValue.text = text
        setIconForLabel(itemBinding.ivIcon, iconRes)
        // 设置文字大小和样式与 tvLabel 一致
        itemBinding.tvValue.textSize = 16f
        itemBinding.tvValue.setTypeface(
            itemBinding.tvValue.typeface,
            android.graphics.Typeface.BOLD
        )
        // 垂直居中
        itemBinding.tvValue.gravity = android.view.Gravity.CENTER_VERTICAL
        itemBinding.root.gravity = android.view.Gravity.CENTER_VERTICAL
        // 增大可点击项的高度
        val paddingV = (10 * context.resources.displayMetrics.density).toInt()
        itemBinding.root.setPadding(
            itemBinding.root.paddingLeft,
            paddingV,
            itemBinding.root.paddingRight,
            paddingV
        )
        if (textColor != null) {
            itemBinding.tvValue.setTextColor(context.getColor(textColor))
        } else {
            itemBinding.tvValue.setTextColor(context.getColor(R.color.onSurfaceVariant))
        }
        itemBinding.root.setOnClickListener { onClick() }
        container.addView(itemBinding.root)
    }

    /**
     * 为 item 左侧图标设置对应 drawable，resId 为 0 则隐藏
     */
    private fun setIconForLabel(icon: android.widget.ImageView, resId: Int) {
        if (resId != 0) {
            icon.setImageResource(resId)
            icon.visibility = View.VISIBLE
        } else {
            icon.visibility = View.GONE
        }
    }

    /**
     * 分享本地文件
     */
    private fun shareLocalFile(song: Song) {
        try {
            val file = File(song.path)
            if (!file.exists()) {
                Toast.makeText(context, R.string.file_not_found, Toast.LENGTH_SHORT).show()
                return
            }

            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )

            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "audio/*"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }

            context.startActivity(Intent.createChooser(shareIntent, context.getString(R.string.share_song)))
        } catch (e: Exception) {
            LogWriter.writeError(TAG, "分享文件失败: ${e.message}", e)
            Toast.makeText(context, R.string.share_failed, Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * 显示删除确认对话框
     */
    private fun showDeleteConfirmDialog(song: Song) {
        val dangerColor = context.getColor(R.color.danger_text)
        val secondaryColor = context.getColor(R.color.secondary)
        val dialog = AlertDialog.Builder(context)
            .setTitle(context.getString(R.string.delete_song_title))
            .setMessage(context.getString(R.string.delete_song_message, song.title))
            .setPositiveButton(context.getString(R.string.delete)) { _, _ ->
                // 通过回调通知外部处理删除
                onDeleteListener?.onDelete(song)
                Toast.makeText(context, R.string.deleted_from_list, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(context.getString(R.string.cancel), null)
            .show()
        // 设置删除按钮文字颜色为危险操作红（danger_text），取消按钮为 secondary 色
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setTextColor(dangerColor)
        dialog.getButton(android.content.DialogInterface.BUTTON_NEGATIVE).setTextColor(secondaryColor)
        // 正文压小一档：appcompat 把 message 写死成 16sp，那个 TextView 在库布局里，只能按 id 取
        dialog.findViewById<TextView>(android.R.id.message)
            ?.setTextAppearance(R.style.TextAppearance_Qing_Dialog_Message)
    }

    /**
     * 删除回调接口
     */
    interface OnDeleteListener {
        fun onDelete(song: Song)
    }

    var onDeleteListener: OnDeleteListener? = null

    /**
     * 添加到歌单回调接口
     */
    interface OnAddToPlaylistListener {
        fun onAddToPlaylist(song: Song)
    }

    var onAddToPlaylistListener: OnAddToPlaylistListener? = null
}

