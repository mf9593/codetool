#!/bin/bash
# CodeTool GPU 测试：容器内离屏渲染 + FPS + PPM，结果写到 /usr/share/tawc/logs/。
# 由合成器桌面「GPU 测试」调用，也可在终端手动执行。
set -u

OUT=/usr/share/tawc/logs
mkdir -p "$OUT"
rm -f "$OUT/gpu-test.done" "$OUT/gpu-test.log" "$OUT/gpu-test.ppm" "$OUT/gpu-test.stop"

BIN=/usr/local/bin/gputest
ICD=/usr/share/vulkan/icd.d/codetool_turnip.json

# 每次都用 App 暂存的最新二进制覆盖，避免旧版 gputest 残留（旧版只渲染一帧，没有动画）
if [ -f /usr/share/tawc/gpu/gputest ]; then
  cp -f /usr/share/tawc/gpu/gputest "$BIN" && chmod 755 "$BIN"
fi
if [ ! -x "$BIN" ]; then
  {
    echo 'ENGINE=不可用'
    echo 'ERROR=gputest 未安装，请先在包管理安装/重装 GPU 驱动'
    echo 'EXIT=1'
  } > "$OUT/gpu-test.log"
  echo done > "$OUT/gpu-test.done"
  exit 1
fi

ENGINE='软件渲染（softpipe）'
ENVV='MESA_LOADER_DRIVER_OVERRIDE=softpipe GALLIUM_DRIVER=softpipe'

# 总开关关闭 / ICD 缺失 / 预检失败 → 用软件渲染跑，保证测试本身可用
if [ "$(cat /etc/codetool/gpu-enabled 2>/dev/null || echo 1)" != "0" ] \
   && [ -f "$ICD" ] \
   && command -v vulkaninfo >/dev/null 2>&1 \
   && VK_ICD_FILENAMES="$ICD" vulkaninfo --summary >/dev/null 2>&1; then
  ENGINE='GPU（zink + Turnip）'
  ENVV="VK_ICD_FILENAMES=$ICD MESA_LOADER_DRIVER_OVERRIDE=zink GALLIUM_DRIVER=zink"
fi

echo "ENGINE=$ENGINE" > "$OUT/gpu-test.log"
# ENVV 是空格分隔的 VAR=VAL，故意不加引号
env $ENVV EGL_PLATFORM=surfaceless GPUTEST_SECONDS=60 GPUTEST_TARGET_FPS=60 \
  GPUTEST_STOP_FILE="$OUT/gpu-test.stop" "$BIN" "$OUT/gpu-test.ppm" >> "$OUT/gpu-test.log" 2>&1
rc=$?
echo "EXIT=$rc" >> "$OUT/gpu-test.log"
echo done > "$OUT/gpu-test.done"
exit $rc
