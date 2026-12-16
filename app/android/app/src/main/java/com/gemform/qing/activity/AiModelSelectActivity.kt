package com.gemform.qing.activity

import android.content.DialogInterface
import android.content.Intent
import android.os.Bundle
import android.view.View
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
import com.gemform.qing.util.ai.AiProviderRegistry
import com.gemform.qing.util.ai.AiSelectionStore
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import okhttp3.Call

/**
 * AI 模型选择页。
 * - 首次进入某厂商且本地无缓存：loading + 拉取模型列表，黑名单筛选后写库
 * - 顶部 SearchView 实时筛选；「重新查询」按 id 集合差异覆盖非自定义缓存
 * - 搜索组件下方输入框 + 「添加」写入自定义模型
 * - 单选，选中行右侧对钩，点击回传给 AiIntegrationActivity
 */
class AiModelSelectActivity : BaseActivity() {

    companion object {
        const val EXTRA_PROVIDER_ID = "extra_provider_id"
        const val EXTRA_SELECTED_MODEL_ID = "extra_selected_model_id"
        const val RESULT_MODEL_ID = "result_model_id"
    }

    private lateinit var binding: ActivityAiModelSelectBinding
    private lateinit var adapter: AiModelAdapter

    private var providerId: String = AiProviderRegistry.PROVIDER_OPENAI
    private var selectedModelId: String? = null
    private var allModels: List<AiModelEntity> = emptyList()
    private var queryJob: Job? = null
    private var fetchCall: Call? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAiModelSelectBinding.inflate(layoutInflater)
        setContentView(binding.root)

        providerId = intent.getStringExtra(EXTRA_PROVIDER_ID)
            ?: AiProviderRegistry.defaultProvider().providerId
        selectedModelId = intent.getStringExtra(EXTRA_SELECTED_MODEL_ID)

        binding.titleBar.setOnBackClickListener { finish() }
        setupRecyclerView()
        setupSearch()
        setupAddModel()
        setupRefresh()
        observeModels()
        loadInitialModels()
    }

    private fun setupRecyclerView() {
        adapter = AiModelAdapter(
            onItemClick = { model -> onModelPicked(model) },
            onItemLongClick = { model -> confirmDeleteModel(model) },
            highlightColor = ThemeSettingActivity.resolveHighlightColor(this)
        )
        adapter.updateSelectedModelId(selectedModelId)
        binding.rvModels.layoutManager = LinearLayoutManager(this)
        binding.rvModels.adapter = adapter
    }

    private fun setupSearch() {
        // Activity 重建（如切换黑白模式）后强制清空并收起搜索，避免残留 query
        binding.searchView.setQuery("", false)
        binding.searchView.isIconified = true

        binding.searchView.queryHint = getString(R.string.ai_search_model_keyword)

        // 设置 SearchView 内部输入框的 hint 文字颜色，确保可见
        val searchAutoComplete = binding.searchView.findViewById<
                android.widget.AutoCompleteTextView>(
            androidx.appcompat.R.id.search_src_text
        )
        searchAutoComplete?.setHintTextColor(
            ContextCompat.getColor(this, R.color.secondary)
        )

        binding.searchView.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String?): Boolean = false

            override fun onQueryTextChange(newText: String?): Boolean {
                filterModels(newText.orEmpty())
                return true
            }
        })
    }

    private fun setupAddModel() {
        binding.btnAddModel.setOnClickListener {
            collapseSearch()
            val name = binding.etCustomModel.text?.toString().orEmpty()
            addCustomModel(name)
        }
        binding.etCustomModel.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) collapseSearch()
        }
    }

    private fun setupRefresh() {
        binding.btnRefresh.setOnClickListener {
            collapseSearch()
            refreshModels()
        }
    }

    private fun collapseSearch() {
        binding.searchView.setQuery("", false)
        binding.searchView.isIconified = true
    }

    private fun observeModels() {
        queryJob?.cancel()
        queryJob = lifecycleScope.launch {
            AiModelRepository.observeModels(this@AiModelSelectActivity, providerId)
                .collectLatest { models ->
                    allModels = models
                    filterModels(binding.searchView.query?.toString().orEmpty())
                }
        }
    }

    private fun filterModels(query: String) {
        val keyword = query.trim().lowercase()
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
    }

    private fun loadInitialModels() {
        lifecycleScope.launch {
            val hasCache = AiModelRepository.hasCache(this@AiModelSelectActivity, providerId)
            if (!hasCache) {
                fetchModels(showLoading = true)
            }
        }
    }

    private fun refreshModels() {
        fetchModels(showLoading = true)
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
        }
        fetchCall = AiModelRepository.fetchModels(this, provider, apiKey,
            object : AiModelRepository.ModelCallback {
                override fun onSuccess(models: List<AiModelEntity>) {
                    runOnUiThread {
                        binding.progressBar.visibility = View.GONE
                        if (models.isEmpty()) {
                            Toast.makeText(
                                this@AiModelSelectActivity,
                                getString(R.string.ai_no_models),
                                Toast.LENGTH_SHORT
                            ).show()
                            return@runOnUiThread
                        }
                        lifecycleScope.launch {
                            val hasCache = AiModelRepository.hasCache(
                                this@AiModelSelectActivity, providerId
                            )
                            if (hasCache) {
                                AiModelRepository.refreshCache(
                                    this@AiModelSelectActivity, providerId, models
                                )
                            } else {
                                AiModelRepository.saveCache(
                                    this@AiModelSelectActivity, providerId, models
                                )
                            }
                        }
                    }
                }

                override fun onFailure(message: String) {
                    runOnUiThread {
                        binding.progressBar.visibility = View.GONE
                        Toast.makeText(this@AiModelSelectActivity, message, Toast.LENGTH_SHORT)
                            .show()
                    }
                }
            })
    }

    private fun addCustomModel(rawName: String) {
        val name = rawName.trim()
        if (name.isEmpty()) {
            Toast.makeText(this, getString(R.string.ai_custom_model_empty), Toast.LENGTH_SHORT)
                .show()
            return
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
            }
        }
    }

    /**
     * 长按模型项：弹删除确认框，确认后从列表与数据库删除。
     * 若删除的是当前选中模型，则清空选中态。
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
                        AiSelectionStore.clearModelId(this@AiModelSelectActivity)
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
        // 正文压小一档：appcompat 把 message 写死成 16sp，那个 TextView 在库布局里，只能按 id 取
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
        // 主题切换导致 Activity 重建时，清除 SearchView 残留的搜索文字
        collapseSearch()
    }

    override fun onDestroy() {
        fetchCall?.cancel()
        queryJob?.cancel()
        super.onDestroy()
    }
}
