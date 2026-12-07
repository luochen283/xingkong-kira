# 「当前运行环境暂不支持系统文件选择器」修复说明（2026-12-06）

## 1. 结论：你的判断方向对，但不是唯一原因，而且不是主因

你怀疑的「`ApkgImportSection` 只读一次 `documents.available`」确实是一个真 Bug，
但在这个工作树里它只是**第二层**；**第一层更致命**：

| 层 | 问题 | 后果 |
|---|---|---|
| 1（主因） | `app/.../kernel/SkyKernelBootstrap.kt` 里的 `SkySecurityRuntime` **没有 `documentsFor()` 覆写**，`MainActivity` 也**没有注册/绑定 SAF 启动器** | 插件拿到的 `context.documents` 是接口默认值 `DocumentPicker.None`，`available` **永远**为 `false` |
| 2（次因） | 插件 UI 在组合期读一次 `documents.available`，并据此**禁用按钮** | 即使第 1 层修好，首帧仍读到 `false`；`available` 不是可观察状态，没有重组触发点 → 按钮永久灰掉 |

第 1 层来自 12-06 18:54 那次文件覆盖：`git diff HEAD -- app/.../SkyKernelBootstrap.kt app/.../MainActivity.kt`
只剩下 87 行删除、8 行新增，删掉的正是：

* `override fun documentsFor(meta): DocumentPicker`（`mediaRuntime.documentPickerFor(...)`）
* `override fun audioPlayerFor(meta): AudioPlayer`
* `openDocumentLauncher`（`ActivityResultContracts.OpenDocument()`）
* `createDocumentLauncher`（`ACTION_CREATE_DOCUMENT` 自定义契约）
* `DisposableEffect` 里的 `documentPickerBus.openDocumentLauncher / createDocumentLauncher / shareChooserLauncher` 绑定与解绑

`KernelDocumentPicker`（`capabilities/media`）、`ForegroundDocumentPickerBus`、`KernelMediaRuntime.documentPickerBus`
这些实现**都在**，就是没接线。所以 `available` 恒为 `false`，
`ApkgImportSection` / 文本导入 / 备份恢复 / 导出「保存到…」「分享」/ 发音文件导入 全部一起失效。

## 2. 本次改动

### 2.1 宿主接线（把 SAF 桥接回来）

`app/src/main/kotlin/dev/planetarium/sky/kernel/SkyKernelBootstrap.kt`

* L28 补 `import dev.planetarium.sky.pluginapi.DocumentPicker`
* L99-102 补回：

```kotlin
override fun documentsFor(meta: PluginManifestMeta): DocumentPicker {
    val bundle = storageCoordinator.bundleForPlugin(meta.id, meta.dataVersion)
    return mediaRuntime.documentPickerFor(meta.id, bundle.storage, bundle.fileShare)
}
```

`app/src/main/kotlin/dev/planetarium/sky/MainActivity.kt`

* L3-6 补 `Context` / `Intent` / `Uri` / `ActivityResultContract` 导入，L46 补 `ForegroundDocumentPickerBus`
* L98-126 补回 `openDocumentLauncher` + `createDocumentLauncher`（结果分别交回 `documentPickerBus.onOpenDocumentResult / onCreateDocumentResult`）
* L195-213 在 `DisposableEffect(securityRuntime)` 里绑定三个 launcher，`onDispose` 里逐个置 `null`

> 未恢复 `audioPlayerFor()`：`PluginContext.audio` 是 `@Deferred("D-04")`，
> 恢复它会连带启用尚未完工的插件音频播放，按 `AGENTS.md` 第 6 条不擅自启用。

### 2.2 插件侧：不再用「一次性快照」当开关

`plugins/plugin-vocab/.../ui/ApkgImportSection.kt` L54-80

* 删掉 `val available = service.context.documents.available` 与 `enabled = available && !picking`
* 按钮恒可点；点了之后由 `pickAndInspectApkg()` 返回原因（宿主没就绪 / 取消 / 太大 / 解析失败）

`plugins/plugin-vocab/.../ui/ImportExportScreens.kt`

* L151「从文件读取」、L235「从 JSON 文件恢复」、L246「从 zip 备份恢复」去掉 `&& documentsAvailable`
* 删除两条「当前宿主未开放文件选择能力…」的灰色提示（它们会在首帧误报）
* L351-354「保存到…」「分享」不再被 `if (documentsAvailable)` 隐藏

`plugins/plugin-vocab/.../ui/NoteEditScreen.kt` L151 / L161：同样去掉 `documents.available` 门禁与提示

### 2.3 文案改成「就绪/未就绪」而不是「未开放能力」

* `ApkgImportOps.kt`：`系统文件选择器暂未就绪，请稍后重试`
* `FileImportOps.kt`：`系统文件选择器暂未就绪，请改用粘贴导入` / `…，请稍后重试`
* `ImportExportOps.kt`：`系统保存对话框暂未就绪，请稍后重试` / `系统分享面板暂未就绪，请稍后重试`

原来那句 `（PluginContext.documents）` 是内部术语，按 `AGENTS.md` 第 8 条改成平实中文。

## 3. 顺带确认：之前那次 trim 修复对这个流程是必要的

`PluginManager.onTrimMemory`（L684-720）在 `level == 20`（`TRIM_MEMORY_UI_HIDDEN`）时
**只停用非当前路由的插件**（`forceAll = level == 15 || level >= 40`）。
打开系统文件选择器一定会收到 20 —— 如果按旧规则「20 及以上一律停用」，
`pluginScope` 会在 `deferred.await()` 期间被取消，导入必定失败。
现在当前路由的插件会被保留，SAF 往返不会打断导入。

## 4. 产物（21:36 构建）

| 文件 | 大小 | SHA-256 |
|---|---|---|
| `D:\workspace\debug.apk` | 61,316,910 B | `C7EB71F6F3BA907EA7C6F040EE08B9F982DEB5F9711D09874BE7433F4320A2D9` |
| `D:\workspace\release.apk` | 10,291,266 B | `88AE0BB85C1849EDAE16DC713FA94F98224B20CA12153865CED812DBABFD00D0` |

* `:app:assembleDebug :app:assembleRelease` BUILD SUCCESSFUL，971 tasks，全部门禁（含 `checkReleasePluginForbiddenApis`、`lintVitalRelease`、16KB 对齐）通过
* `apksigner verify` 两个包都 `exit 0`（debug v2 / release v3）
* 版本 `dev.planetarium.sky` / versionCode 13 / 0.8.0 / compileSdk 37 / targetSdk 37
* 包内核对：`assets/plugins/vocab/html/today/{index.html,today.css}` 在、`assets/plugins/variables/*` 在、
  dex 里能搜到 `CreateDocumentRequest` / `onCreateDocumentResult` / `documentPickerBus` / `系统文件选择器暂未就绪`，
  release 无 `m1_debug` / `leakcanary`

## 5. 遗留：单测编译红，但**不是**这次改出来的，且需要你点头才能修

`gradlew :plugins:plugin-vocab:testDebugUnitTest` 在**编译测试源码**阶段就失败，有 3 处根因：

1. `FakeDocumentPicker` 缺 `queue` / `calls` / `saved` / `shared` / `Script`。
   测试里写的是 `context.documents.queue += FakeDocumentPicker.Script.Pick(name, mime, bytes)`、
   `context.documents.calls.single().maxBytes`、`...calls.map { it.targetDir }`。
2. 由此反推出**新一版 `:plugin-api` 契约**：`pickAndImport` 多了 `maxBytes`，`targetPrefix` 改名 `targetDir`。
   这属于全局契约变更，`AGENTS.md` 红线 1 要求先获批，我没动。
3. `VocabPorts.PRONOUNCE_OUT` 缺失（当前树是旧版 `VocabPorts.kt`，HEAD 里才有这个 `sky.audio.play.v1` 输出端口）。

也就是说：这套测试是按「比当前工作树更新的一代」写的，和树上 `:plugin-api` / `VocabPorts` 对不上。
要我修的话，需要你选一条：

* **A**：批准把 `DocumentPicker.pickAndImport` 升到新签名（`maxBytes` + `targetDir`），我同时改宿主侧
  `KernelDocumentPicker` 与 `ForegroundDocumentPickerBus`、补 `FakeDocumentPicker` 脚本化 API、恢复 `PRONOUNCE_OUT`；
* **B**：把 5 个 verification 测试降级回当前契约（改测试不改契约）；
* **C**：先不管，只要 APK 能用（现状）。

另外提醒：这个工作树整体仍落后于 `HEAD 5d9097d`（`git status` 里 80+ 个 M），
主票路由也停在 `isMainTicketRoute` 旧 API 上。要不要整体对齐，需要你单独给个范围。

---

# 第二轮：`文件选择失败: Missing import_document_max_bytes in assets/sys/asset-spec.toml`（22:0x）

## 这条报错说明上一轮是**成功的**

报错来自 `pickAndImport` 内部、**系统选择器已经返回之后**：

```
requestOpenDocument → 用户选中文件 → maxImportBytesProvider()
  → RuntimeAssetSpecReader.readImportDocumentMaxBytes()
  → error("Missing import_document_max_bytes in assets/sys/asset-spec.toml")
  → 插件 catch (IllegalStateException) → "文件选择失败：${e.message}"
```

也就是说：SAF 真的弹出来了、文件真的被选中了 —— 上一轮的接线修复生效了。
卡住的是**宿主的导入上限配置项缺失**，文件一个字节都还没复制。

## 根因

`build-logic/asset-spec.toml` 也被那次覆盖回退掉了：`[runtime_media_limits]` 里只剩
`import_single_max_bytes = 20971520`，没有 `import_document_max_bytes`。
而这个文件会被 `AssetPipelineEngine` 原样复制进 APK 的 `assets/sys/asset-spec.toml`，
`RuntimeAssetSpecReader` 在运行期直接读它 —— 键不在就 `error(...)`。

要点：**构建期允许缺省，运行期不允许**。
`AssetSpecAndLimits.parseTomlText`（build-logic L60）写的是
`kv["import_document_max_bytes"]?.toLongOrNull() ?: 268_435_456L`，
即缺键时默认 256 MiB；而运行期 `RuntimeAssetSpecReader` 却是硬 `error()`。两边不一致。

## 改动（两处）

**1. `build-logic/asset-spec.toml`（单一事实来源，主修复）**

```toml
[runtime_media_limits]
import_single_max_bytes = 20971520       # 20 MB (MediaStore.import 运行时导入暂定上限)
import_document_max_bytes = 268435456    # 256 MiB (DocumentPicker SAF 流式导入上限)
```

与 `_handoff/…/build-logic/asset-spec.toml` L21、`HOST_PROPOSAL_README.md` 第 11 项、
`VOCAB_PLUGIN_PLAN_v0.11.md`（256 MB `[暂定·可扩展]`）三处文档完全一致，
也与插件侧 `ApkgReader.MAX_APKG_PACKAGE_BYTES = 256 MiB` 对齐。
（这是恢复被回退的配置项，不是放宽任何检查；`build-logic` 里的校验任务一个没动。）

**2. `capabilities/media/.../KernelAssetService.kt`（让运行期不再因缺键而炸）**

* 新增 `const val DEFAULT_IMPORT_DOCUMENT_MAX_BYTES = 268_435_456L`，注释写明与 build-logic 缺省值同源
* `readImportDocumentMaxBytes()` 缺键时改为 `Log.w("Kernel.AssetSpec", …)` + 回退该默认值，不再 `error(...)`

这样即使将来 `asset-spec.toml` 又被回退，最坏也只是 logcat 里一条 WARN，
而不是「选完文件弹一句看不懂的英文」。

## 产物（22:12 构建）

| 文件 | 大小 | SHA-256 |
|---|---|---|
| `D:\workspace\debug.apk` | 61,316,910 B | `7FBC1C1FF86A3FD2FB83A684622C33CF1EFC5ABB31127F3AAB0D2A307C3EE0E4` |
| `D:\workspace\release.apk` | 10,291,318 B | `788A6CB6F5E2D2B0D87963CA205C606AA9EB4BA08FE6487CFEFE1DE37AFC51EF` |

* `:app:assembleDebug :app:assembleRelease` BUILD SUCCESSFUL（966 tasks，44 executed）
* 直接从两个 APK 里解出 `assets/sys/asset-spec.toml` 核对：
  `import_document_max_bytes = 268435456    # 256 MiB (DocumentPicker SAF 流式导入上限)` ✅
* dex 里能搜到新回退文案 `falling back to the build-time default` ✅
* `apksigner verify` 均 exit 0

---

# 第三轮：`导入完成：新增 0，失败 2949`（22:2x）

## 不是字段对应的问题，是 SQLite 建表语句解析的硬编码假设

你问「是不是写了什么硬编码」——**是**，而且只有一个，但它让整条导入链路静默失效：

`compat/SqliteReader.kt` 的 `parseTableDef()` 直接按逗号切 `CREATE TABLE (...)` 的列定义，
**假设建表语句里没有注释**。而真实 Anki 导出的 `notes` / `cards` 建表语句每列后面都带 `/* 0 */` 这类块注释：

```
id              integer primary key,   /* 0 */
guid            text not null,         /* 1 */
flds            text not null,         /* 6 */
```

于是列名被解析成一串 `/*`：

| | 解析出的列名 |
|---|---|
| 修复前 | `id, /*, /*, /*, /*, /*, /*, /*, /*, /*, /*` |
| 修复后 | `id, guid, mid, mod, usn, tags, flds, sfld, csum, flags, data` |

`indexOf("flds") == -1` → `row.text("flds")` 恒为 `null` → 每条笔记的 `fields` 是 `[""]` →
`prepareDraft()` 的单词为空、连「拿第一个非空字段兜底」也救不回来 → 每条笔记都报
「没有可作为单词的内容」。**2949 条全灭，新增 0**，完全对得上截图。

`cards` 表同理（`nid` / `did` 全丢）→ 卡片数 0、拿不到牌组归属、学习进度和媒体都无从谈起。
`col` / `revlog` / `graves` 没有这些注释，所以 `col`（版本、models、decks）和笔记总数仍能读出来——
这也解释了为什么摘要页看起来正常、只有导入全失败。

为什么之前测不出来：仓库里的 `latest-sample.apkg` / `legacy-sample.apkg` 是**我们自己生成的**，
建表语句干净无注释，纯 JVM 单测一直绿；真实 Anki 包第一次进来就露馅。

## 改动（4 处）

1. **`compat/SqliteReader.kt`** — 新增 `stripSqlComments()`：解析 DDL 前剔除块注释与行注释，
   引号内的内容（`'...'` / `"..."` / `` `...` `` / `[...]`，含双写转义）原样保留。
   `parseTableDef()` 改为在剔除注释后的文本上切分。
2. **`compat/SqliteReader.kt`** — `Row.get()` 增加列名大小写不敏感回退（防另一种硬编码假设）。
3. **`compat/ApkgReader.kt`** — 读包时做结构自检：`notes` 缺 `flds`/`mid`、`cards` 缺 `nid`/`did`
   就直接抛「表结构无法识别（建表语句可能带注释或特殊语法）」，不再让这种错误变成 2949 条静默失败。
4. **`core/ApkgImportOps.kt`** — `ApkgFieldMapping.guess()` 的读音关键词补 `假名 / かな / カナ / 注音 / zhuyin`
   （日文牌组常见字段名，之前只认 `kana`）。
5. **新增 `src/test/.../compat/SqliteReaderDdlTest.kt`** — 4 个用例钉住「注释不影响列名」，
   另外覆盖引号列名、行注释、字符串里出现 `--` 的情况。

## 用你那份 39 MB 的牌组实测过（不是推测）

我没有真机，但 `SqliteReader` 是纯 JVM 的：把打过补丁的 `SqliteReader.kt` 单独编译成 jar，
喂给你那份 `01_原书序_词性五十音.apkg` 里的 `collection.anki2`：

```
encoding=UTF-8 pageSize=4096
tables=[col, notes, cards, revlog, graves]
notes cols=[id, guid, mid, mod, usn, tags, flds, sfld, csum, flags, data]
cards cols=[id, nid, did, ord, mod, usn, type, queue, due, ivl, factor, reps, lapses, left, odue, odid, flags, data]
notes count=2949
mid=518230389 guid=ym.FRWPlcT
flds length=350 fields=16
first 3 fields lengths=[1, 2, 1]
cards count=2949
card nid=1795566552251 did=1840107556 type=0
```

同一份包的事实（Python + sqlite3 交叉核对）：`notes 2949 / cards 2949 / revlog 0`（全是新卡）、
媒体 **3030 个 mp3**、每条笔记的「单词音频」字段是 `[sound:w_xxxx.mp3]`。
笔记类型「日语词汇·原书序词卡_v2」16 个字段：`汉字, 假名, 声调, 声调HTML, 标记, 词性, 五十音行, 释义,
本书同字词, 音变示范, 例句, 例句翻译, 单词音频, 例句音频, 页码, 待查`。

补丁后的字段猜测正好对上：**单词=汉字、读音=假名、释义=释义、例句=例句**，
其余（声调/词性/五十音行/本书同字词/页码…）会拼进备注；不想要的字段在「字段对应」里设成「忽略」即可。

回归测试也在独立 JVM 里跑通了：`OK (4 tests)`。

## 产物（22:37 构建）

| 文件 | 大小 | SHA-256 |
|---|---|---|
| `D:\workspace\debug.apk` | 61,316,910 B | `29C5D38D5491A9B4B27638B2AEC4F777521E7F676BCF76A1386E1B7692C00B59` |
| `D:\workspace\release.apk` | 10,291,320 B | `1C93D9C5303C2259B643A7A0490A2F3B44653B35BA869E4D194EC870A8FC649E` |

`assembleDebug` / `assembleRelease` BUILD SUCCESSFUL；两个包 dex 里都能搜到
`建表语句可能带注释或特殊语法`（自检文案），`apksigner verify` 均 exit 0。

## 预计这次的结果

摘要页会变成：词条 **2949**、卡片 **2949（有进度 0）**、复习记录 0、媒体 **3030**；
导入完成后：**新增 2949，失败 0**，发音约 2900+ 个（每条词条只取第一个 `[sound:]`），
图片 0（这份包没有 `<img>`）。

---

# 第四轮：主票面板空白 + 字段映射硬编码（22:4x）

## 4.1 主票面板为什么是一块空的深蓝色

那块蓝底不是「没有内容」，而是 `MainTicketPanel` 自己的背景（`Color(0xD91A2434)`，85% 不透明，
所以能透出一点底层星空网格与 Albireo 标注）。插件内容一层都没画上去。

链路：主票面是 `HtmlContent(HtmlMode.Live)` → 池里的**唯一**实时 WebView。而
`MainActivity.onTrimMemory` 里写的是

```kotlin
if (level >= TRIM_MEMORY_UI_HIDDEN || level >= TRIM_MEMORY_BACKGROUND) {
    SkyKernelBootstrap.securityRuntimeOrNull()?.mediaRuntime?.onTrimMemory()
}
```

`TRIM_MEMORY_UI_HIDDEN = 20` 只是「进程 UI 不可见」——**打开系统文件选择器就一定会收到这一档**。
于是：选文件 → 宿主被盖住 → 20 → `mediaRuntime.onTrimMemory()` → `releaseAllOnMemoryPressure()`
→ 实时 WebView 被 `destroy()`。回到前台后，`AndroidView` 的 `factory` 不会重跑，
池里也没有任何东西会通知 Compose，面板就永远停在「一块蓝」。

### 改动

1. **阈值改成真正的内存压力**（两处，之前是 `>= 10` 和 `>= 20`）：
   * `app/.../MainActivity.kt`：只有 `15`（RUNNING_CRITICAL）与 `40/60/80` 才释放媒体；
     `purgeTransientCaches` 仍按 UI_HIDDEN 触发（那只是清缓存，不影响票面）。
   * `app/.../kernel/SkyKernelBootstrap.kt`：`if (level == 15 || level >= 40)`。
2. **WebView 池加「代号」自愈**：`PluginWebViewPool.liveGeneration` 是 Compose 状态，
   *只有* `releaseAllOnMemoryPressure()` 真正销毁实时实例时才 +1。
   `SandboxedLiveWebBox` 把它读进组合里，并 `key(...)` 包住 `remember` +
   `DisposableEffect` + `AndroidView`：代号一变就重建一张新票面；
   参数（`{{param}}` 数据）变化时也会重建（`{{param}}` 是在 `shouldInterceptRequest` 里注入的，不能只 reload）。
   之前那种「`AndroidView` 只跑一次 factory、`onDispose` 却把 view 销毁」的组合被彻底去掉。
3. **可诊断**：`shouldInterceptRequest` 现在会打 WARN——
   * `Missing plugin asset 'plugins/vocab/html/today/index.html' (plugin=vocab)`
   * `Blocked non-plugin WebView request: <url> (plugin=vocab)`

   下次再出现空白，`adb logcat -s Kernel.WebView` 就能立刻区分「资源没找到」「被隔离策略拦了」还是「根本没请求」。

## 4.2 字段映射：从「关键词 + 按位置硬套」改成「按内容自适应」

老逻辑：关键词匹配 → 匹配不到就把「第 1 个未用字段」当单词、「第 2 个」当释义。
于是「汉字根节点 / 摘要统计 / 索引HTML / 音变示范摘要 / 音频集合」这种索引卡，
释义被强行填成 `本书收录 42 词 · 12 个读音`，而真正的主体 `索引HTML` 没有任何去处。

新逻辑（`ApkgImportOps.kt`）：
摘要阶段每类笔记取前 12 条做**字段画像**（`ApkgFieldStats`：填充率、平均长度、最大长度、
假名/汉字/数字占比、含 HTML 的样本数、唯一值个数），然后：

| 角色 | 依据 |
|---|---|
| 读音 | 假名占比 ≥ 60%、长度 1–16、填充率 ≥ 50% |
| 单词 | 填充率 ≥ 80%、长度 1–24、假名 < 50%、**每条都不同**、不像统计行 → 取最短 |
| 释义 | 填充率 ≥ 50%、长度 2–120、汉字占比 ≥ 15%、不是 HTML 主体、不像统计行 → 取最长 |
| 例句 | 填充率 ≥ 50%、长度 16–200、最大长度 ≥ 24、不是 HTML 主体 |
| 备注 | 填充率 ≥ 30%，且（平均长度 ≥ 120 或大部分带 HTML 且 ≥ 60）→ 取最长 |
| 其余 | 保持「忽略」（仍会以「字段名：内容」附进备注，不丢数据） |

「统计行」判定：长度 ≤ 40 且数字占比 > 4%（`本书收录 42 词 · 12 个读音`、`p0001.png` 都落在这里）。

### 两份真实牌组的实测（用同一套规则在 Python 里跑前 12 条样本）

`02_汉字优先索引.apkg`（索引卡 863 条）

| 字段 | 修复前 | 修复后 |
|---|---|---|
| 汉字根节点 | 单词 | **单词** |
| 摘要统计（`本书收录 42 词…`） | **释义** ❌ | 忽略 ✔ |
| 索引HTML（911 字） | 忽略 | **备注** ✔ |
| 音变示范摘要 / 音频集合 | 忽略 | 忽略 |

`01_原书序_词性五十音.apkg`（词卡 2949 条）：单词=汉字、读音=假名、释义=释义、例句=例句，
`声调HTML` 不再被塞进备注（改为忽略）。

### 顺带的两处保护

* 备注总长上限 **4000 字**、单个附加字段 **1000 字**（索引卡主体可能几万字 HTML）。
* `ApkgFieldMapping.guess()` 保留「只有字段名、没有画像」时的旧兜底，行为向后兼容。

## 4.3 产物（22:47）

| 文件 | 大小 | SHA-256 |
|---|---|---|
| `D:\workspace\debug.apk` | 61,316,910 B | `7C256F80355867C00FA5A1FA502131AE8E1D0D4921E65F480CAA0F8CB6D45679` |
| `D:\workspace\release.apk` | 10,307,708 B | `DC2C152590C0D86D0BF5D7C4838E396B20B73CC2D7808E3AB4322BE86C89B5CA` |

`assembleDebug` / `assembleRelease` BUILD SUCCESSFUL；两条新 WARN 文案都在两个包的 dex 里；
`apksigner verify` 均 exit 0。

## 4.4 卡片渲染方向：见 `CARD_RENDER_SANDBOX_PROPOSAL.md`

按「受控沙盒 + 有限 JS→宿主动作通道」写了契约提案（`HtmlSource.Inline` + `HtmlActionSpec`
+ 卡片专用 CSP + `kira://` 动作白名单，不用 `addJavascriptInterface`、不给网络），
等三点确认后再动 `:plugin-api` 与 `:capabilities:media`。



