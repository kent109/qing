package com.gemform.qing.activity

import com.gemform.qing.util.sort.toSimpleCustom
import com.gemform.qing.util.lyrics.LyricsSaveManager
import com.gemform.qing.R
import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.graphics.drawable.AnimatedVectorDrawable
import android.os.Bundle
import android.util.Log
import android.util.TypedValue
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.gemform.qing.adapter.LrcSearchResultAdapter
import com.gemform.qing.databinding.ActivityLrcSearchBinding
import com.gemform.qing.model.LrcSearchResult
import com.gemform.qing.util.lyrics.LrcFetcher
import com.gemform.qing.util.ai.AiLrcGenerator
import com.gemform.qing.ui.AiSetupDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import java.io.File
import com.gemform.qing.ui.LrcPreviewDialog


/**
 * 歌词搜索界面
 * 允许用户手动输入歌手/歌名搜索 lrclib.net 并选择下载歌词
 */
class LrcSearchActivity : BaseActivity(),
    LrcSearchResultAdapter.OnResultClickListener,
    LrcSearchResultAdapter.OnResultLongClickListener {

    private lateinit var binding: ActivityLrcSearchBinding
    private lateinit var adapter: LrcSearchResultAdapter

    /** 当前播放歌曲的音频文件路径，用于确定 .lrc 保存位置 */
    private var audioPath: String = ""

    /** 进行中的 AI 生成请求，页面销毁时取消 */
    private var aiCall: Call? = null

    /** AI 生成进行中标志：OnTouchListener 依据它消费结果列表触摸（REQ-BLOCK-001） */
    private var isGenerating = false

    // ===== SAF 歌词保存 =====
    // 待保存的歌词内容（授权完成后写入）
    private var pendingSaveContent: String? = null

    // 待保存的文件名
    private var pendingSaveFileName: String? = null

    // SAF 目录选择器启动器：用户授权后持久化树 URI → 确认/创建保存目录 → 执行保存
    private val openDocumentTreeLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { treeUri ->
            if (treeUri != null) {
                LyricsSaveManager.saveTreeUri(this, treeUri)
                // 授权完成，先确认 Download/Qing/Lyrics 目录存在（不存在则创建）
                lifecycleScope.launch(Dispatchers.IO) {
                    val dirReady = LyricsSaveManager.ensureSaveDirExists(this@LrcSearchActivity)
                    withContext(Dispatchers.Main) {
                        if (dirReady) {
                            executePendingSave()
                        } else {
                            pendingSaveContent = null
                            pendingSaveFileName = null
                            Toast.makeText(
                                this@LrcSearchActivity,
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
            }
        }

    companion object {
        const val TAG = "LrcSearchActivity"
        const val EXTRA_ARTIST = "extra_artist"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_AUDIO_PATH = "extra_audio_path"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLrcSearchBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // 获取传入参数
        val artist = intent.getStringExtra(EXTRA_ARTIST) ?: ""
        val title = intent.getStringExtra(EXTRA_TITLE) ?: ""
        audioPath = intent.getStringExtra(EXTRA_AUDIO_PATH) ?: ""

        // 初始化 TitleBar 返回按钮
        binding.titleBar.findViewById<View>(R.id.ivBack).setOnClickListener { finish() }
        binding.titleBar.findViewById<android.widget.TextView>(R.id.tvTitle).text = getString(R.string.lyrics_title)

        // 预填输入框
        binding.etArtist.setText(artist)
        binding.etTitle.setText(title)

        // 初始化 RecyclerView
        adapter = LrcSearchResultAdapter(this, this)
        binding.rvResults.layoutManager = LinearLayoutManager(this)
        binding.rvResults.adapter = adapter
        // AI 生成中消费结果列表全部触摸，禁止滑动与 item 点击；非生成中返回 false 走正常处理。
        // RecyclerView.onTouchEvent 不检查 isEnabled，isEnabled=false 禁不了滑动，必须触摸消费
        @SuppressLint("ClickableViewAccessibility")
        binding.rvResults.setOnTouchListener { _, _ -> isGenerating }

        // 搜索按钮点击
        binding.btnSearch.setOnClickListener { startSearch() }

        // AI 生成歌词按钮点击
        binding.btnAiGenerate.setOnClickListener {
            val artist = binding.etArtist.text?.toString()?.trim() ?: ""
            val title = binding.etTitle.text?.toString()?.trim() ?: ""
            if (artist.isBlank() && title.isBlank()) {
                Toast.makeText(
                    this@LrcSearchActivity,
                    getString(R.string.artist_and_title_required),
                    Toast.LENGTH_SHORT
                ).show()
                return@setOnClickListener
            }
            // 隐藏输入法
            hideKeyboard()
            requestAiLrc(artist, title)
        }

        // 配置 SmartRefreshLayout 的 overscroll 效果
        binding.smartRefreshLayout.apply {
            setEnableOverScrollBounce(true)   // 回弹效果
            setEnableOverScrollDrag(true)    // 拖拽越界效果
            setEnableRefresh(false)          // 禁用下拉刷新（保持纯 overscroll 体验）
        }
    }

    /**
     * 开始搜索
     */
    private fun startSearch() {
        val artist = binding.etArtist.text?.toString()?.trim() ?: ""
        val title = binding.etTitle.text?.toString()?.trim() ?: ""

        when {
            artist.isBlank() && title.isBlank() -> {
                Toast.makeText(this, getString(R.string.artist_and_title_required), Toast.LENGTH_SHORT).show()
                return
            }
        }

        // 隐藏输入法
        hideKeyboard()

        // 禁用输入框和搜索按钮，按钮文字改为"正在搜索"
        setSearchingState(true)

        // 显示 loading，清空旧结果
        binding.progressBar.visibility = View.VISIBLE
        adapter.selectedId = null
        adapter.submitList(emptyList())

        LrcFetcher.searchLyrics(artist, title, object : LrcFetcher.LrcSearchCallback {
            override fun onSearchResults(results: List<LrcSearchResult>) {
                runOnUiThread {
                    binding.progressBar.visibility = View.GONE
                    setSearchingState(false)
                    if (results.isEmpty()) {
                        Toast.makeText(this@LrcSearchActivity, getString(R.string.no_lyrics_found), Toast.LENGTH_SHORT)
                            .show()
                    } else {
                        adapter.submitList(results)
                        Log.i(TAG, "搜索到 ${results.size} 条歌词")
                    }
                }
            }

            override fun onSearchFailure(message: String) {
                runOnUiThread {
                    binding.progressBar.visibility = View.GONE
                    setSearchingState(false)
                    Toast.makeText(this@LrcSearchActivity, getString(R.string.search_failed_with_msg, message), Toast.LENGTH_SHORT)
                        .show()
                    Log.e(TAG, "搜索失败: $message")
                }
            }
        })
    }

    /**
     * AI 生成歌词：先做配置前置校验，校验通过才发起生成请求；
     * 成功后结果置顶插入列表，失败 toast 提示。
     */
    private fun requestAiLrc(artist: String, title: String) {
        lifecycleScope.launch {
            val availability = AiLrcGenerator.checkAvailability(this@LrcSearchActivity)
            if (availability != AiLrcGenerator.Availability.READY) {
                AiSetupDialog.show(this@LrcSearchActivity, availability)
                return@launch
            }

            // 生成中/结束时的 UI 状态切换：禁用输入框与两个按钮，按钮文案切换
            val setGeneratingState = { generating: Boolean ->
                binding.etArtist.isEnabled = !generating
                binding.etTitle.isEnabled = !generating
                binding.btnSearch.isEnabled = !generating
                binding.btnAiGenerate.isEnabled = !generating
                binding.btnAiGenerate.text =
                    getString(if (generating) R.string.ai_generating else R.string.ai_generate)
                // AI 生成 loading 换为动画徽标：与搜索 progressBar 互斥，AVD 不自动循环，显式启停
                binding.loadingBadge.visibility = if (generating) View.VISIBLE else View.GONE
                if (generating) {
                    (binding.loadingBadge.drawable as? AnimatedVectorDrawable)?.apply { stop(); start() }
                } else {
                    (binding.loadingBadge.drawable as? AnimatedVectorDrawable)?.stop()
                }
                // 生成中置位触摸拦截标志并置灰列表（REQ-BLOCK-001：滑动/点击禁用靠 OnTouchListener
                // 返回 isGenerating 消费触摸；isEnabled 对 RecyclerView 滑动无效，不再设置）
                isGenerating = generating
                binding.rvResults.alpha = if (generating) 0.4f else 1f
                binding.smartRefreshLayout.isEnabled = !generating
                binding.smartRefreshLayout.alpha = if (generating) 0.4f else 1f
                // 与搜索态共用同一套双按钮着色，避免 Material 默认黑底禁用态
                setButtonDimmed(binding.btnSearch, generating)
                setButtonDimmed(binding.btnAiGenerate, generating)
            }
            setGeneratingState(true)

            aiCall = AiLrcGenerator.generate(
                this@LrcSearchActivity,
                artist,
                title,
                { result ->
                    // 生成成功：置顶插入 AI 结果（负数 id 避免与 lrclib 结果 id 冲突）
                    setGeneratingState(false)
                    val aiItem = LrcSearchResult(
                        id = -System.currentTimeMillis(),
                        trackName = title,
                        artistName = artist,
                        albumName = result.albumName.orEmpty(),
                        // AI 未返回时长时以 -1.0 哨兵表示，Adapter 显示「未知时长」
                        duration = result.durationSeconds ?: -1.0,
                        syncedLyrics = result.lrcContent,
                        isAiGenerated = true
                    )
                    val newList = adapter.currentList.toMutableList()
                    newList.add(0, aiItem)
                    adapter.submitList(newList)
                    // post 一帧确保布局完成后再平滑滚顶，确保新置顶的 AI 结果项可见
                    binding.rvResults.post { binding.rvResults.smoothScrollToPosition(0) }
                    Log.i(TAG, "AI 生成歌词已置顶插入列表")
                },
                { message ->
                    // 生成失败：恢复按钮可用态，列表保持不变
                    setGeneratingState(false)
                    Toast.makeText(this@LrcSearchActivity, message, Toast.LENGTH_SHORT).show()
                }
            )
        }
    }

    /** 当前显示的歌词预览对话框 */
    private var previewDialog: LrcPreviewDialog? = null

    /**
     * 搜索结果点击 -  弹出"使用歌词"确认对话框
     */
    override fun onResultClick(result: LrcSearchResult) {
        val secondaryColor = this.getColor(R.color.secondary)
        val dialog = AlertDialog.Builder(this)
            .setTitle(getString(R.string.use_lyrics))
            .setMessage(getString(R.string.use_lyrics_message, "${result.trackName} - ${result.artistName}"))
            .setPositiveButton(getString(R.string.confirm)) { _, _ ->
                saveSelectedLyrics(result)
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
        dialog.getButton(android.content.DialogInterface.BUTTON_NEGATIVE).setTextColor(secondaryColor)
    }

    /**
     * 更新搜索结果项的歌词内容，并标记为已修改（右侧显示已修改图标）
     */
    private fun updateResultContent(result: LrcSearchResult, newContent: String) {
        val currentList = adapter.currentList.toMutableList()
        val index = currentList.indexOfFirst { it.id == result.id }
        if (index >= 0) {
            currentList[index] = result.copy(syncedLyrics = newContent, isModified = true)
            adapter.submitList(currentList)
            Log.i(TAG, "已更新第 ${index + 1} 条搜索结果歌词内容（已标记修改）")
        }
    }

    /**
     * 搜索结果长按 - 弹出歌词预览对话框（从 item 位置弹出，可滑动关闭，支持编辑）
     */
    override fun onResultLongClick(result: LrcSearchResult) {
        // 获取列表在屏幕上的中心位置作为动画起点
        val location = IntArray(2)
        binding.rvResults.getLocationOnScreen(location)
        val centerX = location[0] + binding.rvResults.width / 2f
        val centerY = location[1] + binding.rvResults.height / 2f

        previewDialog = LrcPreviewDialog(
            this,
            result.syncedLyrics,
            centerX,
            centerY,
            startInEditMode = true,
            onContentUpdated = { updatedContent ->
                // 更新列表 item 的 syncedLyrics
                updateResultContent(result, updatedContent)
            },
            showSaveButton = false
        ).also { it.show() }
    }

    /**
     * 保存选中的歌词到 Download/Qing/Lyrics/（SAF）
     * 无 SAF 权限时引导用户授权，授权完成后自动继续保存
     */
    private fun saveSelectedLyrics(result: LrcSearchResult) {
        // 歌词文件名与歌曲文件名保持一致（不做繁简转换），内容仍会转简体
        val baseName = File(audioPath).nameWithoutExtension
        val lrcFileName = "$baseName.lrc"

        // 首行插入 "[00:00.00]Artist - Title"
        val artist = result.artistName.ifBlank {
            baseName.substringBefore(" - ").trim()
        }
        val title = result.trackName.ifBlank {
            baseName.substringAfter(" - ", baseName).trim()
        }
        // 清理 <数字:数字.数字> 标签
        val cleanedLyrics = LrcFetcher.cleanTimestampTags(result.syncedLyrics)

        val header = "[00:00.00]$artist - $title"
        val lrcContent = header + "\r\n" + cleanedLyrics

        // 转为简体中文（CRLF 换行）
        val simplifiedContent = lrcContent.toSimpleCustom()

        // 检查 SAF 权限：有则直接保存，无则缓存数据并引导授权
        if (LyricsSaveManager.hasSavedTreeUri(this) &&
            LyricsSaveManager.isTreePermissionValid(this)
        ) {
            performSave(lrcFileName, simplifiedContent)
        } else {
            pendingSaveContent = simplifiedContent
            pendingSaveFileName = lrcFileName
            Toast.makeText(this, getString(R.string.choose_download_dir_to_save), Toast.LENGTH_LONG).show()
            openDocumentTreeLauncher.launch(LyricsSaveManager.getInitialUri(this))
        }
    }

    /**
     * 执行实际的保存写入操作（SAF Download/Qing/Lyrics/）
     */
    private fun performSave(fileName: String, content: String) {
        lifecycleScope.launch(Dispatchers.IO) {
            val dirReady = LyricsSaveManager.ensureSaveDirExists(this@LrcSearchActivity)
            if (!dirReady) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@LrcSearchActivity, getString(R.string.save_dir_create_failed), Toast.LENGTH_SHORT)
                        .show()
                }
                return@launch
            }
            val success = LyricsSaveManager.writeLrcFile(this@LrcSearchActivity, fileName, content)
            withContext(Dispatchers.Main) {
                if (success) {
                    Toast.makeText(this@LrcSearchActivity, getString(R.string.lyrics_saved), Toast.LENGTH_SHORT).show()
                    finish()
                } else {
                    Toast.makeText(this@LrcSearchActivity, getString(R.string.save_failed), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    /**
     * 用户授权 SAF 目录后，执行之前缓存的待保存写入
     */
    private fun executePendingSave() {
        val content = pendingSaveContent ?: return
        val fileName = pendingSaveFileName ?: return
        pendingSaveContent = null
        pendingSaveFileName = null
        performSave(fileName, content)
    }

    /**
     * 设置搜索进行中的 UI 状态
     * @param searching true=禁用输入/按钮并显示"正在搜索"，false=恢复可用
     */
    private fun setSearchingState(searching: Boolean) {
        binding.etArtist.isEnabled = !searching
        binding.etTitle.isEnabled = !searching
        binding.btnSearch.isEnabled = !searching
        // 搜索进行中同步禁用「AI 生成」按钮，避免 search/generating 两个异步状态互相踩踏
        binding.btnAiGenerate.isEnabled = !searching
        binding.btnSearch.text = if (searching) getString(R.string.btn_searching) else getString(R.string.btn_search)
        // 两按钮统一着色：搜索中与生成中同一套禁用色，流程结束一并恢复
        setButtonDimmed(binding.btnSearch, searching)
        setButtonDimmed(binding.btnAiGenerate, searching)
    }

    /**
     * 按既有搜索按钮范式统一设置按钮禁用态着色，避免 Material 默认黑底：
     * dimmed=true 时背景取 colorPrimary 保留 RGB + alpha 0xCC、文字取 onPrimary 保留 RGB + alpha 0x99；
     * dimmed=false 时恢复原 colorPrimary/onPrimary（alpha 0xFF）。
     */
    private fun setButtonDimmed(button: com.google.android.material.button.MaterialButton, dimmed: Boolean) {
        val typedValue = TypedValue()
        theme.resolveAttribute(
            com.google.android.material.R.attr.colorPrimary, typedValue, true
        )
        val color = if (typedValue.resourceId != 0) {
            ContextCompat.getColor(this, typedValue.resourceId)
        } else {
            typedValue.data
        }
        val background = if (dimmed) (color and 0x00FFFFFF) or (0xCC shl 24) else color
        button.backgroundTintList = ColorStateList.valueOf(background)

        // 文字跟随底色做半透明"变灰"，仍保持 onPrimary 色相，不用 Material 的禁用态色
        val onPrimaryValue = TypedValue()
        theme.resolveAttribute(
            com.google.android.material.R.attr.colorOnPrimary, onPrimaryValue, true
        )
        val onPrimary = if (onPrimaryValue.resourceId != 0) {
            ContextCompat.getColor(this, onPrimaryValue.resourceId)
        } else {
            onPrimaryValue.data
        }
        val textAlpha = if (dimmed) 0x99 shl 24 else 0xFF shl 24
        button.setTextColor((onPrimary and 0x00FFFFFF) or textAlpha)
    }

    /**
     * 隐藏软键盘
     */
    private fun hideKeyboard() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
        val view = currentFocus ?: binding.root
        imm?.hideSoftInputFromWindow(view.windowToken, 0)
    }

    override fun onDestroy() {
        super.onDestroy()
        // 取消所有进行中的网络请求
        LrcFetcher.cancelAll()
        // 取消进行中的 AI 生成请求，避免回调已销毁的页面
        aiCall?.cancel()
        aiCall = null
    }
}




