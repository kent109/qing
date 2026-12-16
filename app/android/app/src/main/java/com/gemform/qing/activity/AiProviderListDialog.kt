package com.gemform.qing.activity

import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import com.gemform.qing.R
import com.gemform.qing.adapter.AiProviderAdapter
import com.gemform.qing.util.ScreenCornerUtil
import com.gemform.qing.util.ai.AiProvider
import com.gemform.qing.util.ai.AiProviderRegistry
import com.gemform.qing.databinding.DialogAiProviderListBinding
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog

/**
 * AI 提供商选择弹窗帮助类。
 * 用 BottomSheetDialog + R.style.BottomSheetDialogTheme，列出 13 个提供商显示名。
 */
class AiProviderListDialog(
    private val activity: AiIntegrationActivity,
    private val currentProviderId: String,
    private val onSelected: (AiProvider) -> Unit
) {

    fun show() {
        val dialog = BottomSheetDialog(activity, R.style.BottomSheetDialogTheme)
        val binding = DialogAiProviderListBinding.inflate(LayoutInflater.from(activity))
        dialog.setContentView(binding.root)
        // AC31：输入法显示时打开弹窗，dialog window 默认 adjustResize 会把 BottomSheet 顶离屏幕底部
        applySoftInputMode(dialog)

        binding.rvProviders.layoutManager =
            androidx.recyclerview.widget.LinearLayoutManager(activity)
        binding.rvProviders.adapter = AiProviderAdapter(
            providers = AiProviderRegistry.providers,
            currentProviderId = currentProviderId,
            onSelected = { provider ->
                dialog.dismiss()
                onSelected(provider)
            },
            highlightColor = ThemeSettingActivity.resolveHighlightColor(activity)
        )

        dialog.show()

        val window: android.view.Window? = dialog.window
        window?.let {
            val layoutParams = it.attributes
            layoutParams.windowAnimations = R.style.BottomSheetDialogTheme
            it.attributes = layoutParams
        }

        setupSheetAppearance(dialog)
    }

    /** 弹窗窗口不随输入法调整布局（AC31）：SOFT_INPUT_ADJUST_NOTHING 防止 BottomSheet 被输入法顶离屏幕底部 */
    private fun applySoftInputMode(dialog: BottomSheetDialog) {
        dialog.window?.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
        )
    }

    /** 用 GradientDrawable 替代 MaterialShapeDrawable，防止拖拽时圆角被动画化为 0 */
    private fun setupSheetAppearance(dialog: BottomSheetDialog) {
        val designBottomSheet = dialog.findViewById<View>(
            com.google.android.material.R.id.design_bottom_sheet
        )
        designBottomSheet?.post {
            val behavior = BottomSheetBehavior.from(designBottomSheet)
            behavior.state = BottomSheetBehavior.STATE_EXPANDED
            behavior.isHideable = true
            behavior.skipCollapsed = true

            val cornerRadius = ScreenCornerUtil.getCornerRadiusPx(
                designBottomSheet.context,
                ScreenCornerUtil.SHEET_FALLBACK_CORNER_DP
            )
            val drawable = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(ThemeSettingActivity.resolveDialogPanelColor(activity))
                cornerRadii = floatArrayOf(
                    cornerRadius, cornerRadius, cornerRadius, cornerRadius,
                    0f, 0f, 0f, 0f
                )
            }
            designBottomSheet.background = drawable
            designBottomSheet.clipToOutline = true
            designBottomSheet.outlineProvider = ViewOutlineProvider.BACKGROUND
        }
    }
}
