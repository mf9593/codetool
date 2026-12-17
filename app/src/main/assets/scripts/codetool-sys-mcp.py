#!/usr/bin/env python3
"""codetool-sys — 容器内后台进程清理 + 任务完成通知（不依赖浏览器）。

stdio MCP，只暴露 2 个工具：
  system_cleanup  查看/清理构建残留的 Java 守护进程、无头 Chrome、临时静态站（3000 后端永远保留）
  notify_user     任务收尾时推手机通知（正文由模型写；事件驱动通知自动兜底）

单独成一个 server：用户没装 Chrome、关掉 codetool-browser 时，清理与通知仍然可用。
零第三方依赖，只用 Python 标准库。
"""
import json
import os
import sys
import time
import uuid

NOTIFY_DIR = os.environ.get("CODETOOL_NOTIFY_DIR", "/usr/share/tawc/notify/requests")

# MCP initialize 返回给客户端/模型的服务说明
INSTRUCTIONS = (
    "codetool-sys 提供容器内维护能力（不依赖浏览器 / Shizuku）：\n"
    "1) system_cleanup：查看/清理构建残留的 Java 守护进程（Gradle/Kotlin）、无头 Chrome、"
    "临时静态站。不带 confirm 只预演并列出可清理项；确认没有正在跑的构建后传 confirm=true 才真正结束。"
    "监听 3000 的后端、自己/父进程、正在构建时启动的 Java 守护进程都会被保留。\n"
    "2) notify_user：任务收尾时推手机通知（正文写 1-2 句总结）。事件驱动通知会自动兜底，"
    "调它只是让文案更贴切；不要每个中间步骤都调。"
)


def tool_notify_user(a):
    """让模型在任务收尾时主动推一条通知（正文由模型自己写）。

    事件驱动（opencode 插件）本来就一定会在每轮结束时发通知；这里只是**文案增强**：
    调了就用手写的总结，不调也不影响收到通知。App 侧按项目合并成同一条，不会弹两条。
    """
    text = " ".join(str(a.get("text", "") or "").split())
    if not text:
        return "缺少 text：写 1-2 句本次完成了什么（不要贴大段代码）"
    kind = str(a.get("kind", "done") or "done").strip().lower()
    if kind not in ("done", "failed"):
        return "kind 只能是 done 或 failed"
    text = text[:600]
    # 共享目录没挂载时 os.makedirs 会在 rootfs 里造一个假目录，通知永远发不出去，
    # 所以先确认桥根存在（只对默认路径做这个检查，便于测试时用环境变量改路径）。
    if NOTIFY_DIR.startswith("/usr/share/tawc") and not os.path.isdir("/usr/share/tawc"):
        return ("通知桥未就绪：共享目录 /usr/share/tawc 不存在。"
                "请先在 app 里启动过一次容器（桥随 App 常驻）。")
    try:
        os.makedirs(NOTIFY_DIR, exist_ok=True)
        rid = "mcp-" + uuid.uuid4().hex
        payload = {
            "id": rid,
            "kind": kind,
            "at": int(time.time() * 1000),
            "session": "",
            "cwd": os.getcwd(),
            "model": "",
            "text": text,
            "source": "model",
        }
        tmp = os.path.join(NOTIFY_DIR, rid + ".tmp")
        with open(tmp, "w", encoding="utf-8") as f:
            json.dump(payload, f, ensure_ascii=False)
        os.rename(tmp, os.path.join(NOTIFY_DIR, rid + ".json"))   # 原子写
    except OSError as e:
        return ("写入通知请求失败：%s。请确认 app 的通知桥目录可用"
                "（%s），必要时重启 app。" % (e, NOTIFY_DIR))
    return "已推送任务完成通知（%s，%d 字）" % (kind, len(text))


# ---------- 容器内后台进程：查看 / 清理（构建残留 Java 守护进程、无头 Chrome、临时静态站） ----------

# 默认永远保护：后端 3000（App 还要用），不因调用参数被去掉。
ALWAYS_KEEP_PORTS = {3000}

JAVA_DAEMON_HINTS = (
    "GradleDaemon",
    "gradle-launcher",
    "KotlinCompileDaemon",
    "kotlin-compiler-embeddable",
    "jetbrains.kotlin.daemon",
)
CHROME_NAMES = ("chrome", "google-chrome", "chromium", "chromium-browser", "headless_shell")
STATIC_SERVER_HINTS = (
    "http.server",
    "http-server",
    "busybox httpd",
    "php -s",
    "npx serve",
    "serve -s",
)
# 有构建客户端在跑时不动 Java 守护进程（否则会把用户正在进行的构建搞崩）。
BUILD_CLIENT_HINTS = (
    "GradleWrapperMain",
    "org.gradle.launcher.GradleMain",
    "org.jetbrains.kotlin.cli",
)


def _page_size():
    try:
        return os.sysconf("SC_PAGE_SIZE")
    except (ValueError, OSError):
        return 4096


def _proc_cmdline(pid):
    try:
        with open("/proc/%d/cmdline" % pid, "rb") as f:
            raw = f.read()
    except OSError:
        return []
    return [c.decode("utf-8", "replace") for c in raw.split(b"\0") if c]


def _proc_rss(pid):
    try:
        with open("/proc/%d/statm" % pid, "r") as f:
            fields = f.read().split()
        return int(fields[1]) * _page_size()
    except (OSError, ValueError, IndexError):
        return 0


def _real_uid(pid):
    """真实 uid（tawcroot 里 getuid() 可能是模拟的 0，必须读 /proc/<pid>/status）。"""
    try:
        with open("/proc/%d/status" % pid, "r") as f:
            for line in f:
                if line.startswith("Uid:"):
                    return int(line.split()[1])
    except (OSError, ValueError, IndexError):
        pass
    return -1


def _proc_ppid(pid):
    try:
        with open("/proc/%d/stat" % pid, "r") as f:
            return int(f.read().rsplit(")", 1)[1].split()[1])
    except (OSError, ValueError, IndexError):
        return 0


def _self_and_ancestors():
    """自己 + 所有祖先（shell / CLI / MCP 宿主）：无论匹配什么都不能杀。"""
    pids = set()
    pid = os.getpid()
    while pid > 0 and pid not in pids:
        pids.add(pid)
        pid = _proc_ppid(pid)
    return pids


def _listen_ports():
    """inode -> 监听端口（/proc/net/tcp{,6} 里 st=0A 即 LISTEN）。"""
    out = {}
    for name in ("tcp", "tcp6"):
        try:
            with open("/proc/net/" + name, "r") as f:
                next(f, None)
                for line in f:
                    parts = line.split()
                    if len(parts) < 10 or parts[3] != "0A":
                        continue
                    try:
                        port = int(parts[1].rsplit(":", 1)[1], 16)
                    except (ValueError, IndexError):
                        continue
                    out[parts[9]] = port
        except OSError:
            continue
    return out


def _proc_ports(pid, inode_to_port):
    """该进程打开并处于监听状态的端口集合（用于保护 3000 等）。"""
    ports = set()
    fd_dir = "/proc/%d/fd" % pid
    try:
        fds = os.listdir(fd_dir)
    except OSError:
        return ports
    for fd in fds:
        try:
            link = os.readlink(os.path.join(fd_dir, fd))
        except OSError:
            continue
        if not link.startswith("socket:["):
            continue
        ino = link[8:-1]
        port = inode_to_port.get(ino)
        if port:
            ports.add(port)
    return ports


def _classify(cmd):
    """把进程分成：java-daemon / headless-chrome / static-server / other。

    只认明确的特征，避免误杀用户自己的服务：
    - 构建守护进程按类名匹配（java 进程的 classpath 不会出现 GradleDaemon 之外的东西）；
    - 无头 Chrome 必须带 --headless 或 codetool 的独立 profile（可见 Chrome 不动）；
    - 静态站只认「可执行文件 + 明确参数」，不按 "server.js" / "serve" 这类模糊词匹配，
      也不匹配 `bash -c "... http.server ..."` 这种包装进程（真正的 python 子进程会被单独识别）。
    """
    if not cmd:
        return "other"
    joined = " ".join(cmd)
    low = joined.lower()
    base = os.path.basename(cmd[0]).lower()
    if base in ("java", "javaw") and any(h in joined for h in JAVA_DAEMON_HINTS):
        return "java-daemon"
    if base in CHROME_NAMES or "chrome" in base or "chromium" in base:
        # 无头实例：主进程带 --headless，子进程不一定带，但共用 codetool 的独立 profile
        if any("--headless" in x for x in cmd) or "codetool-chrome-headless" in joined:
            return "headless-chrome"
        return "other"   # 可见 Chrome（合成器里用户在看）不动
    if base in ("python", "python3", "httpd", "php", "busybox", "npx", "serve"):
        if any(h in low for h in STATIC_SERVER_HINTS):
            return "static-server"
    return "other"


def _scan_background():
    """扫描容器内进程，返回带分类、内存、监听端口的列表（只读）。"""
    inode_to_port = _listen_ports()
    protected = _self_and_ancestors()
    my_uid = _real_uid(os.getpid())
    result = []
    try:
        entries = os.listdir("/proc")
    except OSError:
        return result
    for name in entries:
        if not name.isdigit():
            continue
        pid = int(name)
        if pid <= 1 or pid in protected:
            continue
        if _real_uid(pid) != my_uid:
            continue
        cmd = _proc_cmdline(pid)
        if not cmd:
            continue
        kind = _classify(cmd)
        if kind == "other":
            continue
        rss = _proc_rss(pid)
        result.append({
            "pid": pid,
            "kind": kind,
            "cmd": " ".join(cmd),
            "rss": rss,
            "ports": sorted(_proc_ports(pid, inode_to_port)),
        })
    result.sort(key=lambda p: p["rss"], reverse=True)
    return result


def _fmt_mb(n):
    return "%.0fMB" % (n / 1024.0 / 1024.0)


def _active_build():
    """是否存在构建客户端（wrapper / compiler 前端）：有就不动 Java 守护进程。

    只看 **java 可执行文件**：否则 `bash -c "grep KotlinCompileDaemon ..."` 这类命令行
    文本里带类名的进程会被误判成「构建在跑」。守护进程自身也带编译器 jar，同样跳过。
    返回 (是否存在, 客户端 pid/命令) —— 报告里给出 pid，便于用户判断是不是残留客户端。
    """
    protected = _self_and_ancestors()
    for name in os.listdir("/proc"):
        if not name.isdigit():
            continue
        pid = int(name)
        if pid <= 1 or pid in protected:
            continue
        cmd = _proc_cmdline(pid)
        if not cmd:
            continue
        base = os.path.basename(cmd[0]).lower()
        if base not in ("java", "javaw"):
            continue
        joined = " ".join(cmd)
        if any(h in joined for h in JAVA_DAEMON_HINTS):
            continue          # 守护进程本身不算「构建在跑」
        if any(h in joined for h in BUILD_CLIENT_HINTS):
            return True, (pid, joined)
    return False, None


def _format_scan(procs):
    if not procs:
        return "没有发现可清理的后台进程（Java 守护进程 / 无头 Chrome / 临时静态站）。"
    groups = {}
    for p in procs:
        groups.setdefault(p["kind"], []).append(p)
    lines = []
    for kind in ("java-daemon", "headless-chrome", "static-server"):
        rows = groups.get(kind)
        if not rows:
            continue
        total = sum(r["rss"] for r in rows)
        lines.append("%s：%d 个，共 %s" % (kind, len(rows), _fmt_mb(total)))
        for r in rows[:8]:
            ports = (" 监听:%s" % ",".join(str(x) for x in r["ports"])) if r["ports"] else ""
            lines.append("  pid %-6d %-9s %s%s" % (r["pid"], _fmt_mb(r["rss"]), r["cmd"][:120], ports))
        if len(rows) > 8:
            lines.append("  …另外 %d 个同类进程" % (len(rows) - 8))
    return "\n".join(lines)


def tool_system_cleanup(a):
    a = a or {}
    confirm = bool(a.get("confirm", False))
    keep_ports = set(ALWAYS_KEEP_PORTS)
    raw_keep = a.get("keep_ports")
    if isinstance(raw_keep, (list, tuple)):
        for x in raw_keep:
            try:
                keep_ports.add(int(x))
            except (TypeError, ValueError):
                pass
    elif raw_keep is not None:
        try:
            keep_ports.add(int(raw_keep))
        except (TypeError, ValueError):
            pass

    raw_targets = a.get("targets")
    if isinstance(raw_targets, str):
        raw_targets = [raw_targets]
    if not raw_targets:
        targets = {"java-daemon", "headless-chrome", "static-server"}
    else:
        targets = {str(x).strip() for x in raw_targets}
        unknown = targets - {"java-daemon", "headless-chrome", "static-server"}
        if unknown:
            return "targets 里有未知分类：%s（可用：java-daemon / headless-chrome / static-server）" % ", ".join(sorted(unknown))

    procs = _scan_background()
    building, build_client = _active_build()
    victims, skipped = [], []
    for p in procs:
        if p["kind"] not in targets:
            continue
        if p["kind"] == "java-daemon" and building:
            why = "检测到构建客户端仍在运行（pid %d %s），先不动 Java 守护进程" % (
                build_client[0], build_client[1][:90]) if build_client else "检测到构建仍在运行，先不动 Java 守护进程"
            skipped.append((p, why))
            continue
        port_hit = sorted(set(p["ports"]) & keep_ports)
        if port_hit:
            skipped.append((p, "监听受保护端口 %s，保留" % ",".join(str(x) for x in port_hit)))
            continue
        victims.append(p)

    report = []
    if skipped:
        report.append("保留：\n" + "\n".join(
            "  pid %-6d %-9s %s（%s）" % (p["pid"], _fmt_mb(p["rss"]), p["cmd"][:110], why)
            for p, why in skipped))

    if not victims:
        return ("没有需要清理的进程。\n" + ("\n".join(report) if report else
                                         "（Java 守护进程 / 无头 Chrome / 临时静态站都不在运行）"))

    if not confirm:
        # 不带 confirm 时同时充当「查看」：列出全部可清理项 + 保留项，再给预演结论
        kept = ("\n\n" + "\n".join(report)) if report else ""
        return ("容器内后台进程（可清理合计约 %s）：\n%s%s\n\n"
                "这是预演。确认没有正在进行的构建/调试后，调 system_cleanup(confirm=true) 真正结束它们。" % (
                    _fmt_mb(sum(p["rss"] for p in victims)),
                    _format_scan(procs) if procs else "（没有发现可清理的进程）",
                    kept))

    # 先 SIGTERM（Gradle/Kotlin 守护进程需要优雅退出），3 秒后仍未退出的 SIGKILL
    import signal
    errors = []
    for p in victims:
        try:
            os.kill(p["pid"], signal.SIGTERM)
        except OSError as e:
            errors.append("pid %d SIGTERM 失败：%s" % (p["pid"], e))
    deadline = time.time() + 3.0
    while time.time() < deadline:
        if not any(os.path.exists("/proc/%d" % p["pid"]) for p in victims):
            break
        time.sleep(0.1)
    forced = []
    for p in victims:
        if not os.path.exists("/proc/%d" % p["pid"]):
            continue
        try:
            os.kill(p["pid"], signal.SIGKILL)
            forced.append(p["pid"])
        except OSError:
            pass
    time.sleep(0.3)

    freed = sum(p["rss"] for p in victims if not os.path.exists("/proc/%d" % p["pid"]))
    lines = ["已清理 %d/%d 个进程，释放约 %s：" % (
        sum(1 for p in victims if not os.path.exists("/proc/%d" % p["pid"])),
        len(victims), _fmt_mb(freed))]
    for p in victims:
        state = "已结束" if not os.path.exists("/proc/%d" % p["pid"]) else "仍在运行"
        extra = "（SIGKILL）" if p["pid"] in forced else ""
        lines.append("  %s pid %-6d %-9s %s%s" % (state, p["pid"], _fmt_mb(p["rss"]), p["cmd"][:100], extra))
    if report:
        lines.append("")
        lines.extend(report)
    if errors:
        lines.append("")
        lines.extend(errors)
    return "\n".join(lines)


TOOLS = [
    {
        "name": "system_cleanup",
        "description": "查看并清理容器内可回收的后台进程：构建残留的 Java 守护进程（Gradle/Kotlin）、无头 Chrome（--headless）、临时静态站（python -m http.server 等）。不带 confirm 时只扫描并预演（列出可清理项与保留项）；confirm=true 才真正结束。永远保留监听 3000 的后端、自己/父进程；检测到构建仍在运行时不杀 Java 守护进程。构建结束、内存紧张或用户说卡顿时使用。",
        "inputSchema": {"type": "object", "properties": {
            "confirm": {"type": "boolean", "description": "true 才真正结束进程；默认 false 只查看/预演"},
            "targets": {"type": "array", "items": {"type": "string"},
                        "description": "要清理的分类，默认全部：java-daemon / headless-chrome / static-server"},
            "keep_ports": {"type": "array", "items": {"type": "integer"},
                           "description": "额外保留的监听端口；3000 始终保留"},
        }},
    },
    {
        "name": "notify_user",
        "description": "任务完成时给用户手机推一条通知，正文由你写（1-2 句总结完成了什么）。适用：长任务/构建/批量改动收尾、用户可能已离开手机时；不要在每个中间步骤调用。事件驱动通知会自动兜底（不调也能收到），调了只是文案更贴切；App 会把两者合并成同一条。",
        "inputSchema": {"type": "object", "properties": {
            "text": {"type": "string", "description": "一句话总结（1-2 句，不要贴代码/长日志）"},
            "kind": {"type": "string", "description": "done（默认）或 failed"},
        }, "required": ["text"]},
    },
]


def call_tool(name, a):
    try:
        if name == "system_cleanup":
            return tool_system_cleanup(a)
        if name == "notify_user":
            return tool_notify_user(a)
        return "未知工具：%s" % name
    except Exception as e:
        return "工具执行失败：%s" % e


def main():
    for line in sys.stdin:
        line = line.strip()
        if not line:
            continue
        try:
            req = json.loads(line)
        except Exception:
            continue
        if "id" not in req:
            continue
        rid, method = req["id"], req.get("method", "")
        params = req.get("params") or {}
        if method == "initialize":
            result = {
                "protocolVersion": "2024-11-05",
                "capabilities": {"tools": {"listChanged": False}},
                "serverInfo": {"name": "codetool-sys", "version": "1.0.0"},
                "instructions": INSTRUCTIONS,
            }
        elif method == "tools/list":
            result = {"tools": TOOLS}
        elif method == "tools/call":
            text = call_tool(params.get("name", ""), params.get("arguments") or {})
            result = {"content": [{"type": "text", "text": str(text)}]}
        elif method == "ping":
            result = {}
        else:
            sys.stdout.write(json.dumps({
                "jsonrpc": "2.0", "id": rid,
                "error": {"code": -32601, "message": "Method not found: " + method},
            }) + "\n")
            sys.stdout.flush()
            continue
        sys.stdout.write(json.dumps({"jsonrpc": "2.0", "id": rid, "result": result},
                                   ensure_ascii=False) + "\n")
        sys.stdout.flush()


if __name__ == "__main__":
    main()
