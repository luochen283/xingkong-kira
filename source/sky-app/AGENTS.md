# AGENTS.md — kira（Planetarium Sky）AI 插件开发硬性规范

> 本文件是面向所有参与本仓库插件开发的 AI 会话与工程师的**最高优先级工作契约**（对应 `docs/PLAN.md` 第 11 节 M6、第 12 节及 `docs/FRAMEWORK_WRAPUP_AND_OPENNESS.md`）。开始编码前必须完整遵守以下顺序与红线。

---

## 1. 开始工作前的必读顺序

在编写或修改任何一行代码前，**必须按以下顺序阅读**：

1. **`docs/PLAN.md` 第 0 节、第 2 节、第 13–14 节**与 **`docs/FRAMEWORK_WRAPUP_AND_OPENNESS.md`**：理解 `kira` 微内核定位、未完工能力登记表（`D-01..D-06`）、默认插件可卸载机制以及用户显式连接的模块管道流机制。
2. **`docs/PLUGIN_DEV_GUIDE.md`**：掌握 `./gradlew newPlugin` 脚手架、`kernelPlugin { defaultEnabled }` DSL、生命周期、管道端口（`registerOutputPort` / `registerInputPort` / `context.pipes`）、存储/权限/资源/后台/迁移的精确 API 与单测写法。
3. **`default-assets/CATALOG.md`**：需要图标、空状态/异常插画、占位图或反馈动效时，先查默认资源目录复用 `SysAsset.*`，严禁重复打包通用图标。

---

## 2. 八条硬性红线（编译期与字节码期强制拦截）

1. **只修改 `plugins/plugin-<自己的插件ID>/` 目录（且默认保持模块间零隐式耦合）**：
   - 新建插件统一执行 `./gradlew newPlugin -Pid=<id> -PdisplayName="<中文标准名称>"`，`settings.gradle.kts` 与 `:app` 的 `PluginIndex` 会自动发现并注册，**无需且严禁修改 `:app`、`:kernel`、`:capabilities:*`、`build-logic` 或其他插件目录**。
   - **管道流优先解耦原则**：每个插件首先必须是**可独立运行的完整模块**；跨模块联动优先通过自身在 `register(registry)` 中声明 `OutputPortSpec` / `InputPortSpec` 并在运行期调用 `context.pipes.emit(...)`，由**用户在设置中显式建立 `PipelineWire` 连线**后才会生效（默认零耦合，无需修改 `:plugin-api`）。普通业务插件保持 `defaultEnabled.set(false)`，仅经用户明确指定的内置默认插件设为 `defaultEnabled.set(true)`，且所有插件均支持用户随时卸载与重装。
   - 唯一例外：若确需新增全局 `:plugin-api` 契约，必须**先向用户提案获批**，且只将纯接口/数据契约放入 `:plugin-api`。
2. **只依赖 `:plugin-api`，严禁自行引入第三方依赖**：
   - `plugins { id("mk.plugin") }` 已自动注入 `implementation(project(":plugin-api"))` 以及测试依赖 `junit4`、`kotlinx-coroutines-test`。
   - 严禁在插件 `build.gradle.kts` 中依赖其他工程模块或添加任何第三方 Maven 库（确需引入新库时，必须先向用户提案说明体积、许可与必要性）。
3. **所有系统与宿主能力一律通过 `PluginContext` 获取**：
   - 字节码扫描任务 `checkDebugPluginForbiddenApis` / `checkReleasePluginForbiddenApis` 会在编译期直接阻断以下调用：
     - `android.content.Context`、`android.app.Activity`、`android.app.Service`、`android.app.AlarmManager`、`android.content.BroadcastReceiver`、`android.content.ContentProvider`、`android.content.SharedPreferences`
     - `java.io.File` / `FileInputStream` / `FileOutputStream` / `RandomAccessFile` / `java.nio.file.*`
     - `android.webkit.WebView`、`java.net.*`、`javax.net.*`、`okhttp3.*`
     - `java.lang.Thread`、`java.util.Timer`、`kotlinx.coroutines.GlobalScope`
     - `java.lang.Runtime.exec`、`java.lang.ProcessBuilder`、`java.lang.System.loadLibrary`、`java.lang.Class.forName`
   - 插件 `src/main/AndroidManifest.xml` 严禁声明 `<activity>`、`<service>`、`<receiver>`、`<provider>`；声明的 `<uses-permission>` 必须与 `kernelPlugin { permissions(...) }` **1:1 完全一致**。
4. **严禁判断手机品牌或机型**：
   - 禁止读取 `android.os.Build.MANUFACTURER`、`Build.BRAND`、`Build.MODEL`、`Build.PRODUCT`、`Build.HARDWARE`。
   - 所有系统版本与硬件能力差异一律只读 `context.device`（`PluginDeviceCapabilities`）。
5. **严禁放宽任何安全、静态分析或资源上限检查**：
   - 不得修改 `build-logic/` 中的检查任务、不得关闭 Lint、不得修改 `AndroidManifest` 安全门禁。
   - 若业务静态资源确需超出 `build-logic/asset-spec.toml` 默认预算，必须先向用户说明原因获批，再通过插件自身 `kernelPlugin { assetLimits { ... } }` 填写非空 `reason`（由 `./gradlew deferredReport` 公开审计）。
6. **严禁删除、弱化或擅自启用 `D-01..D-06` 未完工条目**：
   - 当前网络（`D-01`）、在线更新检查（`D-02`）、插件音频播放（`D-04`）、短时前台服务（`D-06`）处于登记封锁态；不要编写需要联网或前台常驻服务的功能，更不得修改 `docs/PLAN.md` 第 2 节登记表或移除 `@Deferred` 注解。
7. **实时持久化铁律（`deactivate()` 不保证被调用）**：
   - 用户划掉任务卡片、系统内存回收杀进程或断电时，`deactivate()` **不会执行**。任何用户数据变更必须在发生当下立即写入 `context.kv`、`context.storage`（原子写）或 `context.database.inTransaction { ... }`。
8. **前端壳层零侵入与平实中文文案规范**：
   - 严禁修改壳层票面视觉样式（`styles.css`、`subticket-template/*`），严禁在主票面添加任何悬浮按钮。
   - 所有插件名称、入口副标题、按钮与提示语统一采用**平实清晰的中文「标准名称 + 简短功能说明」**，不使用工程代号、英文缩写前缀或晦涩黑话。
   - 侧边副券入口按内容性质分流：偏交互控制类设 `target = PluginSurfaceTarget.MAIN_TICKET`，偏完整功能/台账类设 `target = PluginSurfaceTarget.SUB_TICKET`。

---

## 3. 提交前强制检查清单（Pre-Commit Checklist）

每次完成插件开发或修改后，提交前必须确认以下全部条目通过：

- [ ] **改动范围检查**：`git status` 确认仅新增/修改了 `plugins/plugin-<id>/` 下的文件，未污染内核或壳层代码。
- [ ] **权限与清单对齐**：`kernelPlugin { permissions(...) }` 与 `src/main/AndroidManifest.xml` 中的 `<uses-permission>` 1:1 对齐。
- [ ] **资源溯源对齐**：若 `src/main/plugin-assets/` 下放置了自带资源，所有文件名仅含 `[a-z0-9_]`，且已在 `src/main/plugin-assets/assets.yaml`（`schema_version: 1`）逐一登记 `path`、`source`、`license`。
- [ ] **单元测试覆盖**：在 `plugins/plugin-<id>/src/test/` 下使用 `FakePluginRegistry` 与 `FakePluginContext` 编写了覆盖路由注册、核心数据读写、权限四态（若涉及权限）及停用释放的单测。
- [ ] **全量门禁与未完工审计全绿**：在常规机器（`>= 4 GB RAM`）上直接运行：
  ```bash
  ./gradlew check deferredReport
  ```
  > **低内存沙盒环境说明（`< 2 GB RAM` 且 0 Swap 容器）**：为避免 `KotlinCompileDaemon` 与测试/Lint 子进程峰值叠加触发 Linux OOM，可按以下等价无守护进程分步执行同一套 `check` + `deferredReport` 门禁（覆盖项目全部静态护栏、单测、Lint 与未完工登记审计）：
  > ```bash
  > JVM_LOW_MEM="-Xmx640m -XX:MaxMetaspaceSize=320m -XX:ReservedCodeCacheSize=64m -XX:+UseSerialGC -Dfile.encoding=UTF-8"
  > ./gradlew deferredReport --no-daemon -Dorg.gradle.jvmargs="$JVM_LOW_MEM"
  > ./gradlew :plugins:plugin-<id>:compileDebugKotlin :plugins:plugin-<id>:checkPluginManifestPermissions :plugins:plugin-<id>:checkDebugPluginForbiddenApis :plugins:plugin-<id>:testDebugUnitTest --no-daemon -Dorg.gradle.jvmargs="$JVM_LOW_MEM"
  > pgrep -f 'org\.jetbrains\.kotlin\.daemon\.KotlinCompileDaemon' | xargs -r kill || true
  > ./gradlew testDebugUnitTest --no-daemon -Dorg.gradle.jvmargs="$JVM_LOW_MEM"
  > pgrep -f 'org\.jetbrains\.kotlin\.daemon\.KotlinCompileDaemon' | xargs -r kill || true
  > ./gradlew :app:checkForceDarkDisabled :app:verifyAndStageDebugShellAssets :app:checkDebugMergedManifestSecurity :app:lintVitalRelease --no-daemon -Dorg.gradle.jvmargs="-Xmx960m -XX:MaxMetaspaceSize=384m -XX:ReservedCodeCacheSize=64m -XX:+UseSerialGC -Dfile.encoding=UTF-8"
  > ```
