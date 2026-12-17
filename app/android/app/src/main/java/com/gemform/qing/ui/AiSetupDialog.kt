package com.gemform.qing.ui

import android.app.Activity
import android.content.Intent
import androidx.appcompat.app.AlertDialog
import com.gemform.qing.R
import com.gemform.qing.activity.AiIntegrationActivity
import com.gemform.qing.util.ai.AiLrcGenerator

/**
 * AI 配置缺失引导对话框。
 * 按缺失状态（开关未开 / 未设提供商或模型 / 未存 API KEY）给出不同文案，
 * 「去设置」跳转到「AI 集成」页面，「取消」关闭且不发起任何请求。
 */
object AiSetupDialog {

    /**
     * 弹出配置引导对话框。
     * @param activity 宿主 Activity（用于取字符串资源与跳转）
     * @param availability 配置缺失状态
     */
    fun show(activity: Activity, availability: AiLrcGenerator.Availability) {
        val messageResId = when (availability) {
            AiLrcGenerator.Availability.AI_DISABLED -> R.string.ai_setup_disabled_message
            AiLrcGenerator.Availability.PROVIDER_OR_MODEL_MISSING -> R.string.ai_setup_config_message
            AiLrcGenerator.Availability.API_KEY_MISSING -> R.string.ai_setup_api_key_message
            AiLrcGenerator.Availability.READY -> R.string.ai_setup_config_message
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.ai_setup_title))
            .setMessage(activity.getString(messageResId))
            .setPositiveButton(activity.getString(R.string.ai_go_to_settings)) { _, _ ->
                activity.startActivity(Intent(activity, AiIntegrationActivity::class.java))
            }
            .setNegativeButton(activity.getString(R.string.cancel), null)
            .show()
        dialog.getButton(android.content.DialogInterface.BUTTON_NEGATIVE)
            .setTextColor(activity.getColor(R.color.secondary))
    }
}
