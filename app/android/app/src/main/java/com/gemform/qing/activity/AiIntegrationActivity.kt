package com.gemform.qing.activity

import android.app.Activity
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.os.Bundle
import android.text.InputFilter
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.graphics.Color
import android.graphics.Typeface
import android.text.TextPaint
import android.text.method.LinkMovementMethod
import android.text.method.PasswordTransformationMethod
import android.text.style.ClickableSpan
import android.text.style.StyleSpan
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.PopupWindow
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.gemform.qing.R
import com.gemform.qing.databinding.ActivityAiIntegrationBinding
import com.gemform.qing.util.ViewUtil
import com.gemform.qing.util.ai.AiApiKeyStore
import com.gemform.qing.util.ai.AiChatClient
import com.gemform.qing.util.ai.AiModelRepository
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
    private var apiKeyTipPopup: PopupWindow? = null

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
        setupProviderRow(); setupModelRow(); setupSaveKey(); setupApiKeyTip()
        setupKeyVisibilityToggle(); setupTest(); setupAiEnableSwitch()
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
            binding.itemProvider.root.isEnabled = true; binding.itemModel.root.isEnabled = true
            binding.btnSaveKey.isEnabled = true; binding.btnClearKey.isEnabled = true
            binding.etApiKey.isEnabled = true; binding.etApiKey.isCursorVisible = true
        } else {
            binding.disableMask.visibility = View.VISIBLE
            binding.smartRefreshLayout.alpha = 0.4f
            binding.itemProvider.root.isEnabled = false; binding.itemModel.root.isEnabled = false
            binding.btnSaveKey.isEnabled = false; binding.btnClearKey.isEnabled = false
            binding.etApiKey.isEnabled = false; binding.etApiKey.isCursorVisible = false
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
        binding.btnSaveKey.setOnClickListener {
            binding.etApiKey.clearFocus(); hideKeyboard(binding.etApiKey)
            saveApiKey()
        }
        binding.btnClearKey.setOnClickListener {
            binding.etApiKey.clearFocus(); hideKeyboard(binding.etApiKey)
            clearApiKey()
        }
    }

    private fun setupApiKeyTip() {
        binding.ivApiKeyQuestion.setOnClickListener { showApiKeyTip(it) }
        // 与主界面标题栏按钮一致：用 TouchDelegate 扩大问号图标的点击区域
        val expandPx = (48 * resources.displayMetrics.density).toInt()
        ViewUtil.expandTouchTarget(binding.ivApiKeyQuestion, expandPx)
    }

    private fun showApiKeyTip(anchor: View) {
        apiKeyTipPopup?.dismiss()
        val view = layoutInflater.inflate(R.layout.popup_api_key_tip, null)
        view.findViewById<TextView>(R.id.tvApiKeyTipContent).apply {
            text = buildApiKeyTipContent(this@AiIntegrationActivity, getString(R.string.ai_api_key_tip_link_label))
            movementMethod = LinkMovementMethod.getInstance()
            highlightColor = Color.TRANSPARENT
        }
        view.findViewById<View>(R.id.btnApiKeyTipGotIt).setOnClickListener { apiKeyTipPopup?.dismiss() }
        val density = resources.displayMetrics.density
        val popupWidthPx = resources.displayMetrics.widthPixels * 2 / 3
        val tipHeadroomPx = (12 * density).toInt()
        val popupHeightPx = measureApiKeyTipContent(view, popupWidthPx) + tipHeadroomPx
        val popup = PopupWindow(view, popupWidthPx, popupHeightPx, true)
        popup.isClippingEnabled = false
        popup.isOutsideTouchable = true
        popup.setOnDismissListener { apiKeyTipPopup = null }
        apiKeyTipPopup = popup
        // 窗口高度 = 两遍测量值 + 12dp 余量（自适应内容）；yOff 与窗口高度同源
        val (xOff, yOff) = apiKeyTipOffsets(anchor, popupWidthPx, popupHeightPx,
            resources.displayMetrics.widthPixels, density)
        popup.showAsDropDown(anchor, xOff, yOff)
    }

    /** EXACTLY 宽度两遍测量取自然高度：首遍测完 forceLayout() 后再测一遍，防 MaterialButton 首遍测量偏小 */
    private fun measureApiKeyTipContent(view: View, widthPx: Int): Int {
        view.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        view.forceLayout()
        view.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        return view.measuredHeight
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
            selectedModelId = validatedModel(provider.providerId)
            refreshUi()
        }
    }

    /**
     * 切回提供商时读取其已选模型，并以本地数据库缓存校验：
     * 模型已不存在则清除持久化（显示未选择），仍存在则恢复使用。
     */
    private suspend fun validatedModel(providerId: String): String? {
        val stored = AiSelectionStore.getModelId(this@AiIntegrationActivity, providerId)
            ?: return null
        if (stored.isBlank()) return null
        return if (AiModelRepository.isModelCached(this@AiIntegrationActivity, providerId, stored)) {
            stored
        } else {
            AiSelectionStore.clearModelId(this@AiIntegrationActivity, providerId)
            null
        }
    }

    private fun showProviderList() {
        AiProviderListDialog(this, provider.providerId) { picked ->
            onProviderPicked(picked)
        }.show()
    }

    /**
     * 切换提供商：不清空已选模型，仍按各提供商分别记忆；清空 API KEY 输入框并更新 providerId。
     * 切回某提供商时读取其记忆的模型，以本地缓存校验后恢复或清除。
     */
    private fun onProviderPicked(picked: AiProvider) {
        if (picked.providerId == provider.providerId) {
            refreshUi()
            return
        }
        provider = picked
        binding.etApiKey.setText("")
        binding.etApiKey.clearFocus()
        lifecycleScope.launch {
            AiSelectionStore.saveProvider(this@AiIntegrationActivity, picked.providerId)
            selectedModelId = validatedModel(picked.providerId)
            refreshUi()
        }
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
        if (!AiApiKeyStore.read(this, provider.providerId).isNullOrBlank()) {
            showOverwriteKeyDialog(key)
        } else {
            performSaveApiKey(key)
        }
    }

    /** 已保存 API KEY 时点击保存需先弹确认框，确认后才覆盖写入（样式与清除确认框一致） */
    private fun showOverwriteKeyDialog(key: String) {
        val dangerColor = getColor(R.color.danger_text)
        val secondaryColor = getColor(R.color.secondary)
        val dialog = AlertDialog.Builder(this)
            .setTitle(getString(R.string.ai_overwrite_key_title))
            .setMessage(getString(R.string.ai_overwrite_key_message))
            .setPositiveButton(getString(R.string.overwrite)) { _, _ -> performSaveApiKey(key) }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setTextColor(dangerColor)
        dialog.getButton(DialogInterface.BUTTON_NEGATIVE).setTextColor(secondaryColor)
        dialog.findViewById<TextView>(android.R.id.message)
            ?.setTextAppearance(R.style.TextAppearance_Qing_Dialog_Message)
    }

    /** 确认后（或首次保存）写入 API KEY 并刷新 UI */
    private fun performSaveApiKey(key: String) {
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
        lifecycleScope.launch { AiSelectionStore.clearModelId(this@AiIntegrationActivity, provider.providerId) }
        binding.etApiKey.setText("")
        binding.tvTestStatus.visibility = View.GONE
        refreshUi()
    }

    /** 「已保存」独立承载于 tvApiKeySaved，标题固定为 API KEY */
    private fun refreshApiKeyLabel() {
        val saved = !AiApiKeyStore.read(this, provider.providerId).isNullOrBlank()
        binding.tvApiKeyLabel.text = getString(R.string.ai_api_key_label)
        binding.tvApiKeySaved.visibility = if (saved) View.VISIBLE else View.GONE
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
        // 名称显示依赖布局自动省略（tvValue wrap_content+maxWidth+ellipsize=end），不做手动截断（AC10）
        binding.itemProvider.tvValue.text = provider.displayName
        if (provider.logoRes != 0) {
            binding.itemProvider.ivLogo.setImageResource(provider.logoRes)
            binding.itemProvider.ivLogo.visibility = View.VISIBLE
        } else {
            binding.itemProvider.ivLogo.setImageDrawable(null)
            binding.itemProvider.ivLogo.visibility = View.GONE
        }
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
            val valid = validatedModel(provider.providerId)
            if (valid != selectedModelId) {
                selectedModelId = valid
                refreshUi()
            }
        }
    }

    override fun onDestroy() {
        testCall?.cancel()
        apiKeyTipPopup?.dismiss(); apiKeyTipPopup = null
        super.onDestroy()
    }
}

/** 隐藏输入法：沿用项目 InputMethodManager 范式（见 LrcSearchActivity / FeedbackActivity） */
private fun Context.hideKeyboard(view: View) {
    val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
    imm?.hideSoftInputFromWindow(view.windowToken, 0)
}

/** 气泡正文：灰底上《隐私政策》链接用主题 privacy_link_color、无下划线、加粗；正文其余部分深色（由布局 textColor 承载），链接点击不关闭气泡 */
private fun buildApiKeyTipContent(context: Context, linkLabel: String): SpannableStringBuilder {
    val text = context.getString(R.string.ai_api_key_tip_content, linkLabel)
    val linkColor = context.getColor(R.color.privacy_link_color)
    val builder = SpannableStringBuilder(text)
    val start = text.indexOf(linkLabel)
    if (start >= 0) {
        val end = start + linkLabel.length
        builder.setSpan(object : ClickableSpan() {
            override fun onClick(widget: View) {
                context.startActivity(Intent(context, DocViewerActivity::class.java)
                    .putExtra(DocViewerActivity.EXTRA_DOC, DocViewerActivity.DOC_PRIVACY))
            }

            override fun updateDrawState(ds: TextPaint) {
                super.updateDrawState(ds)
                ds.isUnderlineText = false
                ds.color = linkColor
            }
        }, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        builder.setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    return builder
}

/** 矢量气泡 bg_bubble.xml 尖嘴中心距气泡左边缘固定 52dp = 42dp 左偏移 + 10dp 半宽 */
private const val TIP_OFFSET_DP = 52f

/** 人工测试反馈：相对第 11 轮位置再上移 1dp（净下移 2dp） */
private const val TIP_SHIFT_DOWN_DP = 2f

/** 基于窗口显式宽高（与 PopupWindow 构造同源）计算偏移：尖嘴对齐图标顶部中心；屏幕安全边距 clamp，min>max 时兜底避免空区间 coerceIn 抛异常 */
private fun apiKeyTipOffsets(anchor: View, windowWidthPx: Int, windowHeightPx: Int, screenWidth: Int, density: Float): Pair<Int, Int> {
    val edgeMargin = (12 * density).toInt()
    // 矢量气泡尖嘴位置固定：尖嘴中心相对气泡左边缘 = 52dp = 42dp 左偏移 + 10dp 半宽，不随宽度缩放
    val tipOffset = TIP_OFFSET_DP * density
    val desiredX = (anchor.width / 2f - tipOffset).toInt()
    val pos = IntArray(2).also { anchor.getLocationOnScreen(it) }
    val minX = edgeMargin - pos[0]
    val maxX = screenWidth - edgeMargin - windowWidthPx - pos[0]
    val xOff = if (minX > maxX) minX else desiredX.coerceIn(minX, maxX)
    val yOff = -(windowHeightPx + anchor.height + (4 * density).toInt()) + (TIP_SHIFT_DOWN_DP * density).toInt()
    return xOff to yOff
}
