# M6 阶段归档说明 — AI 开发模板与微内核框架收官（`v0.7.0-m6`）

- **归档日期**：2026-11-21
- **版本号**：`versionName = "0.7.0-m6"` / `versionCode = 10`
- **Git 提交与标签**：`fa9887a`（`tag: v0.7.0-m6`）
- **应用包名**：`dev.planetarium.sky`

---

## 1. 本次归档完成项

### 1.1 前端与桥接定向修复（严格最小改动边界）
1. **联票「系统设置 -> 画面质量」确认切换按钮与延迟修复**：
   - 在「画面质量」三档按钮下方新增「确认切换」按钮（选择新档位后高亮为「确认切换为『省电 / 标准 / 超清』」，点击确认立即刷新状态，其他任何设置项与布局均未改动）。
   - 修复 `PlanetariumWebShell.kt` 中 `WebMessageListener` 捕获初始 `snapshotPayloadJson` 闭包导致切换后被旧快照覆盖回上一档位的问题（改用 `rememberUpdatedState`），并将高 DPR 星图重烘焙放到浏览器绘制帧之后异步执行、加密配置落盘放到 `Dispatchers.IO` 异步执行，消除 10–30 秒界面卡死与状态回跳。
2. **背景星空流星频率调低**：
   - 将常驻背景流星由高频双槽（每 1–2.8 秒一轮）调整为平缓单槽（初始约 3 秒，后续每 7–15 秒随机划过一颗），除这两处外未改动任何其他前端代码或视觉样式。

### 1.2 M6（AI 开发模板）微内核框架收官产出
1. **仓库根 `AGENTS.md`**：明确 AI 开始编码前的阅读顺序、8 条硬性隔离与前端文案红线，以及提交前 `./gradlew check deferredReport` 强制检查清单。
2. **完整 `docs/PLUGIN_DEV_GUIDE.md`**：覆盖 `./gradlew newPlugin`、`kernelPlugin {}` 全字段、生命周期铁律（强调 `deactivate()` 不保证执行与实时持久化）、`PluginContext` 全量能力可运行示例、默认/自带资源规则与 `assets.yaml`、`dataVersion` 与自包含 `Plugin.migrateData(...)`（含迁移前热快照与失败自动回滚）、权限四态处理、三类后台策略与国产 ROM 限制、UI 适配规则、构建拦截报错速查表及 `D-01..D-06` 未完工说明。
3. **升级 `./gradlew newPlugin -Pid=xxx [-PdisplayName=...]` 脚手架**：自动生成 `build.gradle.kts`、`AndroidManifest.xml`、`src/main/plugin-assets/assets.yaml`、平实中文 Compose 页面模板以及开箱即跑的 JUnit4 单测。
4. **纯 JVM 插件单测套件 `FakePluginContext` + `FakePluginRegistry`**（`dev.planetarium.sky.pluginapi.testing`）：在无需启动模拟器的情况下校验清单声明权限、后台策略、资源归属隔离、KV/原子文件/数据库事务与回滚、后台任务检查点及协程作用域销毁；`id("mk.plugin")` 已自动注入 `junit4` 与 `kotlinx-coroutines-test`。
5. **M6 端到端验收通过**：通过 `./gradlew newPlugin -Pid=m6_verify` 按文档独立构建含加密存储、系统权限四态、默认资源与自带 PNG 图片的验收插件，零内核代码改动通过资产管线、清单一致性、禁用 API 字节码扫描、Lint、`PluginIndex` 自动发现与单元测试验收（验证后已清理临时验证目录，保持正式包零测试杂项）。

---

## 2. 归档文件清单

1. `planetarium-sky-v0.7.0-m6-release-signed.apk` — R8 压缩混淆、16 KB 页对齐、V1+V2+V3 全签名的正式安装包（推荐真机日常使用；若与此前临时签名包签名不同，升级前请先在应用内导出加密冷备，重装后导入恢复）。
2. `planetarium-sky-v0.7.0-m6-debug.apk` — 含 LeakCanary 内存监控的调试安装包。
3. `sky-app-v0.7.0-m6-source.tar.gz` — `v0.7.0-m6` 完整纯净 Git 源码归档（`gitleaks` 零密钥泄漏扫描通过）。
4. `deferred-report-v0.7.0-m6.md` — `D-01..D-06` 未完工登记与插件资源体积审计报告。
5. `M6_AI开发模板与框架收官存档说明_v0.7.0.md` — 本说明文件。
6. `SHA256SUMS.txt` — 全部归档产物的 SHA-256 校验和。
