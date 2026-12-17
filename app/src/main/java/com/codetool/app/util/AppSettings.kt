package com.codetool.app.util

import android.content.Context

/**
 * 应用设置（SharedPreferences 封装）。
 * 目前：终端字体大小（默认调大）。
 */
object AppSettings {

    private const val PREFS = "codetool_settings"
    private const val KEY_FONT_SIZE = "font_size"
    private const val KEY_LOG_AUTO_REFRESH = "log_auto_refresh"
    private const val KEY_LOG_REFRESH_INTERVAL = "log_refresh_interval_ms"
    private const val KEY_LOG_SHOW_DATE = "log_show_date"
    private const val KEY_LOG_SHOW_MS = "log_show_ms"
    private const val KEY_FILE_SHOW_HIDDEN = "file_show_hidden"
    private const val KEY_BATTERY_PROMPTED = "battery_prompted"
    private const val KEY_ONBOARDING_DONE = "onboarding_done"
    private const val KEY_MOUNT_MODE = "mount_mode"
    private const val KEY_APT_MIRROR = "apt_mirror"
    private const val KEY_VIBRATION = "terminal_vibration"
    private const val KEY_VIBRATION_PCT = "terminal_vibration_pct"
    private const val KEY_DL_REPO = "dl_repo"
    private const val KEY_DL_MIRROR_ON = "dl_mirror_on"
    private const val KEY_DL_MIRROR_PREFIX = "dl_mirror_prefix"
    private const val KEY_GPU_ACCEL = "gpu_accel"
    private const val KEY_GPU_ENABLED = "gpu_enabled"
    private const val KEY_TITLE_BAR_BURN_IN = "title_bar_burn_in"
    private const val KEY_AI_TASK_NOTIFY = "ai_task_notify"

    /** 默认开启：AI 任务完成通知（用户可在「AI 模型」页关闭）。 */
    const val DEFAULT_AI_TASK_NOTIFY = true

    /** 默认终端字号（dp）。Termux 默认 14，这里调大。 */
    const val DEFAULT_FONT_SIZE = 30
    const val MIN_FONT_SIZE = 12
    const val MAX_FONT_SIZE = 44

    /** 默认日志页自动刷新：开启。 */
    const val DEFAULT_LOG_AUTO_REFRESH = true

    /** 默认日志刷新间隔：2 秒。 */
    const val DEFAULT_LOG_REFRESH_INTERVAL = 2000
    /** 可选刷新间隔范围：1 秒 ~ 10 秒。 */
    const val MIN_LOG_REFRESH_INTERVAL = 1000
    const val MAX_LOG_REFRESH_INTERVAL = 10000

    /** 日志时间戳默认不显示日期（同一天日志重复日期是噪音，只看时间即可分清先后）。 */
    const val DEFAULT_LOG_SHOW_DATE = false
    /** 日志时间戳默认显示毫秒（同秒内多条日志靠它排序）。 */
    const val DEFAULT_LOG_SHOW_MS = true

    /** 默认 APT 源镜像 id：清华（国内网络下官方源易被 DNS/CDN 污染导致 apt 挂死）。 */
    const val DEFAULT_APT_MIRROR = "tuna"

    /** 默认终端按键振动反馈：开启。 */
    const val DEFAULT_TERMINAL_VIBRATION = true

    fun fontSize(context: Context): Int =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getInt(KEY_FONT_SIZE, DEFAULT_FONT_SIZE)
            .coerceIn(MIN_FONT_SIZE, MAX_FONT_SIZE)

    fun setFontSize(context: Context, size: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putInt(KEY_FONT_SIZE, size.coerceIn(MIN_FONT_SIZE, MAX_FONT_SIZE)).apply()
    }

    /** 日志页自动刷新开关。 */
    fun logAutoRefresh(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_LOG_AUTO_REFRESH, DEFAULT_LOG_AUTO_REFRESH)

    fun setLogAutoRefresh(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_LOG_AUTO_REFRESH, enabled).apply()
    }

    /** 日志页自动刷新间隔（毫秒），1~10 秒。 */
    fun logRefreshIntervalMs(context: Context): Int =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getInt(KEY_LOG_REFRESH_INTERVAL, DEFAULT_LOG_REFRESH_INTERVAL)
            .coerceIn(MIN_LOG_REFRESH_INTERVAL, MAX_LOG_REFRESH_INTERVAL)

    fun setLogRefreshIntervalMs(context: Context, ms: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putInt(KEY_LOG_REFRESH_INTERVAL, ms.coerceIn(MIN_LOG_REFRESH_INTERVAL, MAX_LOG_REFRESH_INTERVAL)).apply()
    }

    /** 日志时间戳是否显示日期（yyyy-MM-dd 前缀）。默认关闭（只看时间，去掉重复日期噪音）。 */
    fun logShowDate(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_LOG_SHOW_DATE, DEFAULT_LOG_SHOW_DATE)

    fun setLogShowDate(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_LOG_SHOW_DATE, enabled).apply()
    }

    /** 日志时间戳是否显示毫秒（.SSS 后缀）。默认开启（同秒内多条靠它排序）。 */
    fun logShowMs(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_LOG_SHOW_MS, DEFAULT_LOG_SHOW_MS)

    fun setLogShowMs(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_LOG_SHOW_MS, enabled).apply()
    }

    /** 文件管理是否显示隐藏文件（以 . 开头）。默认不显示。 */
    fun fileShowHidden(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_FILE_SHOW_HIDDEN, false)

    fun setFileShowHidden(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_FILE_SHOW_HIDDEN, enabled).apply()
    }

    /** 是否已提示过电池优化引导（只提示一次，避免每次启动都跳设置）。 */
    fun batteryPrompted(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_BATTERY_PROMPTED, false)

    fun setBatteryPrompted(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_BATTERY_PROMPTED, true).apply()
    }

    /** 首次引导页（电池+通知授权）是否已完成。 */
    fun onboardingDone(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_ONBOARDING_DONE, false)

    fun setOnboardingDone(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_ONBOARDING_DONE, true).apply()
    }

    /** 清除引导完成标记（关于页「重新进入引导」用，幂等）。 */
    fun resetOnboarding(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_ONBOARDING_DONE, false).apply()
    }

    private const val KEY_FORCE_ENV_SETUP = "force_env_setup"

    /** 标记「下次进主页前强制进 AI 环境安装页」（关于页重置引导用）。 */
    fun forceEnvSetupOnce(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_FORCE_ENV_SETUP, true).apply()
    }

    /** 读取并清除「强制进环境安装页」标记；没标记返回 false。 */
    fun consumeForceEnvSetup(context: Context): Boolean {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val v = p.getBoolean(KEY_FORCE_ENV_SETUP, false)
        if (v) p.edit().remove(KEY_FORCE_ENV_SETUP).apply()
        return v
    }

    // ─────────────────────────────────────────────────────────────────────────
    // 发布新版本时强制用户「重走引导 / 重新阅读设置」的开关（默认关闭）。
    //
    // 用法：要构建一个需要用户重新走引导、重新确认设置的新版本时，把
    // [FORCE_REONBOARD_AFTER_VERSION] 改成该版本的 versionCode（例如 2.1.0 的
    // versionCode=5 就写 5），并在 MainActivity.onCreate 调用 [maybeForceReOnboard]。
    // 首次以 >= 该版本的代码启动时会把 onboarding_done 清掉，引导链自动重跑。
    //
    // 注意两件事（缺一不可）：
    //  - 只清引导，**不清协议同意状态**。协议正文有实质变更时，还必须把
    //    com.codetool.app.UserAgreement.VERSION +1，已同意旧版协议的用户才会
    //    重新走一次同意流程（两套机制独立，别混淆）。
    //  - 阈值只生效一次（按 versionCode 记 applied），之后改回 0 即可永久关闭，
    //    不会每次启动都骚扰用户。
    // ─────────────────────────────────────────────────────────────────────────
    private const val FORCE_REONBOARD_AFTER_VERSION = 0   // 0 = 不启用
    private const val KEY_REONBOARD_APPLIED_VERSION = "reonboard_applied_version"

    /** 达到 [FORCE_REONBOARD_AFTER_VERSION] 版本后首次启动清除引导标记（幂等）。 */
    fun maybeForceReOnboard(context: Context) {
        if (FORCE_REONBOARD_AFTER_VERSION <= 0) return
        val vc = runCatching {
            val pi = context.packageManager.getPackageInfo(context.packageName, 0)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                pi.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                pi.versionCode.toLong()
            }
        }.getOrNull() ?: return
        if (vc < FORCE_REONBOARD_AFTER_VERSION) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getLong(KEY_REONBOARD_APPLIED_VERSION, 0) >= vc) return
        prefs.edit().putLong(KEY_REONBOARD_APPLIED_VERSION, vc).apply()
        resetOnboarding(context)
    }

    /** 容器挂载 Android 共享存储的模式。 */
    object MountMode {
        const val DOWNLOAD = "download"   // 仅 Download（默认，最小暴露）
        const val FULL = "full"           // 整个共享存储 /storage/emulated/0
        const val NONE = "none"           // 不挂载
    }

    fun mountMode(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_MOUNT_MODE, MountMode.DOWNLOAD) ?: MountMode.DOWNLOAD

    fun setMountMode(context: Context, mode: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_MOUNT_MODE, mode).apply()
    }

    /** 容器 APT 源镜像 id（默认清华，见 [DEFAULT_APT_MIRROR]）。 */
    fun aptMirror(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_APT_MIRROR, DEFAULT_APT_MIRROR) ?: DEFAULT_APT_MIRROR

    fun setAptMirror(context: Context, id: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_APT_MIRROR, id).apply()
    }

    /** 终端底部按键振动反馈。默认开启。 */
    fun terminalVibration(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_VIBRATION, DEFAULT_TERMINAL_VIBRATION)

    fun setTerminalVibration(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_VIBRATION, enabled).apply()
    }

    /** 终端按键振动强度百分比（无极滑条）。0~100，默认弱（30）。 */
    fun vibrationStrengthPct(context: Context): Int =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getInt(KEY_VIBRATION_PCT, DEFAULT_VIBRATION_PCT)
            .coerceIn(MIN_VIBRATION_PCT, MAX_VIBRATION_PCT)

    fun setVibrationStrengthPct(context: Context, pct: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putInt(KEY_VIBRATION_PCT, pct.coerceIn(MIN_VIBRATION_PCT, MAX_VIBRATION_PCT)).apply()
    }

    /** 振动强度滑条范围与默认（默认偏弱，接近输入法手感）。 */
    const val MIN_VIBRATION_PCT = 5
    const val MAX_VIBRATION_PCT = 100
    const val DEFAULT_VIBRATION_PCT = 30

    // ---------------- 在线下载（构建环境包） ----------------

    /** 默认下载仓库：用户自己的 codetool-env（含全部 14 个上游资产 + JDK17/21）。 */
    const val DEFAULT_DL_REPO = "mf9593/codetool-env"
    /** 默认镜像：实测 ghfast.top 明显最快（直连/ghproxy 在大文件上只有 10~50KB/s）。 */
    const val DEFAULT_DL_MIRROR_PREFIX = "https://ghfast.top/"

    fun downloadRepo(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_DL_REPO, DEFAULT_DL_REPO).orEmpty().ifBlank { DEFAULT_DL_REPO }

    fun setDownloadRepo(context: Context, repo: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_DL_REPO, repo.trim()).apply()
    }

    /** 镜像加速开关（开启后下载链接前加镜像前缀）。 */
    fun downloadMirrorOn(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_DL_MIRROR_ON, false)

    fun setDownloadMirrorOn(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_DL_MIRROR_ON, enabled).apply()
    }

    fun downloadMirrorPrefix(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_DL_MIRROR_PREFIX, DEFAULT_DL_MIRROR_PREFIX).orEmpty()

    fun setDownloadMirrorPrefix(context: Context, prefix: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_DL_MIRROR_PREFIX, prefix.trim()).apply()
    }

    // ---------------- GPU 加速（B1，实验） ----------------

    /**
     * GPU 总开关（默认开）。
     * 实际是否生效还要求：设备是受支持的 Adreno（/dev/kgsl-3d0）、驱动已安装、且容器内
     * `/etc/codetool/gpu-enabled` 不是 `0`。非骁龙机型不会注入任何 GPU 环境。
     */
    fun gpuEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_GPU_ENABLED, true)

    fun setGpuEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_GPU_ENABLED, enabled).apply()
    }

    /**
     * 桌面 GUI 是否走 GPU（zink）。
     * 默认关闭：容器拿不到 DRM/dma-buf，部分 Electron/Chromium 应用强行要 GPU 会黑屏，
     * 所以保持 llvmpipe 为安全默认，用户显式开启后仅对**之后启动**的桌面应用生效。
     */
    fun gpuAccel(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_GPU_ACCEL, false)

    fun setGpuAccel(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_GPU_ACCEL, enabled).apply()
    }

    // ---------------- 标题栏防烧屏 ----------------

    /** 标题栏定时像素偏移 + 闲置变暗（防 OLED 静态图标残影），默认开。 */
    fun titleBarBurnIn(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_TITLE_BAR_BURN_IN, true)

    fun setTitleBarBurnIn(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_TITLE_BAR_BURN_IN, enabled).apply()
    }

    // ---------------- AI 任务完成通知 ----------------

    /**
     * opencode 每轮任务结束时发手机通知（默认开）。
     * 关闭后 App 侧直接丢弃容器写来的请求；插件本身不用改，随时可再打开。
     * 只在「用户不在终端页」时提醒（[com.codetool.app.ai.NotifyBridge] 判断）。
     */
    fun aiTaskNotify(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_AI_TASK_NOTIFY, DEFAULT_AI_TASK_NOTIFY)

    fun setAiTaskNotify(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_AI_TASK_NOTIFY, enabled).apply()
    }

}
