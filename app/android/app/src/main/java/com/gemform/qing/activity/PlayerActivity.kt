package com.gemform.qing.activity

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.animation.AnimationUtils
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.graphics.drawable.toDrawable
import androidx.core.graphics.toColorInt
import androidx.core.view.doOnPreDraw
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import com.hw.lrcviewlib.LrcRow
import com.gemform.qing.R
import com.gemform.qing.databinding.ActivityPlayerBinding
import com.gemform.qing.manager.MusicManager
import com.gemform.qing.model.Song
import com.gemform.qing.repository.MusicRepository
import com.gemform.qing.service.MusicService
import com.gemform.qing.ui.LrcPreviewDialog
import com.gemform.qing.ui.AiSetupDialog
import com.gemform.qing.ui.player.PlayerPagerAdapter
import com.gemform.qing.util.DisplayUtil
import com.gemform.qing.util.DynamicBgColorUtil
import com.gemform.qing.util.LogWriter
import com.gemform.qing.util.ViewUtil
import com.gemform.qing.util.ai.AiLrcGenerator
import com.gemform.qing.util.cover.CoverEditorHelper
import com.gemform.qing.util.cover.ImagePicker
import com.gemform.qing.util.datastore.lyricsDataStore
import com.gemform.qing.util.lyrics.LrcFetcher
import com.gemform.qing.util.lyrics.LrcHelper
import com.gemform.qing.util.lyrics.LyricsSaveManager
import com.gemform.qing.util.lyrics.formatTimeLabel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.Call
import java.io.File

class PlayerActivity : BaseActivity(), MusicManager.ConnectionCallback {

    private lateinit var binding: ActivityPlayerBinding
    private var musicService: MusicService? = null
    private lateinit var pagerAdapter: PlayerPagerAdapter
    private lateinit var coverEditor: CoverEditorHelper
    private var isUserScrolling = false
    private val scrollDebounceHandler = Handler(Looper.getMainLooper())

    // 最近一次已由 currentSong 观察者处理过的歌曲 id：
    // 用于区分"切歌"与"同一首歌的记录刷新"（如改写封面后重新派发）
    private var lastHandledSongId = -1L

    // 窗口背景取色代数：切歌后只让最新一次取色结果落背景，丢弃过期的异步结果
    private var bgGeneration = 0

    // 修改封面：相册选图
    private val coverPickerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        coverEditor.onImagePicked(
            if (result.resultCode == RESULT_OK) ImagePicker.extractUri(result.data) else null
        )
    }

    // ===== 歌词进度更新抑制 =====
    // true 时忽略 currentPosition 观察者的所有更新。
    // 用于：亮屏恢复（LiveData 粘性派发旧值）、用户拖动 seekbar（异步 seek
    // 期间 mediaPlayer.currentPosition 短暂返回旧值），避免库的动画跳到错误行
    private var positionUpdateSuppressed = false

    // 抑制窗口结束时的重同步任务：按实际播放位置无动画重新定位
    private val endSuppressRunnable = Runnable { endPositionSuppress() }

    // 上次 onPause 的时间戳，onStart 用于区分"灭屏/后台离开"与"短暂时离开（如设置页）"
    private var pausedElapsedRealtime = 0L

    // 标记是否主动跳转 LrcSearchActivity。返回 onResume 时需要重新加载歌词
    // （用户可能下载了新歌词）；而灭屏亮屏时该值为 false，歌词仍在内存，
    // 只需即时重定位、不应重新加载
    private var leavingForLrcSearch = false

    // 本次 Activity 是否已完成首次歌词加载。
    // 打开 PlayerActivity 时首次加载必须传入当前播放位置即时定位，
    // 避免"先高亮第一行、再滚动到当前行"；之后切歌走正常动画流程
    private var hasInitiallyLoadedLrc = false

    // 外部文件播放（文件管理器 ACTION_VIEW）相关
    private val repository by lazy { MusicRepository(applicationContext) }

    // 待播放的外部歌曲（service 未就绪时暂存，onServiceConnected 消费）
    private data class PendingExternal(val song: Song, val isTemp: Boolean)

    private var pendingExternal: PendingExternal? = null

    // 标记服务在 PlayerActivity 启动前是否未运行（用于外部文件播放结束后停止服务）
    private var serviceWasNotRunning = false

    // 标记是否为外部文件播放会话
    private var isExternalPlayback = false

    companion object {
        const val TAG = "PlayerActivity"

        /** 本次运行已确认"网络无歌词"的歌曲路径：本地无歌词时直接显示"新建歌词"，不再重复搜索；搜索失败不标记、可重试 */
        private val noLyricsConfirmedPaths = mutableSetOf<String>()

        /** seekbar 操作的进度抑制时长：拖动中随 progress 续期，松手后覆盖 seek 生效期 */
        private const val SEEK_SUPPRESS_MS = 1000L

        /** 亮屏恢复时的抑制时长，覆盖粘性派发 + 首轮进度 */
        private const val RESUME_SUPPRESS_MS = 1200L

        /** onPause→onStart 间隔超过该值才视为"灭屏/后台离开"，需要抑制恢复 */
        private const val AWAY_THRESHOLD_MS = 2000L
    }

    // 匹配 LRC 行内所有时间戳标记 [mm:ss.xx] / [mm:ss.xxx]
    private val LRC_TIME_PATTERN_REGEX = Regex("\\[\\d{2}:\\d{2}\\.\\d{2,3}]")

    /**
     * 同步读取"显示时间标签"DataStore 键
     */
    private fun isTimeLabelVisible(timeLabelDefault: Boolean = false): Boolean = runBlocking {
        try {
            applicationContext.lyricsDataStore.data.first()[LyricsOptionsActivity.TIME_LABEL_VISIBLE]
                ?: timeLabelDefault
        } catch (e: Exception) {
            Log.e(TAG, "读取 time_label_visible 失败", e)
            timeLabelDefault
        }
    }

    /**
     * 根据"显示时间标签"设置转换 LrcRow 列表。
     *
     * 两路解析路径形状不同：
     *  - LrcDataBuilder.Build：RowData 仅含 [mm:ss.xx] 之后的纯文本
     *  - parseLrcManually：RowData 含整行 [mm:ss.xx]歌词文本
     *
     * 为统一格式，开关打开时一律基于 CurrentRowTime 重新格式化为 "[mm:ss.xx] 歌词文本"
     * （中括号括起，百分秒两位）。开关关闭时一律剥离时间戳标记，仅保留纯文本。
     */
    private fun applyTimeLabelToRows(rows: List<LrcRow>): List<LrcRow> {
        val visible = isTimeLabelVisible(timeLabelDefault = false)
        return rows.map { row ->
            val textOnly = row.rowData.replace(LRC_TIME_PATTERN_REGEX, "").trim()
            val formatted = formatTimeLabel(row.CurrentRowTime)
            // 注意必须保留 TimeText，LrcView 拖动时左侧时间标签就是从这字段画出的
            if (visible) {
                LrcRow("$formatted $textOnly", formatted, row.CurrentRowTime)
            } else {
                LrcRow(textOnly, formatted, row.CurrentRowTime)
            }
        }
    }

    // 防止循环调用的标志
    private var isHandlingSongChange = false

    // 标记是否是初始设置ViewPager
    private var isInitialSetup = false

    // 标记是否是代码设置的ViewPager位置
    private var isProgrammaticSetItem = false

    // 标记LrcView是否处于全屏状态
    var isLrcFullscreen = false
        private set

    // 非全屏时歌词区顶部与 playPauseButton 底部之间额外留出的间距
    private val lrcTopGap: Int by lazy { DisplayUtil.dp2px(this, 16f) }

    // 进入全屏时正在播放的歌曲路径，用于判断切歌时是否退出全屏
    private var fullscreenSongPath: String? = null

    // 每次绘制前同步非全屏容器顶部位置（playPauseButton 位置可能因布局/切页变化）
    private val preDrawListener = ViewTreeObserver.OnPreDrawListener {
        if (!isLrcFullscreen) {
            applyNonFullscreenTopMargin()
        }
        true
    }

    // 标记当前歌曲是否搜索/加载不到歌词（本地+网络均无结果），用于显示"新建歌词"按钮
    private var showNoLyricsButton = false

    // 歌词加载代数计数器：每次调用 loadAndShowLrc 递增，异步结果只在接受时检查代数是否匹配，
    // 保证只有最新一次调用的结果生效，避免并发加载互相覆盖
    private var lrcLoadGeneration = 0

    // 歌词区当前对应的歌曲路径：切歌时立即清空上一首歌词，避免 SAF/网络加载期间旧歌词滞留
    private var lastLrcAudioPath: String? = null

    // ===== SAF 歌词保存 =====
    // 待保存的歌词内容（授权完成后写入）
    private var pendingSaveContent: String? = null

    // 待保存的文件名
    private var pendingSaveFileName: String? = null

    // 待保存的音频路径（保存时可能已切歌，避免保存到下一首的歌词文件）
    private var pendingSaveAudioPath: String? = null

    // SAF 目录选择器启动器：用户授权后持久化树 URI → 确认/创建保存目录 → 执行保存
    private val openDocumentTreeLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { treeUri ->
            if (treeUri != null) {
                LyricsSaveManager.saveTreeUri(this, treeUri)
                // 授权完成，先确认 Download/Qing/Lyrics 目录存在（不存在则创建）
                lifecycleScope.launch(Dispatchers.IO) {
                    val dirReady = LyricsSaveManager.ensureSaveDirExists(this@PlayerActivity)
                    withContext(Dispatchers.Main) {
                        if (dirReady) {
                            executePendingSave()
                        } else {
                            pendingSaveContent = null
                            pendingSaveFileName = null
                            pendingSaveAudioPath = null
                            Toast.makeText(
                                this@PlayerActivity,
                                getString(R.string.save_dir_create_failed),
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
            } else {
                // 用户取消选择，清理待保存数据
                pendingSaveContent = null
                pendingSaveFileName = null
                pendingSaveAudioPath = null
            }
        }

    // "开启歌词"用的 SAF 目录选择器：授权成功后按设置页开关的同一流程启用歌词并加载当前歌曲歌词
    private val enableLyricsTreeLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { treeUri ->
            if (treeUri != null) {
                LyricsSaveManager.saveTreeUri(this, treeUri)
                LyricsOptionsActivity.toggleLyricsEnabled(this, lifecycleScope, true)
                showLyricsAfterEnable()
            }
        }

    // 普通行颜色与高亮行颜色，进入/退出全屏时切换
    private var normalRowColor: Int = 0
    private var highlightRowColor: Int = 0

    // 缓存普通行字号，用于在非全屏时让高亮行字号与普通行一致（视觉上"禁止"高亮）
    private var normalRowTextSize: Int = 0
    private var highlightRowTextSize: Int = 0

    // 拖动选中行的独立颜色和字号，非全屏时也与普通行一致
    private var trySelectRowColor: Int = 0
    private var trySelectRowTextSize: Int = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPlayerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // 恢复歌词开关状态并初始化 LrcView
        syncLyricsEnabled()
        initLrcView()

        // 初始化adapter（初始为空）
        pagerAdapter = PlayerPagerAdapter(this)
        binding.viewPager.adapter = pagerAdapter

        // 配置ViewPager预加载：预加载前后各2页，避免切换时跳动感
        binding.viewPager.offscreenPageLimit = 2

        // 设置页面切换动画，提供更平滑的过渡效果
        binding.viewPager.setPageTransformer { page, position ->
            PlayerLayout.transformPage(page, position)
        }

        // 禁用轻扫切歌，需要拖动足够距离才翻页
        disableLightFling()

        // 向下箭头点击收起播放页面
        binding.ivCollapse.setOnClickListener {
            if (isLrcFullscreen) {
                exitLrcFullscreen()
            } else {
                finishAndAnimate()
            }
        }

        // topBar 向下箭头：收起播放页（带退场动画，覆盖控件默认的 finish()）。
        // 该箭头仅在非全屏时显示，歌词全屏时会隐藏，由 ivCollapse 负责退出全屏
        binding.dropdown.setOnClickListener {
            finishAndAnimate()
        }
        val expandPx = (48 * resources.displayMetrics.density).toInt()
        ViewUtil.expandTouchTarget(binding.dropdown, expandPx)

        // ivShare：分享当前播放歌曲的本地文件（与歌曲信息弹窗"分享本地文件"操作一致）
        binding.ivShare.setOnClickListener {
            val song = musicService?.currentSong?.value ?: return@setOnClickListener
            shareCurrentSong(song)
        }

        // ivEditCover：为当前播放歌曲设置本地封面副本（不改动音频文件）
        coverEditor = CoverEditorHelper(
            context = this,
            startImagePicker = {
                coverPickerLauncher.launch(ImagePicker.createIntent(this@PlayerActivity))
            },
            onCoverConfirmed = { song, coverPath -> saveSongCover(song, coverPath) }
        )
        binding.ivEditCover.setOnClickListener {
            val song = musicService?.currentSong?.value ?: return@setOnClickListener
            coverEditor.show(song)
        }
        ViewUtil.expandTouchTarget(binding.ivEditCover, expandPx)

        // ivLyrics：跳转歌词搜索页（与长按歌词区入口一致）
        binding.ivLyrics.setOnClickListener {
            val song = musicService?.currentSong?.value ?: return@setOnClickListener
            val intent = Intent(this@PlayerActivity, LrcSearchActivity::class.java).apply {
                putExtra(LrcSearchActivity.EXTRA_ARTIST, song.artist)
                putExtra(LrcSearchActivity.EXTRA_TITLE, song.title)
                putExtra(LrcSearchActivity.EXTRA_AUDIO_PATH, song.path)
            }
            leavingForLrcSearch = true
            startActivity(intent)
        }
        ViewUtil.expandTouchTarget(binding.ivLyrics, expandPx)

        // 注册绘制前监听：非全屏时持续把容器顶部锚到当前页 playPauseButton 底部
        binding.root.viewTreeObserver.addOnPreDrawListener(preDrawListener)

        // 注册返回键回调（替代已废弃的onBackPressed）
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (isLrcFullscreen) {
                    exitLrcFullscreen()
                } else {
                    finishAndAnimate()
                }
            }
        })

        bindMusicService()

        // 处理外部启动 intent（文件管理器 ACTION_VIEW）
        handleExternalIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // singleTask 下外部再次打开会走这里；更新 intent 供后续读取
        setIntent(intent)
        handleExternalIntent(intent)
    }

    /**
     * 处理外部音频文件打开请求（ACTION_VIEW）。
     * - 仅处理 ACTION_VIEW 且带 data 的 intent，其它走原流程。
     * - 解析 URI 构建 Song，并根据路径动态判断是否在排除目录内：
     *   在排除目录内 → 临时模式（不入库、不保存进度）；
     *   否则 → 永久模式（写入 DB、加入全库队列、保存进度）。
     * - 始终从头播放，即使当前正在播放同一首歌。
     * - service 未就绪时暂存 pendingExternal，onServiceConnected 消费。
     */
    private fun handleExternalIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_VIEW) return
        val uri: Uri = intent.data ?: return
        // 标记为外部文件播放会话
        isExternalPlayback = true
        lifecycleScope.launch(Dispatchers.IO) {
            val song = repository.buildSongFromExternalUri(uri)
            if (song == null) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(
                        this@PlayerActivity,
                        getString(R.string.cannot_open_audio),
                        Toast.LENGTH_SHORT
                    ).show()
                    finish()
                }
                return@launch
            }
            // 动态判断：路径在排除目录内 → 临时模式（不入库、不保存进度）
            val isTemp = repository.isPathExcluded(song.path)
            val finalSong = if (isTemp) song else repository.ensureSongInDb(song)
            withContext(Dispatchers.Main) {
                val svc = musicService
                if (svc != null) {
                    svc.playExternalSong(finalSong, isTemp)
                    pendingExternal = null
                } else {
                    // service 未就绪，暂存待 onServiceConnected 消费
                    pendingExternal = PendingExternal(finalSong, isTemp)
                }
            }
        }
    }

    fun applyPageTransformer() {
        binding.viewPager.doOnPreDraw {
            applyTransformToVisiblePages()
        }
    }

    private fun applyTransformToVisiblePages() {
        val pager = binding.viewPager
        val rv = pager.getChildAt(0) as? RecyclerView ?: return
        val currentItem = pager.currentItem
        for (i in 0 until rv.childCount) {
            val child = rv.getChildAt(i)
            val adapterPos = rv.getChildAdapterPosition(child)
            if (adapterPos != RecyclerView.NO_POSITION) {
                // ViewPager2 稳定态下 position ≈ adapterPos - currentItem
                val position = (adapterPos - currentItem).toFloat()
                PlayerLayout.transformPage(child, position)
            }
        }
    }

    /**
     * 禁用轻扫（fling）切歌：手指水平位移不足 MIN_SWIPE_DRAG_RATIO × 页宽时松手，
     * 作废这次手势并动画回到按下时的那一页，不切歌也不重播。
     *
     * ViewPager2 的翻页判定在内部 RecyclerView 的 SnapHelper fling 回调里（只看速度），
     * 没有对外开关；OnItemTouchListener 会在 RecyclerView 读取 UP 的 action 之前先收到
     * 同一个事件对象，所以在此把 action 改写为 CANCEL 即可阻止 fling。
     */
    private fun disableLightFling() {
        val pager = binding.viewPager
        val rv = pager.getChildAt(0) as? RecyclerView ?: return
        rv.addOnItemTouchListener(object : RecyclerView.OnItemTouchListener {
            private var downX = 0f
            private var downItem = 0

            override fun onInterceptTouchEvent(
                recyclerView: RecyclerView,
                event: MotionEvent
            ): Boolean {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = event.rawX
                        downItem = pager.currentItem
                    }

                    MotionEvent.ACTION_UP -> {
                        val minDrag = pager.width * PlayerLayout.MIN_SWIPE_DRAG_RATIO
                        // 只在播放页自身被拖动时介入，避免打断进度条、歌词等子 View 的手势
                        if (kotlin.math.abs(event.rawX - downX) < minDrag
                            && recyclerView.scrollState == RecyclerView.SCROLL_STATE_DRAGGING
                            && PlayerLayout.pageOffset(recyclerView, downItem) != 0
                        ) {
                            event.action = MotionEvent.ACTION_CANCEL
                            recyclerView.post {
                                val dx = PlayerLayout.pageOffset(recyclerView, downItem)
                                if (dx != 0) recyclerView.smoothScrollBy(dx, 0)
                            }
                        }
                    }
                }
                return false
            }

            override fun onTouchEvent(recyclerView: RecyclerView, event: MotionEvent) {}

            override fun onRequestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {}
        })
    }

    /**
     * 从 DataStore 恢复"显示歌词"的运行时状态。
     *
     * LrcFetcher.lyricsEnabled 是进程内存值，只有歌词设置页会同步它；进程重启后必须读回
     * 持久化状态，否则打开状态下歌词不会出现，关闭状态下"开启歌词"按钮也会消失。
     */
    private fun syncLyricsEnabled() {
        LrcFetcher.lyricsEnabled = runBlocking {
            try {
                applicationContext.lyricsDataStore.data.first()[LyricsOptionsActivity.LYRICS_ENABLED]
                    ?: LrcFetcher.lyricsEnabled
            } catch (e: Exception) {
                Log.e(TAG, "读取 lyrics_enabled 失败", e)
                LrcFetcher.lyricsEnabled
            }
        }
    }

    /**
     * 从 DataStore 读取字体大小设置并应用到 LrcView。
     * 非全屏模式：拖动选中行保持普通行字号；全屏模式：拖动选中行独立字号。
     */
    private fun applyFontSize() {
        val tier = runBlocking {
            try {
                val size =
                    applicationContext.lyricsDataStore.data.first()[LyricsOptionsActivity.FONT_SIZE]
                        ?: LyricsOptionsActivity.FONT_SIZE_MEDIUM
                size.coerceIn(0, 2)
            } catch (e: Exception) {
                Log.e(TAG, "读取 font_size 失败", e)
                LyricsOptionsActivity.FONT_SIZE_MEDIUM
            }
        }
        val sizes = PlayerLayout.fontSizeTiers[tier]
        normalRowTextSize = DisplayUtil.sp2px(this, sizes[0])
        highlightRowTextSize = DisplayUtil.sp2px(this, sizes[1])
        trySelectRowTextSize = DisplayUtil.sp2px(this, sizes[2])

        if (!::binding.isInitialized) return
        val setting = binding.lrcView.lrcSetting
            .setNormalRowTextSize(normalRowTextSize)
            .setHeightLightRowTextSize(highlightRowTextSize)
        if (isLrcFullscreen) {
            setting.setTrySelectRowTextSize(trySelectRowTextSize)
        } else {
            setting.setTrySelectRowTextSize(normalRowTextSize)
        }
        binding.lrcView.commitLrcSettings()
    }

    /**
     * 初始化 LrcView 配置
     */
    private fun initLrcView() {
        val lrcView = binding.lrcView

        // 从资源获取颜色，自动适配白天/黑夜模式
        this.normalRowColor = getColor(R.color.lrc_normal_row)
        val timeTextColor = getColor(R.color.lrc_time_text)

        // 高亮相关颜色使用主题色
        val typedValue = TypedValue()
        theme.resolveAttribute(
            com.google.android.material.R.attr.colorPrimary, typedValue, true
        )
        val themeColor = if (typedValue.resourceId != 0) {
            ContextCompat.getColor(this, typedValue.resourceId)
        } else {
            typedValue.data
        }
        this.highlightRowColor = ThemeSettingActivity.resolveHighlightColor(this)
        this.trySelectRowColor = (0x55000000 or (themeColor and 0x00FFFFFF))

        // 字号由 applyFontSize() 读取 DataStore 后设置（下方），此处仅提供默认值兜底
        this.normalRowTextSize = DisplayUtil.sp2px(this, 15)
        this.highlightRowTextSize = DisplayUtil.sp2px(this, 18)
        this.trySelectRowTextSize = DisplayUtil.sp2px(this, 16)

        // 配置歌词显示样式
        // 正常大小时：高亮行恢复醒目颜色（高亮当前播放行）；
        // 拖动选中行仍保持普通行样式（拖动文字不会带上选中色）。
        // 全屏时恢复为醒目的高亮色与大字号，便于拖动时定位当前行。
        lrcView.lrcSetting.setNormalRowColor(normalRowColor)
            .setTimeTextSize(DisplayUtil.sp2px(this, 14)).setSelectLineColor(themeColor)
            .setSelectLineTextSize(DisplayUtil.sp2px(this, 18)).setHeightRowColor(highlightRowColor)
            .setNormalRowTextSize(normalRowTextSize)
            .setHeightLightRowTextSize(highlightRowTextSize)
            .setTrySelectRowTextSize(normalRowTextSize).setTimeTextColor(timeTextColor)
            .setTrySelectRowColor(normalRowColor)
            // 默认不显示拖动指示器；进入全屏后再开启，退出全屏后关闭
            .setShowTimeText(false)
            .setShowTriangle(false)
            .setShowSelectLine(false)
            // 行间距：库默认 LinePadding=40px（约 13dp 额外间隔），视觉上偏大，收紧为 11dp
            .setLinePadding(DisplayUtil.dp2px(this, 11f))
        // 应用设置（确保 ShowTimeText/ShowTriangle 生效）
        lrcView.commitLrcSettings()
        // 三角形宽度默认 0，库只在 viewWidth>0 且 TriangleWidth==0 时按 viewWidth/50 赋默认值；
        // onCreate 时 viewWidth 仍是 0，显式指定像素宽度并在测量完成后再次 commit，确保三角形可见
        binding.lrcView.lrcSetting.setTriangleWidth(DisplayUtil.dp2px(this, 10f))
        binding.lrcView.post { binding.lrcView.commitLrcSettings() }

        // 滚动动画时长：库默认 400ms，调快为 250ms（seekbar 定位与切行滚动均生效）
        lrcView.automaticMoveAnimationDuration = 250

        // 应用字号设置（从 DataStore 读取字体大小偏好）
        applyFontSize()

        // "新建歌词"按钮：弹出歌词编辑对话框（空白编辑模式），保存后通过 SAF 写入 Download/Qing/Lyrics
        binding.btnCreateLyrics.setOnClickListener {
            val song = musicService?.currentSong?.value
            if (song == null) {
                Toast.makeText(this@PlayerActivity, getString(R.string.no_playing_song), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            // 在打开弹窗时即捕获音频路径，避免保存时已切歌导致写入到下一首的歌词文件
            val songPath = song.path
            // 以 LrcView 中心作为弹窗动画起点
            val location = IntArray(2)
            binding.lrcView.getLocationOnScreen(location)
            val centerX = location[0] + binding.lrcView.width / 2f
            val centerY = location[1] + binding.lrcView.height / 2f

            lrcPreviewDialog = LrcPreviewDialog(
                this@PlayerActivity,
                "",
                centerX,
                centerY,
                startInEditMode = true,
                onSave = { content -> saveLyrics(content, songPath) },
                // 新建场景保存空内容：不生成空文件
                onEmptySave = {
                    Toast.makeText(this@PlayerActivity, getString(R.string.lyrics_empty_not_saved), Toast.LENGTH_SHORT).show()
                },
                showSaveButton = false,
                // 传入歌手与歌名，弹窗内才显示「AI 生成」按钮
                aiArtist = song.artist,
                aiTitle = song.title,
                onAiGenerateClicked = { requestAiLrc(song) },
                // 弹窗关闭时取消该弹窗发起的生成请求
                onCancelAiRequest = { cancelAiLrcRequest() }
            ).also { it.show() }
        }

        // "开启歌词"按钮：歌词开关处于关闭时显示，点击与设置页打开"显示歌词"开关完全同流程
        binding.btnEnableLyrics.setOnClickListener {
            if (!LyricsOptionsActivity.toggleLyricsEnabled(this, lifecycleScope, true)) {
                // 无 SAF 歌词目录权限：先引导授权，回调里再启用
                enableLyricsTreeLauncher.launch(LyricsSaveManager.getInitialUri(this))
                return@setOnClickListener
            }
            showLyricsAfterEnable()
        }

        // 点击LrcView进入全屏显示
        lrcView.setOnClickListener {
            // 歌词功能未开启、或正处于"新建歌词"（无歌词）状态时不进全屏
            if (!LrcFetcher.lyricsEnabled || showNoLyricsButton) return@setOnClickListener
            showNoLyricsButton = false
            binding.btnCreateLyrics.visibility = View.GONE
            if (!isLrcFullscreen) {
                enterLrcFullscreen()
            }
        }

        // 长按LrcView（通过容器拦截，绕过 LrcView 不调用 super.onTouchEvent 的问题）
        // 全屏模式下：弹出本地歌词预览/编辑弹窗；非全屏：进入歌词搜索界面
        binding.lrcViewContainer.onLongPressListener = listener@{
            val song = musicService?.currentSong?.value
            if (song == null) {
                Toast.makeText(this@PlayerActivity, getString(R.string.no_playing_song), Toast.LENGTH_SHORT).show()
                return@listener
            }
            if (isLrcFullscreen) {
                showLrcPreviewForLocalFile(song.path)
            } else {
                val intent = Intent(this@PlayerActivity, LrcSearchActivity::class.java).apply {
                    putExtra(LrcSearchActivity.EXTRA_ARTIST, song.artist)
                    putExtra(LrcSearchActivity.EXTRA_TITLE, song.title)
                    putExtra(LrcSearchActivity.EXTRA_AUDIO_PATH, song.path)
                }
                leavingForLrcSearch = true
                startActivity(intent)
            }
        }
    }

    /** 当前显示的歌词预览对话框 */
    private var lrcPreviewDialog: LrcPreviewDialog? = null

    /** 进行中的 AI 歌词生成请求，页面销毁或弹窗关闭时取消 */
    private var aiLrcCall: Call? = null

    /**
     * 弹窗内「AI 生成」：先做配置前置校验，校验通过才发起生成；
     * 成功后把歌词正文回填到编辑区（光标置于末尾），失败 toast 提示。
     */
    private fun requestAiLrc(song: Song) {
        lifecycleScope.launch {
            val availability = AiLrcGenerator.checkAvailability(this@PlayerActivity)
            if (availability != AiLrcGenerator.Availability.READY) {
                AiSetupDialog.show(this@PlayerActivity, availability)
                return@launch
            }

            lrcPreviewDialog?.setAiGenerating(true, getString(R.string.ai_generating))

            aiLrcCall = AiLrcGenerator.generate(
                this@PlayerActivity,
                song.artist,
                song.title,
                { result ->
                    // 生成成功：回填编辑区，光标置于末尾，弹窗保持打开
                    aiLrcCall = null
                    lrcPreviewDialog?.setAiGenerating(false)
                    lrcPreviewDialog?.setGeneratedContent(result.lrcContent)
                },
                { message ->
                    // 生成失败：toast 具体失败文案（空文案时兜底通用提示），弹窗保持打开，编辑区内容不变
                    aiLrcCall = null
                    lrcPreviewDialog?.setAiGenerating(false)
                    Toast.makeText(
                        this@PlayerActivity,
                        message.ifBlank { getString(R.string.ai_lrc_failed) },
                        Toast.LENGTH_SHORT
                    ).show()
                }
            )
        }
    }

    /** 取消进行中的 AI 歌词生成请求（弹窗关闭或页面销毁时） */
    private fun cancelAiLrcRequest() {
        aiLrcCall?.cancel()
        aiLrcCall = null
    }

    /**
     * 全屏模式下长按 LrcView 时：从 Download/Qing/Lyrics 读取 .lrc 文件内容，弹出编辑预览对话框
     */
    private fun showLrcPreviewForLocalFile(audioPath: String) {
        val lrcFileName = File(audioPath).nameWithoutExtension + ".lrc"
        val content = LyricsSaveManager.readLrcFile(this, lrcFileName)
        if (content == null) {
            Toast.makeText(this, getString(R.string.local_lyrics_not_found), Toast.LENGTH_SHORT).show()
            return
        }

        // 以 LrcView 中心作为弹窗动画起点
        val location = IntArray(2)
        binding.lrcView.getLocationOnScreen(location)
        val centerX = location[0] + binding.lrcView.width / 2f
        val centerY = location[1] + binding.lrcView.height / 2f

        lrcPreviewDialog = LrcPreviewDialog(
            this,
            content,
            centerX,
            centerY,
            startInEditMode = true,
            onSave = { newContent -> saveLyrics(newContent, audioPath) },
            // 编辑已有歌词场景保存空内容：删掉本地歌词文件
            onEmptySave = { deleteLyricsFile(audioPath) },
            showSaveButton = false
        ).also { it.show() }
    }

    /**
     * 编辑弹窗里把歌词清空后点保存：删除本地歌词文件；若删的是当前播放歌曲，刷新 LrcView
     */
    private fun deleteLyricsFile(audioPath: String) {
        val fileName = File(audioPath).nameWithoutExtension + ".lrc"
        lifecycleScope.launch(Dispatchers.IO) {
            val deleted = LyricsSaveManager.deleteLrcFile(this@PlayerActivity, fileName)
            withContext(Dispatchers.Main) {
                Toast.makeText(
                    this@PlayerActivity,
                    if (deleted) getString(R.string.lyrics_delete_success) else getString(R.string.lyrics_delete_fail),
                    Toast.LENGTH_SHORT
                ).show()
                if (deleted && audioPath == musicService?.currentSong?.value?.path) {
                    reloadLrcView(audioPath)
                }
            }
        }
    }

    /**
     * 歌词保存入口（SAF 实现）：
     * 1. 检查是否拥有 Download 目录的 SAF 树 URI 权限——有则直接写入
     *    Download/Qing/Lyrics/ 目录（自动创建子目录）
     * 2. 无权限则缓存待保存数据，启动 SAF 选择器定位到 Download 目录引导用户授权
     *
     * 使用 SAF 树 URI + DocumentFile API 在授权目录内逐级操作。
     * 树 URI 授予的读写权限覆盖整个子树，无需系统级权限。
     *
     * @param content 要保存的歌词文本内容
     * @param audioPath 打开编辑弹窗时的音频路径。即便保存时已切到下一首，
     *                  也按此路径推导歌词文件名，避免覆盖到下一首的 .lrc 文件。
     */
    private fun saveLyrics(content: String, audioPath: String) {
        try {
            // 使用音频文件名（不含扩展名）作为歌词文件名，与歌曲文件名保持一致
            // 例如音频文件为 "a - b.mp3"，则保存为 "a - b.lrc"
            val fileName = File(audioPath).nameWithoutExtension + ".lrc"

            // 1. 先检查是否有保存的 tree URI（没有则无法创建目录，直接授权）
            if (!LyricsSaveManager.hasSavedTreeUri(this)) {
                Log.d(TAG, "saveLyrics: 无保存的 tree URI，启动目录选择器")
                Toast.makeText(this, getString(R.string.choose_download_dir_to_save), Toast.LENGTH_LONG).show()
                pendingSaveContent = content
                pendingSaveFileName = fileName
                pendingSaveAudioPath = audioPath
                openDocumentTreeLauncher.launch(LyricsSaveManager.getInitialUri(this))
                return
            }

            // 2. 有 tree URI，在 IO 协程中检查/创建目录
            lifecycleScope.launch(Dispatchers.IO) {
                val dirReady = LyricsSaveManager.ensureSaveDirExists(this@PlayerActivity)
                if (!dirReady) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(this@PlayerActivity, getString(R.string.save_dir_create_failed), Toast.LENGTH_SHORT)
                            .show()
                    }
                    return@launch
                }
                // 3. 目录就绪，再检查权限是否仍有效
                if (!LyricsSaveManager.isTreePermissionValid(this@PlayerActivity)) {
                    withContext(Dispatchers.Main) {
                        pendingSaveContent = content
                        pendingSaveFileName = fileName
                        pendingSaveAudioPath = audioPath
                        openDocumentTreeLauncher.launch(LyricsSaveManager.getInitialUri(this@PlayerActivity))
                    }
                    return@launch
                }
                // 4. 目录就绪且权限有效，执行写入
                withContext(Dispatchers.Main) {
                    performSave(fileName, content, audioPath)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "saveLyrics 异常: ${e.javaClass.name}: ${e.message}", e)
            Toast.makeText(this, getString(R.string.save_failed_with_msg, e.message ?: ""), Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * 执行实际的保存写入操作（在协程内完成 IO）。
     * 目录已在 SAF 回调中确认存在，此处直接写入。
     * 保存成功后自动刷新 LrcView 显示（仅当被编辑的歌曲仍是当前播放歌曲时）。
     *
     * @param fileName 歌词文件名（按打开弹窗时的音频路径推导）
     * @param content 要保存的歌词文本内容
     * @param audioPath 打开编辑弹窗时的音频路径，用于判断是否仍为当前播放歌曲以决定是否刷新 LrcView
     */
    private fun performSave(fileName: String, content: String, audioPath: String) {
        lifecycleScope.launch(Dispatchers.IO) {
            val success = LyricsSaveManager.writeLrcFile(this@PlayerActivity, fileName, content)
            withContext(Dispatchers.Main) {
                Toast.makeText(
                    this@PlayerActivity,
                    if (success) getString(R.string.lyrics_save_success) else getString(R.string.lyrics_save_fail),
                    Toast.LENGTH_SHORT
                ).show()
                // 保存成功后刷新 LrcView 显示
                // 仅当被编辑的歌曲仍是当前播放歌曲时才刷新；若已切歌，无需在此刷新
                // （当前正在播放另一首歌，刷新反而会显示错乱的歌词）
                if (success && audioPath == musicService?.currentSong?.value?.path) {
                    reloadLrcView(audioPath)
                }
            }
        }
    }

    /**
     * 用户授权 SAF 目录后，执行之前缓存的待保存写入。
     */
    private fun executePendingSave() {
        val content = pendingSaveContent ?: return
        val fileName = pendingSaveFileName ?: return
        val audioPath = pendingSaveAudioPath ?: return
        pendingSaveContent = null
        pendingSaveFileName = null
        pendingSaveAudioPath = null
        performSave(fileName, content, audioPath)
    }

    /**
     * 重新加载 LrcView 数据（从 Download/Qing/Lyrics 解析 .lrc 文件并刷新视图）
     * 文件不存在（如清空内容保存后已删除）时回到"无歌词"状态并显示"新建歌词"按钮
     */
    private fun reloadLrcView(audioPath: String) {
        lifecycleScope.launch {
            try {
                val lrcRows = loadLrcFromDocuments(audioPath)
                if (!lrcRows.isNullOrEmpty()) {
                    showNoLyricsButton = false
                    binding.btnCreateLyrics.visibility = View.GONE
                    binding.lrcView.setLrcData(applyTimeLabelToRows(lrcRows))
                    binding.lrcView.visibility = View.VISIBLE
                    // 同步到当前播放位置
                    val pos = musicService?.getCurrentPosition() ?: 0
                    binding.lrcView.seekLrcToTime(pos.toLong())
                } else {
                    showNoLyricsButton = true
                    // 用户刚主动删除歌词，本次运行内不再自动网络搜索，避免歌词"复活"
                    noLyricsConfirmedPaths.add(audioPath)
                    binding.lrcView.setLrcData(emptyList())
                    binding.lrcView.visibility = View.GONE
                    if (isLrcFullscreen) {
                        // 全屏下删除当前歌曲歌词：退出全屏（退出动画结束时会显示"新建歌词"按钮）
                        exitLrcFullscreen()
                    } else {
                        updateLyricsButtonsVisibility()
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "重载歌词失败: ${e.message}", e)
            }
        }
    }

    /**
     * 将当前高亮歌词行立即滚动到 LrcView 垂直中心。
     *
     * 背景：LrcView(V1.4) 只在播放进度回调驱动 seekLrcToTime 时居中，且
     * StartMoveAnimation 在"目标行 == 当前高亮行"时直接 return。因此进入/退出全屏
     * 改变高度后，要等下一句歌词切换（甚至暂停时永远不会）才会重新居中。
     *
     * 在 doOnPreDraw（确保已按新高度完成测量）中调用 fork 开放的公共 API，
     * 即时生效，与播放/暂停状态无关。
     */
    private fun snapLrcHighlightToCenter() {
        binding.lrcView.doOnPreDraw {
            binding.lrcView.cancelMoveAnimation()
            binding.lrcView.recenterHighlightImmediate()
        }
    }

    /**
     * 应用歌词数据并立即定位到 [position] 对应的歌词行：无动画、无首行闪烁。
     *
     * 灭屏再亮屏时走 onResume → loadAndShowLrc → setLrcData。而 setLrcData 会把
     * 高亮下标、首行偏移全部重置为 0，导致第一帧高亮第一行，之后要等播放进度
     * 回调驱动 seekLrcToTime 才滚到当前播放行（暂停时更久）。
     *
     * fork 开放的 positionToTimeImmediate 在首帧绘制前完成行布局生成与
     * "行盒居中 + 终点锁相位"定位，使第一帧即为正确状态。
     *
     * @return true 表示已立即定位；false 表示视图尺寸未就绪，调用方可下一帧重试
     */
    private fun applyLrcRowsImmediate(rows: List<LrcRow>, position: Long): Boolean {
        val view = binding.lrcView
        if (view.height <= 0 || view.width <= 0) return false
        // setLrcData 内部重置高亮/偏移；positionToTimeImmediate 幂等触发布局并即时定位
        view.setLrcData(rows)
        return view.positionToTimeImmediate(position)
    }

    /**
     * 立即（无动画）把歌词定位到 [position] 对应行并垂直居中（含终点锁相位）。
     * 要求歌词数据已通过 setLrcData 设置。
     *
     * @return true 成功；false 数据/尺寸未就绪，调用方应回退到 seekLrcToTime
     */
    private fun positionLrcImmediate(position: Long): Boolean =
        binding.lrcView.positionToTimeImmediate(position)

    /**
     * 即时应用歌词并定位到 [position]；若视图尚未完成测量（如服务在 onCreate 中
     * 同步连接、协程极快返回时 height 仍为 0），延迟到下一帧绘制前重试，
     * 保证第一帧高亮的就是 [position] 对应行，不会先闪现第一行。
     */
    private fun applyLrcRowsWhenReady(rows: List<LrcRow>, position: Long) {
        if (applyLrcRowsImmediate(rows, position)) return
        binding.lrcView.doOnPreDraw {
            if (!applyLrcRowsImmediate(rows, position)) {
                // 重试仍失败（如反射异常）：回退普通流程
                binding.lrcView.setLrcData(rows)
            }
        }
    }

    /**
     * 进入歌词全屏模式
     * ViewPager向上滑出消失，LrcView向上滑入全屏显示
     */
    private fun enterLrcFullscreen() {
        if (isLrcFullscreen) return
        isLrcFullscreen = true
        // 记录进入全屏时的歌曲路径，切歌判断用
        fullscreenSongPath = musicService?.currentSong?.value?.path
        // 进入全屏时隐藏"新建歌词"按钮
        binding.btnCreateLyrics.visibility = View.GONE
        // 全屏：显示居中收起箭头，隐藏 topBar 向下箭头、修改封面和分享按钮
        binding.ivCollapse.visibility = View.VISIBLE
        binding.dropdown.visibility = View.GONE
        binding.ivLyrics.visibility = View.GONE
        binding.ivEditCover.visibility = View.GONE
        binding.ivShare.visibility = View.GONE

        // 容器顶部位于 topBar 下方、底部撑满父布局（不使用百分比高度、不设 topMargin）
        val containerParams = binding.lrcViewContainer.layoutParams as ConstraintLayout.LayoutParams
        containerParams.height = 0 // 0dp，配合上下约束填满可用空间
        containerParams.topToTop = ConstraintLayout.LayoutParams.UNSET
        containerParams.topToBottom = R.id.topBar
        containerParams.topMargin = 0
        containerParams.bottomToBottom = ConstraintLayout.LayoutParams.PARENT_ID
        containerParams.marginStart = 0
        containerParams.marginEnd = 0
        binding.lrcViewContainer.layoutParams = containerParams

        // LrcView 在 FrameLayout 容器内撑满
        val lrcParams = binding.lrcView.layoutParams as android.widget.FrameLayout.LayoutParams
        lrcParams.height = android.widget.FrameLayout.LayoutParams.MATCH_PARENT
        binding.lrcView.layoutParams = lrcParams
        binding.lrcView.visibility = View.VISIBLE

        // ViewPager向上滑出动画 (XML定义)
        val slideOutUp = AnimationUtils.loadAnimation(this, R.anim.slide_out_up)
        slideOutUp.setAnimationListener(object :
            android.view.animation.Animation.AnimationListener {
            override fun onAnimationStart(animation: android.view.animation.Animation?) {}
            override fun onAnimationEnd(animation: android.view.animation.Animation?) {
                binding.viewPager.visibility = View.GONE
            }

            override fun onAnimationRepeat(animation: android.view.animation.Animation?) {}
        })
        binding.viewPager.startAnimation(slideOutUp)

        // LrcView向上滑入全屏动画 (XML定义)
        val slideUpIn = AnimationUtils.loadAnimation(this, R.anim.slide_up_in)
        slideUpIn.startOffset = 0
        binding.lrcView.startAnimation(slideUpIn)

        // 全屏模式：开启拖动时间标签 + 三角形指示器，高亮行+拖动选中行恢复醒目颜色和字号
        binding.lrcView.lrcSetting.setShowTimeText(true).setShowTriangle(true)
            .setShowSelectLine(true)
            .setHeightRowColor(highlightRowColor)
            .setHeightLightRowTextSize(highlightRowTextSize)
            .setTrySelectRowColor(trySelectRowColor)
            .setTrySelectRowTextSize(trySelectRowTextSize)
        commitLrcSettingsAndSnap()
    }

    /**
     * 提交歌词设置并在新布局下把当前高亮行立即滚动到垂直中心
     */
    private fun commitLrcSettingsAndSnap() {
        binding.lrcView.commitLrcSettings()
        snapLrcHighlightToCenter()
    }

    /**
     * 退出歌词全屏模式
     * LrcView向下滑出，ViewPager向下滑入恢复显示
     */
    private fun exitLrcFullscreen() {
        if (!isLrcFullscreen) return
        isLrcFullscreen = false
        // 清除全屏歌曲路径标记
        fullscreenSongPath = null

        // ViewPager向下滑入动画 (XML定义)
        val slideInDown = AnimationUtils.loadAnimation(this, R.anim.slide_in_down)
        slideInDown.startOffset = 0
        binding.viewPager.visibility = View.VISIBLE
        binding.viewPager.startAnimation(slideInDown)

        // LrcView向下滑出动画 (XML定义)
        val slideOutDown = AnimationUtils.loadAnimation(this, R.anim.slide_out_down)
        slideOutDown.setAnimationListener(object :
            android.view.animation.Animation.AnimationListener {
            override fun onAnimationStart(animation: android.view.animation.Animation?) {}
            override fun onAnimationEnd(animation: android.view.animation.Animation?) {
                // 退出全屏后，若无歌词则重新显示"新建歌词"按钮
                updateLyricsButtonsVisibility()
                // 退出全屏：隐藏居中收起箭头，恢复 topBar 向下箭头、修改封面和分享按钮
                binding.ivCollapse.visibility = View.GONE
                binding.dropdown.visibility = View.VISIBLE
                binding.ivLyrics.visibility = View.VISIBLE
                binding.ivEditCover.visibility = View.VISIBLE
                binding.ivShare.visibility = View.VISIBLE
                // 恢复容器非全屏布局：左右 16dp、底部 24dp；
                // 顶部动态锚到当前页 playPauseButton 底部（不使用百分比高度）
                val containerParams =
                    binding.lrcViewContainer.layoutParams as ConstraintLayout.LayoutParams
                containerParams.height = 0
                containerParams.topToBottom = ConstraintLayout.LayoutParams.UNSET
                containerParams.bottomToBottom = ConstraintLayout.LayoutParams.PARENT_ID
                containerParams.marginStart = DisplayUtil.dp2px(this@PlayerActivity, 16f)
                containerParams.marginEnd = DisplayUtil.dp2px(this@PlayerActivity, 16f)
                binding.lrcViewContainer.layoutParams = containerParams
                applyNonFullscreenTopMargin(force = true)

                // 恢复 LrcView 在 FrameLayout 内撑满
                val lrcParams =
                    binding.lrcView.layoutParams as android.widget.FrameLayout.LayoutParams
                lrcParams.height = android.widget.FrameLayout.LayoutParams.MATCH_PARENT
                binding.lrcView.layoutParams = lrcParams

                // 退出全屏：关闭拖动时间标签 + 三角形指示器
                // 高亮行恢复为醒目颜色（非全屏下仍高亮当前播放行）
                // 拖动选中行保持普通行样式（拖动文字不带选中色）
                binding.lrcView.lrcSetting.setShowTimeText(false).setShowTriangle(false)
                    .setShowSelectLine(false)
                    .setHeightRowColor(highlightRowColor)
                    .setHeightLightRowTextSize(highlightRowTextSize)
                    .setTrySelectRowColor(normalRowColor)
                    .setTrySelectRowTextSize(normalRowTextSize)
                commitLrcSettingsAndSnap()
            }

            override fun onAnimationRepeat(animation: android.view.animation.Animation?) {}
        })
        binding.lrcView.startAnimation(slideOutDown)
    }

    /**
     * 从 ViewPager2 当前页面查找 playPauseButton。
     * ViewPager2 内部第一层为 RecyclerView，其 item 视图即 PlayerFragment 根视图。
     */
    private fun findCurrentPlayPauseButton(): View? {
        val rv = binding.viewPager.getChildAt(0) as? RecyclerView ?: return null
        for (i in 0 until rv.childCount) {
            val itemView = rv.getChildAt(i)
            if (rv.getChildAdapterPosition(itemView) == binding.viewPager.currentItem) {
                return itemView.findViewById(R.id.playPauseButton)
            }
        }
        return null
    }

    /**
     * 非全屏时把 lrcViewContainer 顶部锚到当前页 playPauseButton 底部。
     *
     * playPauseButton 位于 ViewPager2 的 Fragment 内，不是 ConstraintLayout
     * 的直接子 View，无法直接建立约束（预加载的多个 Fragment 还存在同 ID 按钮），
     * 因此采用：topToTop=parent + 动态 topMargin（按钮底部相对根布局的 Y 值 + lrcTopGap）。
     * 由 preDrawListener 在每帧绘制前调用；值未变化时不重复设置，避免布局循环。
     *
     * @param force true 时强制重新应用（如刚退出全屏）
     */
    private fun applyNonFullscreenTopMargin(force: Boolean = false) {
        if (isLrcFullscreen) return
        val button = findCurrentPlayPauseButton() ?: return
        val rootLocation = IntArray(2)
        binding.root.getLocationOnScreen(rootLocation)
        val buttonLocation = IntArray(2)
        button.getLocationOnScreen(buttonLocation)
        val buttonBottom = buttonLocation[1] + button.height - rootLocation[1]
        if (buttonBottom <= 0) return
        val targetTop = buttonBottom + lrcTopGap

        val params = binding.lrcViewContainer.layoutParams as ConstraintLayout.LayoutParams
        if (!force &&
            params.topToTop == ConstraintLayout.LayoutParams.PARENT_ID &&
            params.topToBottom == ConstraintLayout.LayoutParams.UNSET &&
            params.topMargin == targetTop
        ) {
            return
        }
        params.topToTop = ConstraintLayout.LayoutParams.PARENT_ID
        params.topToBottom = ConstraintLayout.LayoutParams.UNSET
        params.topMargin = targetTop
        binding.lrcViewContainer.layoutParams = params
    }

    /**
     * 检查是否拥有有效的 SAF 树 URI 权限
     */
    private fun hasValidSafPermission(): Boolean {
        return LyricsSaveManager.hasSavedTreeUri(this) &&
                LyricsSaveManager.isTreePermissionValid(this)
    }

    /**
     * 从 Download/Qing/Lyrics 加载歌词
     */
    private suspend fun loadLrcFromDocuments(audioPath: String): List<LrcRow>? {
        return withContext(Dispatchers.IO) {
            val fileName = File(audioPath).nameWithoutExtension + ".lrc"
            val content = LyricsSaveManager.readLrcFile(this@PlayerActivity, fileName)
                ?: return@withContext null
            LrcHelper.parseLrcContent(this@PlayerActivity, content)
        }
    }

    /**
     * 关闭歌词功能并同步开关状态
     */
    private fun disableLyrics() {
        showNoLyricsButton = false
        binding.lrcView.setLrcData(emptyList())
        binding.lrcView.visibility = View.GONE
        binding.lrcSearchingBar.visibility = View.GONE
        LyricsOptionsActivity.toggleLyricsEnabled(this, lifecycleScope, false)
        updateLyricsButtonsVisibility()
    }

    /**
     * 加载并显示歌词，优先级：Download/Qing/Lyrics > 网络下载。
     * 无 SAF 权限时不显示歌词、不下载，并关闭歌词开关。
     *
     * @param syncPosition 非 null 时（如 onResume 灭屏亮屏恢复），数据应用后立即
     *                     定位到该播放位置，避免 setLrcData 重置导致首帧高亮第一行；
     *                     null 时保持原有加载动画流程
     */
    private fun loadAndShowLrc(
        audioPath: String,
        syncPosition: Long? = null
    ) {
        Log.d(TAG, "loadAndShowLrc: path=$audioPath")
        // 歌词功能被关闭时，清空并隐藏 LrcView，在原位显示"开启歌词"按钮
        if (!LrcFetcher.lyricsEnabled) {
            showNoLyricsButton = false
            binding.lrcView.setLrcData(emptyList())
            binding.lrcView.visibility = View.GONE
            updateLyricsButtonsVisibility()
            return
        }
        // 切换到不同歌曲时，如果LrcView处于全屏状态，才退出全屏；
        // 同一首歌（如 onResume 重新加载歌词）保持全屏不变
        if (isLrcFullscreen && audioPath != fullscreenSongPath) {
            exitLrcFullscreen()
        }

        val myGeneration = ++lrcLoadGeneration
        if (audioPath != lastLrcAudioPath) {
            // 切歌瞬间：立即清空上一首歌词与"新建歌词"按钮；
            // 搜索提示要等确认本地无歌词、发起网络下载时才显示，本地命中不闪 loading
            lastLrcAudioPath = audioPath
            showNoLyricsButton = false
            binding.lrcView.setLrcData(emptyList())
            binding.lrcView.visibility = View.GONE
            binding.btnCreateLyrics.visibility = View.GONE
        }
        binding.lrcSearchingBar.visibility = View.GONE
        lifecycleScope.launch {
            try {
                // 1. SAF 权限前置检查——无权限则关闭歌词开关，不显示不下载
                if (!hasValidSafPermission()) {
                    Log.d(TAG, "无 SAF 权限，关闭歌词功能")
                    disableLyrics()
                    return@launch
                }
                // 2. Download 优先
                val docsRows = loadLrcFromDocuments(audioPath)
                Log.d(TAG, "loadLrcFromDocuments 返回: ${docsRows?.size ?: "null"} 行")
                // 检查代数：若加载期间有新的 loadAndShowLrc 调用，丢弃本次结果
                if (lrcLoadGeneration != myGeneration) {
                    Log.d(TAG, "歌词加载已过时(generation=$myGeneration, current=$lrcLoadGeneration)，丢弃: $audioPath")
                    return@launch
                }
                if (!docsRows.isNullOrEmpty()) {
                    showNoLyricsButton = false
                    binding.btnCreateLyrics.visibility = View.GONE
                    val displayRows = applyTimeLabelToRows(docsRows)
                    if (syncPosition != null) {
                        // 即时定位（视图未就绪时等下一帧），首帧即为当前播放行
                        applyLrcRowsWhenReady(displayRows, syncPosition)
                    } else {
                        binding.lrcView.setLrcData(displayRows)
                    }
                    binding.lrcView.visibility = View.VISIBLE
                    Log.d(TAG, "Download 歌词加载成功: ${docsRows.size} 行")
                    return@launch
                }
                // 3. 网络兜底：已确认无结果的歌曲直接显示"新建歌词"，不再重复搜索；
                //    搜索失败不标记，下次（含 onResume）可重试
                binding.lrcView.setLrcData(emptyList())
                binding.lrcView.visibility = View.GONE
                if (audioPath in noLyricsConfirmedPaths) {
                    Log.d(TAG, "网络歌词已确认无结果，跳过搜索: $audioPath")
                    showNoLyricsButton = true
                    updateLyricsButtonsVisibility()
                    return@launch
                }
                binding.lrcSearchingBar.visibility = View.VISIBLE
                binding.btnCreateLyrics.visibility = View.GONE
                Log.d(TAG, "Download 无歌词，尝试网络下载")
                fetchLrcFromNetwork(audioPath, myGeneration, syncPosition)
            } catch (e: Exception) {
                binding.lrcView.visibility = View.GONE
                Log.e(TAG, "加载歌词失败", e)
            }
        }
    }

    /**
     * 更新歌词区两个互斥按钮的可见性：歌词功能关闭时在原位显示"开启歌词"；
     * 开启后仅当标记为无歌词且 LrcView 未处于全屏时显示"新建歌词"
     */
    private fun updateLyricsButtonsVisibility() {
        if (!LrcFetcher.lyricsEnabled) {
            binding.btnEnableLyrics.visibility = View.VISIBLE
            binding.btnCreateLyrics.visibility = View.GONE
            return
        }
        binding.btnEnableLyrics.visibility = View.GONE
        binding.btnCreateLyrics.visibility =
            if (showNoLyricsButton && !isLrcFullscreen) View.VISIBLE else View.GONE
    }

    /**
     * 歌词刚被开启：刷新按钮可见性并立即加载当前歌曲歌词
     */
    private fun showLyricsAfterEnable() {
        updateLyricsButtonsVisibility()
        musicService?.currentSong?.value?.let { loadAndShowLrc(it.path) }
    }

    /**
     * 从网络下载歌词，下载成功后刷新 LrcView
     *
     * @param syncPosition 非 null 时下载成功后立即定位到该播放位置，避免首帧高亮第一行
     */
    private fun fetchLrcFromNetwork(
        audioPath: String,
        generation: Int,
        syncPosition: Long? = null
    ) {
        LrcFetcher.fetchLrc(this@PlayerActivity, audioPath, object : LrcFetcher.LrcFetchCallback {
            override fun onSuccess(lrcFileName: String) {
                lifecycleScope.launch {
                    // 检查代数：若下载期间有新的 loadAndShowLrc 调用，丢弃本次结果
                    if (lrcLoadGeneration != generation) {
                        Log.d(TAG, "网络歌词加载已过时(generation=$generation, current=$lrcLoadGeneration)，丢弃: $audioPath")
                        return@launch
                    }
                    binding.lrcSearchingBar.visibility = View.GONE
                    try {
                        val lrcRows = loadLrcFromDocuments(audioPath)
                        if (!lrcRows.isNullOrEmpty()) {
                            showNoLyricsButton = false
                            binding.btnCreateLyrics.visibility = View.GONE
                            val displayRows = applyTimeLabelToRows(lrcRows)
                            if (syncPosition != null) {
                                applyLrcRowsWhenReady(displayRows, syncPosition)
                            } else {
                                binding.lrcView.setLrcData(displayRows)
                            }
                            binding.lrcView.visibility = View.VISIBLE
                            Log.d(TAG, "网络歌词加载成功: ${lrcRows.size} 行")
                        } else {
                            // 下载成功但内容不可用，等同无结果，不再重复自动搜索
                            noLyricsConfirmedPaths.add(audioPath)
                            showNoLyricsButton = true
                            updateLyricsButtonsVisibility()
                            binding.lrcView.visibility = View.GONE
                            Log.d(TAG, "下载的歌词文件解析为空")
                        }
                    } catch (e: Exception) {
                        binding.lrcView.visibility = View.GONE
                        Log.e(TAG, "加载网络歌词失败", e)
                    }
                }
            }

            override fun onFileExists(lrcFileName: String) {
                // 已在 loadAndShowLrc 中处理本地文件，此处仅收起"正在搜索歌词"提示，避免卡在加载态
                Log.d(TAG, "歌词文件已存在（回调）: $lrcFileName")
                runOnUiThread {
                    if (lrcLoadGeneration == generation) {
                        binding.lrcSearchingBar.visibility = View.GONE
                    }
                }
            }

            override fun onNoLyricsFound() {
                lifecycleScope.launch {
                    // 代数不匹配说明已有更新的歌词请求，不应影响新歌曲的状态
                    if (lrcLoadGeneration != generation) return@launch
                    binding.lrcSearchingBar.visibility = View.GONE
                    // 标记已确认无结果，之后不再自动搜索
                    noLyricsConfirmedPaths.add(audioPath)
                    showNoLyricsButton = true
                    updateLyricsButtonsVisibility()
                    binding.lrcView.visibility = View.GONE
                    Log.d(TAG, "未搜索到网络歌词，显示新建歌词按钮")
                }
            }

            override fun onFailure(message: String) {
                lifecycleScope.launch {
                    if (lrcLoadGeneration != generation) return@launch
                    binding.lrcSearchingBar.visibility = View.GONE
                    showNoLyricsButton = true
                    updateLyricsButtonsVisibility()
                    binding.lrcView.visibility = View.GONE
                    Log.e(TAG, "网络下载歌词失败: $message")
                }
            }
        })
    }

    /**
     * 观察播放位置变化，同步更新歌词显示
     * 使用 seekLrcToTime 方法，传入当前播放位置（毫秒）
     * 方法内部会找到 CurrentRowTime <= position 的歌词行并滚动到该位置。
     * 抑制窗口内（亮屏恢复/seekbar 拖动）忽略所有更新，避免旧进度驱动动画跳到错误行
     */
    private fun observeCurrentPosition() {
        musicService?.let { service ->
            service.currentPosition.observe(this) { position ->
                if (positionUpdateSuppressed) return@observe
                // 将播放进度（毫秒）传递给 LrcView，滚动到对应歌词行
                binding.lrcView.seekLrcToTime(position.toLong())
            }
        }
    }

    /**
     * 开启进度更新抑制窗口：窗口内观察者忽略一切进度，结束时按实际位置无动画重定位。
     * 重复调用会重置窗口（拖动 seekbar 时持续续期）。
     */
    private fun beginPositionSuppress(durationMs: Long) {
        positionUpdateSuppressed = true
        scrollDebounceHandler.removeCallbacks(endSuppressRunnable)
        scrollDebounceHandler.postDelayed(endSuppressRunnable, durationMs)
    }

    /**
     * 抑制窗口结束：按 MediaPlayer 实际位置无动画重新定位歌词，随后恢复正常更新
     */
    private fun endPositionSuppress() {
        positionUpdateSuppressed = false
        val position = musicService?.getCurrentPosition() ?: return
        positionLrcImmediate(position.toLong())
    }

    /**
     * 用户正在拖动（或点击）seekbar，由 PlayerFragment 在每次 progress 变化时回调：
     * 1. 续期进度抑制窗口（异步 seek 期间进度线程可能读到旧位置）
     * 2. 取消可能在播放中的滚动动画（如松手动画未结束又再次拖动）
     * 拖动期间歌词保持原位不动，避免逐帧跳变；松手时才播放滚动动画
     */
    fun onUserSeeking() {
        beginPositionSuppress(SEEK_SUPPRESS_MS)
        binding.lrcView.cancelMoveAnimation()
    }

    /**
     * 用户松手结束 seekbar 操作，由 PlayerFragment 在 onStopTrackingTouch 回调。
     * 调用库的 seekLrcToTime：目标行与当前高亮行不同时，库用 400ms ValueAnimator
     * 平滑滚动过去（库内部会先取消旧动画）；目标行相同则直接 return（无需滚动）。
     * 抑制窗口覆盖异步 seek 生效期，窗口结束再按实际位置校正一次终态
     */
    fun onUserSeekEnd(position: Int) {
        beginPositionSuppress(SEEK_SUPPRESS_MS)
        binding.lrcView.seekLrcToTime(position.toLong())
    }

    private fun setupViewPager() {
        musicService?.let { service ->
            // 设置页面切换监听（只注册一次）
            binding.viewPager.registerOnPageChangeCallback(object :
                androidx.viewpager2.widget.ViewPager2.OnPageChangeCallback() {
                override fun onPageScrolled(
                    position: Int, positionOffset: Float, positionOffsetPixels: Int
                ) {
                    super.onPageScrolled(position, positionOffset, positionOffsetPixels)
                    // 标记用户正在滑动
                    isUserScrolling = positionOffsetPixels != 0
                }

                override fun onPageScrollStateChanged(state: Int) {
                    super.onPageScrollStateChanged(state)
                    // 当滑动状态改变时
                    when (state) {
                        androidx.viewpager2.widget.ViewPager2.SCROLL_STATE_IDLE -> {
                            // 滑动停止
                            isUserScrolling = false
                        }

                        androidx.viewpager2.widget.ViewPager2.SCROLL_STATE_DRAGGING, androidx.viewpager2.widget.ViewPager2.SCROLL_STATE_SETTLING -> {
                            // 用户开始滑动
                            isUserScrolling = true
                        }
                    }
                }

                override fun onPageSelected(position: Int) {
                    super.onPageSelected(position)
                    // 只在用户滑动时处理，代码设置时不处理
                    if (!isProgrammaticSetItem) {
                        handlePageSelected(position)
                    }
                }
            })

            // 标记为初始设置
            isInitialSetup = true
            // 标记为代码设置
            isProgrammaticSetItem = true

            // 检查是否有歌曲列表
            val songs = service.getSongList()
            if (songs.isEmpty()) {
                if (!isExternalPlayback) {
                    // 没有歌曲，显示空状态
                    showEmptyState()
                    // 尝试从数据库加载
                    loadSongsFromDatabase(service)
                }
            } else {
                if (isExternalPlayback) {
                    // 外部播放正在处理中，不要覆盖即将播放的外部歌曲
                } else {
                    // 有歌曲，隐藏空状态
                    hideEmptyState()

                    // 找到当前播放歌曲在列表中的位置
                    val currentSong = service.currentSong.value
                    val startPosition = if (currentSong != null) {
                        val index = songs.indexOfFirst { it.id == currentSong.id }
                        if (index >= 0) {
                            Log.d(TAG, "Found current song at position $index")
                            index
                        } else {
                            Log.w(
                                TAG,
                                "Current song not in list, using index ${service.currentIndex}"
                            )
                            service.currentIndex
                        }
                    } else {
                        Log.d(TAG, "No current song, using index ${service.currentIndex}")
                        service.currentIndex
                    }

                    // 设置初始歌曲
                    pagerAdapter.updateSongs(songs, startPosition)
                    Log.d(
                        TAG,
                        "Initialized ViewPager with ${songs.size} songs, starting at position $startPosition"
                    )

                    // 重要：确保初始设置时不触发播放
                    // 只更新当前歌曲，不播放
                    Log.d(TAG, "Setting current song: ${songs[startPosition].title}")
                    service.setCurrentSong(songs[startPosition])
                }
            }

            // 初始设置完成
            isProgrammaticSetItem = false
            isInitialSetup = false

            // 对齐到正在播放的歌；首帧布局前再兜一次，因为 updateSongs 的
            // notifyDataSetChanged 还没应用，前一次 setCurrentItem 可能被挂起的整表刷新吃掉
            syncPagerToPlayingSong()
            binding.viewPager.doOnPreDraw { syncPagerToPlayingSong() }
        }
    }

    private fun observeCurrentSong() {
        musicService?.let { service ->
            // 观察当前歌曲变化，同步ViewPager位置和歌词
            service.currentSong.observe(this) { song ->
                // 同一首歌的记录刷新（如改封面后重新派发）也重新取色，让背景跟随新封面；
                // 页面各自背景由 PlayerFragment 处理，这里负责窗口与顶栏
                song?.let { applyWindowBackground(it) }

                // 同一首歌的记录刷新（如封面改写后重新派发）：页面位置与歌词都无需重做
                val isSameSongRefresh = song?.id == lastHandledSongId
                song?.let { lastHandledSongId = it.id }

                // 换歌就收起修改封面弹窗：弹窗编辑的是打开时那一首，留着会让用户
                // 以为点"确定更换"是给当前播放的歌设封面
                if (!isSameSongRefresh) coverEditor.dismissForSongChange()

                if (isHandlingSongChange) return@observe
                if (isSameSongRefresh) return@observe

                song?.let {
                    // 如果是初始设置，不处理
                    if (isInitialSetup) return@observe

                    // 首次加载（打开 PlayerActivity）：传入当前播放位置即时定位，
                    // 避免"先高亮第一行、再滚动到当前行"；之后切歌走正常动画流程
                    if (!hasInitiallyLoadedLrc) {
                        hasInitiallyLoadedLrc = true
                        loadAndShowLrc(it.path, service.getCurrentPosition().toLong())
                    } else {
                        // 加载歌词
                        loadAndShowLrc(it.path)
                    }

                    val currentSongs = pagerAdapter.songs
                    if (currentSongs.isNotEmpty()) {
                        val index = currentSongs.indexOfFirst { it.id == song.id }
                        if (index >= 0) {
                            if (binding.viewPager.currentItem != index && !isUserScrolling) {
                                // 只在非用户滑动时更新ViewPager位置
                                isProgrammaticSetItem = true
                                try {
                                    // 直接设置当前项，不触发onPageSelected
                                    binding.viewPager.setCurrentItem(index, false)
                                } finally {
                                    // 重置标记
                                    isProgrammaticSetItem = false
                                }
                            }
                        } else {
                            // 当前歌曲不在 pagerAdapter 中（如临时播放结束切回全库），
                            // 从 service 的 songList 刷新 pagerAdapter
                            val list = service.getSongList()
                            val idx = list.indexOfFirst { it.id == song.id }.coerceAtLeast(0)
                            if (list.isNotEmpty()) {
                                isProgrammaticSetItem = true
                                try {
                                    pagerAdapter.updateSongs(list, idx)
                                    binding.viewPager.setCurrentItem(idx, false)
                                } finally {
                                    isProgrammaticSetItem = false
                                }
                            }
                        }
                        // 有歌曲时确保空状态被隐藏
                        hideEmptyState()
                    } else {
                        // pagerAdapter 为空：优先从 service.songList 填充（外部播放刚设置），
                        // 否则从数据库加载
                        val list = service.getSongList()
                        if (list.isNotEmpty()) {
                            val idx = list.indexOfFirst { it.id == song.id }.coerceAtLeast(0)
                            isProgrammaticSetItem = true
                            try {
                                pagerAdapter.updateSongs(list, idx)
                                binding.viewPager.setCurrentItem(idx, false)
                            } finally {
                                isProgrammaticSetItem = false
                            }
                            hideEmptyState()
                        } else {
                            if (!isExternalPlayback) {
                                loadSongsFromDatabase(service)
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * 播放页整体动态背景：有封面用封面主色、无封面用主题色（日夜自动回混保证文字可读）。
     * window 背景覆盖状态栏与歌词全屏区域，topBar 跟随同一颜色保持整页一致；
     * 结果经代数校验后才落背景，丢弃切歌前的过期颜色
     */
    private fun applyWindowBackground(song: Song) {
        val gen = ++bgGeneration
        lifecycleScope.launch {
            val color = DynamicBgColorUtil.extract(this@PlayerActivity, song.albumArt)
            if (gen != bgGeneration || isFinishing || isDestroyed) return@launch
            window.setBackgroundDrawable(color.toDrawable())
            binding.topBar.setBackgroundColor(color)
        }
    }

    /**
     * 把 ViewPager 对齐到正在播放的那首歌。
     *
     * 配置变更（自动黑白模式、切主题色）导致的 relaunch 会让 ViewPager2 恢复到灭屏前的页码，
     * 而灭屏期间播放器已经自动切到下一首，于是回来看到的是旧那一首歌（lrcView 由 service
     * 直接驱动，所以是对的）。setupViewPager 算出了正确起点却没挪过 pager，唯一会挪的
     * currentSong 观察者只粘性派发一次、且同一首歌的后续派发会被 lastHandledSongId 拦掉，
     * 那一次没生效就再也不会重试，所以这里主动兜底对齐。
     */
    private fun syncPagerToPlayingSong() {
        val song = musicService?.currentSong?.value ?: return
        val songs = pagerAdapter.songs
        if (songs.isEmpty()) return
        val index = songs.indexOfFirst { it.id == song.id }
        if (index < 0) return
        // 用户正在翻页时不打断。用 scrollState 而不是 isUserScrolling：后者由
        // onPageScrolled 的 positionOffsetPixels!=0 置位，恢复期的中间态事件能把它误置真
        // 且没有对应的 IDLE 回调来清
        if (binding.viewPager.scrollState
            != androidx.viewpager2.widget.ViewPager2.SCROLL_STATE_IDLE
        ) return
        if (binding.viewPager.currentItem == index) return

        isProgrammaticSetItem = true
        try {
            binding.viewPager.setCurrentItem(index, false)
        } finally {
            isProgrammaticSetItem = false
        }
    }

    private fun handlePageSelected(position: Int) {
        if (isHandlingSongChange) return

        musicService?.let { service ->
            val songs = pagerAdapter.songs
            if (songs.isEmpty()) return

            // 边界检查
            if (position !in songs.indices) return

            // 如果是初始设置，不触发播放
            if (isInitialSetup) {
                Log.d(TAG, "Initial setup, skipping playback")
                return
            }

            // 程序化对齐页码（打开/恢复时跳到正在播的那首）也会派发 onPageSelected。
            // 这一页已经是当前播放歌时什么都不做：走下面的分支会重新请求焦点并
            // playCurrentSong，把正在放的声音打断成冷恢复
            if (songs[position].id == service.currentSong.value?.id) return

            // 如果当前歌曲位置与目标位置不同，才切换歌曲
            if (service.currentIndex != position) {
                isHandlingSongChange = true
                try {
                    // 更新adapter数据
                    pagerAdapter.updateSongs(songs, position)

                    // 设置当前歌曲
                    service.currentIndex = position
                    service.setCurrentSong(songs[position])
                    service.requestAudioFocusAndPlayCurrentSong()
                } finally {
                    isHandlingSongChange = false
                }

                // 切换歌曲后加载歌词，动态显示/隐藏 LrcView
                loadAndShowLrc(songs[position].path)
            }
        }
    }

    private fun loadSongsFromDatabase(service: MusicService) {
        if (isExternalPlayback) return
        // 从数据库加载歌曲列表
        val database = com.gemform.qing.database.MusicDatabase.getDatabase(this)

        // 使用协程作用域来collect数据
        lifecycleScope.launch {
            try {
                database.songDao().getAllSongs().collect { songs ->
                    if (songs.isNotEmpty()) {
                        // 找到当前播放歌曲在列表中的位置
                        val currentSong = service.currentSong.value
                        val startPosition = if (currentSong != null) {
                            val index = songs.indexOfFirst { it.id == currentSong.id }
                            if (index >= 0) {
                                Log.d(
                                    TAG,
                                    "Found current song at position $index in loaded list"
                                )
                                index
                            } else {
                                Log.w(
                                    TAG,
                                    "Current song not in loaded list, using index ${service.currentIndex}"
                                )
                                service.currentIndex.coerceIn(0, songs.size - 1)
                            }
                        } else {
                            Log.d(
                                TAG,
                                "No current song, using index ${service.currentIndex}"
                            )
                            service.currentIndex.coerceIn(0, songs.size - 1)
                        }

                        // 设置歌曲列表到service
                        service.setSongList(songs, startPosition)

                        // 更新ViewPager
                        pagerAdapter.updateSongs(songs, startPosition)
                        // 加载成功后隐藏空状态
                        hideEmptyState()
                        Log.d(
                            TAG,
                            "Loaded ${songs.size} songs from database, starting at position $startPosition"
                        )

                        // 重要：确保初始设置时不触发播放
                        // 只更新当前歌曲，不播放
                        service.setCurrentSong(songs[startPosition])

                        // 注意：不再自动重启播放，让歌曲从当前位置继续
                        // 这样可以避免进入PlayerActivity时歌曲从头开始播放的问题
                    } else {
                        Log.w(TAG, "No songs found in database")
                    }
                }
            } catch (e: Exception) {
                LogWriter.writeError(
                    TAG, "Error loading songs from database: ${e.message}", e
                )
            }
        }
    }

    private fun bindMusicService() {
        // 记录服务在绑定前是否未运行（用于外部文件播放结束后停止服务）
        serviceWasNotRunning = MusicManager.getService() == null
        // 注册服务连接回调，在异步绑定完成时收到通知
        MusicManager.registerConnectionCallback(this)
        // 使用MusicManager绑定MusicService
        val alreadyConnected = MusicManager.bind(this)
        // 获取MusicService实例（如果服务已绑定则立即返回，否则需等待回调）
        musicService = MusicManager.getService()
        if (alreadyConnected && musicService != null) {
            // 服务已连接（非首次绑定），直接执行初始化
            onServiceConnected(musicService)
        }
    }

    // ==================== MusicManager.ConnectionCallback 实现 ====================

    override fun onServiceConnected(service: MusicService?) {
        musicService = service ?: return
        musicService?.syncCurrentPositionToDataStore()
        setupViewPager()
        observeCurrentSong()
        observeCurrentPosition()
        // 消费待播放的外部歌曲（外部启动时 service 异步绑定完成）
        pendingExternal?.let { pending ->
            musicService?.playExternalSong(pending.song, pending.isTemp)
            pendingExternal = null
        }
    }

    override fun onServiceDisconnected() {
        musicService = null
    }

    @Suppress("DEPRECATION")
    private fun finishAndAnimate() {
        finish()
        // 主界面淡入，播放界面向下滑出
        overridePendingTransition(R.anim.fade_in, R.anim.slide_top_out)
    }

    override fun onPause() {
        super.onPause()
        pausedElapsedRealtime = SystemClock.elapsedRealtime()
        musicService?.savePlaybackState()
    }

    override fun onStart() {
        // 判断是否为灭屏/长时间后台后恢复。正常播放期间 LiveData 在后台持续累积进度，
        // 观察者在 super.onStart() 中激活时会粘性派发旧值，可能驱动动画跳到旧行。
        val wasLongAway = pausedElapsedRealtime != 0L &&
                SystemClock.elapsedRealtime() - pausedElapsedRealtime >= AWAY_THRESHOLD_MS
        if (wasLongAway) {
            // 必须在 super.onStart() 之前抑制：粘性派发发生在 super 调用内部
            beginPositionSuppress(RESUME_SUPPRESS_MS)
            // 取消残留的滚动动画
            binding.lrcView.cancelMoveAnimation()
        }
        super.onStart()
    }

    override fun onResume() {
        super.onResume()
        // 字体大小可能在歌词选项中被修改，恢复时即时生效
        applyFontSize()
        musicService?.let { service ->
            val currentPos = service.getCurrentPosition().toLong()
            when {
                // 从歌词搜索页返回：用户可能下载了新歌词，需要重新加载并即时定位
                leavingForLrcSearch -> {
                    leavingForLrcSearch = false
                    if (LrcFetcher.lyricsEnabled) {
                        service.currentSong.value?.let { song ->
                            loadAndShowLrc(song.path, currentPos)
                        }
                    }
                }
                // 灭屏亮屏等恢复场景：歌词数据仍在内存中，只无动画即时重定位，
                // 绝不重新加载——setLrcData 的重置 + 异步加载会引入错误帧竞争
                LrcFetcher.lyricsEnabled -> {
                    positionLrcImmediate(currentPos)
                }
                else -> {
                    binding.lrcView.seekLrcToTime(currentPos)
                }
            }
        }
    }

    /**
     * 分享歌曲的本地文件（与歌曲信息弹窗中"分享本地文件"的操作一致）：
     * 通过 FileProvider 生成 content URI，调起系统分享面板
     */
    private fun shareCurrentSong(song: Song) {
        try {
            val file = File(song.path)
            if (!file.exists()) {
                Toast.makeText(this, getString(R.string.file_not_found), Toast.LENGTH_SHORT).show()
                return
            }
            val uri = FileProvider.getUriForFile(
                this,
                "${packageName}.fileprovider",
                file
            )
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "audio/*"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(shareIntent, "分享歌曲"))
        } catch (e: Exception) {
            LogWriter.writeError(TAG, "分享文件失败: ${e.message}", e)
            Toast.makeText(this, getString(R.string.share_failed), Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * 修改封面确认后落库：coverPath 为 null 表示恢复默认（回到媒体库记录的系统封面）。
     * 图片只在应用私有目录里，不涉及音频文件写入，因此无需分区存储授权。
     */
    private fun saveSongCover(song: Song, coverPath: String?) {
        lifecycleScope.launch {
            refreshPlayerCover(repository.applySongCover(song, coverPath))
        }
    }

    /**
     * 封面记录变化后刷新界面：播放页当前页由 PlayerFragment 自行观察 service 派发，
     * 播放队列/底部播放栏/通知由 Service 同步
     */
    private fun refreshPlayerCover(updated: Song) {
        val index = pagerAdapter.songs.indexOfFirst { it.id == updated.id }
        if (index >= 0) {
            pagerAdapter.replaceSong(index, updated)
        }
        musicService?.refreshSongRecord(updated)
    }

    /**
     * 播放队列在播放页被重新排序后调用：同步刷新 ViewPager 页面顺序，
     * 并保持停留在当前播放歌曲的页面
     */
    fun onPlayQueueReordered() {
        val service = musicService ?: return
        val list = service.getSongList()
        if (list.isEmpty()) return
        val idx = list.indexOfFirst { it.id == service.currentSong.value?.id }
            .coerceAtLeast(0)
        isProgrammaticSetItem = true
        try {
            pagerAdapter.updateSongs(list, idx)
            binding.viewPager.setCurrentItem(idx, false)
        } finally {
            isProgrammaticSetItem = false
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        // 移除绘制前监听，避免泄漏
        if (binding.root.viewTreeObserver.isAlive) {
            binding.root.viewTreeObserver.removeOnPreDrawListener(preDrawListener)
        }
        // 关闭歌词预览对话框，避免内存泄漏
        lrcPreviewDialog?.dismiss()
        lrcPreviewDialog = null
        // 取消所有进行中的歌词网络请求，避免回调访问已销毁的 UI
        LrcFetcher.cancelAll()
        // 取消进行中的 AI 歌词生成请求
        cancelAiLrcRequest()
        // 取消待处理的任务
        scrollDebounceHandler.removeCallbacksAndMessages(null)
        isHandlingSongChange = false

        // 移除空状态TextView
        emptyTextView?.let { textView ->
            binding.root.removeView(textView)
            emptyTextView = null
        }

        // 使用MusicManager解绑
        MusicManager.unregisterConnectionCallback(this)
        // 外部文件播放且服务之前未运行：停止服务，避免残留
        if (isExternalPlayback && serviceWasNotRunning) {
            LogWriter.writeDiag(
                TAG,
                "onDestroy: stopSelf (isExternalPlayback=true, serviceWasNotRunning=true)"
            )
            musicService?.stopSelf()
        }
        MusicManager.unbind(this)
    }

    // 提供给Fragment访问Service的方法
    fun getMusicService(): MusicService? = musicService

    // 空状态提示
    private var emptyTextView: TextView? = null

    private fun showEmptyState() {
        binding.viewPager.visibility = View.GONE
        // 创建一个简单的空状态提示
        if (emptyTextView == null) {
            emptyTextView = TextView(this).apply {
                text = "没有找到音乐文件\n\n请在设备存储中添加音乐文件后重试"
                textSize = 16f
                gravity = android.view.Gravity.CENTER
                setPadding(50, 50, 50, 50)
                setTextColor("#666666".toColorInt())
            }
            val params = ConstraintLayout.LayoutParams(
                ConstraintLayout.LayoutParams.WRAP_CONTENT,
                ConstraintLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topToTop = ConstraintLayout.LayoutParams.PARENT_ID
                bottomToBottom = ConstraintLayout.LayoutParams.PARENT_ID
                startToStart = ConstraintLayout.LayoutParams.PARENT_ID
                endToEnd = ConstraintLayout.LayoutParams.PARENT_ID
            }
            binding.root.addView(emptyTextView, params)
        }
        emptyTextView?.visibility = View.VISIBLE
    }

    private fun hideEmptyState() {
        binding.viewPager.visibility = View.VISIBLE
        emptyTextView?.visibility = View.GONE
    }
}




