package com.gemform.qing.activity

import android.annotation.SuppressLint
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.text.InputFilter
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SearchView
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.gemform.qing.R
import com.gemform.qing.adapter.AiModelAdapter
import com.gemform.qing.databinding.ActivityAiModelSelectBinding
import com.gemform.qing.model.AiModelEntity
import com.gemform.qing.util.ai.AiApiKeyStore
import com.gemform.qing.util.ai.AiModelRepository
import com.gemform.qing.util.ai.AiProvider
import com.gemform.qing.util.ai.AiProviderRegistry
import com.gemform.qing.util.ai.AiSelectionStore
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import okhttp3.Call

/**
 * AI 模型选择页面
 * - 首次进入时若无缓存则加载模型列表供筛选与选择
 * - 支持 SearchView 实时筛选模型（不触发重新查询，只过滤本地列表）
 * - 支持手动添加自定义模型（通过输入框），自定义模型按创建时间降序置顶展示
 * - 支持长按删除模型
 * - 顶部显示厂商标题 + 水平虚线（布局引用 bg_ai_dash_divider，短横无圆点，颜色适配黑夜模式）
 */
class AiModelSelectActivity : BaseActivity() {

    companion object {
        const val EXTRA_PROVIDER_ID = "extra_provider_id"
        const val EXTRA_SELECTED_MODEL_ID = "extra_selected_model_id"
        const val RESULT_MODEL_ID = "result_model_id"
    }

    /** 自定义模型名输入过滤器：仅允许 ASCII 可打印字符（0x20-0x7E），拒绝中文及其他非 ASCII 输入 */
    private val asciiModelNameFilter = InputFilter { source, _, _, _, _, _ ->
        if (source.isNullOrEmpty()) {
            null
        } else {
            for (i in 0 until source.length) {
                if (source[i] < ' ' || source[i] > '~') return@InputFilter ""
            }
            null
        }
    }

    private lateinit var binding: ActivityAiModelSelectBinding
    private lateinit var adapter: AiModelAdapter

    private var providerId: String = AiProviderRegistry.PROVIDER_OPENAI
    private var selectedModelId: String? = null
    private var allModels: List<AiModelEntity> = emptyList()
    private var queryJob: Job? = null
    private var fetchCall: Call? = null

    /** 重新查询 loading 期间禁止列表触摸（isEnabled 对 RecyclerView 滑动无效，需触摸消费） */
    private var listTouchBlocked = false

    /** 30s 看门狗：查询回调丢失时强制恢复虚线以下区域并取消请求（REQ-LOAD-002） */
    private val fetchWatchdog = Runnable {
        fetchCall?.cancel()
        setBelowDashEnabled(true)
        binding.progressBar.visibility = View.GONE
    }

    /** 待置顶标志：新增模型成功后置位，在 Room Flow collect 提交列表后消费（滚动对齐数据刷新，AC27） */
    private var pendingScrollToTop = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAiModelSelectBinding.inflate(layoutInflater)
        setContentView(binding.root)

        providerId = intent.getStringExtra(EXTRA_PROVIDER_ID)
            ?: AiProviderRegistry.defaultProvider().providerId
        selectedModelId = intent.getStringExtra(EXTRA_SELECTED_MODEL_ID)

        binding.titleBar.setOnBackClickListener { if (!binding.searchView.isIconified) exitSearchMode() else finish() }
        setupBackPressHandler()

        val provider = AiProviderRegistry.byId(providerId) ?: return
        setupProviderHeader(provider)
        setupModelList()
        setupSearch()

        binding.etCustomModel.filters = arrayOf(asciiModelNameFilter)
        binding.btnAddModel.setOnClickListener {
            binding.etCustomModel.clearFocus(); hideKeyboard(binding.etCustomModel)
            exitSearchMode()
            val name = binding.etCustomModel.text?.toString().orEmpty()
            if (name.isEmpty()) {
                Toast.makeText(this, getString(R.string.ai_custom_model_empty), Toast.LENGTH_SHORT)
                    .show()
                return@setOnClickListener
            }
            lifecycleScope.launch {
                val entity = AiModelRepository.addCustomModel(
                    this@AiModelSelectActivity, providerId, name
                )
                if (entity != null) {
                    binding.etCustomModel.setText("")
                    Toast.makeText(
                        this@AiModelSelectActivity,
                        getString(R.string.ai_model_added),
                        Toast.LENGTH_SHORT
                    ).show()
                    // 置顶标志位：滚动延迟到 Room Flow collect 提交列表后执行，避免被 adapter 更新打断
                    pendingScrollToTop = true
                }
            }
        }
        binding.etCustomModel.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) exitSearchMode()
        }

        binding.btnRefresh.setOnClickListener {
            binding.etCustomModel.clearFocus(); hideKeyboard(binding.etCustomModel)
            exitSearchMode()
            fetchModels(showLoading = true)
        }

        observeModels()
        loadInitialModels()
    }

    /** 顶部厂商标题：logo + 名称（与提供商弹窗同一资源与文案） */
    private fun setupProviderHeader(provider: AiProvider) {
        if (provider.logoRes != 0) {
            binding.ivProviderLogo.setImageResource(provider.logoRes)
            binding.ivProviderLogo.visibility = View.VISIBLE
        } else {
            binding.ivProviderLogo.visibility = View.GONE
        }
        binding.tvProviderName.text = provider.displayName
        binding.ivProviderLogo.contentDescription = provider.displayName
    }

    /** 列表初始化：RecyclerView + 适配器（点击选择、长按删除、选中高亮） */
    private fun setupModelList() {
        adapter = AiModelAdapter(
            onItemClick = { model -> onModelPicked(model) },
            onItemLongClick = { model -> confirmDeleteModel(model) },
            highlightColor = ThemeSettingActivity.resolveHighlightColor(this)
        )
        adapter.updateSelectedModelId(selectedModelId)
        binding.rvModels.layoutManager = LinearLayoutManager(this)
        binding.rvModels.adapter = adapter
        // 重新查询 loading 期间消费列表全部触摸，禁止滑动与 item 点击/长按；非 loading 返回 false 走正常处理。
        // RecyclerView.onTouchEvent 不检查 isEnabled，isEnabled=false 禁不了滑动，必须触摸消费
        @SuppressLint("ClickableViewAccessibility")
        binding.rvModels.setOnTouchListener { _, _ -> listTouchBlocked }
    }

    /** 搜索框：实时过滤本地列表，不触发重新查询 */
    private fun setupSearch() {
        exitSearchMode()
        binding.searchView.queryHint = getString(R.string.ai_search_model_keyword)
        val searchAutoComplete = binding.searchView.findViewById<android.widget.AutoCompleteTextView>(
            androidx.appcompat.R.id.search_src_text
        )
        searchAutoComplete?.setHintTextColor(ContextCompat.getColor(this, R.color.secondary))
        binding.searchView.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String?): Boolean = false
            override fun onQueryTextChange(newText: String?): Boolean {
                val keyword = newText?.trim()?.lowercase() ?: ""
                val filtered = if (keyword.isEmpty()) allModels
                else allModels.filter { it.displayName.lowercase().contains(keyword) }
                adapter.submitList(filtered)
                if (filtered.isEmpty()) {
                    binding.tvAvailableTitle.visibility = View.GONE
                    binding.tvEmptyModels.visibility = View.VISIBLE
                } else {
                    binding.tvAvailableTitle.visibility = View.VISIBLE
                    binding.tvEmptyModels.visibility = View.GONE
                }
                return true
            }
        })
    }

    private fun observeModels() {
        queryJob?.cancel()
        queryJob = lifecycleScope.launch {
            AiModelRepository.observeModels(this@AiModelSelectActivity, providerId)
                .collectLatest { models ->
                    // 自定义模型置顶（createdAt 降序），其余保持原序（displayName 升序）
                    val sorted = models.sortedWith(
                        compareByDescending<AiModelEntity> { it.isCustom }
                            .thenByDescending { it.createdAt }
                            .thenBy { it.displayName }
                    )
                    allModels = sorted
                    val keyword = binding.searchView.query?.toString()?.trim()?.lowercase() ?: ""
                    val filtered = if (keyword.isEmpty()) sorted
                    else sorted.filter { it.displayName.lowercase().contains(keyword) }
                    adapter.submitList(filtered)
                    if (filtered.isEmpty()) {
                        binding.tvAvailableTitle.visibility = View.GONE
                        binding.tvEmptyModels.visibility = View.VISIBLE
                    } else {
                        binding.tvAvailableTitle.visibility = View.VISIBLE
                        binding.tvEmptyModels.visibility = View.GONE
                    }
                    if (pendingScrollToTop) {
                        pendingScrollToTop = false
                        // post 一帧确保布局完成后再平滑滚顶（新增自定义模型置顶可见）
                        binding.rvModels.post { binding.rvModels.smoothScrollToPosition(0) }
                    }
                }
        }
    }

    private fun loadInitialModels() {
        lifecycleScope.launch {
            val hasCache = AiModelRepository.hasCache(this@AiModelSelectActivity, providerId)
            if (!hasCache) {
                fetchModels(showLoading = true)
            }
        }
    }

    /**
     * 虚线 vDashDivider 以下区域启用/禁用：仿 AiIntegrationActivity.applyAiEnabledState
     * （isEnabled + alpha=0.4f 置灰），覆盖搜索框/重新查询/手动添加/两个标签/模型列表，
     * 输入框 hint 与「可用的模型」「暂无可用模型」文字颜色随 enabled 同步切换（REQ-LOAD-001）
     */
    private fun setBelowDashEnabled(enabled: Boolean) {
        listTouchBlocked = !enabled
        val alpha = if (enabled) 1f else 0.4f
        listOf<View>(
            binding.searchView,
            binding.btnRefresh,
            binding.etCustomModel,
            binding.btnAddModel,
            binding.tvAvailableTitle,
            binding.tvEmptyModels,
            binding.smartRefreshLayout
        ).forEach {
            it.isEnabled = enabled
            it.alpha = alpha
        }
        binding.tilCustomModel.isEnabled = enabled
        binding.tilCustomModel.alpha = alpha
        applyBelowDashTextColor(enabled)
    }

    /** 虚线以下文字颜色：禁用切专用不可用色 ai_disabled_text、恢复 onSurfaceVariant（REQ-LOAD-001 第 16 轮） */
    private fun applyBelowDashTextColor(enabled: Boolean) {
        val color = getColor(if (enabled) R.color.onSurfaceVariant else R.color.ai_disabled_text)
        binding.etCustomModel.setHintTextColor(color)
        binding.tilCustomModel.hintTextColor = ColorStateList.valueOf(color)
        binding.tilCustomModel.defaultHintTextColor = ColorStateList.valueOf(color)
        binding.tvAvailableTitle.setTextColor(color)
        binding.tvEmptyModels.setTextColor(color)
    }

    private fun fetchModels(showLoading: Boolean) {
        val provider = AiProviderRegistry.byId(providerId) ?: return
        val apiKey = AiApiKeyStore.read(this, providerId)
        if (apiKey.isNullOrBlank()) {
            Toast.makeText(this, getString(R.string.ai_no_api_key), Toast.LENGTH_SHORT).show()
            return
        }
        if (showLoading) {
            binding.progressBar.visibility = View.VISIBLE
            setBelowDashEnabled(false)
            binding.root.removeCallbacks(fetchWatchdog)
            binding.root.postDelayed(fetchWatchdog, 30_000)
        }
        fetchCall = AiModelRepository.fetchModels(this, provider, apiKey,
            object : AiModelRepository.ModelCallback {
                override fun onSuccess(models: List<AiModelEntity>) {
                    runOnUiThread {
                        binding.progressBar.visibility = View.GONE
                        setBelowDashEnabled(true); binding.root.removeCallbacks(fetchWatchdog)
                        if (models.isEmpty()) {
                            Toast.makeText(this@AiModelSelectActivity, getString(R.string.ai_no_models), Toast.LENGTH_SHORT).show()
                            return@runOnUiThread
                        }
                        lifecycleScope.launch {
                            val hasCache = AiModelRepository.hasCache(this@AiModelSelectActivity, providerId)
                            if (hasCache) {
                                AiModelRepository.refreshCache(this@AiModelSelectActivity, providerId, models)
                            } else {
                                AiModelRepository.saveCache(this@AiModelSelectActivity, providerId, models)
                            }
                        }
                    }
                }

                override fun onFailure(message: String) {
                    runOnUiThread {
                        binding.progressBar.visibility = View.GONE
                        setBelowDashEnabled(true); binding.root.removeCallbacks(fetchWatchdog)
                        Toast.makeText(this@AiModelSelectActivity, message, Toast.LENGTH_SHORT).show()
                    }
                }
            })
    }

    /**
     * 删除模型：确认后从数据库删除，同时刷新 UI
     * 若删除的是当前选中模型，则清除选中状态
     */
    private fun confirmDeleteModel(model: AiModelEntity) {
        val dangerColor = getColor(R.color.danger_text)
        val secondaryColor = getColor(R.color.secondary)
        val dialog = AlertDialog.Builder(this)
            .setTitle(getString(R.string.ai_delete_model_title))
            .setMessage(getString(R.string.ai_delete_model_message, model.displayName))
            .setPositiveButton(getString(R.string.delete)) { _, _ ->
                lifecycleScope.launch {
                    AiModelRepository.deleteModel(this@AiModelSelectActivity, model)
                    if (model.modelId == selectedModelId) {
                        selectedModelId = null
                        adapter.updateSelectedModelId(null)
                        AiSelectionStore.clearModelId(this@AiModelSelectActivity, providerId)
                    }
                    Toast.makeText(
                        this@AiModelSelectActivity,
                        getString(R.string.ai_deleted),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setTextColor(dangerColor)
        dialog.getButton(DialogInterface.BUTTON_NEGATIVE).setTextColor(secondaryColor)
        dialog.findViewById<TextView>(android.R.id.message)
            ?.setTextAppearance(R.style.TextAppearance_Qing_Dialog_Message)
    }

    private fun onModelPicked(model: AiModelEntity) {
        selectedModelId = model.modelId
        adapter.updateSelectedModelId(model.modelId)
        lifecycleScope.launch {
            AiSelectionStore.save(this@AiModelSelectActivity, providerId, model.modelId)
        }
        setResult(RESULT_OK, Intent().putExtra(RESULT_MODEL_ID, model.modelId))
        finish()
    }

    override fun onRestoreInstanceState(savedInstanceState: Bundle) {
        super.onRestoreInstanceState(savedInstanceState)
        exitSearchMode()
    }

    /** 搜索态先清空查询并收起搜索框，不结束 Activity */
    private fun exitSearchMode() {
        binding.searchView.setQuery("", false)
        binding.searchView.isIconified = true
    }

    /** 系统返回键：搜索态先退出搜索，收起态才结束页面（仿 MainActivity） */
    private fun setupBackPressHandler() {
        onBackPressedDispatcher.addCallback(
            this,
            object : androidx.activity.OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (!binding.searchView.isIconified) exitSearchMode() else finish()
                }
            })
    }

    override fun onDestroy() {
        binding.root.removeCallbacks(fetchWatchdog)
        fetchCall?.cancel()
        queryJob?.cancel()
        super.onDestroy()
    }
}

/** 隐藏输入法：沿用项目 InputMethodManager 范式（见 LrcSearchActivity / FeedbackActivity） */
private fun Context.hideKeyboard(view: View) {
    val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
    imm?.hideSoftInputFromWindow(view.windowToken, 0)
}
