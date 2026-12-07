# Planetarium Sky `v0.4.0-m3` (`versionCode = 5`) — 双档星空渲染 + 缓存治理 + M3 可靠性里程碑

## 1. 星空双档画质/帧率切换与三层缓存严管
- **双档位切换（原生 + 前端持久化同步）**：
  - **超清画质（默认，`ultra`）**：最高 `3.0x` 原生物理像素 DPR 星空渲染、高精度星芒精灵与三层视差磨砂玻璃；切换天区或空闲时采用 `LRU = 1` 严格上限。
  - **高刷流畅（`fluent`）**：`2.0x` DPR 上限、自适应 90Hz/120Hz VSync 帧预算，拖动磨砂片时合并为单遍合成，消除高分屏带宽卡顿。
  - **帧率与物理平滑修复**：陀螺仪 `dt` 指数弹簧（彻底消除 90Hz/120Hz 下抖动或加速偏移）、双缓冲擦霜遮罩统一降至 `1.0x` CSS 分辨率（减少最高 `9x` 离屏带宽）。
- **三层缓存严格回收**：
  1. **GPU 离屏 Canvas 显存同步零化**：淘汰天区贴图、切换渲染档位、进入插件原生遮罩（`setHostPaused(true)`）及收到系统 `onTrimMemory` 时，显式执行 `canvas.width = 0; canvas.height = 0;` 立即归还 Chromium/Skia 纹理内存，并在「系统设置」内提供手动「清理渲染与静态缓存」按钮。
  2. **升级穿刺 URL（`?v=040m3`）**：绕过旧版 `v0.3.1-m2` 的 `immutable` WebView 磁盘缓存，覆盖安装后首帧即加载新版资源。
  3. **原生 ETag 协商 + 跨版本精准清缓存**：`PlanetariumWebShell` 改为 `Cache-Control: private, no-cache` + 绑定 `versionCode` 的 `ETag`（命中返回 `304 Not Modified`），并在检测到 APK `versionCode` 升级时自动执行一次 `webView.clearCache(false)`。

## 2. 主页纯净恢复与右上角「系统设置」入口
- 移除 `SamplePlugin` 的首页卡片注册，主票玻璃卡槽与左侧副票目录恢复定稿纯净态，不再出现「内核验证示例」。
- 主票右上角新增精巧半透明 `SYS · 系统设置 ▸` 入口（与左侧副票目录「系统设置」共用同一联票设置页），内置双档画质切换、缓存清理、M2/M3 安全与可靠性中心、内核验证示例页直达入口及插件隔离状态管理。

## 3. M3 可靠性全套落地（`docs/PLAN.md` 第 6 节 & 第 11 节 M3）
- **崩溃记录、归因与自动隔离（6.3）**：`UncaughtExceptionHandler` 同步 `fsync` 落盘脱敏崩溃账本 + `PluginManager` 独立 `CoroutineExceptionHandler`；按栈帧包名 `dev.planetarium.sky.plugin.<id>.*` 归因；**10 分钟内 >= 2 次崩溃**或**连续 3 次启动崩溃**自动置为 `QUARANTINED`。
- **连续启动失败安全模式与退出原因读取（6.3 / 6.6）**：首帧渲染且稳定存活 **10 秒**后才清除启动标记；结合 API 30+ `ApplicationExitInfo` 排除用户划卡/系统低内存误判；连续 3 次异常启动失败自动进入零插件实例化的**安全模式**，支持在安全模式内直接导出/导入 `.mkbak` 冷备、查看日志与解除隔离。
- **`dataVersion` 数据版本管理、迁移前快照回滚与降级锁定（6.4）**：新增 Room Schema `2.json` 与显式 `MIGRATION_1_2`；`storedVer > codeVer` 自动进入 `DATA_LOCKED` 拒绝读写；`storedVer < codeVer` 迁移前自动创建 `PRE_MIGRATION` 热备快照，迁移抛错时**自动从快照回滚全部插件文件/KV/DB 与版本号**并隔离该插件。
- **在线加密热备与跨设备 `.mkbak` 冷备（6.5）**：
  - SQLCipher 在线备份：通过 `ATTACH DATABASE ... KEY` + `SELECT sqlcipher_export(...)` 原子导出全程加密的一致性快照（热备自动保留最近 3 份，迁移前保留 1 份，进入后台满 24h 自动触发；备份期间自动挂起孤儿清理）。
  - `.mkbak` 冷备容器：`MKBAK01\n` + AAD 绑定 JSON 文件头（含各条目 SHA-256 与插件 `dataVersion`）+ `PBKDF2-HMAC-SHA256`（600,000 次迭代）口令派生 `AES-256-GCM` 重包裹各插件 DEK 与数据；支持可选 Keystore 加密缓存派生密钥以供 SAF 目录周期自动冷备；导出前强制全局应用锁验证（若已开启）；恢复时遵循 6 步暂存原子切换（`pre-restore/` -> 进程重启 -> 下次 10 秒健康启动后清理 `pre-restore/`），支持卸载重装、跨手机恢复与恢复模式自救。
- **孤儿数据管理与启动清理（6.2 / 6.7）**：冷启动自动清扫全部残留 `*.tmp`；设置中心列出已移除插件遗留的孤儿数据目录供用户确认删除，绝不静默误删。

## 4. 产物校验信息（`SHA-256`）
- `planetarium-sky-v0.4.0-m3-release.apk`（R8 混淆压缩包，约 9.0 MB）：`3713e4803d395434779a3aafc077c762d8f6431d10a3f2c10d111d92eea43b9f`
- `planetarium-sky-v0.4.0-m3-debug.apk`（调试包，支持 `adb install -r -d` 与 `m3-kill-stress-test.sh`）：`a64fe0d87ab58fbf4bedcb96bab7e11f2513b945c9ae14288f9e0f8e817b5239`
- **安装提示**：若手机此前安装的是不同签名密钥构建的包，覆盖安装提示签名冲突时，可先导出冷备或卸载旧测试包后安装 `planetarium-sky-v0.4.0-m3-release.apk`。
