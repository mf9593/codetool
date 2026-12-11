#!/bin/bash
# CodeTool GPU 安装脚本（B1）
#
# 由「工具 → 包管理 → GPU 加速」调用，也可以在终端手动执行：
#   /usr/local/bin/04-gpu.sh
#
# 前提：App 已把驱动 gzip 暂存到 /usr/share/tawc/gpu/turnip.so.gz
#       （Android 侧 dataDir/share/gpu，随 APK 分发，无需下载）
#
# 说明：App 域只能访问 /dev/kgsl-3d0；/dev/dri 与 /dev/dma_heap 被 SELinux 拒绝，
#       所以这里装的是走 KGSL 的 glibc Turnip（Mesa 27），不是发行版自带的那份。
set -u

GZ=/usr/share/tawc/gpu/turnip.so.gz
LIB=/usr/lib/aarch64-linux-gnu/libvulkan_freedreno_husk.so
ICD=/usr/share/vulkan/icd.d/codetool_turnip.json

echo '=== [1/3] 安装 Vulkan / Mesa / xcb 依赖 ==='
export DEBIAN_FRONTEND=noninteractive
apt-get update || echo '[WARN] apt update 失败，继续尝试（可能是某个第三方源）'
apt-get install -y --no-install-recommends \
  libvulkan1 vulkan-tools gzip libgl1-mesa-dri libegl-mesa0 libglx-mesa0 \
  libxcb-dri3-0 libxcb1 libx11-xcb1 libxcb-present0 libxcb-xfixes0 \
  libxcb-sync1 libxcb-randr0 libxcb-shm0 libxshmfence1 \
  || { echo '[ERROR] 依赖安装失败，请检查上方 apt 报错'; exit 1; }

echo '=== [2/3] 安装 Turnip（KGSL）驱动 ==='
if [ ! -f "$GZ" ]; then
  echo "[ERROR] 驱动文件缺失：$GZ（请从 App 的 GPU 加速页重新点击安装）"
  exit 1
fi
mkdir -p /usr/lib/aarch64-linux-gnu /usr/share/vulkan/icd.d /etc/profile.d /usr/local/bin
if ! gzip -dc "$GZ" > "$LIB.tmp"; then
  echo '[ERROR] 驱动解压失败'
  exit 1
fi
mv -f "$LIB.tmp" "$LIB"
chmod 644 "$LIB"

if [ -f /usr/share/tawc/gpu/gputest ]; then
  cp -f /usr/share/tawc/gpu/gputest /usr/local/bin/gputest
  chmod 755 /usr/local/bin/gputest
fi

cat > "$ICD" <<'JSON'
{
  "ICD": {
    "api_version": "1.4.368",
    "library_arch": "64",
    "library_path": "/usr/lib/aarch64-linux-gnu/libvulkan_freedreno_husk.so"
  },
  "file_format_version": "1.0.1"
}
JSON
chmod 644 "$ICD"

cat > /usr/local/bin/gpu-run <<'EOF'
#!/bin/sh
# GPU 启动包装：总开关关闭 / 驱动不可用 → 自动回退软件渲染。
ENABLED=/etc/codetool/gpu-enabled
ICD=/usr/share/vulkan/icd.d/codetool_turnip.json
if [ -f "$ENABLED" ] && [ "$(cat "$ENABLED" 2>/dev/null)" = "0" ]; then
  echo '[GPU] 已在设置中关闭，使用软件渲染' >&2
  unset VK_ICD_FILENAMES
  export LIBGL_ALWAYS_SOFTWARE=1 GALLIUM_DRIVER=llvmpipe MESA_LOADER_DRIVER_OVERRIDE=llvmpipe
  exec "$@"
fi
# 预检必须强制用本项目的 Turnip ICD：否则容器里若还有其它 ICD（如 lavapipe），
# vulkaninfo 会成功，但随后强制 Turnip 时仍可能失败，回退承诺就失效了。
if [ -f "$ICD" ] && command -v vulkaninfo >/dev/null 2>&1 \
   && VK_ICD_FILENAMES="$ICD" vulkaninfo --summary >/dev/null 2>&1; then
  export VK_ICD_FILENAMES="$ICD"
  # 关键：桌面启动前缀 ENV_PREFIX 会 export LIBGL_ALWAYS_SOFTWARE=1 兜底软件渲染，
  # 它优先级高于 MESA_LOADER_DRIVER_OVERRIDE；不清掉的话 zink 永远不会生效。
  unset LIBGL_ALWAYS_SOFTWARE
  export MESA_LOADER_DRIVER_OVERRIDE=zink GALLIUM_DRIVER=zink
else
  echo '[GPU] 驱动不可用，自动回退软件渲染' >&2
  unset VK_ICD_FILENAMES
  export LIBGL_ALWAYS_SOFTWARE=1 GALLIUM_DRIVER=llvmpipe MESA_LOADER_DRIVER_OVERRIDE=llvmpipe
fi
exec "$@"
EOF
chmod 755 /usr/local/bin/gpu-run

mkdir -p /etc/codetool
# 首次安装默认开启；已有开关状态（用户关过）必须保留，否则重装会把用户的选择改回开。
[ -f /etc/codetool/gpu-enabled ] || printf '1' > /etc/codetool/gpu-enabled

cat > /etc/profile.d/codetool-gpu.sh <<'EOF'
# CodeTool GPU（自动生成，勿手改）
# 必须跟随 App 里的总开关：关闭时不能给新 shell 注入 ICD。
if [ "$(cat /etc/codetool/gpu-enabled 2>/dev/null)" != "0" ] && \
   [ -f /usr/share/vulkan/icd.d/codetool_turnip.json ]; then
  export VK_ICD_FILENAMES=/usr/share/vulkan/icd.d/codetool_turnip.json
fi
EOF

printf '%s' 'husk-turnip-mesa27.0.0-devel' > /.codetool-gpu

echo '=== [3/3] 自检 ==='
export VK_ICD_FILENAMES="$ICD"
vulkaninfo --summary 2>/dev/null | grep -E 'deviceName|driverName|driverInfo' | head -3 \
  || echo '[WARN] vulkaninfo 未输出设备信息（可能驱动与当前 GPU 不匹配）'
echo ''
echo '[OK] GPU 驱动安装完成。'
echo '  · Vulkan 应用：直接运行（终端已注入 VK_ICD_FILENAMES）'
echo '  · GL 程序：用 gpu-run <命令> 启动（例如 gpu-run glxgears）'
echo '  · 桌面应用：到「工具 → 包管理 → GPU 加速」打开实验开关（下次启动生效）'
