package com.gemform.qing.activity

import com.gemform.qing.R
import android.content.DialogInterface
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.gemform.qing.model.Song
import com.gemform.qing.service.MusicService
import com.gemform.qing.ui.SongMultiChoiceFragment
import com.gemform.qing.util.PlaylistHelper
import com.gemform.qing.util.ScrollToTopHelper
import com.gemform.qing.viewmodel.MusicViewModel
import com.gemform.qing.viewmodel.PlaylistViewModel
import kotlinx.coroutines.launch
import com.gemform.qing.ui.player.BottomPlayerController

open class SongMultiChoiceBaseActivity : BaseActivity(),
    SongMultiChoiceFragment.OnMultiChoiceActionListener {

    // 服务绑定
    protected var musicService: MusicService? = null
    private var songMultiChoiceFragment: SongMultiChoiceFragment? = null

    protected var playlistId: Long = -1L
    protected var multiChoiceView: View? = null

    protected lateinit var viewModel: MusicViewModel
    protected lateinit var playlistViewModel: PlaylistViewModel
    protected lateinit var bottomPlayerController: BottomPlayerController

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (songMultiChoiceFragment != null) {
            outState.putInt("SongMultiChoiceFragment", 1)
        }
    }

    protected fun handleRecreate(savedInstanceState: Bundle?) {
        if (savedInstanceState != null && savedInstanceState.getInt("SongMultiChoiceFragment") == 1) {
            bottomPlayerController.hide()
        }
    }

    override fun onDeleteSelected(playlistId: Long, selectedSongIds: Set<Long>) {
        showDeleteConfirmDialog(playlistId, selectedSongIds)
    }

    /** 多选面板是否正覆盖列表：期间禁用长按拖动排序，避免与多选勾选互相干扰 */
    protected fun isMultiChoiceActive(): Boolean = songMultiChoiceFragment != null

    private fun updateServiceSongList() {
        // 当前播放来源不是 f0 时，不覆盖播放列表
        val currentSong = musicService?.currentSong?.value
        if (currentSong != null && musicService?.isPlayingFromSongs() == false) return

        val sortedSongs = viewModel.getSortedFullSongs()
        if (sortedSongs.isEmpty()) return

        val currentIndex = if (currentSong != null) {
            sortedSongs.indexOfFirst { it.id == currentSong.id }.takeIf { it != -1 } ?: 0
        } else {
            0
        }
        musicService?.setSongList(sortedSongs, currentIndex)
    }

    private fun showDeleteConfirmDialog(playlistId: Long, selectedSongIds: Set<Long>) {
        val title = getString(R.string.delete_songs_title)
        val message = getString(R.string.delete_songs_message)

        val dangerColor = this.getColor(R.color.danger_text)
        val secondaryColor = this.getColor(R.color.secondary)
        val dialog = AlertDialog.Builder(this).setTitle(title).setMessage(message)
            .setPositiveButton(getString(R.string.delete)) { _, _ ->
                // 通过回调通知外部处理删除
                handleDeleteSelected(playlistId, selectedSongIds)
                Toast.makeText(this, getString(R.string.deleted_from_list), Toast.LENGTH_SHORT).show()
            }.setNegativeButton(getString(R.string.cancel), null).show()
        // 设置删除按钮文字颜色为危险操作红（danger_text），取消按钮为 secondary 色
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setTextColor(dangerColor)
        dialog.getButton(DialogInterface.BUTTON_NEGATIVE).setTextColor(secondaryColor)
    }

    private fun handleDeleteSelected(playlistId: Long, selectedSongIds: Set<Long>) {
        lifecycleScope.launch {
            val clone = selectedSongIds.toMutableSet()
            for (songId in clone) {
                // 从当前歌单移除该歌曲；ViewModel reload 后列表自动刷新
                viewModel.removeSongFromPlaylist(playlistId, songId)
            }
            updateServiceSongList()
            setResult(RESULT_OK)
        }
        dismissMultiChoiceFragment()
    }

    private fun dismissMultiChoiceFragment() {
        if (songMultiChoiceFragment == null) {
            songMultiChoiceFragment =
                supportFragmentManager.findFragmentByTag("SMCF") as SongMultiChoiceFragment?
        }

        if (songMultiChoiceFragment == null) {
            return
        }
        supportFragmentManager.beginTransaction().remove(songMultiChoiceFragment!!).commitNow()
        bottomPlayerController.show()
        songMultiChoiceFragment = null
    }

    override fun onAddToPlaylist(selectedSongIds: Set<Long>) {
        PlaylistHelper.addToPlaylist(selectedSongIds, this, viewModel, musicService)
    }

    override fun onCancel() {
        dismissSongMultiChoiceFragment()
    }

    override fun dispatchTouchEvent(ev: MotionEvent?): Boolean {
        if (ev?.action == MotionEvent.ACTION_UP) {
            if (songMultiChoiceFragment != null) {
                ScrollToTopHelper.scrollToTop(
                    songMultiChoiceFragment!!.getClickView(), ev
                ) { songMultiChoiceFragment!!.scrollToTop() }
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    protected fun setupBackPressHandler() {
        onBackPressedDispatcher.addCallback(
            this, object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (songMultiChoiceFragment != null) {
                        dismissSongMultiChoiceFragment()
                    } else {
                        // 非多选模式，执行默认返回行为
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                        isEnabled = true
                    }
                }
            })
    }

    protected fun showSongMultiChoiceFragment(fragmentType: Int, songList: List<Song>) {
        bottomPlayerController.hide()
        setupSongMultiChoiceFragment(fragmentType, songList)
        supportFragmentManager.beginTransaction()
            .replace(R.id.multiChoiceFragmentContainer, songMultiChoiceFragment!!, "SMCF")
            .commitNow()
    }

    private fun setupSongMultiChoiceFragment(fragmentType: Int, songList: List<Song>) {
        songMultiChoiceFragment = SongMultiChoiceFragment()
        val args = Bundle()
        args.putInt("type", fragmentType)
        args.putParcelableArrayList("list", ArrayList(songList))
        args.putLong("playlistId", playlistId)
        songMultiChoiceFragment?.arguments = args
    }

    private fun dismissSongMultiChoiceFragment() {
        if (songMultiChoiceFragment == null) {
            songMultiChoiceFragment =
                supportFragmentManager.findFragmentByTag("SMCF") as SongMultiChoiceFragment?
        }

        if (songMultiChoiceFragment == null) {
            return
        }
        supportFragmentManager.beginTransaction().remove(songMultiChoiceFragment!!).commitNow()
        bottomPlayerController.show()
        songMultiChoiceFragment = null
    }
}

