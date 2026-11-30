package com.gemform.qing.ui

import com.gemform.qing.util.sort.CustomSortStore
import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.gemform.qing.activity.MainActivity
import com.gemform.qing.activity.PlaylistSongsActivity
import com.gemform.qing.R
import com.gemform.qing.adapter.HeaderSpacerAdapter
import com.gemform.qing.adapter.PlaylistAdapter
import com.gemform.qing.adapter.SelectableImportPlaylistAdapter
import com.gemform.qing.databinding.DialogPlaylistImportBinding
import com.gemform.qing.databinding.FragmentPlaylistBinding
import com.gemform.qing.model.Cover
import com.gemform.qing.repository.MusicRepository
import com.gemform.qing.util.cover.CoverStore
import com.gemform.qing.util.cover.ImagePicker
import com.gemform.qing.util.PlayHelper
import com.gemform.qing.util.PlaylistFileManager
import com.gemform.qing.viewmodel.PlaylistViewModel
import com.gemform.qing.viewmodel.PlaylistViewModelFactory
import com.gemform.qing.widget.BezierCircleHeader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 歌单标签页
 *
 * - 懒加载：首次切到该 tab 才查 DB（PlaylistViewModel.hasLoadedOnce 守卫），后续切回不重查
 * - 下拉刷新：强制重查
 * - 左滑 item 露出「编辑 / 删除」；右下角 FAB 新建歌单
 * - 写操作主动刷新：
 *   · 本地增/删/改播放列表 → 操作返回后立即 refreshPlaylists()
 *   · 从歌单详情页（PlaylistSongsActivity）返回 → ActivityResult 回调中 refreshPlaylists()
 */
class PlaylistFragment : Fragment(), PlaylistAdapter.OnPlaylistClickListener {
    private var _binding: FragmentPlaylistBinding? = null
    private val binding get() = _binding!!

    private lateinit var viewModel: PlaylistViewModel
    private lateinit var adapter: PlaylistAdapter
    private lateinit var musicViewModel: com.gemform.qing.viewmodel.MusicViewModel

    /**
     * 启动歌单详情页的 launcher；返回 RESULT_OK 时表示歌曲有改动，需刷新列表
     */
    private lateinit var playlistSongsLauncher: ActivityResultLauncher<Intent>

    /** 歌单封面系统选择器 */
    private lateinit var coverPickerLauncher: ActivityResultLauncher<Intent>

    /** 当前显示中的新建/编辑歌单弹窗（选图返回后刷新其封面预览） */
    private var activeDialog: NewPlaylistDialog? = null

    /** 发起选图时弹窗对应的歌单 id（-1 表示新建模式），用于副本分组命名 */
    private var pendingCoverEditId: Long = -1L

    companion object {
        fun newInstance() = PlaylistFragment()

        /** 歌单封面副本的分组键类型（CoverStore 中映射为 "playlist_" 前缀） */
        private const val COVER_TYPE_PLAYLIST = 2
    }

    /** SAF 授权完成后的待执行操作；NONE 表示没有挂起的操作。 */
    private var pendingAction: PendingAction = PendingAction.NONE

    private enum class PendingAction { NONE, EXPORT_ONE, IMPORT }

    /** 挂起的单个导出歌单 id（EXPORT_ONE 时使用） */
    private var pendingExportPlaylistId: Long = -1L

    /** SAF 目录选择器：授权后持久化树 URI -> 确保目录存在 -> 执行挂起操作 */
    private val openDocumentTreeLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            PlaylistFileManager.saveTreeUri(requireContext(), treeUri)
            ensurePermissionAndDir(pendingAction, pendingExportPlaylistId)
        } else {
            // 用户取消授权
            pendingAction = PendingAction.NONE
            pendingExportPlaylistId = -1L
            restoreImportFab()
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentPlaylistBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        setupPlaylistSongsLauncher()
        setupCoverPickerLauncher()
        setupViewModel()
        setupRecyclerView()
        setupSwipeRefresh()
        setupFab()
        observeData()
        // 悬空封面记录兜底清理（副本文件缺失时回退默认图标并清除记录）
        viewLifecycleOwner.lifecycleScope.launch {
            MusicRepository(requireContext()).cleanupMissingCovers()
        }
    }

    override fun onStart() {
        super.onStart()
        // 首次可见时触发懒加载；切回 tab 时 hasLoadedOnce 守卫会阻止重查
        viewModel.loadPlaylists()
        // 注册歌单刷新监听器（从其他页面添加歌曲到歌单后触发刷新）
        PlaylistRefresher.addListener(refreshListener)
    }

    override fun onStop() {
        super.onStop()
        PlaylistRefresher.removeListener(refreshListener)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        activeDialog = null
        binding.recyclerView.adapter = null
        _binding = null
    }

    /** 歌单刷新监听器（其他页面添加歌曲到歌单后通知刷新） */
    private val refreshListener: () -> Unit = {
        viewModel.refreshPlaylists()
    }

    /**
     * 注册歌单详情页返回回调：
     * 仅当歌曲列表有改动（RESULT_OK）时才主动刷新，否则保持懒加载。
     */
    private fun setupPlaylistSongsLauncher() {
        playlistSongsLauncher = registerForActivityResult(
            ActivityResultContracts.StartActivityForResult()
        ) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                // 歌单内歌曲有改动 → 主动刷新列表（更新歌曲数量、更新时间）
                viewModel.refreshPlaylists()
            }
        }
    }

    private fun setupViewModel() {
        val repository = MusicRepository(requireContext())
        val factory = PlaylistViewModelFactory(repository, requireActivity().application)
        viewModel = ViewModelProvider(requireActivity(), factory)[PlaylistViewModel::class.java]
        // 获取 MusicViewModel 用于排序歌单歌曲
        musicViewModel =
            ViewModelProvider(requireActivity())[com.gemform.qing.viewmodel.MusicViewModel::class.java]

        // 乐库为空时隐藏新建/导入按钮，有数据后恢复
        musicViewModel.hasLoaded.observe(viewLifecycleOwner) { loaded ->
            if (loaded) {
                updateFabVisibility(musicViewModel.allSongs.value.isNullOrEmpty())
            }
        }
        musicViewModel.allSongs.observe(viewLifecycleOwner) { songs ->
            // 首次加载完成前不处理，避免启动时闪现
            if (musicViewModel.hasLoaded.value != true) return@observe
            updateFabVisibility(songs.isNullOrEmpty())
        }
    }

    private fun updateFabVisibility(libraryEmpty: Boolean) {
        val visibility = if (libraryEmpty) View.GONE else View.VISIBLE
        binding.fabAddPlaylist.visibility = visibility
        binding.fabImportPlaylist.visibility = visibility
    }

    private fun setupRecyclerView() {
        adapter = PlaylistAdapter(this)
        val headerAdapter = HeaderSpacerAdapter()
        val concatAdapter = ConcatAdapter(headerAdapter, adapter)
        binding.recyclerView.apply {
            layoutManager = LinearLayoutManager(requireContext())
            adapter = concatAdapter
            // 禁用 item 的 change 动画（notifyItemChanged 触发的交叉淡入淡出）；
            // 否则展开/关闭操作按钮时 item 会闪一下。保留 add/remove/move 动画。
            (itemAnimator as? androidx.recyclerview.widget.SimpleItemAnimator)
                ?.supportsChangeAnimations = false
            // 由 [SwipeRevealListener] 接管手势（点击/长按/左右拖动、松手决策），
            // 不用 ItemTouchHelper，避免 SWIPE_SUCCESS 路径产生 RecoverAnimation 孤儿，
            // 从而避免"首次点击无法关闭"的 bug。
            addOnItemTouchListener(SwipeRevealListener())
            // 监听滚动状态：下拉刷新完成后等列表回到 IDLE 静止再收起已展开的 item
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrollStateChanged(rv: RecyclerView, newState: Int) {
                    if (newState == RecyclerView.SCROLL_STATE_IDLE &&
                        pendingCollapseAfterRefresh
                    ) {
                        pendingCollapseAfterRefresh = false
                        this@PlaylistFragment.adapter.collapseVisibleExpandedItems()
                    }
                }
            })
        }
    }

    /**
     * 把手势完全从 ItemTouchHelper 搬到 RecyclerView.OnItemTouchListener：
     * - 水平拖动：实时 clamp [PlaylistAdapter.setCardX]；
     * - 松手决策：[-aW*0.4, ∞) 补开到全闭/全开，按当前位置方向翻转到目标；
     * - 拖动过程中调用 setViewPagerSwipe(false) 防止 ViewPager2 切页；
     * - 不复用 ItemTouchHelper 的 SWIPE_SUCCESS，故没有 RecoverAnimation 孤儿。
     */
    private inner class SwipeRevealListener : RecyclerView.OnItemTouchListener {
        private val TOUCH_SLOP = 16f
        private var downX = 0f
        private var downY = 0f
        private var dragging = false
        private var lastDx = 0f
        private var draggedHolder: PlaylistAdapter.PlaylistHolder? = null
        private var startTx = 0f

        override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.x; downY = e.y
                    draggedHolder = null; dragging = false; startTx = 0f; lastDx = 0f
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = e.x - downX
                    val dy = e.y - downY
                    if (!dragging && kotlin.math.abs(dx) > TOUCH_SLOP && kotlin.math.abs(dx) >= kotlin.math.abs(
                            dy
                        )
                    ) {
                        // 找到手指下的 item，确认其 cardContent
                        val child = rv.findChildViewUnder(downX, downY) ?: return false
                        val vh =
                            rv.findContainingViewHolder(child) as? PlaylistAdapter.PlaylistHolder
                                ?: return false
                        val pos = vh.bindingAdapterPosition
                        if (pos == RecyclerView.NO_POSITION) return false
                        // 已展开时只允许右滑关闭，未开时只允许左滑打开
                        if (adapter.isSwiped(pos) && dx < 0) return false
                        if (!adapter.isSwiped(pos) && dx > 0) return false
                        draggedHolder = vh
                        startTx = vh.cardContent().translationX
                        dragging = true
                        setViewPagerSwipe(false)
                        return true
                    }
                }
            }
            return false
        }

        override fun onTouchEvent(rv: RecyclerView, e: MotionEvent) {
            val vh = draggedHolder ?: return
            when (e.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.x - downX
                    lastDx = dx
                    val aW = adapter.actionWidthPx
                    val target = (startTx + dx).coerceIn(-aW.toFloat(), 0f)
                    vh.setCardX(target)
                    setViewPagerSwipe(false)
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        val pos = vh.bindingAdapterPosition
                        val aW = adapter.actionWidthPx
                        if (pos != RecyclerView.NO_POSITION && aW > 0) {
                            val openThreshold = -aW * 0.4f
                            val curX = vh.cardContent().translationX
                            val targetOpen = if (adapter.isSwiped(pos)) {
                                // 已开，做 close 判定
                                !(lastDx > aW * 0.2f || curX > -aW * 0.6f)
                            } else {
                                // 未开，做 open 判定
                                lastDx < -aW * 0.2f || curX < openThreshold
                            }
                            if (targetOpen && !adapter.isSwiped(pos)) {
                                vh.setCardX(-aW.toFloat())
                                adapter.openSwipe(pos)
                            } else if (!targetOpen && adapter.isSwiped(pos)) {
                                vh.setCardX(0f)
                                adapter.resetSwipedItem()
                            } else {
                                vh.animateCardTo(
                                    if (adapter.isSwiped(pos)) -aW.toFloat() else 0f,
                                    120L
                                )
                            }
                        }
                    }
                    dragging = false
                    draggedHolder = null
                    setViewPagerSwipe(true)
                }
            }
        }

        override fun onRequestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {}
    }

    /**
     * 切换主界面 ViewPager2 的切页滑动开关。
     * 在歌单 tag 之外（未 attach 时）调用是安全的。
     */
    private fun setViewPagerSwipe(enabled: Boolean) {
        (activity as? MainActivity)?.setViewPagerSwipeEnabled(enabled)
    }

    /**
     * 标记：下拉刷新数据回来后，等 RecyclerView 回到 IDLE 静止状态再收起已展开的 item
     */
    private var pendingCollapseAfterRefresh = false

    private fun setupSwipeRefresh() {
        val bezierCircleHeader = BezierCircleHeader(context)
        binding.smartRefreshLayout.setRefreshHeader(bezierCircleHeader)
        binding.smartRefreshLayout.apply {
            setOnRefreshListener {
                viewModel.refreshPlaylists()
            }
        }
    }

    private fun observeData() {
        viewModel.playlists.observe(viewLifecycleOwner) { playlists ->
            // 判断是否由下拉刷新触发（isRefreshing 在 finishRefresh 调用后变 false）
            val wasRefreshing = binding.smartRefreshLayout.isRefreshing
            if (wasRefreshing) {
                // 标记延迟收起，等 RecyclerView 回到 IDLE 静止后再收起
                pendingCollapseAfterRefresh = true
                // 兜底：刷新头部收回动画（finishRefresh(200) 延迟 + BezierCircleHeader onFinish
                // 返回 800ms）结束后若 onScrollStateChanged 未触发，直接收起
                binding.recyclerView.postDelayed({
                    if (pendingCollapseAfterRefresh) {
                        pendingCollapseAfterRefresh = false
                        adapter.collapseVisibleExpandedItems()
                    }
                }, 1100)
            }
            // 先清除 swiped 状态标记，防止 DiffUtil 让新滑入该位置的 item 继承旧平移
            adapter.forceResetSwipeState()
            adapter.submitList(playlists)
            binding.smartRefreshLayout.finishRefresh(200)

            // 非刷新场景（新建/删除/编辑歌单）立即带动画收起已展开的 item
            if (!wasRefreshing) {
                adapter.collapseVisibleExpandedItems()
            }

            if (playlists.isEmpty()) {
                binding.ivNoData.visibility = View.VISIBLE
                binding.recyclerView.visibility = View.GONE
                // 无数据时禁止下拉刷新
                binding.smartRefreshLayout.setEnableRefresh(false)
            } else {
                binding.ivNoData.visibility = View.GONE
                binding.recyclerView.visibility = View.VISIBLE
                binding.smartRefreshLayout.setEnableRefresh(true)
            }
        }

        viewModel.isLoading.observe(viewLifecycleOwner) { isLoading ->
            // 首次加载通过刷新控件提示；后续手动刷新已通过 setOnRefreshListener 控制
            if (!isLoading) {
                binding.smartRefreshLayout.finishRefresh()
            }
        }

        viewModel.currentPlayingPlaylistId.observe(viewLifecycleOwner) { playlistId ->
            adapter.setPlayingPlaylistId(playlistId)
        }
    }

    private fun setupFab() {
        binding.fabAddPlaylist.setOnClickListener {
            showNewPlaylistDialog()
        }
        binding.fabImportPlaylist.setOnClickListener {
            // 立即置灰防连点，所有结束分支恢复可用
            binding.fabImportPlaylist.isEnabled = false
            ensurePermissionAndDir(PendingAction.IMPORT)
        }
    }

    /**
     * 检查 SAF 权限 + 确保目录存在。
     * 已授权：异步确保目录存在后执行挂起动作；
     * 未授权：启动 SAF 选择器，授权后回到 [openDocumentTreeLauncher] 继续执行。
     */
    private fun ensurePermissionAndDir(action: PendingAction, playlistId: Long = -1L) {
        pendingAction = action
        pendingExportPlaylistId = playlistId
        if (!PlaylistFileManager.hasPermission(requireContext())) {
            openDocumentTreeLauncher.launch(PlaylistFileManager.getInitialUri(requireContext()))
            return
        }
        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            val ready = PlaylistFileManager.ensureSaveDirExists(requireContext())
            withContext(Dispatchers.Main) {
                if (ready) {
                    when (pendingAction) {
                        PendingAction.EXPORT_ONE ->
                            precheckAndExport(pendingExportPlaylistId)
                        PendingAction.IMPORT -> startImportFlow()
                        PendingAction.NONE -> {}
                    }
                } else {
                    Toast.makeText(requireContext(), getString(R.string.auth_dir_create_failed), Toast.LENGTH_SHORT).show()
                    restoreImportFab()
                }
                pendingAction = PendingAction.NONE
                pendingExportPlaylistId = -1L
            }
        }
    }

    private fun restoreImportFab() {
        _binding?.fabImportPlaylist?.isEnabled = true
    }

    /** 导入流程入口：读取导出文件列表后弹出导入弹窗（空列表也弹窗，确定禁用） */
    private fun startImportFlow() {
        if (view == null) return
        viewModel.loadImportItems { items ->
            if (view != null) {
                showImportPlaylistDialog(items)
            } else {
                restoreImportFab()
            }
        }
    }

    /** 导入弹窗：复选框多选导出文件，确定后执行导入 */
    private fun showImportPlaylistDialog(items: List<PlaylistViewModel.PlaylistImportItem>) {
        val dialogBinding = DialogPlaylistImportBinding.inflate(layoutInflater)
        val dialog = AlertDialog.Builder(requireContext())
            .setView(dialogBinding.root)
            .setCancelable(true)
            .create()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        val adapter = SelectableImportPlaylistAdapter { selectedCount ->
            dialogBinding.btnConfirm.isEnabled = selectedCount > 0
        }
        dialogBinding.recyclerView.layoutManager = LinearLayoutManager(requireContext())
        dialogBinding.recyclerView.adapter = adapter
        adapter.submitList(items)
        dialogBinding.btnConfirm.isEnabled = false
        if (items.isEmpty()) {
            dialogBinding.recyclerView.visibility = View.GONE
            dialogBinding.tvEmpty.visibility = View.VISIBLE
        } else {
            dialogBinding.tvEmpty.visibility = View.GONE
        }

        // 确认后由导入回调恢复 FAB；取消/直接关闭弹窗时在 dismiss 监听恢复
        var confirmed = false
        dialog.setOnDismissListener {
            if (!confirmed) restoreImportFab()
        }
        dialogBinding.btnConfirm.setOnClickListener {
            val selected = adapter.getSelectedFiles()
            if (selected.isEmpty()) return@setOnClickListener
            confirmed = true
            dialog.dismiss()
            _binding?.fabImportPlaylist?.isEnabled = false
            viewModel.importPlaylists(selected) { created, merged, failed, droppedSongs ->
                restoreImportFab()
                if (view == null) return@importPlaylists
                if (created + merged > 0) {
                    var msg = "导入完成：新建 $created 个，合并 $merged 个"
                    if (failed > 0) {
                        msg += "，失败 $failed 个"
                    }
                    Toast.makeText(requireContext(), msg, Toast.LENGTH_SHORT).show()
                    if (droppedSongs > 0) {
                        Toast.makeText(
                            requireContext(),
                            "$droppedSongs 首歌曲已不在曲库，未导入",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                } else {
                    Toast.makeText(requireContext(), getString(R.string.import_failed), Toast.LENGTH_SHORT).show()
                }
            }
        }
        dialogBinding.btnCancel.setOnClickListener { dialog.dismiss() }
        dialog.show()
    }

    /**
     * 导出预检与执行（单个歌单）：
     * - 存在同名（不同 playlistId）导出文件 → 先弹同名处理弹窗，用户选择
     *   合并 / 覆盖后继续；取消则中止；
     * - 解决冲突后仍超上限（或本就超上限）→ 弹清理弹窗，删除后用户需重新点击导出；
     * - 否则直接导出。
     */
    private fun precheckAndExport(playlistId: Long) {
        viewModel.precheckExport(listOf(playlistId)) { pre ->
            if (view == null) return@precheckExport
            if (pre.conflicts.isNotEmpty()) {
                PlaylistExportConflictDialog.show(
                    requireContext(), pre.conflicts
                ) { merge ->
                    if (view == null || merge == null) return@show
                    if (pre.overLimit) {
                        PlaylistExportCleanupDialog.show(
                            requireContext(), viewLifecycleOwner.lifecycleScope
                        )
                    } else {
                        exportSinglePlaylist(playlistId, merge)
                    }
                }
            } else if (pre.overLimit) {
                PlaylistExportCleanupDialog.show(
                    requireContext(), viewLifecycleOwner.lifecycleScope
                )
            } else {
                exportSinglePlaylist(playlistId, false)
            }
        }
    }

    /** 单个歌单导出（item 滑开按钮触发，滑开项已合拢，无需禁用按钮） */
    private fun exportSinglePlaylist(playlistId: Long, mergeConflicts: Boolean = false) {
        if (playlistId <= 0L) return
        viewModel.exportPlaylists(
            listOf(playlistId), mergeConflicts
        ) { success, failed ->
            if (view == null) return@exportPlaylists
            if (success > 0) {
                Toast.makeText(requireContext(), getString(R.string.exported), Toast.LENGTH_SHORT).show()
            } else if (failed > 0) {
                Toast.makeText(requireContext(), getString(R.string.export_failed), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showNewPlaylistDialog(
        initialName: String = "",
        editId: Long = -1L,
        initialCoverPath: String = ""
    ) {
        val isRename = editId != -1L
        NewPlaylistDialog(
            context = requireContext(),
            initialName = initialName,
            initialCoverPath = initialCoverPath,
            // 点击「修改」：弹窗不关闭，跳系统选图；结果回来后经 activeDialog.updateCover 刷新预览
            onEditCover = { dialog ->
                activeDialog = dialog
                pendingCoverEditId = editId
                coverPickerLauncher.launch(ImagePicker.createIntent(requireContext()))
            },
            // 在 [onDuplicate] 里关闭对话框，避免先关闭再弹 Toast 的歧义
            onConfirm = { name, coverPath ->
                // 统一在 ViewModel 内部 [trim] + 校验同名；同名时调用 [onDuplicate] 弹 Toast，
                // 写库成功后 ViewModel 内部会自动 refreshPlaylistsInternal()，这里无需手动刷新。
                val duplicateHandler: () -> Unit = {
                    // 关闭输入对话框，避免其遮挡 Toast 并提示用户可重新输入
                    if (view != null) {
                        Toast.makeText(
                            requireContext(),
                            getString(R.string.playlist_name_exists, name.trim()),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
                if (isRename) {
                    val coverChanged =
                        if (coverPath == initialCoverPath) null else coverPath
                    viewModel.renamePlaylist(
                        editId, name, coverChanged, duplicateHandler,
                        onRenamed = {
                            if (coverChanged != null) {
                                CoverStore.cleanupPlaylistCoverGroup(
                                    requireContext(), editId, keepPath = coverChanged
                                )
                            }
                        }
                    )
                } else {
                    // 写库后再整组清理该新歌单的临时副本组（含刚入库的路径本身会被
                    // 保留：仅删除同前缀的其它候选图）
                    viewModel.createPlaylist(
                        name, coverPath, duplicateHandler,
                        onCreated = { newId ->
                            if (coverPath.isNotEmpty()) {
                                CoverStore.cleanupPlaylistCoverGroup(
                                    requireContext(), newId, keepPath = coverPath
                                )
                            }
                        }
                    )
                }
            }
        ).show()
    }

    /**
     * 歌单封面选择器：选图完成后写入私有目录副本；弹窗仍打开时刷新预览，
     * 未点确定则不写库（候选副本由确认时的整组清理兜底）。
     */
    private fun setupCoverPickerLauncher() {
        coverPickerLauncher = registerForActivityResult(
            ActivityResultContracts.StartActivityForResult()
        ) { result ->
            val editId = pendingCoverEditId
            pendingCoverEditId = -1L
            val uri = if (result.resultCode == Activity.RESULT_OK) {
                ImagePicker.extractUri(result.data)
            } else null
            if (uri == null) return@registerForActivityResult
            val saved = CoverStore.saveCover(
                requireContext(), uri, COVER_TYPE_PLAYLIST, "p$editId"
            )
            if (saved == null) {
                Toast.makeText(requireContext(), getString(R.string.image_read_failed_retry), Toast.LENGTH_SHORT).show()
                return@registerForActivityResult
            }
            val (_, path) = saved
            val current = activeDialog
            if (current == null || view == null || !current.isShowing()) {
                // 弹窗已关闭：候选副本不写库，按组清理避免残留
                CoverStore.cleanupPlaylistCoverGroup(
                    requireContext(), editId, keepPath = ""
                )
                return@registerForActivityResult
            }
            current.updateCover(path)
        }
    }

    // ==================== OnPlaylistClickListener ====================

    override fun onPlaylistClick(
        playlist: PlaylistViewModel.PlaylistInfo,
        position: Int
    ) {
        // 使用 launcher 启动，以便在歌曲改动后（RESULT_OK）触发刷新
        playlistSongsLauncher.launch(
            PlaylistSongsActivity.newIntent(requireContext(), playlist.id, playlist.name)
        )
    }

    override fun onEditClicked(
        playlist: PlaylistViewModel.PlaylistInfo,
        position: Int
    ) {
        showNewPlaylistDialog(
            initialName = playlist.name,
            editId = playlist.id,
            initialCoverPath = playlist.coverPath
        )
    }

    override fun onDeleteClicked(
        playlist: PlaylistViewModel.PlaylistInfo,
        position: Int
    ) {
        val dangerColor = requireContext().getColor(R.color.danger_text)
        val secondaryColor = requireContext().getColor(R.color.secondary)
        val dialog = AlertDialog.Builder(requireContext())
            .setTitle(getString(R.string.delete_playlist_title))
            .setMessage(getString(R.string.delete_playlist_message, playlist.name))
            .setNegativeButton(getString(R.string.cancel), null)
            .setPositiveButton(getString(R.string.delete)) { _, _ ->
                val service = (activity as? MainActivity)?.musicService
                viewModel.deletePlaylist(playlist.id) { deletedId ->
                    service?.handlePlaylistDeleted(setOf(deletedId))
                }
            }
            .show()
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setTextColor(dangerColor)
        dialog.getButton(android.content.DialogInterface.BUTTON_NEGATIVE).setTextColor(secondaryColor)
        // 正文压小一档：appcompat 把 message 写死成 16sp，那个 TextView 在库布局里，只能按 id 取
        dialog.findViewById<TextView>(android.R.id.message)
            ?.setTextAppearance(R.style.TextAppearance_Qing_Dialog_Message)
    }

    override fun onSwipedOpened(position: Int) {
        // 占位：如需在此处理滑动打开后的日志或统计可在此扩展
    }

    override fun onExportClicked(
        playlist: PlaylistViewModel.PlaylistInfo,
        position: Int
    ) {
        ensurePermissionAndDir(PendingAction.EXPORT_ONE, playlist.id)
    }

    /**
     * 关闭当前展开的 item
     * @return true: 成功关闭item，false: item未展开
     */
    fun closeExpandedItem(): Boolean {
        return adapter.resetSwipedItem()
    }

    override fun onPlayClicked(
        playlist: PlaylistViewModel.PlaylistInfo,
        position: Int
    ) {
        val service = (activity as? MainActivity)?.musicService
        // 按当前排序模式对歌单歌曲排序；处于自定义排序时用本歌单的拖动顺序
        val sortedSongs =
            musicViewModel.sortWithCurrentMode(playlist.songList, CustomSortStore.playlistScope(playlist.id))

        PlayHelper.playPlaylist(
            context = requireContext(),
            service = service,
            playlistId = playlist.id,
            songs = sortedSongs
        )
    }
}


