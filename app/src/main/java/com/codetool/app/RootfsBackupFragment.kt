package com.codetool.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.codetool.app.runtime.RootfsBackupManager
import com.codetool.app.runtime.RootfsBackupService
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import java.io.File

/**
 * rootfs 备份 / 恢复（工具页独立 tab）。
 *
 * 规范：破坏性 / 低频管理入口不放首页。真正的 tar 任务由 [RootfsBackupService]
 * 前台服务执行（WakeLock + 进度通知），本页只负责进度展示与操作入口。
 */
class RootfsBackupFragment : Fragment() {

    private lateinit var backupStatus: TextView
    private lateinit var backupProgress: LinearProgressIndicator
    private lateinit var btnBackup: MaterialButton
    private lateinit var btnRestore: MaterialButton
    private lateinit var btnBackupCancel: MaterialButton
    private lateinit var backupList: android.widget.LinearLayout
    private lateinit var backupEmptyHint: TextView
    private lateinit var backupCount: TextView
    private var receiver: BroadcastReceiver? = null

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_rootfs_backup, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        backupStatus = view.findViewById(R.id.backupStatus)
        backupProgress = view.findViewById(R.id.backupProgress)
        btnBackup = view.findViewById(R.id.btnBackup)
        btnRestore = view.findViewById(R.id.btnRestore)
        btnBackupCancel = view.findViewById(R.id.btnBackupCancel)
        backupList = view.findViewById(R.id.backupList)
        backupEmptyHint = view.findViewById(R.id.backupEmptyHint)
        backupCount = view.findViewById(R.id.backupCount)

        btnBackup.setOnClickListener { startBackupService(null) }
        btnRestore.setOnClickListener { pickRestore() }
        btnBackupCancel.setOnClickListener { cancelBackupService() }
        syncBackupUi(RootfsBackupService.snapshot())
        refreshBackupList()

        val r = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val done = intent.getBooleanExtra(RootfsBackupService.EXTRA_DONE, false)
                val err = intent.getStringExtra(RootfsBackupService.EXTRA_ERROR)
                val pct = intent.getIntExtra(RootfsBackupService.EXTRA_PERCENT, -1)
                val msg = intent.getStringExtra(RootfsBackupService.EXTRA_MESSAGE).orEmpty()
                when {
                    done -> {
                        syncBackupUi(null)
                        refreshBackupList()
                        toast(msg.ifEmpty { "完成" })
                    }
                    err != null -> {
                        syncBackupUi(null)
                        toast(err)
                    }
                    else -> syncBackupUi(RootfsBackupService.Snapshot(pct, msg, ""))
                }
            }
        }
        receiver = r
        // 同 HomeFragment：用 ContextCompat 兼容 Android 13 以下的 RECEIVER_NOT_EXPORTED。
        ContextCompat.registerReceiver(
            requireContext(),
            r,
            IntentFilter(RootfsBackupService.BROADCAST),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    override fun onResume() {
        super.onResume()
        if (::backupProgress.isInitialized) syncBackupUi(RootfsBackupService.snapshot())
        if (::backupList.isInitialized) refreshBackupList()
    }

    /** 可恢复备份列表：文件名 + 本地时间 + 大小；右侧可删除（二次确认）。 */
    private fun refreshBackupList() {
        if (!::backupList.isInitialized) return
        val files = RootfsBackupManager.listBackups()
        backupCount.text = "${files.size} 个"
        backupEmptyHint.visibility = if (files.isEmpty()) View.VISIBLE else View.GONE
        backupList.removeAllViews()
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault())
        files.forEach { f ->
            val item = layoutInflater.inflate(R.layout.item_backup, backupList, false)
            item.findViewById<TextView>(R.id.backupItemName).text = f.name
            item.findViewById<TextView>(R.id.backupItemMeta).text =
                "${fmt.format(java.util.Date(f.lastModified()))} · ${humanSize(f.length())}"
            item.findViewById<android.widget.ImageButton>(R.id.backupItemDelete)
                .setOnClickListener { confirmDelete(f) }
            backupList.addView(item)
        }
    }

    /**
     * 删除备份：破坏性且不可撤销，必须二次确认。
     * 任务进行中不允许删（恢复可能正在读这个文件）。
     */
    private fun confirmDelete(f: File) {
        if (RootfsBackupService.snapshot() != null) {
            toast("有备份/恢复任务进行中，稍后再删")
            return
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("删除备份")
            .setMessage("将永久删除：\n${f.name}\n(${humanSize(f.length())})\n\n删除后无法恢复，rootfs 不会受影响。")
            .setPositiveButton("删除") { _, _ ->
                val ok = RootfsBackupManager.deleteBackup(f)
                refreshBackupList()
                refreshBackupStatus()
                toast(if (ok) "已删除 ${f.name}" else "删除失败（文件可能被占用）")
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun humanSize(bytes: Long): String = when {
        bytes >= 1L shl 30 -> String.format(java.util.Locale.US, "%.2f GB", bytes / 1073741824.0)
        bytes >= 1L shl 20 -> String.format(java.util.Locale.US, "%.1f MB", bytes / 1048576.0)
        bytes >= 1024 -> String.format(java.util.Locale.US, "%.0f KB", bytes / 1024.0)
        else -> "$bytes B"
    }

    override fun onDestroyView() {
        receiver?.let { runCatching { context?.unregisterReceiver(it) } }
        receiver = null
        super.onDestroyView()
    }

    private fun toast(msg: String) {
        Toast.makeText(requireContext(), msg, Toast.LENGTH_SHORT).show()
    }

    private fun refreshBackupStatus() {
        val n = RootfsBackupManager.listBackups().size
        backupStatus.text = "备份存于 Download/codetool/backup/ · 现有 $n 个备份"
    }

    /** s == null 空闲；进行中显示进度条、禁用按钮、显示取消。 */
    private fun syncBackupUi(s: RootfsBackupService.Snapshot?) {
        if (!::backupProgress.isInitialized) return
        val busy = s != null
        btnBackup.isEnabled = !busy
        btnRestore.isEnabled = !busy
        btnBackupCancel.visibility = if (busy) View.VISIBLE else View.GONE
        if (!busy) {
            backupProgress.hide()
            refreshBackupStatus()
            return
        }
        backupProgress.show()
        backupStatus.text = s!!.message.ifEmpty { "任务进行中…" }
        if (s.percent < 0) {
            backupProgress.setIndeterminate(true)
        } else {
            backupProgress.setIndeterminate(false)
            backupProgress.setProgressCompat(s.percent.coerceIn(0, 100), true)
        }
    }

    /** 启动前台服务执行备份 / 恢复。restoreFile == null 表示备份。 */
    private fun startBackupService(restoreFile: File?) {
        if (RootfsBackupService.snapshot() != null) {
            toast("有备份/恢复任务进行中")
            return
        }
        val i = Intent(requireContext(), RootfsBackupService::class.java).apply {
            action = if (restoreFile == null) RootfsBackupService.ACTION_BACKUP
            else RootfsBackupService.ACTION_RESTORE
            restoreFile?.let { putExtra(RootfsBackupService.EXTRA_BACKUP_PATH, it.absolutePath) }
        }
        ContextCompat.startForegroundService(requireContext(), i)
        syncBackupUi(
            RootfsBackupService.Snapshot(
                0,
                if (restoreFile == null) "正在准备备份…" else "正在准备恢复…",
                "",
            )
        )
    }

    private fun cancelBackupService() {
        requireContext().startService(
            Intent(requireContext(), RootfsBackupService::class.java)
                .setAction(RootfsBackupService.ACTION_CANCEL)
        )
        toast("正在取消…")
    }

    /** 恢复：列出备份 → 二次确认 → 前台服务。 */
    private fun pickRestore() {
        if (RootfsBackupService.snapshot() != null) {
            toast("有备份/恢复任务进行中")
            return
        }
        val list = RootfsBackupManager.listBackups()
        if (list.isEmpty()) {
            toast("还没有备份，先点「备份」")
            return
        }
        val names = list.map { "${it.name} (${it.length() / 1048576} MB)" }.toTypedArray()
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("选择要恢复的备份")
            .setItems(names) { _, which ->
                val f = list[which]
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle("确认恢复（覆盖当前 rootfs）")
                    .setMessage("将用 ${f.name} 覆盖当前 rootfs，当前系统内已安装的软件与配置会被替换。\n失败或取消会自动回滚。\n\n建议恢复后重启 app。")
                    .setPositiveButton("覆盖恢复") { _, _ -> startBackupService(f) }
                    .setNegativeButton("取消", null)
                    .show()
            }
            .setNegativeButton("取消", null)
            .show()
    }
}
