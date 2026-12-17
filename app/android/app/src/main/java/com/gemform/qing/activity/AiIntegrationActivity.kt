package com.gemform.qing.activity

import android.app.Activity
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.os.Bundle
import android.text.InputFilter
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.method.PasswordTransformationMethod
import android.text.style.ForegroundColorSpan
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.gemform.qing.R
import com.gemform.qing.databinding.ActivityAiIntegrationBinding
import com.gemform.qing.util.ai.AiApiKeyStore
import com.gemform.qing.util.ai.AiChatClient
import com.gemform.qing.util.ai.AiProvider
import com.gemform.qing.util.ai.AiProviderRegistry
import com.gemform.qing.util.ai.AiSelectionStore
import com.google.android.material.switchmaterial.SwitchMaterial
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Call

/**
 * AI 集成页面：提供商选择、API KEY 存储、模型选择、连通性测试
 */
class AiIntegrationActivity : BaseActivity() {

    private lateinit var binding: ActivityAiIntegrationBinding

    private var provider: AiProvider = AiProviderRegistry.defaultProvider()
    private var selectedModelId: String? = null
    private var testCall: Call? = null
    private var currentAiEnabled: Boolean = true

    /** API KEY 输入过滤器：仅允许 ASCII 可打印字符（0x20-0x7E），拒绝中文及其他非 ASCII 输入 */
    private val asciiPrintableFilter = InputFilter { source, _, _, _, _, _ ->
        if (source.isNullOrEmpty()) {
            null
        } else {
            for (i in 0 until source.length) {
                if (source[i] < ' ' || source[i] > '~') return@InputFilter ""
            }
            null
        }
    }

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
        setupKeyVisibilityToggle()
        setupTest()
        setupAiEnableSwitch()
        restoreState()
    }

    /**
     * AI 关闭状态控制：内容区禁用（alpha + 禁用），同时显示遮罩 View 吞掉触摸事件
     * 遮罩 View 作为 FrameLayout 直接子节点叠加在内容之上，不会遮挡滚动
     * 注意：不设置 etApiKey.isFocusable——该写操作联动清除 focusableInTouchMode，
     * 且恢复 isFocusable=true 不会还原，导致开关重开后点击输入框不弹输入法；
     * 关闭态拦截由 disableMask 与 isEnabled=false 承担
     */
    private fun applyAiEnabledState(enabled: Boolean) {
        currentAiEnabled = enabled
        if (enabled) {
            binding.disableMask.visibility = View.GONE
            binding.smartRefreshLayout.alpha = 1f
            binding.itemProvider.root.isEnabled = true
            binding.itemModel.root.isEnabled = true
            binding.btnSaveKey.isEnabled = true
            binding.btnClearKey.isEnabled = true
            binding.etApiKey.isEnabled = true
            binding.etApiKey.isCursorVisible = true
        } else {
            binding.disableMask.visibility = View.VISIBLE
            binding.smartRefreshLayout.alpha = 0.4f
            binding.itemProvider.root.isEnabled = false
            binding.itemModel.root.isEnabled = false
            binding.btnSaveKey.isEnabled = false
            binding.btnClearKey.isEnabled = false
            binding.etApiKey.isEnabled = false
            binding.etApiKey.isCursorVisible = false
        }
        refreshTestButton()
    }

    /** AI 启用开关：TitleBar 右侧添加 SwitchMaterial，状态与 DataStore 同步读取/写入，切换时实时更新状态 */
    private fun setupAiEnableSwitch() {
        val switchAiEnable = SwitchMaterial(this, null, com.google.android.material.R.attr.switchStyle).apply {
            id = View.generateViewId()
            contentDescription = getString(R.string.ai_enable)
        }
        binding.titleBar.addViewToRight(switchAiEnable)
        val enabled = runBlocking {
            try {
                AiSelectionStore.isAiEnabled(applicationContext)
            } catch (e: Exception) {
                true
            }
        }
        switchAiEnable.isChecked = enabled
        switchAiEnable.setOnCheckedChangeListener { _, isChecked ->
            lifecycleScope.launch {
                AiSelectionStore.saveAiEnabled(this@AiIntegrationActivity, isChecked)
            }
            applyAiEnabledState(isChecked)
        }
        applyAiEnabledState(enabled)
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
        binding.etApiKey.filters = arrayOf(asciiPrintableFilter)
        binding.btnSaveKey.setOnClickListener { saveApiKey() }
        binding.btnClearKey.setOnClickListener { clearApiKey() }
    }

    /**
     * API KEY 明文/密文切换：初始密文（on 图标），on ⇔ 密文 ⇔ PasswordTransformationMethod
     * 独立 ImageView 叠加在输入框内右端（Material endIcon 在真机上点击不触发，弃用）
     * 在 restoreState 之前调用，恢复的 key 以密文显示（符合"初始密文"要求）
     */
    private fun setupKeyVisibilityToggle() {
        binding.etApiKey.transformationMethod = PasswordTransformationMethod.getInstance()
        binding.ivKeyEye.setOnClickListener {
            val isCipher = binding.etApiKey.transformationMethod is PasswordTransformationMethod
            if (isCipher) {
                binding.etApiKey.transformationMethod = null
                binding.ivKeyEye.setImageResource(R.drawable.ic_cipher_off)
            } else {
                binding.etApiKey.transformationMethod = PasswordTransformationMethod.getInstance()
                binding.ivKeyEye.setImageResource(R.drawable.ic_cipher_on)
            }
            binding.etApiKey.setSelection(binding.etApiKey.text?.length ?: 0)
        }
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
     * 切换提供商：模型选择在不同提供商下切换，同时更新本地存储的 providerId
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

    /** 已保存 API KEY 时点击清除需先弹确认框，确认后才执行删除逻辑（与长按删除模型确认框一致） */
    private fun clearApiKey() {
        val dangerColor = getColor(R.color.danger_text)
        val secondaryColor = getColor(R.color.secondary)
        val dialog = AlertDialog.Builder(this)
            .setTitle(getString(R.string.ai_clear_key_title))
            .setMessage(getString(R.string.ai_clear_key_message))
            .setPositiveButton(getString(R.string.ai_clear_key_confirm)) { _, _ ->
                performClearApiKey()
            }
            .setNegativeButton(getString(R.string.ai_clear_key_cancel), null)
            .show()
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setTextColor(dangerColor)
        dialog.getButton(DialogInterface.BUTTON_NEGATIVE).setTextColor(secondaryColor)
        dialog.findViewById<TextView>(android.R.id.message)
            ?.setTextAppearance(R.style.TextAppearance_Qing_Dialog_Message)
    }

    /** 确认后执行删除：删除 API KEY + 清除已选择模型 + 刷新 UI */
    private fun performClearApiKey() {
        AiApiKeyStore.delete(this, provider.providerId)

        selectedModelId = null
        lifecycleScope.launch { AiSelectionStore.clearModelId(this@AiIntegrationActivity) }
        binding.etApiKey.setText("")
        binding.tvTestStatus.visibility = View.GONE
        refreshUi()
    }

    /** 已保存时回退显示颜色（已保存），未保存时显示未配置提示 */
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

    /** 测试结果成功/失败后恢复按钮状态与动态文案 */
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
        // 名称显示依赖布局自动省略（tvValue 0dp+weight=1+ellipsize=end），不做手动截断（AC10）
        binding.itemProvider.tvValue.text = provider.displayName
        binding.itemModel.tvValue.text = selectedModelId ?: getString(R.string.ai_select_model_none)
        val savedKey = AiApiKeyStore.read(this, provider.providerId)
        val hasKey = !savedKey.isNullOrBlank()
        refreshApiKeyLabel()
        binding.btnClearKey.visibility = if (hasKey) View.VISIBLE else View.GONE
        refreshTestButton()
        refreshModelRow()
        applyAiEnabledState(currentAiEnabled)
    }

    /** 选择模型/清除 API KEY 后未保存 API KEY 时无法进入模型选择 */
    private fun refreshModelRow() {
        val hasKey = !AiApiKeyStore.read(this, provider.providerId).isNullOrBlank()
        binding.itemModel.root.isEnabled = hasKey
        binding.itemModel.root.isClickable = hasKey
        binding.itemModel.root.alpha = if (hasKey) 1f else 0.4f
    }

    private fun refreshTestButton() {
        val hasKey = !AiApiKeyStore.read(this, provider.providerId).isNullOrBlank()
        val hasModel = !selectedModelId.isNullOrBlank()
        val enabled = currentAiEnabled && hasKey && hasModel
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
