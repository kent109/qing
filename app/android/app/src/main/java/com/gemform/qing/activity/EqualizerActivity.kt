package com.gemform.qing.activity

import android.app.AlertDialog
import android.os.Bundle
import android.util.Log
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.bullhead.equalizer.AudioEffectManager
import com.bullhead.equalizer.EqualizerFragment
import com.bullhead.equalizer.Settings
import com.gemform.qing.R
import com.gemform.qing.activity.EqualizerActivity.Companion.MAX_CONFIG_COUNT
import com.gemform.qing.adapter.MultiSelectableEqConfigAdapter
import com.gemform.qing.adapter.SelectableEqConfigAdapter
import com.gemform.qing.databinding.ActivityEqualizerBinding
import com.gemform.qing.databinding.DialogEqCleanupConfigsBinding
import com.gemform.qing.databinding.DialogEqExportFilenameBinding
import com.gemform.qing.databinding.DialogEqImportConfigBinding
import com.gemform.qing.databinding.EqualizerOptionsBinding
import com.gemform.qing.equalizer.EqualizerConfig
import com.gemform.qing.equalizer.TenBandEqualizerProcessor
import com.gemform.qing.manager.MusicManager
import com.gemform.qing.service.MusicService
import com.gemform.qing.util.EqualizerConfigManager
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class EqualizerActivity : BaseActivity(), MusicManager.ConnectionCallback {

    private lateinit var binding: ActivityEqualizerBinding
    private var musicService: MusicService? = null

    /** SAF 授权完成后的待执行操作；NONE 表示没有挂起的操作。 */
    private var pendingAction: PendingAction = PendingAction.NONE

    private enum class PendingAction { NONE, EXPORT, IMPORT }

    /** SAF 目录选择器启动器：授权后持久化树 URI -> 确保目录存在 -> 执行挂起操作。 */
    private val openDocumentTreeLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { treeUri ->
            if (treeUri != null) {
                EqualizerConfigManager.saveTreeUri(this, treeUri)
                lifecycleScope.launch(Dispatchers.IO) {
                    val dirReady =
                        EqualizerConfigManager.ensureSaveDirExists(this@EqualizerActivity)
                    withContext(Dispatchers.Main) {
                        if (dirReady) {
                            when (pendingAction) {
                                PendingAction.EXPORT -> startExportFlow()
                                PendingAction.IMPORT -> showImportConfigDialog()
                                PendingAction.NONE -> {}
                            }
                        } else {
                            Toast.makeText(
                                this@EqualizerActivity,
                                getString(R.string.auth_dir_create_failed),
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                        pendingAction = PendingAction.NONE
                    }
                }
            } else {
                // 用户取消授权
                pendingAction = PendingAction.NONE
            }
        }

    companion object {
        private const val TAG = "EqualizerActivity"

        /** 导出目录允许保存的配置文件数量上限，达到后需先清理。 */
        private const val MAX_CONFIG_COUNT = 10
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityEqualizerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupTitleBar()
        bindMusicService()
    }

    override fun onDestroy() {
        super.onDestroy()
        // 注销服务连接回调并解绑
        MusicManager.unregisterConnectionCallback(this)
        MusicManager.unbind(this)
    }

    override fun onStart() {
        super.onStart()
        if (musicService != null) {
            // 即使当前没有 audioSession（从未播放），也创建 Fragment：
            // Fragment 自身从持久化渲染上次的开关/模式/频段/旋钮状态，
            // 仅以遮罩置灰；待 session 可用时 tryRefreshEffects() 自动解除
            setupEqualizerFragment()
            tryRefreshEffects()
        }
    }

    /**
     * 确保系统音效对象已按当前 audioSessionId 创建。
     * AudioEffectManager.initialize 幂等（已初始化时直接返回）。
     */
    private fun ensureEffectsInitialized(sessionId: Int) {
        if (!AudioEffectManager.areEffectsEnabled()) {
            Log.d(
                TAG,
                "ensureEffectsInitialized: initializing AudioEffectManager for session=$sessionId"
            )
            AudioEffectManager.initialize(applicationContext, sessionId)
        }
    }

    /**
     * audioSession 可用时：创建系统音效、按开关 enable/disable、通知 Fragment 解除遮罩。
     * session 尚为 0（未播放、ExoPlayer 未 prepare）时静默等待 LiveData 下次回调。
     */
    private fun tryRefreshEffects() {
        val service = musicService ?: return
        val sessionId = service.getAudioSessionId()
        if (sessionId == 0) {
            return
        }
        ensureEffectsInitialized(sessionId)
        if (Settings.isEqualizerEnabled) {
            AudioEffectManager.enableEffects(this)
        } else {
            AudioEffectManager.disableEffects()
        }
        // 库内部 applyBassAndReverb 会把系统 PresetReverb enable；
        // App 内 FDN 软件环绕取代之，这里统一压回禁用，防双份尾音
        service.forceDisableSystemReverb()
        notifyFragmentEffectsReady()
    }

    /**
     * 通知已添加的 EqualizerFragment 音效已就绪，解除未播放遮罩。
     */
    private fun notifyFragmentEffectsReady() {
        val fragment = supportFragmentManager.findFragmentByTag("f_eq") as? EqualizerFragment
        fragment?.refreshAudioEffectsState()
    }

    private fun setupTitleBar() {
        binding.titleBar.setOnBackClickListener {
            val equalizerFragment =
                supportFragmentManager.findFragmentByTag("f_eq") as? EqualizerFragment
            if (equalizerFragment == null) {
                finish()
                return@setOnBackClickListener
            }
            equalizerFragment.showSaveEqDialog(true, null)
        }

        val optionsBinding = EqualizerOptionsBinding.inflate(layoutInflater)
        binding.titleBar.addViewToRight(optionsBinding.root)

        // 均衡器配置：导入 / 导出
        optionsBinding.ivImport.setOnClickListener { onImportClicked() }
        optionsBinding.ivExport.setOnClickListener { onExportClicked() }
    }

    // ==================== 均衡器配置导入/导出 ====================

    private fun onExportClicked() {
        ensurePermissionAndDir(PendingAction.EXPORT)
    }

    private fun onImportClicked() {
        ensurePermissionAndDir(PendingAction.IMPORT)
    }

    /**
     * 检查 SAF 权限 + 确保目录存在。
     * 已授权：异步确保目录存在后执行 [action]；
     * 未授权：启动 SAF 选择器，授权后回到 [openDocumentTreeLauncher] 回调执行 [action]。
     */
    private fun ensurePermissionAndDir(action: PendingAction) {
        if (!EqualizerConfigManager.hasPermission(this)) {
            pendingAction = action
            openDocumentTreeLauncher.launch(EqualizerConfigManager.getInitialUri(this))
            return
        }
        // 已授权：异步确保目录存在
        lifecycleScope.launch(Dispatchers.IO) {
            val ready = EqualizerConfigManager.ensureSaveDirExists(this@EqualizerActivity)
            withContext(Dispatchers.Main) {
                if (ready) {
                    when (action) {
                        PendingAction.EXPORT -> startExportFlow()
                        PendingAction.IMPORT -> showImportConfigDialog()
                        PendingAction.NONE -> {}
                    }
                } else {
                    Toast.makeText(
                        this@EqualizerActivity,
                        getString(R.string.dir_create_failed),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    /**
     * 导出流程入口：实时读取已存在的配置文件数量。
     * - 达到 [MAX_CONFIG_COUNT]：先弹出清理弹窗，删除后不做后续操作，需重新点击导出；
     * - 未达上限：进入文件名输入弹窗（文件列表同时用于重名检测）。
     */
    private fun startExportFlow() {
        lifecycleScope.launch(Dispatchers.IO) {
            val existingFiles = EqualizerConfigManager.listConfigFiles(this@EqualizerActivity)
            withContext(Dispatchers.Main) {
                if (existingFiles.size >= MAX_CONFIG_COUNT) {
                    showCleanupConfigsDialog(existingFiles)
                } else {
                    showExportFilenameDialogInternal(existingFiles)
                }
            }
        }
    }

    /** 显示配置清理弹窗（多选删除）。删除后刷新列表，不自动继续导出流程。 */
    private fun showCleanupConfigsDialog(initialFiles: List<String>) {
        val dialogBinding = DialogEqCleanupConfigsBinding.inflate(layoutInflater)
        val dialog = AlertDialog.Builder(this)
            .setView(dialogBinding.root)
            .setCancelable(true)
            .create()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        val adapter = MultiSelectableEqConfigAdapter { selectedCount ->
            dialogBinding.btnDelete.isEnabled = selectedCount > 0
            dialogBinding.btnDelete.text = if (selectedCount > 0) "删除($selectedCount)" else "删除"
        }
        dialogBinding.recyclerView.layoutManager = LinearLayoutManager(this)
        dialogBinding.recyclerView.adapter = adapter

        /** 渲染列表：空列表时显示空态提示。 */
        fun render(files: List<String>) {
            if (files.isEmpty()) {
                dialogBinding.recyclerView.visibility = View.GONE
                dialogBinding.tvEmpty.visibility = View.VISIBLE
            } else {
                dialogBinding.tvEmpty.visibility = View.GONE
                dialogBinding.recyclerView.visibility = View.VISIBLE
            }
            adapter.submitList(files)
            dialogBinding.btnDelete.isEnabled = false
            dialogBinding.btnDelete.text = getString(R.string.delete)
        }
        render(initialFiles)

        dialogBinding.btnDelete.setOnClickListener {
            val toDelete = adapter.getSelectedFiles()
            if (toDelete.isEmpty()) {
                return@setOnClickListener
            }
            lifecycleScope.launch(Dispatchers.IO) {
                var successCount = 0
                toDelete.forEach { name ->
                    if (EqualizerConfigManager.deleteConfig(this@EqualizerActivity, name)) {
                        successCount++
                    }
                }
                withContext(Dispatchers.Main) {
                    // 删除完成后关闭弹窗，不自动进入导出，用户需重新点击导出
                    dialog.dismiss()
                    Toast.makeText(
                        this@EqualizerActivity,
                        "已删除 $successCount 个配置",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
        dialogBinding.btnCancel.setOnClickListener { dialog.dismiss() }
        dialog.show()
    }

    private fun showExportFilenameDialogInternal(existingFiles: List<String>) {
        val dialogBinding = DialogEqExportFilenameBinding.inflate(layoutInflater)
        val dialog = AlertDialog.Builder(this)
            .setView(dialogBinding.root)
            .setCancelable(true)
            .create()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        // 归一化为小写文件名集合，作为重名判定的单一事实来源
        val existingNames = existingFiles.map { it.lowercase() }.toHashSet()

        dialogBinding.btnConfirm.setOnClickListener {
            // 先去除首尾空白并回写到输入框，保证后续校验/保存基于同一个 trim 后的值
            val input = dialogBinding.etFileName.text?.toString()?.trim().orEmpty()
            if (input != dialogBinding.etFileName.text?.toString()) {
                dialogBinding.etFileName.setText(input)
                dialogBinding.etFileName.setSelection(input.length)
            }
            if (input.isEmpty()) {
                Toast.makeText(
                    this,
                    getString(R.string.input_filename_required),
                    Toast.LENGTH_SHORT
                ).show()
                return@setOnClickListener
            }
            val fileName = EqualizerConfigManager.normalizeFileName(input)
            // 勾选"覆盖同名配置"时跳过重名检查直接覆盖；否则走原重名检查逻辑
            if (!dialogBinding.cbOverwrite.isChecked && existingNames.contains(fileName.lowercase())) {
                // 重名时在输入框下方显示红色错误提示，用户可修改后再次点击"确定"
                dialogBinding.tilFileName.error = "已存在同名配置文件，请更换名称"
                return@setOnClickListener
            }
            dialog.dismiss()
            performExport(fileName)
        }
        dialogBinding.btnCancel.setOnClickListener { dialog.dismiss() }
        dialog.show()
    }

    /** 执行导出：读取当前 Settings -> 序列化为 JSON -> 写入文件。 */
    private fun performExport(fileName: String) {
        // surroundLevel：旋钮原始刻度 0..19（可选扩展字段，精确还原连续强度）；
        // 从未存过刻度时按派生预设的区间中心锚点补齐
        val rawProgress = Settings.loadReverbProgress(this)
        val surroundLevel = if (rawProgress in 0..19) rawProgress
        else TenBandEqualizerProcessor.surroundAnchorLevel(Settings.reverbPreset.toInt())
        val config = EqualizerConfig(
            bandLevels = Settings.seekbarpos.toList(),
            bassStrength = Settings.bassStrength.toInt(),
            reverbPreset = Settings.reverbPreset.toInt(),
            surroundLevel = surroundLevel
        )
        val json = try {
            Gson().toJson(config)
        } catch (e: Exception) {
            Log.e(TAG, "序列化配置失败", e)
            Toast.makeText(this, getString(R.string.serialization_failed), Toast.LENGTH_SHORT)
                .show()
            return
        }
        lifecycleScope.launch(Dispatchers.IO) {
            val ok = EqualizerConfigManager.writeConfig(this@EqualizerActivity, fileName, json)
            withContext(Dispatchers.Main) {
                Toast.makeText(
                    this@EqualizerActivity,
                    if (ok) "已导出到 Download/Qing/Equalizer/$fileName" else "写入失败",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    /** 显示导入弹窗：先异步读取目录下的 .json 文件列表。 */
    private fun showImportConfigDialog() {
        lifecycleScope.launch(Dispatchers.IO) {
            val files = EqualizerConfigManager.listConfigFiles(this@EqualizerActivity)
            withContext(Dispatchers.Main) {
                showImportDialogInternal(files)
            }
        }
    }

    private fun showImportDialogInternal(files: List<String>) {
        val dialogBinding = DialogEqImportConfigBinding.inflate(layoutInflater)
        val dialog = AlertDialog.Builder(this)
            .setView(dialogBinding.root)
            .setCancelable(true)
            .create()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        if (files.isEmpty()) {
            dialogBinding.recyclerView.visibility = View.GONE
            dialogBinding.tvEmpty.visibility = View.VISIBLE
            dialogBinding.btnConfirm.isEnabled = false
        } else {
            dialogBinding.tvEmpty.visibility = View.GONE
            dialogBinding.recyclerView.visibility = View.VISIBLE
            val adapter = SelectableEqConfigAdapter { selected ->
                dialogBinding.btnConfirm.isEnabled = selected != null
            }
            dialogBinding.recyclerView.layoutManager = LinearLayoutManager(this)
            dialogBinding.recyclerView.adapter = adapter
            adapter.submitList(files)
        }

        dialogBinding.btnConfirm.setOnClickListener {
            val adapter = dialogBinding.recyclerView.adapter as? SelectableEqConfigAdapter
            val selected = adapter?.selectedFileName
            if (selected.isNullOrEmpty()) {
                Toast.makeText(this, getString(R.string.choose_a_config), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            dialog.dismiss()
            performImport(selected)
        }
        dialogBinding.btnCancel.setOnClickListener { dialog.dismiss() }
        dialog.show()
    }

    /**
     * 导入配置失败时弹出确认框，提示是否删除该无效配置。
     *
     * @param reason 具体错误原因（原 Toast 文案，作为 message 首行）
     * @param fileName 出错的配置文件名（含 .json），点击删除时传给 EqualizerConfigManager
     */
    private fun showImportErrorDialog(reason: String, fileName: String) {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_clear_cache, null)
        val dialog = AlertDialog.Builder(this)
            .setView(view)
            .setCancelable(true)
            .create()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        view.findViewById<TextView>(R.id.tvTitle).text = getString(R.string.import_error)
        // 展示名去掉 .json 后缀
        val displayName = fileName.removeSuffix(".json")
        view.findViewById<TextView>(R.id.tvMessage).text =
            getString(R.string.import_error_delete_confirm, reason, displayName)
        val btnConfirm = view.findViewById<TextView>(R.id.btnConfirm)
        btnConfirm.text = getString(R.string.delete)
        btnConfirm.setOnClickListener {
            dialog.dismiss()
            lifecycleScope.launch(Dispatchers.IO) {
                val deleted =
                    EqualizerConfigManager.deleteConfig(this@EqualizerActivity, fileName)
                withContext(Dispatchers.Main) {
                    Toast.makeText(
                        this@EqualizerActivity,
                        if (deleted) "已删除配置『$displayName』" else "删除失败",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
        val btnCancel = view.findViewById<TextView>(R.id.btnCancel)
        btnCancel.text = getString(R.string.cancel)
        btnCancel.setOnClickListener { dialog.dismiss() }
        dialog.show()
    }

    /** 执行导入：读取 JSON -> 反序列化 -> 调用 EqualizerFragment.applyImportedConfig。 */
    private fun performImport(fileName: String) {
        lifecycleScope.launch(Dispatchers.IO) {
            val content = EqualizerConfigManager.readConfig(this@EqualizerActivity, fileName)
            if (content.isNullOrEmpty()) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(
                        this@EqualizerActivity,
                        getString(R.string.read_failed),
                        Toast.LENGTH_SHORT
                    ).show()
                }
                return@launch
            }
            val config = try {
                Gson().fromJson(content, EqualizerConfig::class.java)
            } catch (e: Exception) {
                Log.e(TAG, "解析配置失败", e)
                withContext(Dispatchers.Main) {
                    showImportErrorDialog(getString(R.string.import_error_format), fileName)
                }
                return@launch
            }
            val bandArr = IntArray(10) { i -> config.bandLevels[i] }
            val bass = config.bassStrength.toShort()
            // 虚拟音效连续强度：优先取 v2 可选字段 surroundLevel（0..19）精确还原；
            // 缺失/越界（旧文件）时回退 reverbPreset（0..6）的区间中心锚点刻度
            val fileLevel = config.surroundLevel?.takeIf { it in 0..19 }
            val surroundLevel = fileLevel
                ?: TenBandEqualizerProcessor.surroundAnchorLevel(config.reverbPreset)
            // 文件带精确刻度时预设由刻度派生，保证库模型与实际生效强度一致
            val reverb = (fileLevel?.let { it * 6 / 19 } ?: config.reverbPreset)
                .coerceIn(0, 6).toShort()
            withContext(Dispatchers.Main) {
                val fragment =
                    supportFragmentManager.findFragmentByTag("f_eq") as? EqualizerFragment
                if (fragment == null) {
                    Toast.makeText(
                        this@EqualizerActivity,
                        getString(R.string.equalizer_not_ready),
                        Toast.LENGTH_SHORT
                    ).show()
                    return@withContext
                }
                // 库 1.0.1 四参重载：内部按文件精确刻度落盘 saveReverbProgress、
                // 用区间中心公式刷旋钮视觉位置，并经 TenBandEqBridge.SurroundApplier
                // 回调下发 App 内 FDN 连续插值强度，无需 App 侧再覆盖
                val applied = fragment.applyImportedConfig(bandArr, bass, reverb, surroundLevel)
                Log.d(
                    TAG,
                    "imported surround: preset=$reverb level=$surroundLevel " +
                            "(${surroundLevel * 100 / 19}%)"
                )
                Toast.makeText(
                    this@EqualizerActivity,
                    if (applied) "已导入并应用到当前音效"
                    else "已导入（开关未打开，下次开启后生效）",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    // ==================== MusicManager.ConnectionCallback 实现 ====================

    private fun bindMusicService() {
        MusicManager.registerConnectionCallback(this)
        val alreadyConnected = MusicManager.bind(this)
        musicService = MusicManager.getService()
        if (alreadyConnected && musicService != null) {
            onServiceConnected(musicService)
        }
    }

    override fun onServiceConnected(service: MusicService?) {
        musicService = service ?: return

        // 先创建 Fragment（无 session 时以遮罩只读展示上次状态）
        setupEqualizerFragment()
        tryRefreshEffects()

        // 观察歌曲切换/播放状态：冷启动后从未播放（session=0）时，
        // 用户一旦选歌播放（player prepare → session 非零），立即初始化音效并解除遮罩
        service.currentSong.observe(this) { tryRefreshEffects() }
        service.isPlaying.observe(this) { tryRefreshEffects() }
    }

    override fun onServiceDisconnected() {
        musicService = null
    }

    private fun setupEqualizerFragment() {
        val sessionId = musicService?.getAudioSessionId() ?: 0

        var equalizerFragment =
            supportFragmentManager.findFragmentByTag("f_eq") as? EqualizerFragment
        if (equalizerFragment != null && equalizerFragment.isVisible) {
            return
        }

        val typedValue = TypedValue()
        theme.resolveAttribute(
            com.google.android.material.R.attr.colorPrimary, typedValue, true
        )
        val accentColor = if (typedValue.resourceId != 0) {
            ContextCompat.getColor(this, typedValue.resourceId)
        } else {
            typedValue.data
        }

        // sessionId 可能为 0（从未播放）：Fragment 以遮罩只读态展示持久化状态，
        // 音效初始化由 tryRefreshEffects() 在 session 可用后完成
        equalizerFragment = EqualizerFragment.newBuilder()
            .setAccentColor(accentColor)
            .setAudioSessionId(sessionId)
            .build()

        supportFragmentManager.beginTransaction()
            .replace(R.id.eqFrame, equalizerFragment, "f_eq")
            .commit()
    }

    override fun onResume() {
        super.onResume()
        if (musicService != null) {
            setupEqualizerFragment()
            tryRefreshEffects()
        }
    }

    override fun onPause() {
        super.onPause()
        musicService?.savePlaybackState()
    }
}
