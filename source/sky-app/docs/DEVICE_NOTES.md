# 设备适配记录（DEVICE_NOTES.md）

> 对应 `docs/PLAN.md` 第 9.1 / 9.4 / 9.5 节：每台实测设备记录一行。发现任何新的厂商差异时，**必须先记入本表，再在 `kernel/compat/` 或壳层宿主中集中处理**，严禁在插件代码里判断机型。

## 1. 适配矩阵记录表

| 厂商 | 系统版本 | API 级别 | 是否有 GMS | WebView 包名和版本 | 密钥位置（StrongBox 或 TEE） | 后台任务实测 | 发现的问题 |
|---|---|---|---|---|---|---|---|
| HUAWEI (OCE-AN10) | HarmonyOS 4.2.0 (Android 12) | 31 | 无 | com.huawei.webview 15.0.4.326 | TEE | M5 实测通过（`v0.6.0-m5`） | M0–M5 真机全阶段验证通过；早期发现 `enableSlowWholeDocumentDraw()` 与实时 `backdrop-filter` 重排掉帧已在 M1 解决；M5 真机验证通过，另发现联票「系统设置 -> 画面质量」点击档位同步重烘焙高 DPR 离屏星图 + `WebMessageListener` 初始闭包快照导致界面状态停留旧档位约 10–30 秒，已在 M6（`v0.7.0-m6`）通过新增「确认切换」按钮、帧后异步切换星图档位及 `rememberUpdatedState` 实时快照修复，并调低背景流星出现频率以减少高刷唤醒 |
| Google AOSP Emulator (`sky_api28_phone`) | Android 9 | 28 | 有 | Android System WebView | TEE / Software | 待 M5 后台自测 | `minSdk 28` 下限基线（无 `ApplicationExitInfo`） |
| Google AOSP Emulator (`sky_api35_nogms_aosp`) | Android 15 (AOSP 无 GMS) | 35 | 无 | `com.android.webview` | TEE / Software | 待 M5 后台自测 | 无 GMS 纯净镜像基线（验证零 GMS 依赖与 SAF 回退） |
| Google AOSP Emulator (`sky_api37_latest_phone`) | Android 17 | 37 | 有 | `com.google.android.webview` | TEE / Software | 待 M5 后台自测 | 当前最新稳定 `targetSdk 37` 基线 |
| Google AOSP Emulator (`sky_api37_foldable`) | Android 17 (Foldable) | 37 | 有 | `com.google.android.webview` | TEE / Software | 待 M5 后台自测 | 折叠屏展开/合上动态尺寸与不锁方向基线（`WindowSizeClass` 自适应） |

---

## 2. 厂商 WebView 与 GPU 合成适配备忘（基于 `HUAWEI OCE-AN10` 实测）

1. **禁止在 `Application` 全局调用 `WebView.enableSlowWholeDocumentDraw()`**：
   - 该 API 会关闭进程内所有 WebView 的 Chromium 视口分块裁剪（Tile Culling），导致 90/120Hz 交互式 Canvas 壳层每帧被迫全量录制与光栅化。已在用户确认后移除全局调用，未来 M4 静态快照采用视口级位图捕获。
2. **避免在高频刷新的 `<canvas>` 之上使用实时 `backdrop-filter: blur()` + `height` 布局动画**：
   - 在 `com.huawei.webview 15.0.4.326`（Mali-G78）上，手指推拉改变容器 `height` 会逐帧触发 Flexbox 重排并迫使 GPU 每帧重分配模糊 FBO；同时全屏实时 SVG `<feTurbulence>` + `mix-blend-mode: overlay` 会引发整屏回读。
   - 统一规范：壳层采用固定高度容器 + 纯合成器线程 `transform: translate3d(...)` 位移，毛玻璃背景采用预烘焙的 1/5 分辨率深空星云高斯模糊位图缓存，纸张纹理采用静态离线位图缓存。
3. **本地壳层资源缓存策略**：
   - `WebSettings.cacheMode = WebSettings.LOAD_DEFAULT` 配合 `WebViewAssetLoader` 静态资源 `Cache-Control: public, max-age=31536000, immutable`，激活华为 WebView 的 V8 JS 字节码编译缓存（Code Cache）与字体光栅缓存。

---

## 3. M4 资源渲染管线、HTML 快照与无 GMS 图片导入适配记录

1. **M4 HTML 离线模板快照捕获（`HtmlMode.Snapshot`，严禁调用 `enableSlowWholeDocumentDraw()`）**：
   - 依据 `HUAWEI OCE-AN10` (`com.huawei.webview 15.0.4.326`) 在 M0/M1 的实测结论，`capabilities/media` 中的 `PluginWebViewPool` **绝不在全局或局部调用 `WebView.enableSlowWholeDocumentDraw()`**。
   - 快照捕获采用离屏精确视口尺寸（`measure(EXACTLY)` + `layout(0, 0, widthPx, heightPx)`）渲染，在 `onPageFinished` 后等待帧稳定再绘制至 `ARGB_8888` `Bitmap`，随后**立即销毁离屏 WebView 实例**（确保实例池严格 `<= 2`），并将 PNG 结果经插件专属 Tink `StreamingAead` 加密落盘至 `cacheDir/plugins/<id>/render/<sha256>.png.enc`（自动排除于冷/热备份之外，系统 `onTrimMemory` 时自动清空）。
   - **鸿蒙真机实测路径**：安装 `v0.5.0-m4` APK -> 右上角「系统设置」->「模块管理与设备信息」（或进入「可靠性与诊断 -> 打开 M4 资源管线验证实验室」）-> 打开 `M4 资源管线实验室 (asset_lab)`，观察第 3 项卡片（离线 HTML 模板快照 vs 实时沙箱切换、天区参数切换重绘、深浅色主题切换）并记录首帧耗时与显示一致性。
2. **无 Google Play / 无 GMS 环境下的免权限图片导入回退（`MediaPickerContractSelector`）**：
   - `HUAWEI OCE-AN10`（HarmonyOS 4.2，无 GMS）及 `sky_api35_nogms_aosp` 模拟器不具备 GMS 下发的 Android Photo Picker 扩展模块。
   - `MediaPickerContractSelector` 在检测到 `PickVisualMedia.isPhotoPickerAvailable(context) == false` 时，自动无感回退至系统级 `Intent.ACTION_OPEN_DOCUMENT`（`image/*` + `CATEGORY_OPENABLE`），全流程无需申请 `READ_MEDIA_IMAGES` 权限，流式导入后验证文件头魔数并按内容 SHA-256 去重加密存储。

---

## 4. M5 后台定时调度、厂商保活引导与运行诊断实测指南

1. **厂商设置跳转与无崩溃回退（`compat/vendor_settings.json` + `VendorSettingsNavigator`）**：
   - 已内置华为/鸿蒙、荣耀/MagicOS、小米/澎湃 OS、OPPO/一加/真我、vivo/iQOO、三星及通用 Android 的自启动与省电管理 Intent 链路；当组件不存在或被系统拦截时自动 `try-catch` 回退至 `ACTION_APPLICATION_DETAILS_SETTINGS` 应用详情页，自动化测试已全量篡改所有厂商组件为不存在类名并验证 100% 回退无崩溃。
2. **鸿蒙真机「15 分钟后台定时测试」实测路径**：
   - 安装 `v0.6.0-m5` 已签名安装包 -> 打开联票「系统设置 -> 隐私与高级设置 -> 高级设置」：
     - 可先进入「后台运行设置引导」确认应用启动管理与电池省电状态；
     - 进入「运行诊断 -> 后台定时测试」，点击「开始测试」（同时登记 15 分钟后的 WorkManager 可延迟任务与 `AlarmManager.setExactAndAllowWhileIdle` 精确定时提醒），锁屏静置 15 分钟；
     - 触发完成后，点击「复制兼容性报告」即可一键导出含实测偏差的 8 列记录行回填本表。


