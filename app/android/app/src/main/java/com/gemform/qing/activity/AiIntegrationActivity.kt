package com.gemform.qing.activity

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Toast
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.gemform.qing.R
import com.gemform.qing.databinding.ActivityAiIntegrationBinding
import com.gemform.qing.util.ai.AiApiKeyStore
import com.gemform.qing.util.ai.AiChatClient
import com.gemform.qing.util.ai.AiProvider
import com.gemform.qing.util.ai.AiProviderRegistry
import com.gemform.qing.util.ai.AiSelectionStore
import kotlinx.coroutines.launch
import okhttp3.Call

/**
 * AI 集成页：提供商选择、API KEY 加密保存、选择模型、连通性测试。
 */
class AiIntegrationActivity : BaseActivity() {

    private lateinit var binding: ActivityAiIntegrationBinding

    private var provider: AiProvider = AiProviderRegistry.defaultProvider()
    private var selectedModelId: String? = null
    private var testCall: Call? = null

    private val modelSelectLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            result.data?.getStringExtra(AiModelSelectActivity.RESULT_MODEL_ID)?.let { modelId ->
                selectedModelId = modelId
                refreshUi()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAiIntegrationBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.titleBar.setOnBackClickListener { finish() }
        setupProviderRow()
        setupModelRow()
        setupSaveKey()
        setupTest()
        restoreState()
    }

    private fun setupProviderRow() {
        binding.itemProvider.tvLabel.text = getString(R.string.ai_provider_label)
        binding.itemProvider.root.setOnClickListener { showProviderList() }
    }

    private fun setupModelRow() {
        binding.itemModel.tvLabel.text = getString(R.string.ai_select_model)
        binding.itemModel.root.setOnClickListener { openModelSelect() }
    }

    private fun setupSaveKey() {
        binding.btnSaveKey.setOnClickListener { saveApiKey() }
        binding.btnClearKey.setOnClickListener { clearApiKey() }
    }

    private fun setupTest() {
        binding.btnTest.setOnClickListener { testConnectivity() }
    }

    private fun restoreState() {
        lifecycleScope.launch {
            val providerId = AiSelectionStore.getProviderId(this@AiIntegrationActivity)
            provider = AiProviderRegistry.byId(providerId) ?: AiProviderRegistry.defaultProvider()
            selectedModelId = AiSelectionStore.getModelId(this@AiIntegrationActivity)
            refreshUi()
        }
    }

    private fun showProviderList() {
        AiProviderListDialog(this, provider.providerId) { picked ->
            onProviderPicked(picked)
        }.show()
    }

    /**
     * 切换提供商：模型属于不同厂商，切换后清空已选模型并持久化新的 providerId。
     */
    private fun onProviderPicked(picked: AiProvider) {
        if (picked.providerId == provider.providerId) {
            refreshUi()
            return
        }
        provider = picked
        selectedModelId = null
        lifecycleScope.launch {
            AiSelectionStore.saveProvider(this@AiIntegrationActivity, picked.providerId)
        }
        refreshUi()
    }

    private fun openModelSelect() {
        if (AiApiKeyStore.read(this, provider.providerId).isNullOrBlank()) {
            return
        }
        val intent = Intent(this, AiModelSelectActivity::class.java)
            .putExtra(AiModelSelectActivity.EXTRA_PROVIDER_ID, provider.providerId)
            .putExtra(AiModelSelectActivity.EXTRA_SELECTED_MODEL_ID, selectedModelId)
        modelSelectLauncher.launch(intent)
    }

    private fun saveApiKey() {
        val key = binding.etApiKey.text?.toString().orEmpty().trim()
        if (key.isEmpty()) {
            Toast.makeText(this, getString(R.string.ai_api_key_empty), Toast.LENGTH_SHORT).show()
            return
        }
        AiApiKeyStore.save(this, provider.providerId, key)
        binding.etApiKey.setText("")
        Toast.makeText(this, getString(R.string.ai_save_success), Toast.LENGTH_SHORT).show()
        refreshUi()
    }

    /** 清除已保存的 API KEY，并清空已选模型。 */
    private fun clearApiKey() {
        AiApiKeyStore.delete(this, provider.providerId)
        selectedModelId = null
        lifecycleScope.launch { AiSelectionStore.clearModelId(this@AiIntegrationActivity) }
        binding.etApiKey.setText("")
        binding.tvTestStatus.visibility = View.GONE
        refreshUi()
    }

    /** 已保存时标题追加绿色「 (已保存)」后缀，未保存时仅显示「API KEY」。 */
    private fun refreshApiKeyLabel() {
        val saved = !AiApiKeyStore.read(this, provider.providerId).isNullOrBlank()
        if (!saved) {
            binding.tvApiKeyLabel.text = getString(R.string.ai_api_key_label)
            return
        }
        val builder = SpannableStringBuilder()
            .append(getString(R.string.ai_api_key_label))
        val suffix = getString(R.string.ai_key_saved_suffix)
        builder.append(suffix)
        builder.setSpan(
            ForegroundColorSpan(getColor(R.color.green_500)),
            builder.length - suffix.length,
            builder.length,
            SpannableStringBuilder.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        binding.tvApiKeyLabel.text = builder
    }

    private fun testConnectivity() {
        val modelId = selectedModelId
        val apiKey = AiApiKeyStore.read(this, provider.providerId)
        if (modelId.isNullOrBlank() || apiKey.isNullOrBlank()) {
            return
        }
        binding.tvTestStatus.visibility = View.GONE
        binding.btnTest.isEnabled = false
        binding.btnTest.alpha = 0.4f
        binding.btnTest.text = getString(R.string.ai_testing)
        testCall = AiChatClient.test(this, provider, apiKey, modelId,
            object : AiChatClient.TestCallback {
                override fun onSuccess() {
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        resetTestButton()
                        showTestStatus(getString(R.string.ai_test_ok), true)
                    }
                }

                override fun onFailure(message: String) {
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        resetTestButton()
                        showTestStatus(message, false)
                    }
                }
            })
    }

    /** 测试结束（成功/失败）恢复「测试连通」按钮可用态 */
    private fun resetTestButton() {
        binding.btnTest.isEnabled = true
        binding.btnTest.alpha = 1f
        binding.btnTest.text = getString(R.string.ai_test_connectivity)
    }

    private fun showTestStatus(message: String, success: Boolean) {
        binding.tvTestStatus.text = message
        binding.tvTestStatus.setTextColor(
            getColor(if (success) R.color.green_500 else R.color.error)
        )
        binding.tvTestStatus.visibility = View.VISIBLE
    }

    private fun refreshUi() {
        binding.itemProvider.tvValue.text = provider.displayName
        binding.itemModel.tvValue.text = selectedModelId
            ?: getString(R.string.ai_select_model_none)
        val savedKey = AiApiKeyStore.read(this, provider.providerId)
        val hasKey = !savedKey.isNullOrBlank()
        refreshApiKeyLabel()
        binding.btnClearKey.visibility = if (hasKey) View.VISIBLE else View.GONE
        refreshTestButton()
        refreshModelRow()
    }

    /** 「选择模型」行：未保存 API KEY 时置灰不可点击 */
    private fun refreshModelRow() {
        val hasKey = !AiApiKeyStore.read(this, provider.providerId).isNullOrBlank()
        binding.itemModel.root.isEnabled = hasKey
        binding.itemModel.root.isClickable = hasKey
        binding.itemModel.root.alpha = if (hasKey) 1f else 0.4f
    }

    private fun refreshTestButton() {
        val hasKey = !AiApiKeyStore.read(this, provider.providerId).isNullOrBlank()
        val hasModel = !selectedModelId.isNullOrBlank()
        val enabled = hasKey && hasModel
        binding.btnTest.isEnabled = enabled
        binding.btnTest.alpha = if (enabled) 1f else 0.4f
    }

    override fun onResume() {
        super.onResume()
        lifecycleScope.launch {
            val stored = AiSelectionStore.getModelId(this@AiIntegrationActivity)
            if (stored != selectedModelId) {
                selectedModelId = stored
                refreshUi()
            }
        }
    }

    override fun onDestroy() {
        testCall?.cancel()
        super.onDestroy()
    }
}
