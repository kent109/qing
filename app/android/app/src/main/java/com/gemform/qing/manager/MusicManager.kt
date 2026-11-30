package com.gemform.qing.manager

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import com.gemform.qing.service.MusicService
import com.gemform.qing.util.LogWriter
import java.lang.ref.WeakReference

/**
 * MusicManager - MusicService全局管理器
 * 负责MusicService的全局绑定、解绑和实例获取。
 *
 * 绑定是异步的：第一次调用 bind() 会触发 startService + bindService，
 * onServiceConnected 回调中设置 musicService 实例。
 * 后续 Activity 调用 bind() 时，如果服务已连接，直接返回已有实例。
 *
 * Activity 应在 onCreate 中调用 bind()，在 onDestroy 中调用 unbind()。
 * 绑定后通过 getService() 获取 MusicService 实例（可能为 null，如果异步绑定尚未完成）。
 *
 * 关键设计：
 * - 使用真正的 WeakReference 存储 Activity 引用，避免内存泄漏
 * - 引用计数：所有 Activity 都 unbind 后（延后 REAL_UNBIND_DELAY_MS）才真正解绑服务
 * - onServiceConnected 回调通知所有活跃的 Activity
 */
object MusicManager {

    private const val TAG = "MusicManager"

    private var musicService: MusicService? = null
    private var isBound = false
    private var isServiceStarted = false

    /**
     * Activity recreate（切主题色、系统深色模式、配置变更）时空窗期 binding 归零。
     * 此时若服务不处于 started 态，AMS 会直接销毁正在出声的服务实例，
     * 新实例只能 setMediaItem+prepare 冷恢复，表现为可闻断裂 + 从保存点续播。
     * 真解绑延后到空窗期结束，期间任何 bind() 会取消它。
     */
    private const val REAL_UNBIND_DELAY_MS = 1000L

    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * 待执行的真解绑任务。这里必须由闭包持有 unbind 传入的 Context，而不是存成字段：
     * object 是进程级单例，任何 Context 类型的静态字段都会被 lint 判成泄漏。
     * 该引用最长存活 REAL_UNBIND_DELAY_MS，任务执行、bind() 取消或 forceCleanup() 时清空。
     * 不能改成 WeakReference：空窗期 Activity 往往已被 GC，但 ActivityThread 里的 binding
     * 仍在，取不到 Context 就无法 unbindService，服务会被这个遗留 binding 永久钉住。
     */
    private var pendingUnbind: Runnable? = null

    /** 活跃的 Activity 引用集合（弱引用，避免内存泄漏） */
    private val activityReferences = mutableSetOf<WeakReference<Any>>()

    /** 服务连接回调集合：Activity 可注册回调以在服务连接/断开时收到通知 */
    private val connectionCallbacks = mutableSetOf<WeakReference<ConnectionCallback>>()

    /**
     * 当前的连接对象。必须在"服务实例死亡/真解绑"后换成新对象：
     * ActivityThread 按 ServiceConnection 复用 ServiceDispatcher，旧对象绑在已销毁的
     * Activity 上下文上，再 bindService 也只会复用那条已废的记录，收不到 onServiceConnected。
     */
    private var serviceConnection = newConnection()

    private fun newConnection(): ServiceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as MusicService.MusicBinder
            musicService = binder.getService()
            isBound = true
            notifyServiceConnected()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            isBound = false
            musicService = null
            notifyServiceDisconnected()
        }
    }

    /** 取消尚未执行的真解绑 */
    private fun cancelPendingUnbind() {
        pendingUnbind?.let { mainHandler.removeCallbacks(it) }
        pendingUnbind = null
    }

    private fun realUnbind(context: Context) {
        if (isBound) {
            try {
                context.unbindService(serviceConnection)
            } catch (e: IllegalArgumentException) {
                // 服务未绑定或已解绑，忽略
            }
            isBound = false
        }
        musicService = null
        isServiceStarted = false
        serviceConnection = newConnection()
        LogWriter.writeDiag(TAG, "realUnbind: 服务 binding 已释放")
    }

    /**
     * 绑定 MusicService
     * @param context 用于 startService/bindService 的 Context（通常是 Activity）
     * @return 是否立即获取到已连接的 MusicService 实例（如果服务之前已绑定则返回 true）
     */
    fun bind(context: Context): Boolean {
        // 取消上一次 unbind 延后的真解绑：recreate 的新实例接着绑上，服务实例得以存活
        cancelPendingUnbind()

        activityReferences.add(WeakReference(context))
        LogWriter.writeDiag(
            TAG,
            "bind: ${context.javaClass.simpleName}, started=$isServiceStarted, " +
                    "bound=$isBound, refs=${activityReferences.size}"
        )

        // 每次绑定都显式 startService：只有处于 started 态的服务才能在 binding
        // 暂时归零时存活，否则 AMS 会销毁正在播放的实例（isServiceStarted 只是本进程记账，
        // 不能代表 AMS 侧的 started 状态，故不再作为跳过条件）
        context.startService(Intent(context, MusicService::class.java))
        isServiceStarted = true

        if (!isBound && musicService == null) {
            val intent = Intent(context, MusicService::class.java)
            context.bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
        }

        return musicService != null
    }

    /**
     * 解绑 MusicService
     * @param context 用于 unbindService 的 Context（通常是 Activity）
     */
    fun unbind(context: Context) {
        // 从弱引用集合中移除该 Context
        activityReferences.removeAll { it.get() === context }

        // 清理已被 GC 回收的弱引用
        activityReferences.removeIf { it.get() == null }
        connectionCallbacks.removeIf { it.get() == null }

        LogWriter.writeDiag(
            TAG,
            "unbind: ${context.javaClass.simpleName}, remainingRefs=${activityReferences.size}, " +
                    "willUnbindFromService=${activityReferences.isEmpty() && isBound}"
        )

        // 引用归零不立即解绑：recreate 场景下新 Activity 几十毫秒后就会 bind 回来，
        // 立即 unbindService 会让 AMS 销毁正在播放的服务实例。延后到空窗期结束再判一次。
        if (activityReferences.isEmpty()) {
            cancelPendingUnbind()
            val unbindTask = Runnable {
                pendingUnbind = null
                cleanupInvalidReferences()
                if (activityReferences.isNotEmpty()) return@Runnable
                realUnbind(context)
            }
            pendingUnbind = unbindTask
            mainHandler.postDelayed(unbindTask, REAL_UNBIND_DELAY_MS)
        }
    }

    /**
     * 获取 MusicService 实例
     * @return 当前已连接的 MusicService 实例，如果尚未连接则返回 null
     */
    fun getService(): MusicService? = musicService

    /**
     * 注册服务连接回调
     * Activity 可在 bind() 之后注册回调，以便在异步绑定完成时收到通知。
     * 回调使用弱引用持有，不会阻止 Activity 被 GC。
     *
     * @param callback 连接回调
     */
    fun registerConnectionCallback(callback: ConnectionCallback) {
        connectionCallbacks.add(WeakReference(callback))
    }

    /**
     * 注销服务连接回调
     * @param callback 要注销的回调
     */
    fun unregisterConnectionCallback(callback: ConnectionCallback) {
        connectionCallbacks.removeAll { it.get() === callback || it.get() == null }
    }

    /**
     * MusicService.onDestroy 的自报死亡入口。
     *
     * 系统只在宿主进程异常时回调 serviceConnection.onServiceDisconnected；服务被后台
     * 策略回收或真解绑后销毁时不会通知客户端，于是 Activity 仍持有播放器已 release、
     * 线程池已 shutdown 的死实例，点击播放按钮即在主线程抛 RejectedExecutionException。
     *
     * 按实例比对：recreate 空窗期旧实例的 onDestroy 可能晚于新实例 onServiceConnected，
     * 不能误清新引用。
     *
     * isBound 必须跟着一起订废：划掉最近任务后服务随旧 Activity 的 binding 一起被框架清除，
     * 之后服务被 startService 重建时框架不会再给这个 connection 派发 onServiceConnected（真机实测）。
     * 留着 true 会让 bind() 跳过 bindService，Activity 永远拿不到新实例，底部播放条空白。
     */
    fun onServiceDestroyed(service: MusicService) {
        if (musicService !== service) {
            return
        }
        musicService = null
        isBound = false
        serviceConnection = newConnection()
        LogWriter.writeDiag(TAG, "onServiceDestroyed: 清除死实例 ${service.hashCode()}")
        notifyServiceDisconnected()
    }

    /**
     * 强制清理所有状态（用于进程恢复场景）
     */
    fun forceCleanup() {
        cancelPendingUnbind()
        activityReferences.clear()
        connectionCallbacks.clear()
        isBound = false
        isServiceStarted = false
        musicService = null
    }

    // ==================== 内部方法 ====================

    private fun notifyServiceConnected() {
        cleanupInvalidReferences()
        activityReferences.forEach { ref ->
            ref.get()?.let { _ ->
                connectionCallbacks.forEach { cbRef ->
                    cbRef.get()?.onServiceConnected(musicService)
                }
            }
        }
        cleanupInvalidReferences()
    }

    private fun notifyServiceDisconnected() {
        connectionCallbacks.forEach { cbRef ->
            cbRef.get()?.onServiceDisconnected()
        }
        cleanupInvalidReferences()
    }

    private fun cleanupInvalidReferences() {
        activityReferences.removeIf { it.get() == null }
        connectionCallbacks.removeIf { it.get() == null }
    }

    /**
     * 服务连接回调接口
     * Activity 实现此接口并在 bind() 后注册，以便在异步绑定完成时收到通知。
     */
    interface ConnectionCallback {
        fun onServiceConnected(service: MusicService?)
        fun onServiceDisconnected()
    }
}
