/**
 * codetool-notify —— opencode 每轮任务结束 → 手机通知。
 *
 * 由 CodeTool 自动注入到 <rootfs>/root/.config/opencode/plugins/codetool-notify.ts
 * （内容变化自动覆盖），**不要手改容器里的副本**，改动请改 assets/scripts/opencode-notify.ts。
 *
 * 链路：
 *   opencode 事件（session.execution.succeeded / failed / idle）
 *     → 原子写 /usr/share/tawc/notify/requests/<id>.json
 *     → App 侧 NotifyBridge（FileObserver）发通知
 *
 * 只做「写请求 JSON」，不解析任何协议、不发网络请求；写失败只记日志，绝不影响会话。
 * 开关在 App 的「AI 模型 → 任务完成通知」里，关闭后 App 侧直接丢弃请求（插件不再需要感知）。
 */
import { Plugin } from "@opencode/plugin"
import { appendFileSync, closeSync, mkdirSync, openSync, renameSync, writeSync } from "node:fs"

const REQ_DIR = process.env.CODETOOL_NOTIFY_DIR || "/usr/share/tawc/notify/requests"
const LOG_FILE = process.env.CODETOOL_NOTIFY_LOG || "/usr/share/tawc/logs/opencode-notify.log"

/** 通知正文上限（App 侧还会再截一次）。 */
const TEXT_LIMIT = 600
/** 同一会话同类事件去重窗口：TUI 里 succeeded 与 idle 可能前后脚都到（毫秒级），
 *  窗口要小，避免用户连续发两条短指令时把第二条也吞掉。 */
const DEDUPE_MS = 2000
/** 会话状态表上限，防长跑进程无限增长。 */
const MAX_SESSIONS = 200

type SessionState = { cwd: string; model: string; text: string }

function log(msg: string) {
  try {
    appendFileSync(LOG_FILE, `${new Date().toISOString()} ${msg}\n`)
  } catch {
    // 日志目录不可写也不影响通知主链路
  }
}

function send(kind: "done" | "failed", st: SessionState, session: string) {
  const id = `${Date.now()}-${Math.random().toString(36).slice(2, 8)}`
  const payload = JSON.stringify({
    id,
    kind,
    at: Date.now(),
    session,
    cwd: st.cwd,
    model: st.model,
    text: (st.text || "").slice(0, TEXT_LIMIT),
    // 来源：插件 = 事件兜底；模型主动调的 notify_user 由 MCP 写 source=model
    source: "event",
  })
  try {
    mkdirSync(REQ_DIR, { recursive: true })
    const tmp = `${REQ_DIR}/${id}.tmp`
    const fd = openSync(tmp, "w")
    try {
      writeSync(fd, payload)
    } finally {
      closeSync(fd)
    }
    // 原子改名：App 侧 FileObserver 只会看到完整 JSON，不会读到半截
    renameSync(tmp, `${REQ_DIR}/${id}.json`)
  } catch (e) {
    log(`write request failed: ${e}`)
  }
}

export default Plugin.define({
  id: "codetool.notify",
  async setup(ctx) {
    const sessions = new Map<string, SessionState>()
    const lastSent = new Map<string, number>()
    /** 本会话在本进程里是否真的跑过东西：TUI 启动/切会话时的 idle 不该弹通知。 */
    const active = new Set<string>()

    const state = (sid: string): SessionState => {
      let s = sessions.get(sid)
      if (!s) {
        if (sessions.size >= MAX_SESSIONS) sessions.clear()
        s = { cwd: "", model: "", text: "" }
        sessions.set(sid, s)
      }
      return s
    }

    /** 同一会话 + 同类事件 5 秒内只发一次（succeeded 后常紧跟 idle）。 */
    const claim = (sid: string, kind: string): boolean => {
      const now = Date.now()
      const key = `${sid}|${kind}`
      const prev = lastSent.get(key) || 0
      if (now - prev < DEDUPE_MS) return false
      if (lastSent.size >= MAX_SESSIONS * 2) lastSent.clear()
      lastSent.set(key, now)
      return true
    }

    const controller = new AbortController()
    // types 传字面量集合；用 as any 避免不同 opencode 版本的事件联合类型收窄导致插件加载失败。
    const watched = [
      "session.step.started",
      "session.text.ended",
      "session.execution.succeeded",
      "session.execution.failed",
      "session.idle",
    ] as any

    void (async () => {
      try {
        for await (const event of ctx.event.subscribe({ signal: controller.signal, types: watched })) {
          const e = event as any
          const data = e.data || {}
          const sid: string = data.sessionID || ""
          if (!sid) continue

          if (e.type === "session.step.started") {
            // 项目目录 / 模型只在 step 事件里带，先记下来给完成通知用
            const s = state(sid)
            active.add(sid)
            const dir = e.location?.directory
            if (dir) s.cwd = String(dir)
            const m = data.model
            if (m?.providerID && m?.id) s.model = `${m.providerID}/${m.id}`
            continue
          }

          if (e.type === "session.text.ended") {
            if (typeof data.text === "string" && data.text.trim()) {
              state(sid).text = data.text
            }
            active.add(sid)
            continue
          }

          // session.idle 只在「本次真的跑过东西」后通知：否则 TUI 启动/切会话的 idle 会误报
          if (e.type === "session.idle" && !active.has(sid)) continue

          // 剩余三种都是「这一轮结束了」：只有 failed 算失败，idle 视为正常完成
          const kind: "done" | "failed" = e.type === "session.execution.failed" ? "failed" : "done"
          const s = state(sid)

          // 子会话（task 工具起的 subagent）不通知：父会话还会继续跑，提前通知只会打扰
          let isRoot = true
          try {
            const info: any = await ctx.session.get({ sessionID: sid })
            if (info?.parentID) isRoot = false
            const dir = info?.location?.directory
            if (dir) s.cwd = String(dir)
            const m = info?.model
            if (m?.providerID && m?.id) s.model = `${m.providerID}/${m.id}`
          } catch {
            // 拿不到会话信息就按顶层会话处理，宁可多通知也不漏
          }
          if (!isRoot) {
            sessions.delete(sid)
            active.delete(sid)
            continue
          }

          if (!claim(sid, kind)) {
            // 同一轮的另一条完成事件（succeeded + idle）：不重复通知，清掉本轮状态
            active.delete(sid)
            s.text = ""
            continue
          }

          if (kind === "failed") {
            const msg = data.error?.message || data.message || data.error || ""
            if (typeof msg === "string" && msg.trim()) s.text = `错误：${msg}`
          }
          send(kind, s, sid)
          // 一轮结束，清掉正文；下一条消息（step.started/text.ended）会重新填
          active.delete(sid)
          s.text = ""
        }
      } catch (e) {
        log(`event loop stopped: ${e}`)
      }
    })()

    return () => controller.abort()
  },
})
