package com.codetool.app.ai

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.FileObserver
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.codetool.app.CodeToolApp
import com.codetool.app.MainActivity
import com.codetool.app.R
import com.codetool.app.util.AppSettings
import com.codetool.app.util.FileLog
import java.io.File

/**
 * AI 任务完成通知桥：容器内 opencode 每轮执行结束 → 手机通知。
 *
 * 复用 [com.codetool.app.runtime.TawcrootRuntime] 已有的 bind mount：
 * `dataDir/share` ↔ 容器 `/usr/share/tawc`。容器内注入的 opencode 插件
 * `~/.config/opencode/plugins/codetool-notify.ts` 把请求原子写入
 * `share/notify/requests/<id>.json`，这里用 FileObserver 收到后发通知并删除请求。
 *
 * 与 [com.codetool.app.gui.BrowserBridge] 同一套文件桥思想，不引入网络 / 协议解析。
 * 开关见 [AppSettings.aiTaskNotify]：关掉后请求直接丢弃（插件不需要感知，避免改容器状态）。
 */
object NotifyBridge {

    private const val TAG = "NotifyBridge"

    /** 同一会话同类事件去重窗口（毫秒）。 */
    private const val DEDUPE_MS = 2_000L

    private val main = Handler(Looper.getMainLooper())

    @Volatile
    private var running = false

    private var observer: FileObserver? = null

    /** 去重表：dedupeKey → 最近通知时间。只在主线程读写。 */
    private val lastSent = HashMap<String, Long>()

    /** 模型主动推送的最近总结：projectKey → 内容（事件通知到达时优先用它做正文）。 */
    private val modelPushes = HashMap<String, NotifyPlanner.ModelPush>()

    /** 请求目录（Android 侧真实路径；容器里对应 /usr/share/tawc/notify/requests）。 */
    fun dir(ctx: Context): File =
        File(ctx.applicationContext.dataDir, "share/notify/requests").apply { mkdirs() }

    /** 启动监听（幂等）。App 启动时调用，FileObserver 只在主进程，不需要额外的前台服务。 */
    fun start(ctx: Context) {
        if (running) return
        val app = ctx.applicationContext
        val reqDir = dir(app)
        FileLog.i(app, TAG, "start: ${reqDir.absolutePath} exists=${reqDir.isDirectory}")
        observer = object : FileObserver(reqDir.absolutePath, CREATE or MOVED_TO) {
            override fun onEvent(event: Int, path: String?) {
                if (path == null || !path.endsWith(".json")) return
                val f = File(reqDir, path)
                val body = runCatching { f.readText() }.getOrDefault("")
                f.delete()
                if (body.isEmpty()) return
                main.post { handle(app, body) }
            }
        }.also { it.startWatching() }
        running = true
        // 进程被杀期间请求会留在 share 里：启动时补发 10 分钟内的，过期的直接删。
        drain(app)
    }

    fun stop() {
        runCatching { observer?.stopWatching() }
        observer = null
        running = false
    }

    /**
     * 发一条测试通知：走完整文件桥（写请求 → FileObserver → 通知），
     * 用于在系统里验证通知权限 / 渠道样式是否正常，不需要真跑一轮 AI 任务。
     */
    fun enqueueTest(ctx: Context) {
        val app = ctx.applicationContext
        val id = "test-" + System.currentTimeMillis()
        val body = org.json.JSONObject()
            .put("id", id)
            .put("kind", "done")
            .put("at", System.currentTimeMillis())
            .put("session", "")
            .put("cwd", "/root/codetool")
            .put("model", "通知测试")
            .put("text", "这是一条测试通知：点它应该回到终端页。")
            .put("source", "model")
            .toString()
        runCatching {
            val d = dir(app)
            val tmp = File(d, "$id.tmp")
            tmp.writeText(body)
            tmp.renameTo(File(d, "$id.json"))
        }.onFailure { FileLog.w(app, TAG, "enqueueTest 失败：${it.message}") }
    }

    /** 关闭开关时清掉待发请求，避免重新打开时一次性弹一堆旧通知。 */
    fun clearPending(ctx: Context) {
        dir(ctx).listFiles()?.forEach { runCatching { it.delete() } }
    }

    /** 补发/清理启动前堆积的请求（按文件名里的时间戳旧→新处理）。 */
    private fun drain(ctx: Context) {
        val files = dir(ctx).listFiles()?.filter { it.isFile && it.name.endsWith(".json") }
            ?: return
        if (files.isEmpty()) return
        files.sortedBy { it.name }.forEach { f ->
            val body = runCatching { f.readText() }.getOrDefault("")
            f.delete()
            if (body.isNotEmpty()) handle(ctx, body)
        }
    }

    /**
     * 主线程：校验 → 开关 → 去重 → 合并成一条通知。
     *
     * 事件（插件）和模型推送（MCP notify_user）走同一个入口：
     * - 模型推送先到：立刻发/更新本项目通知（带模型写的总结）；
     * - 事件完成随后到：同项目、总结在有效期内 → 只更新同一条（不再响铃），正文保留模型的；
     * - 事件失败：以错误信息为准（模型文案可能只写了「已完成」）。
     */
    private fun handle(ctx: Context, body: String) {
        val p = AiNotifyPayload.parse(body, System.currentTimeMillis()) ?: return
        if (!AppSettings.aiTaskNotify(ctx)) return
        // 用户正盯着终端页时不用再弹（切走了才需要提醒）
        if (MainActivity.terminalVisible) return

        val now = System.currentTimeMillis()
        val key = NotifyPlanner.projectKey(p)
        val dedupeKey = if (p.source == AiNotifyPayload.Source.MODEL) "model|$key" else p.dedupeKey
        if (now - (lastSent[dedupeKey] ?: 0L) < DEDUPE_MS) return
        if (lastSent.size > 200) lastSent.clear()
        lastSent[dedupeKey] = now

        if (p.source == AiNotifyPayload.Source.MODEL) {
            modelPushes[key] = NotifyPlanner.ModelPush(now, p.text, p.model, p.project)
            if (modelPushes.size > 100) modelPushes.clear()
        }

        val plan = NotifyPlanner.plan(p, modelPushes[key], now)
        postNotification(ctx, p, plan)

        // 文案已消费：下一轮没调工具时不该再显示上一轮的总结。
        // 失败后也清掉，避免"完成"通知沿用失败前的旧总结。
        if (p.source == AiNotifyPayload.Source.EVENT) modelPushes.remove(key)
    }

    private fun postNotification(ctx: Context, p: AiNotifyPayload, plan: NotifyPlanner.Plan) {
        val nm = NotificationManagerCompat.from(ctx)
        if (!nm.areNotificationsEnabled()) {
            FileLog.w(ctx, TAG, "通知权限未授予，丢弃 ${p.id}（kind=${p.kind}）")
            return
        }
        ensureChannel(ctx)
        val title = plan.title
        val where = plan.subText
        val body = plan.body
        val intent = Intent(ctx, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_OPEN_TERMINAL, true)
            .addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
            )
        val pi = PendingIntent.getActivity(
            ctx, plan.id, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(ctx, CodeToolApp.CHANNEL_AI_TASK)
            .setSmallIcon(R.drawable.ic_ai)
            .setContentTitle(title)
            .setContentText(body.lineSequence().firstOrNull() ?: body)
            .setSubText(where)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body).setSummaryText(where))
            .setContentIntent(pi)
            .setAutoCancel(true)
            // 失败要允许再响一次（否则同一个项目之前发过"完成"，失败只能静默改字）；
            // 其余更新同一 id 时保持静默，避免一条任务反复打扰。
            .setOnlyAlertOnce(p.kind != AiNotifyPayload.Kind.FAILED)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        runCatching { nm.notify(plan.id, n) }
            .onFailure { FileLog.w(ctx, TAG, "notify 失败：${it.message}") }
    }

    /** 渠道兜底创建（[CodeToolApp] 启动时已建；Service/Receiver 单独用本对象时也不会缺）。 */
    private fun ensureChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CodeToolApp.CHANNEL_AI_TASK) != null) return
        nm.createNotificationChannel(
            NotificationChannel(
                CodeToolApp.CHANNEL_AI_TASK,
                "AI 任务完成",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply { description = "opencode 每轮任务结束后的提醒" }
        )
    }
}
