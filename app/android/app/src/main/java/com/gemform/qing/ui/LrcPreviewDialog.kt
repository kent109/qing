package com.gemform.qing.ui

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.AnimatedVectorDrawable
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.InputMethodManager
import androidx.core.graphics.drawable.toDrawable
import com.gemform.qing.R
import com.gemform.qing.databinding.ViewLrcPreviewBinding
import kotlin.math.abs
import kotlin.math.hypot

/**
 * 歌词预览对话框（基于 AlertDialog）
 *
 * 支持上下滑动关闭；返回键与点外部不关闭，退出只走取消/保存按钮。
 * 支持编辑模式：点击"编辑"进入编辑态，点击"保存"判断是否更新内容。
 */
class LrcPreviewDialog(
    private val context: Context,
    private val lrcContent: String,
    private val triggerX: Float,
    private val triggerY: Float,
    private val onContentUpdated: ((String) -> Unit)? = null,
    private val startInEditMode: Boolean = false,
    private val onSave: ((String) -> Unit)? = null,
    /** 保存时内容已清空的兜底：是否生成/删除文件由宿主按场景决定（新建不落文件、编辑删文件、不给则等同取消） */
    private val onEmptySave: (() -> Unit)? = null,
    private val showSaveButton: Boolean = true,
    /** AI 生成所需的歌手名；与 aiTitle 同时非空时才显示「AI 生成」按钮 */
    private val aiArtist: String? = null,
    /** AI 生成所需的歌曲名 */
    private val aiTitle: String? = null,
    /** 点击「AI 生成」按钮时回调宿主（宿主负责前置校验与发起请求） */
    private val onAiGenerateClicked: (() -> Unit)? = null,
    /** 弹窗关闭时回调宿主，取消该弹窗发起的生成请求 */
    private val onCancelAiRequest: (() -> Unit)? = null
) {

    private var dialog: AlertDialog? = null
    private var isDismissing = false
    private lateinit var previewView: View
    private lateinit var binding: ViewLrcPreviewBinding

    /** 初始文本，用于保存时对比是否修改 */
    private val originalContent: String = lrcContent

    /** 是否处于编辑模式 */
    private var isEditMode = false

    // 触摸追踪
    private var startY = 0f
    private var startX = 0f
    private var isDragging = false
    private val dismissThreshold = 200f

    fun show() {
        // 构建内容视图
        binding = ViewLrcPreviewBinding.inflate(android.view.LayoutInflater.from(context))
        binding.etLrcContent.setText(lrcContent)
        binding.dragHandle.visibility = View.GONE  // 隐藏拖动指示条
        previewView = binding.root

        // 初始透明，避免尺寸跳变（先以默认大小显示但不可见，调整尺寸后再淡入）
        previewView.alpha = 0f

        // 设置按钮点击监听
        setupButtonListeners()

        // 若指定以编辑模式启动，直接进入编辑态（新建歌词场景）
        if (startInEditMode) {
            enterEditMode()
        }

        // 设置触摸监听
        setupTouchListener()

        // 创建 AlertDialog（无标题、无按钮）
        val builder = AlertDialog.Builder(context)
        builder.setView(previewView)
        // false = 返回键和点面板外都不再关闭，退出只走取消/保存按钮（预览态的取消按钮因此常驻）
        builder.setCancelable(false)

        dialog = builder.create()

        // 预先设置透明背景，避免默认背景闪烁
        dialog?.window?.setBackgroundDrawable(Color.TRANSPARENT.toDrawable())

        // 弹窗显示动画 + 设置窗口大小（必须在 show 之后设置才生效）
        dialog?.setOnShowListener {
            val metrics = context.resources.displayMetrics
            // 动态把根布局 minHeight 设为屏幕一半：无论 EditText 内容怎么删，窗口高度都不会低于此值
            previewView.minimumHeight = (metrics.heightPixels * 0.5f).toInt()

            dialog?.window?.apply {
                setBackgroundDrawable(Color.TRANSPARENT.toDrawable())
                // 宽度 90%，高度 50%
                setLayout(
                    (metrics.widthPixels * 0.9f).toInt(),
                    (metrics.heightPixels * 0.5f).toInt()
                )
            }
            playShowAnimation()
        }

        dialog?.setOnDismissListener {
            isDismissing = false
            // 取消路径：AI 入口弹窗关闭时复位 loading 与光标，避免残留生成中状态
            if (binding.btnAiGenerate.visibility == View.VISIBLE) {
                setAiGenerating(false)
            }
            // 弹窗关闭：取消该弹窗发起的生成请求，避免回调已关闭的 UI
            onCancelAiRequest?.invoke()
        }

        dialog?.show()
    }

    /**
     * 设置按钮点击监听
     */
    private fun setupButtonListeners() {
        // 编辑按钮 - 进入编辑模式
        binding.btnEdit.setOnClickListener {
            enterEditMode()
        }

        // 保存按钮 - 保存并关闭弹窗
        // 初始可见性由 showSaveButton 控制；若初始隐藏，进入编辑模式时会自动显示
        binding.btnSave.visibility = if (showSaveButton) View.VISIBLE else View.GONE
        binding.btnSave.setOnClickListener {
            saveAndDismiss()
        }

        // 取消按钮 - 直接关闭弹窗；返回键/点外部已禁用，预览态也必须显示它作为退出入口
        binding.btnCancel.visibility = View.VISIBLE
        binding.btnCancel.setOnClickListener {
            dismiss()
        }

        // AI 生成按钮：仅在宿主同时提供歌手名与歌曲名时显示
        val aiCallback = onAiGenerateClicked
        val aiEnabled = !aiArtist.isNullOrBlank() && !aiTitle.isNullOrBlank() && aiCallback != null
        binding.btnAiGenerate.visibility = if (aiEnabled) View.VISIBLE else View.GONE
        binding.btnAiGenerate.setOnClickListener {
            aiCallback?.invoke()
        }
    }

    /**
     * 进入编辑模式
     */
    private fun enterEditMode() {
        isEditMode = true

        // 切换按钮可见性：隐藏编辑按钮，显示保存和取消按钮
        binding.btnEdit.visibility = View.GONE
        binding.btnSave.visibility = View.VISIBLE
        binding.btnCancel.visibility = View.VISIBLE

        // 启用 EditText 编辑
        val editText = binding.etLrcContent
        editText.isEnabled = true
        editText.isFocusableInTouchMode = true
        editText.isCursorVisible = true
        editText.requestFocus()
        // 将光标移到末尾
        editText.setSelection(editText.text?.length ?: 0)

        // 弹出软键盘
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.showSoftInput(editText, InputMethodManager.SHOW_IMPLICIT)
    }

    /**
     * 保存后关闭弹窗
     */
    private fun saveAndDismiss() {
        val currentText = binding.etLrcContent.text?.toString() ?: ""

        // 内容已清空：不走 onContentUpdated/onSave，交给宿主决定是否动文件，弹窗照常收起
        if (currentText.isBlank()) {
            onEmptySave?.invoke()
            dismiss()
            return
        }

        // 内容有变化才回调更新列表
        if (currentText != originalContent) {
            onContentUpdated?.invoke(currentText)
        }

        // 触发保存回调（如写入外部存储）
        onSave?.invoke(currentText)

        // 关闭弹窗
        dismiss()
    }

    /**
     * 显示动画：从触发位置放大到中心
     */
    private fun playShowAnimation() {
        val metrics = context.resources.displayMetrics
        val centerX = metrics.widthPixels / 2f
        val centerY = metrics.heightPixels / 2f

        val offsetX = triggerX - centerX
        val offsetY = triggerY - centerY

        previewView.apply {
            scaleX = 0.1f
            scaleY = 0.1f
            translationX = offsetX
            translationY = offsetY
            alpha = 0f
            animate()
                .scaleX(1f)
                .scaleY(1f)
                .translationX(0f)
                .translationY(0f)
                .alpha(1f)
                .setDuration(250)
                .setListener(null)
                .start()
        }
    }

    /**
     * 关闭对话框（带缩放淡出动画）
     */
    fun dismiss() {
        if (isDismissing) return
        isDismissing = true

        val metrics = context.resources.displayMetrics
        val centerX = metrics.widthPixels / 2f
        val centerY = metrics.heightPixels / 2f
        val offsetX = triggerX - centerX
        val offsetY = triggerY - centerY

        previewView.animate()
            .scaleX(0.1f)
            .scaleY(0.1f)
            .translationX(offsetX)
            .translationY(offsetY)
            .alpha(0f)
            .setDuration(200)
            .setListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    dialog?.dismiss()
                }
            })
            .start()
    }

    /**
     * 回弹到原始位置
     */
    private fun resetPreviewPosition() {
        previewView.animate()
            .translationY(0f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(200)
            .start()
    }

    /**
     * 设置触摸监听：上下滑动关闭（编辑模式下不拦截）
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun setupTouchListener() {
        val gestureListener = object : GestureDetector.SimpleOnGestureListener() {
            override fun onScroll(
                e1: MotionEvent?,
                e2: MotionEvent,
                distanceX: Float,
                distanceY: Float
            ): Boolean {
                // 编辑模式下不处理滑动关闭
                if (isEditMode || isDismissing) return false

                val scrollView = binding.scrollContent
                val canScrollUp = scrollView.canScrollVertically(-1)
                val canScrollDown = scrollView.canScrollVertically(1)

                val deltaY = e2.y - (e1?.y ?: e2.y)
                val shouldIntercept = (deltaY > 0 && !canScrollUp) || (deltaY < 0 && !canScrollDown)

                if (shouldIntercept) {
                    isDragging = true
                    val offset =
                        hypot((e2.x - startX).toDouble(), (e2.y - startY).toDouble()).toFloat()
                    val progress = (offset / dismissThreshold).coerceIn(0f, 1f)
                    previewView.translationY += -distanceY * 0.5f
                    previewView.scaleX = 1f - progress * 0.15f
                    previewView.scaleY = 1f - progress * 0.15f
                    return true
                }
                return false
            }

            override fun onDown(e: MotionEvent): Boolean {
                startX = e.x
                startY = e.y
                isDragging = false
                return true
            }

            override fun onFling(
                e1: MotionEvent?,
                e2: MotionEvent,
                velocityX: Float,
                velocityY: Float
            ): Boolean {
                // 编辑模式下不处理滑动关闭
                if (isEditMode || isDismissing) return false
                if (abs(velocityY) > 800) {
                    dismiss()
                    return true
                }
                return false
            }
        }

        val gestureDetector = GestureDetector(context, gestureListener)

        previewView.setOnTouchListener { _, event ->
            gestureDetector.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (isDragging && !isDismissing && !isEditMode) {
                        val offset = hypot(
                            (event.x - startX).toDouble(),
                            (event.y - startY).toDouble()
                        ).toFloat()
                        if (offset > dismissThreshold) {
                            dismiss()
                        } else {
                            resetPreviewPosition()
                        }
                    }
                    isDragging = false
                }
            }
            true
        }
    }

    fun isShowing(): Boolean = dialog?.isShowing == true

    /**
     * 回填 AI 生成的歌词正文，光标置于末尾（弹窗保持打开，用户可继续编辑后手动保存）
     */
    fun setGeneratedContent(text: String) {
        binding.etLrcContent.setText(text)
        binding.etLrcContent.setSelection(text.length)
    }

    /**
     * 切换「AI 生成」按钮的生成中状态：禁用按钮并切换文案；
     * 同时切换弹窗 loading 显隐与 etLrcContent 光标停闪/恢复（仅 AI 入口弹窗由宿主调用）。
     * @param generatingLabel 生成中文案（由宿主提供，便于统一多语言取值）
     */
    fun setAiGenerating(
        generating: Boolean,
        generatingLabel: String = context.getString(R.string.ai_generating)
    ) {
        // 生成期间禁用保存，避免保存半状态内容；结束（成功/失败/取消）后恢复可用
        binding.btnSave.isEnabled = !generating
        binding.btnAiGenerate.isEnabled = !generating
        binding.btnAiGenerate.text =
            if (generating) generatingLabel else context.getString(R.string.ai_generate)
        // AI 生成中显示透明遮罩拦截歌词区点击，结束/取消隐藏恢复交互（REQ-BLOCK-002）
        binding.touchMask.visibility = if (generating) View.VISIBLE else View.GONE
        // AI 生成 loading：动画徽标显隐 + AVD 显式启停（不会自动循环播放）
        binding.loadingBadge.visibility = if (generating) View.VISIBLE else View.GONE
        if (generating) {
            (binding.loadingBadge.drawable as? AnimatedVectorDrawable)?.apply { stop(); start() }
        } else {
            (binding.loadingBadge.drawable as? AnimatedVectorDrawable)?.stop()
        }
        binding.etLrcContent.isCursorVisible = !generating
    }
}
