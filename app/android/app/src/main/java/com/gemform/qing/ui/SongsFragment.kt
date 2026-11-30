package com.gemform.qing.ui

import com.gemform.qing.util.sort.CustomSortStore
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.Observer
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.LinearLayoutManager
import com.gemform.qing.R
import com.gemform.qing.activity.ThemeSettingActivity
import com.gemform.qing.adapter.HeaderSpacerAdapter
import com.gemform.qing.adapter.SongAdapter
import com.gemform.qing.databinding.FragmentSongsBinding
import com.gemform.qing.model.Song
import com.gemform.qing.repository.MusicRepository
import com.gemform.qing.service.MusicService
import com.gemform.qing.util.SongDragReorderHelper
import com.gemform.qing.viewmodel.MusicViewModel
import com.gemform.qing.viewmodel.MusicViewModelFactory
import com.gemform.qing.widget.CustomRadarHeader

/**
 * 歌曲标签页 Fragment，承载歌曲列表、下拉刷新、滚动定位等功能。
 * 通过 SongListHost 接口将歌曲点击/更多操作委托给宿主 Activity。
 */
class SongsFragment : Fragment(), SongAdapter.OnSongClickListener,
    SongAdapter.OnSongMoreClickListener {

    private var _binding: FragmentSongsBinding? = null
    private val binding get() = _binding!!

    private lateinit var viewModel: MusicViewModel
    private lateinit var songAdapter: SongAdapter
    private lateinit var dragHelper: SongDragReorderHelper

    private var host: SongListHost? = null

    // 用于移除观察者
    private var currentSongObserver: Observer<Song?>? = null
    private var isPlayingObserver: Observer<Boolean>? = null
    private var currentPositionObserver: Observer<Int>? = null

    // 扫描相关状态
    private var isScanning = false
    /** 标记正在等待扫描结果：allSongs 观察者检测到空列表时，触发停止播放逻辑 */
    private var awaitingScanEmptyCheck = false
    private var savedCurrentSongId: Long? = null
    private var savedIsPlaying = false

    private val hideHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var hideRunnable: Runnable = Runnable {
        binding.btnScrollToCurrent.visibility = View.GONE
    }
    private var scrollToContentClick = false

    companion object {
        const val TAG = "SongsFragment"
    }

    /**
     * 宿主 Activity 需实现的接口，用于处理歌曲交互
     */
    interface SongListHost {
        val musicService: MusicService?
        fun onSongClick(song: Song, position: Int)
        fun onMoreClick(song: Song, position: Int)
        /**
         * 扫描完成回调，empty=true 表示扫描结果为空
         */
        fun onScanCompleted(empty: Boolean) {}

        /**
         * 搜索框是否处于输入状态：搜索结果是全量列表的子集，此时不允许拖动排序
         */
        fun isSearchActive(): Boolean = false
    }

    override fun onAttach(context: android.content.Context) {
        super.onAttach(context)
        host = context as? SongListHost
            ?: throw IllegalStateException("Host activity must implement SongListHost")
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentSongsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        setupViewModel()
        setupRecyclerView()
        setupSmartRefreshLayout()
        setupScrollStateListener()
    }

    override fun onResume() {
        super.onResume()
        observeMusicService()
        val service = host?.musicService
        val newCassetteMode = ThemeSettingActivity.resolveIconMode(requireContext()) == ThemeSettingActivity.SONG_ICON_MODE_CASSETTE
        if (songAdapter.isCassetteMode != newCassetteMode) {
            songAdapter.isCassetteMode = newCassetteMode
            songAdapter.notifyDataSetChanged()
        }
        if (service != null) {
            songAdapter.isPlaying = service.isPlaying.value == true
            songAdapter.currentPlayingSong = service.currentSong.value
            songAdapter.isPaused = false
            songAdapter.resumeCurrentSongAnimation()
            service.currentPosition.value?.let { position ->
                songAdapter.updateCassetteAnimationProgress(position.toLong())
            }
        }
    }

    override fun onPause() {
        super.onPause()
        host?.musicService?.savePlaybackState()
        songAdapter.isPaused = true
        songAdapter.pauseCurrentSongAnimation()
        removeMusicServiceObservers()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        dragHelper.release()
        songAdapter.stopCurrentSongAnimation()
        recyclerView = null
        hideHandler.removeCallbacksAndMessages(null)
        _binding = null
    }

    override fun onDetach() {
        super.onDetach()
        host = null
    }

    private var recyclerView: androidx.recyclerview.widget.RecyclerView? = null

    /**
     * 启动时尝试观察 MusicService 的播放状态（服务可能尚未绑定）
     */
    private fun observeMusicService() {
        val service = host?.musicService ?: return

        // 先移除旧的观察者，避免重复注册
        removeMusicServiceObservers()

        currentSongObserver = Observer { song ->
            song?.let {
                songAdapter.currentPlayingSong = it
                songAdapter.currentPlaybackPositionMs = 0L
                songAdapter.notifyDataSetChanged()
            }
        }
        isPlayingObserver = Observer { isPlaying ->
            songAdapter.isPlaying = isPlaying
            if (isPlaying) {
                songAdapter.resumeCurrentSongAnimation()
            } else {
                songAdapter.pauseCurrentSongAnimation()
            }
        }
        currentPositionObserver = Observer { position ->
            songAdapter.currentPlaybackPositionMs = position.toLong()
        }
        service.currentSong.observe(viewLifecycleOwner, currentSongObserver!!)
        service.isPlaying.observe(viewLifecycleOwner, isPlayingObserver!!)
        service.currentPosition.observe(viewLifecycleOwner, currentPositionObserver!!)
    }

    /**
     * 服务连接后由宿主调用，重新注册观察者
     */
    fun onServiceConnected() {
        if (_binding != null) {
            observeMusicService()
        }
    }

    /**
     * 服务断开后由宿主调用，移除观察者
     */
    fun onServiceDisconnected() {
        removeMusicServiceObservers()
    }

    private fun removeMusicServiceObservers() {
        val service = host?.musicService
        currentSongObserver?.let { service?.currentSong?.removeObserver(it) }
        isPlayingObserver?.let { service?.isPlaying?.removeObserver(it) }
        currentPositionObserver?.let { service?.currentPosition?.removeObserver(it) }
        currentSongObserver = null
        isPlayingObserver = null
        currentPositionObserver = null
    }

    // 标记 ViewModel 已完成首次数据加载，此前不操作 emptyView 以防止启动闪现
    private var hasLoaded = false

    private fun setupViewModel() {
        val factory = MusicViewModelFactory(MusicRepository(requireContext()), requireContext())
        viewModel = ViewModelProvider(requireActivity(), factory)[MusicViewModel::class.java]

        // 监听加载完成状态，加载完成后才允许 emptyView 显示
        viewModel.hasLoaded.observe(viewLifecycleOwner) { loaded ->
            hasLoaded = loaded
            if (!loaded) return@observe
            // 加载完成后根据当前列表是否为空，设置一次 emptyView 状态
            val songs = viewModel.allSongs.value
            if (songs.isNullOrEmpty()) {
                binding.emptyView.visibility = View.VISIBLE
                binding.recyclerView.visibility = View.GONE
                binding.smartRefreshLayout.setEnableRefresh(false)
                binding.btnScrollToCurrent.visibility = View.GONE
                binding.tvSongCount.visibility = View.GONE
            }
        }

        viewModel.allSongs.observe(viewLifecycleOwner) { songs ->
            dragHelper.submit(songs)
            updateSongCount(songs.size)
            // 数据加载完成后，才根据列表是否为空切换 emptyView，避免启动时闪现
            if (!hasLoaded) return@observe
            applySongsVisibility(songs)
        }

        viewModel.isLoading.observe(viewLifecycleOwner) { isLoading ->
            if (isScanning) {
                // 扫描期间由 startScan/下拉刷新控制 progressBar 显示；
                // 扫描完成（isLoading 从 true 跳变到 false）时收尾，
                // 而非在 allSongs 变化时触发，避免 clearHiddenSongs 先行误判扫描结束。
                if (!isLoading) {
                    onScanComplete()
                }
            } else {
                binding.progressBar.visibility = if (isLoading) View.VISIBLE else View.GONE
            }
        }
    }

    private fun setupRecyclerView() {
        songAdapter = SongAdapter(this, this)
        songAdapter.observePlayableChanges(viewLifecycleOwner)
        songAdapter.isCassetteMode = ThemeSettingActivity.resolveIconMode(requireContext()) == ThemeSettingActivity.SONG_ICON_MODE_CASSETTE
        recyclerView = binding.recyclerView
        val headerAdapter = HeaderSpacerAdapter()
        val concatAdapter = ConcatAdapter(headerAdapter, songAdapter)
        binding.recyclerView.apply {
            layoutManager = LinearLayoutManager(requireContext())
            adapter = concatAdapter
            songAdapter.setRecyclerView(this@apply)
        }
        // 自定义排序模式下的长按拖动排序；列表是 ConcatAdapter（顶部占位 + 歌曲），
        // helper 内部按 SongAdapter 的局部位置重排数据，ItemTouchHelper 负责整表的移动通知
        dragHelper = SongDragReorderHelper(
            recyclerView = binding.recyclerView,
            adapter = songAdapter,
            scopeProvider = { CustomSortStore.allSongsScope() },
            canDrag = { viewModel.isCustomSortEnabled() && host?.isSearchActive() != true },
            serviceProvider = { host?.musicService },
            onOrderChanged = { scope, songs -> viewModel.saveCustomOrder(scope, songs.map { it.path }) }
        ).apply { attach() }
        // "立即扫描"按钮点击
        binding.tvScan.setOnClickListener { startScan() }
    }

    /**
     * 点击"立即扫描"按钮开始扫描，显示 loading 状态
     */
    private fun startScan() {
        if (isScanning) return
        savedCurrentSongId = host?.musicService?.currentSong?.value?.id
        savedIsPlaying = host?.musicService?.isPlaying?.value == true
        isScanning = true
        awaitingScanEmptyCheck = true
        // 隐藏空数据提示，显示 loading
        binding.emptyView.visibility = View.GONE
        binding.progressBar.visibility = View.VISIBLE
        viewModel.loadMusic(force = true) { count ->
            if (count == 0 && awaitingScanEmptyCheck) {
                awaitingScanEmptyCheck = false
                host?.onScanCompleted(empty = true)
            }
            restoreUiAfterScan(count)
        }
    }

    /**
     * 按当前列表切换空数据提示与列表的可见性。
     */
    private fun applySongsVisibility(songs: List<Song>?) {
        val binding = _binding ?: return
        if (songs.isNullOrEmpty()) {
            binding.emptyView.visibility = View.VISIBLE
            binding.recyclerView.visibility = View.GONE
            binding.smartRefreshLayout.setEnableRefresh(false)
            binding.btnScrollToCurrent.visibility = View.GONE
            binding.tvSongCount.visibility = View.GONE
        } else {
            binding.emptyView.visibility = View.GONE
            binding.recyclerView.visibility = View.VISIBLE
            binding.smartRefreshLayout.setEnableRefresh(true)
        }
    }

    private fun updateSongCount(count: Int) {
        binding.tvSongCount.text = getString(R.string.songs_count, count)
    }

    /**
     * 扫描收尾恢复 UI 可见性。
     * 扫描未改动数据库（如搜索无结果状态下点击"立即扫描"）时 Room Flow 不会重发，
     * allSongs 观察者收不到回调，emptyView 与列表会同时不可见导致空白；
     * 但空曲库扫出新歌时 Flow 马上会重发完整列表，此时不应按"空"状态提前显示 emptyView 造成闪现。
     */
    private fun restoreUiAfterScan(scannedCount: Int) {
        val shown = viewModel.allSongs.value.orEmpty()
        val full = viewModel.fullSongs.value.orEmpty()
        if (shown.isEmpty() && full.isEmpty() && scannedCount > 0) return
        applySongsVisibility(shown)
    }

    private fun setupSmartRefreshLayout() {
        val smartRefreshLayout = binding.smartRefreshLayout

        val radarHeader = CustomRadarHeader(requireContext())
        radarHeader.setPrimaryColorId(R.color.background)
        radarHeader.setAccentColorId(R.color.icon_color)
        smartRefreshLayout.setRefreshHeader(radarHeader)

        smartRefreshLayout.setHeaderHeight(100f)
        smartRefreshLayout.setEnableOverScrollBounce(true)
        smartRefreshLayout.setEnableRefresh(true)
        smartRefreshLayout.setEnableOverScrollDrag(true)

        smartRefreshLayout.setOnRefreshListener {
            Log.d(TAG, "下拉刷新触发, isScanning=$isScanning")
            if (isScanning) {
                Log.d(TAG, "正在扫描中，忽略本次刷新")
                smartRefreshLayout.finishRefresh(0)
                return@setOnRefreshListener
            }
            // 保存当前播放状态
            savedCurrentSongId = host?.musicService?.currentSong?.value?.id
            savedIsPlaying = host?.musicService?.isPlaying?.value == true
            isScanning = true
            awaitingScanEmptyCheck = true
            // 立即隐藏中间进度条，避免下拉刷新时显示
            binding.progressBar.visibility = View.GONE
            viewModel.loadMusic(force = true) { count ->
                if (count == 0 && awaitingScanEmptyCheck) {
                    awaitingScanEmptyCheck = false
                    host?.onScanCompleted(empty = true)
                }
            }
        }
    }

    private fun setupScrollStateListener() {
        var isScrolling = false

        binding.recyclerView.addOnScrollListener(object :
            androidx.recyclerview.widget.RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(
                recyclerView: androidx.recyclerview.widget.RecyclerView,
                newState: Int
            ) {
                // 主题切换重建时 RecyclerView 会先 detach 并派发 IDLE，此时视图已销毁
                val binding = _binding ?: return
                when (newState) {
                    androidx.recyclerview.widget.RecyclerView.SCROLL_STATE_DRAGGING -> {
                        isScrolling = true
                        binding.btnScrollToCurrent.visibility = View.GONE
                        hideRunnable.let { hideHandler.removeCallbacks(it) }
                    }

                    androidx.recyclerview.widget.RecyclerView.SCROLL_STATE_IDLE -> {
                        isScrolling = false
                        if (!scrollToContentClick) {
                            binding.btnScrollToCurrent.visibility = View.VISIBLE
                            hideRunnable.let { hideHandler.removeCallbacks(it) }
                            hideHandler.postDelayed(hideRunnable, 1000)
                        } else {
                            binding.btnScrollToCurrent.visibility = View.GONE
                        }
                        scrollToContentClick = false
                    }
                }
            }

            override fun onScrolled(
                recyclerView: androidx.recyclerview.widget.RecyclerView,
                dx: Int,
                dy: Int
            ) {
                val binding = _binding ?: return
                if (isScrolling) {
                    binding.btnScrollToCurrent.visibility = View.GONE
                }

                val layoutManager = recyclerView.layoutManager as? LinearLayoutManager
                if (layoutManager != null) {
                    val totalItemCount = layoutManager.itemCount
                    val lastVisibleItem = layoutManager.findLastVisibleItemPosition()

                    val isAtBottom = if (lastVisibleItem == totalItemCount - 1) {
                        val lastItemView = layoutManager.findViewByPosition(lastVisibleItem)
                        lastItemView != null && lastItemView.bottom <= recyclerView.bottom
                    } else {
                        false
                    }

                    // 乐库为空（仅剩头部占位 item）时不显示数量信息
                    binding.tvSongCount.visibility =
                        if (isAtBottom && totalItemCount > 1) View.VISIBLE else View.GONE
                }
            }
        })

        binding.btnScrollToCurrent.setOnClickListener {
            scrollToContentClick = true
            hideRunnable.let { hideHandler.removeCallbacks(it) }
            scrollToCurrentlyPlayingSong()
        }
    }

    private fun scrollToCurrentlyPlayingSong() {
        val currentSong = host?.musicService?.currentSong?.value ?: return
        val allSongs = viewModel.allSongs.value ?: return

        val position = allSongs.indexOfFirst { it.id == currentSong.id }
        if (position != -1) {
            binding.btnScrollToCurrent.visibility = View.GONE
            val layoutManager = binding.recyclerView.layoutManager as? LinearLayoutManager
            if (layoutManager != null) {
                val smoothScroller = object : androidx.recyclerview.widget.LinearSmoothScroller(requireContext()) {
                    override fun getVerticalSnapPreference(): Int = SNAP_TO_START
                }
                smoothScroller.targetPosition = position + 1
                layoutManager.startSmoothScroll(smoothScroller)
            }

            hideHandler.postDelayed({
                scrollToContentClick = false
            }, 500)
        }
    }

    private fun onScanComplete() {
        isScanning = false

        val currentSong = host?.musicService?.currentSong?.value
        if (currentSong != null && currentSong.id != savedCurrentSongId) {
            if (savedIsPlaying) {
                host?.musicService?.pause()
            }
        }

        binding.smartRefreshLayout.finishRefresh(500)
        binding.progressBar.visibility = View.GONE
        // 扫描结果为空时的停止播放逻辑已移至 loadMusic 回调中，
        // 直接根据 scanMusicFiles 返回的数量判断，避免与 Room Flow 竞态。
        Log.d(TAG, "扫描完成，列表已更新")
    }

    /**
     * 双击搜索框时滚动到顶部（由宿主 Activity 调用）
     */
    fun scrollToTop() {
        val layoutManager = binding.recyclerView.layoutManager as? LinearLayoutManager
        if (layoutManager != null && layoutManager.itemCount > 0) {
            binding.recyclerView.smoothScrollToPosition(0)
        }
    }

    // 实现 OnSongClickListener 接口：委托给宿主 Activity
    override fun onSongClick(song: Song, position: Int) {
        host?.onSongClick(song, position)
    }

    // 实现 OnSongMoreClickListener 接口：委托给宿主 Activity
    override fun onMoreClick(song: Song, position: Int) {
        host?.onMoreClick(song, position)
    }
}


