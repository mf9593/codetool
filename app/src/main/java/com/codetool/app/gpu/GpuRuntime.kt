package com.codetool.app.gpu

import android.content.Context
import com.codetool.app.runtime.RootfsManager
import com.codetool.app.util.AppSettings
import com.codetool.app.util.FileLog
import java.io.File

/**
 * 容器 GPU 加速（B1）。
 *
 * 背景（2026-12-10 实机验证）：
 * - App 域只能打开 `/dev/kgsl-3d0`（SELinux `gpu_device`）；
 *   `/dev/dri/renderD128`（`graphics_device`）和 `/dev/dma_heap` 下的节点都被拒绝，shell 域同样。
 * - 发行版自带的 Mesa Turnip 只支持 DRM/MSM，必须有 render node，因此在本机不可用。
 * - 走 KGSL 的 glibc Turnip（Mesa 27，Husk 发行快照）可以在容器里直接工作：
 *   `vulkaninfo` 识别 Adreno 840，zink 离屏渲染 GL 4.6 / GLES 3.2，Vulkan compute 实测通过。
 *
 * 安装模型：
 * - 驱动本体随 APK 分发（3.3MB gzip），安装时从 App 侧复制到 `dataDir/share/gpu/`，
 *   该目录在容器内就是 `/usr/share/tawc/gpu/`；解压、写 ICD 由终端脚本完成。
 * - 容器最小 rootfs 没有 Vulkan loader / Mesa / xcb，安装脚本会 apt 安装这些依赖
 *   （需要联网，和 Chrome 等安装项一致），并输出真实自检结果。
 *
 * 开关与回退：
 * - 总开关（AppSettings.gpuEnabled）+ 设备受支持（Adreno）+ 驱动已安装 = 实际启用。
 * - 非骁龙机型 `supported()` 为 false，不会注入任何 GPU 环境。
 * - `gpu-run` 启动前用 `vulkaninfo` 预检，关闭/驱动异常时自动回退 llvmpipe。
 */
object GpuRuntime {

    /** 驱动版本标识：变了会触发重新安装。 */
    const val VERSION = "husk-turnip-mesa27.0.0-devel"

    /** 容器内路径（guest 视角）。 */
    const val ICD_GUEST = "/usr/share/vulkan/icd.d/codetool_turnip.json"
    const val LIB_GUEST = "/usr/lib/aarch64-linux-gnu/libvulkan_freedreno_husk.so"
    const val GZ_GUEST = "/usr/share/tawc/gpu/turnip.so.gz"

    private const val ENABLED_FLAG = "/etc/codetool/gpu-enabled"
    private const val MARKER = ".codetool-gpu"

    /** Qualcomm Adreno（KGSL）：当前唯一随包支持的家族。 */
    fun hasAdreno(): Boolean = File("/dev/kgsl-3d0").exists()

    /** MediaTek Mali（kbase）：暂未随包，保留判断给后续 PanVK。 */
    fun hasMali(): Boolean = File("/dev/mali0").exists()

    fun supported(): Boolean = hasAdreno()

    /** 从 sysfs 读型号（App 进程可读）；读不到给空串。 */
    fun model(): String = runCatching {
        File("/sys/class/kgsl/kgsl-3d0/gpu_model").readText().trim()
    }.getOrDefault("").ifBlank { if (hasAdreno()) "Adreno" else "" }

    fun isInstalled(ctx: Context): Boolean {
        val root = RootfsManager.get(ctx).containerRoot
        val marker = File(root, MARKER)
        if (!marker.isFile) return false
        if (runCatching { marker.readText().trim() }.getOrNull() != VERSION) return false
        return guestFile(root, LIB_GUEST).isFile && guestFile(root, ICD_GUEST).isFile
    }

    /**
     * GPU 是否实际启用：设备受支持 + 驱动已安装 + 用户总开关打开。
     * 非骁龙机型 `supported()` 为 false，永远不会注入 GPU 环境。
     */
    fun isEnabled(ctx: Context): Boolean =
        supported() && isInstalled(ctx) && AppSettings.gpuEnabled(ctx)

    /** 总开关：同时把状态写到容器 `/etc/codetool/gpu-enabled`，供 `gpu-run` 判断。 */
    fun setEnabled(ctx: Context, enabled: Boolean) {
        AppSettings.setGpuEnabled(ctx, enabled)
        runCatching {
            val root = RootfsManager.get(ctx).containerRoot
            val f = guestFile(root, ENABLED_FLAG)
            f.parentFile?.mkdirs()
            f.writeText(if (enabled) "1" else "0")
        }
    }

    /**
     * 把驱动 gzip 和测试程序复制到 App 的 share 目录（容器内 `/usr/share/tawc/gpu/`）。
     * 供终端安装/测试脚本使用；失败返回 false。
     */
    fun stageDriver(ctx: Context): Boolean = try {
        val dir = File(ctx.dataDir, "share/gpu").apply { mkdirs() }
        copyAsset(ctx, "gpu/adreno/libvulkan_freedreno_husk_turnip.bin", File(dir, "turnip.so.gz"))
        copyAsset(ctx, "gpu/adreno/gputest", File(dir, "gputest"))
        // 测试脚本也从 assets 暂存：避免 rootfs 里旧版脚本/旧版二进制残留（旧版只渲染一帧）。
        copyAsset(ctx, "scripts/gpu-test.sh", File(dir, "gpu-test.sh"))
        File(dir, "gpu-test.sh").setExecutable(true)
        true
    } catch (e: Throwable) {
        FileLog.e(ctx, "GpuRuntime", "GPU 驱动暂存失败：${e.message}", e)
        false
    }

    private fun copyAsset(ctx: Context, asset: String, out: File) {
        ctx.assets.open(asset).use { input ->
            File(out.absolutePath + ".tmp").outputStream().use { o -> input.copyTo(o, 1 shl 16) }
        }
        val tmp = File(out.absolutePath + ".tmp")
        if (!tmp.renameTo(out)) {
            tmp.copyTo(out, overwrite = true)
            tmp.delete()
        }
    }

    /** 容器内安装脚本（由 TawcrootRuntime 从 assets/scripts/04-gpu.sh 注入）。 */
    const val INSTALL_SCRIPT_GUEST = "/usr/local/bin/04-gpu.sh"

    private fun guestFile(root: File, guestPath: String): File =
        File(root, guestPath.trimStart('/'))

    /** 终端/脚本环境：只注入 ICD。 */
    fun envLines(ctx: Context): String =
        if (isEnabled(ctx)) "export VK_ICD_FILENAMES=$ICD_GUEST\n" else ""
}
