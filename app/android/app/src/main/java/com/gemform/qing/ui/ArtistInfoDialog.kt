package com.gemform.qing.ui

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.Window
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.gemform.qing.R
import com.gemform.qing.activity.ThemeSettingActivity
import com.gemform.qing.databinding.DialogSongInfoBinding
import com.gemform.qing.databinding.ItemSongInfoBinding
import com.gemform.qing.model.Artist
import com.gemform.qing.util.LogWriter
import com.gemform.qing.util.ScreenCornerUtil
import com.gemform.qing.util.SizeUtil
import java.io.File

/**
 * 歌手信息对话框帮助类
 * 负责显示歌手详细信息、播放歌手歌曲、添加到歌单功能
 */
class ArtistInfoDialog(
    private val context: Context,
    private val artist: Artist,
    private val onAddToPlaylist: () -> Unit,
    private val onPlay: (() -> Unit)? = null,
    private val onEditCover: (() -> Unit)? = null,
    private val onResetCover: (() -> Unit)? = null
) {

    companion object {
        private const val TAG = "ArtistInfoDialog"
    }

    /**
     * 显示歌手信息的 BottomSheetDialog
     */
    fun show() {
        val bottomSheetDialog = BottomSheetDialog(context, R.style.BottomSheetDialogTheme)
        val dialogBinding = DialogSongInfoBinding.inflate(LayoutInflater.from(context))
        bottomSheetDialog.setContentView(dialogBinding.root)

        dialogBinding.apply {
            tvSongTitle.text = context.getString(R.string.artist_info)
            tvSongTitle.isSelected = true

            val fileSize = calculateTotalFileSize(artist.songList)
            val songCount = artist.songCount

            val infoItems = listOf(
                Triple(context.getString(R.string.info_artist), artist.name, R.drawable.ic_artist_s),
                Triple(context.getString(R.string.info_count), context.resources.getQuantityString(R.plurals.song_count, songCount, songCount), R.drawable.ic_count_s),
                Triple(context.getString(R.string.info_file_size), fileSize, R.drawable.ic_filesize_s)
            )

            infoItems.forEach { (label, value, iconRes) ->
                val itemBinding = ItemSongInfoBinding.inflate(LayoutInflater.from(context))
                itemBinding.tvLabel.text = label
                itemBinding.tvValue.text = value
                itemBinding.root.background = null
                setIconForLabel(itemBinding.ivIcon, iconRes)
                infoContainer.addView(itemBinding.root)
            }

            if (onPlay != null) {
                addClickableItem(
                    infoContainer, context.getString(R.string.info_play), R.color.blue_500, R.drawable.ic_play2
                ) {
                    bottomSheetDialog.dismiss()
                    onPlay()
                }
            }

            addClickableItem(
                infoContainer, context.getString(R.string.info_add_to_playlist), R.color.disc_playing_color_4, R.drawable.ic_add_to_play
            ) {
                bottomSheetDialog.dismiss()
                onAddToPlaylist()
            }

            if (onEditCover != null) {
                addClickableItem(
                    infoContainer, context.getString(R.string.info_edit_avatar), R.color.disc_playing_color_2, R.drawable.ic_edit2
                ) {
                    bottomSheetDialog.dismiss()
                    onEditCover()
                }
            }

            // 仅当前为自定义图片时才提供「默认头像」
            if (onResetCover != null && artist.coverPath.isNotEmpty()) {
                addClickableItem(
                    infoContainer, context.getString(R.string.info_default_avatar), R.color.primary, R.drawable.ic_reset
                ) {
                    bottomSheetDialog.dismiss()
                    onResetCover()
                }
            }
        }

        bottomSheetDialog.show()

        val designBottomSheet = bottomSheetDialog.findViewById<android.view.ViewGroup>(
            com.google.android.material.R.id.design_bottom_sheet
        )
        designBottomSheet?.post {
            val behavior =
                com.google.android.material.bottomsheet.BottomSheetBehavior.from(designBottomSheet)
            behavior.state =
                com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
            behavior.isHideable = true
            behavior.skipCollapsed = true

            val cornerRadius =
                ScreenCornerUtil.getCornerRadiusPx(
                    designBottomSheet.context,
                    ScreenCornerUtil.SHEET_FALLBACK_CORNER_DP
                )
            val drawable = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                setColor(ThemeSettingActivity.resolveDialogPanelColor(context))
                cornerRadii = floatArrayOf(
                    cornerRadius, cornerRadius, cornerRadius, cornerRadius, 0f, 0f, 0f, 0f
                )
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
     * 计算歌手所有歌曲的总文件大小
     */
    private fun calculateTotalFileSize(songs: List<com.gemform.qing.model.Song>): String {
        var totalSize = 0L
        for (song in songs) {
            try {
                val file = File(song.path)
                if (file.exists()) {
                    totalSize += file.length()
                }
            } catch (e: Exception) {
                LogWriter.writeError(TAG, "获取文件大小失败: ${song.path}", e)
            }
        }

        return SizeUtil.formatSize(totalSize)
    }

    /**
     * 添加可点击的操作项
     * @param iconRes 左侧图标资源 ID，0 表示不显示
     */
    private fun addClickableItem(
        container: android.view.ViewGroup, text: String, textColor: Int, iconRes: Int = 0, onClick: () -> Unit
    ) {
        val itemBinding = ItemSongInfoBinding.inflate(LayoutInflater.from(context))
        itemBinding.tvLabel.visibility = android.view.View.GONE
        itemBinding.tvValue.text = text
        setIconForLabel(itemBinding.ivIcon, iconRes)
        itemBinding.tvValue.textSize = 16f
        itemBinding.tvValue.setTypeface(
            itemBinding.tvValue.typeface, android.graphics.Typeface.BOLD
        )
        itemBinding.tvValue.gravity = android.view.Gravity.CENTER_VERTICAL
        itemBinding.root.gravity = android.view.Gravity.CENTER_VERTICAL
        val paddingV = (10 * context.resources.displayMetrics.density).toInt()
        itemBinding.root.setPadding(
            itemBinding.root.paddingLeft, paddingV, itemBinding.root.paddingRight, paddingV
        )
        itemBinding.tvValue.setTextColor(context.getColor(textColor))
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
}
