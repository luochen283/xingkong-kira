# Task-2 词卡插件 .apkg 崩溃修复报告（Drive 留档版）

> 状态：根因分析完成；补丁已实施（工具返回 success）但**编译验证未完成**（沙盒 E2B 实例在首次 Gradle 构建期间失联）。
> 本文档是沙盒失联期间的完整留档：含精确补丁块、构建方案、未验证声明清单。沙盒恢复后应同步回 `/home/user/src/sky-app/docs/` 并完成构建验证。
> 生成日期：2026-12-06。工作树：`/home/user/src/sky-app`（487/487 文件，blob-sha1 全部验证过；3 个 M 文件为工作副本）。
> 可机读补丁：同目录 `apply_task2_patches.py`（16 处精确替换，幂等，含 CRLF 兼容）；本地构建指引：`TASK2_LOCAL_BUILD_README.md`。

---

## 一、崩溃根因（复杂 .apkg 导入弹回主界面）

### 1.1 系统性根因（主因）

词卡 UI 统一异常护栏 `guarded()`（`plugins/plugin-vocab/src/main/kotlin/dev/planetarium/sky/plugin/vocab/ui/VocabUi.kt` L42）只捕获 `VocabException` / `IllegalArgumentException` / `IllegalStateException`。任何其他异常（解析器越界、SQL 运行时异常如 SQLiteFull/DiskIO、NPE 等）以及 **`OutOfMemoryError`**（≤64MB collection 解压、大媒体）都会穿透 Compose `scope.launch` 协程 → **杀死宿主 Activity → 重启回到主界面**。`ApkgImportSection` 的 `scope.launch { pickAndInspectApkg() }` 同样无兜底捕获。

### 1.2 插件归因链（次因）

导入 job 跑在 `context.pluginScope`（`VocabService.apkgJob`）；其中逃逸的异常由 `PluginManager.kt` L382 `Kernel.CoroutineShield`（CoroutineExceptionHandler）计入插件崩溃归因 → **60 秒内 ≥2 次 → `quarantinePlugin`** → 词卡插件 UI 被整个卸载，同样表现为弹回主界面（PLUGIN_IMPORT_PLAN.md 的 2/60s 隔离策略）。

### 1.3 取消吞掉 bug

`java.util.concurrent.CancellationException` **继承自 `IllegalStateException`**。`flushNotes`、进度批处理等处的 `catch (e: IllegalStateException)` 会把「用户点取消」误判为批次失败吞掉，导致取消语义错误。

### 1.4 进度显示缺失

- Running 面板（`ApkgImportSection`）已有 phase done/total + LinearProgressIndicator + 取消按钮，但 phase 是内部常量（`"n"`/`"p"`/`"m"`）、无百分比、无「后台继续」提示。
- **Inspecting 阶段只有「正在读取…」静态文案**，大牌组解压期长时间无反馈（卡顿观感）。

### 1.5 审计结论（防误判）

MiniJson / ProtoReader / SqliteReader / ApkgReader 的 throw 点全部是 `IllegalArgumentException`（require/throw）；`VocabException : IllegalArgumentException`（VocabService.kt:46）。因此 IAE/ISE 捕获已覆盖解析错误；真正的逃逸向量是 **OOM（Error）与非 IAE/ISE 的 RuntimeException**。AnkiTextCodec 正则存在理论 O(n²) 回溯风险但未证实触发。

---

## 二、补丁内容（16 处，与 apply_task2_patches.py 一致）

> ⚠️ 未验证声明：补丁在沙盒内经 edit_file 返回 success，但其后沙盒失联，**turn-end 快照是否收录存在不确定性**。以 `apply_task2_patches.py` 为准机读执行；本节供人工核对。

### 2.1 `core/ApkgImportOps.kt`（9 处）

**(a) Inspecting 加 detail：**
```kotlin
// old:
data class Inspecting(val fileName: String) : ApkgJobState
// new:
data class Inspecting(val fileName: String, val detail: String = "") : ApkgJobState
```

**(b) inspectApkg：子进度 + 条目回调（节流）：**
```kotlin
// old 开头:
apkgState.value = ApkgJobState.Inspecting(document.displayName)
try {
    val pkg = withContext(Dispatchers.IO) {
        val stream = context.storage.openReadStream(document.relativePath, document.inCache)
            ?: throw VocabException("导入的文件已不存在，请重新选择")
        stream.use { ApkgReader.readPackage(it) }
    }
    val inspection = withContext(Dispatchers.Default) { summarizeApkg(document, pkg) }
// new:
apkgState.value = ApkgJobState.Inspecting(document.displayName, "正在解压并解析牌组数据…")
try {
    val pkg = withContext(Dispatchers.IO) {
        val stream = context.storage.openReadStream(document.relativePath, document.inCache)
            ?: throw VocabException("导入的文件已不存在，请重新选择")
        stream.use { input ->
            var seen = 0
            ApkgReader.readPackage(input) { entryName ->
                seen++
                // 大包可能有上万条媒体条目：只在关键条目或每 100 条时更新一次，避免刷爆重组。
                if (seen <= 5 || seen % 100 == 0 || entryName.startsWith("collection") || entryName == "media" || entryName == "meta") {
                    apkgState.value = ApkgJobState.Inspecting(
                        document.displayName,
                        "正在解压并解析牌组数据…（已扫描 $seen 个条目：$entryName）",
                    )
                }
            }
        }
    }
    apkgState.value = ApkgJobState.Inspecting(document.displayName, "正在分析笔记类型、牌组与媒体…")
    val inspection = withContext(Dispatchers.Default) { summarizeApkg(document, pkg) }
```

**(c) inspectApkg 尾部捕获扩宽（保留原 IAE/ISE，追加 OOM + Exception 兜底）：**
```kotlin
// 在原 catch(e: CancellationException) / IAE / ISE 之后追加:
    } catch (e: OutOfMemoryError) {
        // 复杂 / 巨大的牌组包在解析期把内存打满：转成可读错误，绝不能放任其炸掉宿主进程（弹回主界面）。
        discardApkgDocument(document)
        apkgState.value = ApkgJobState.Idle
        return "内存不足：这个牌组文件的解压内容或媒体过多，超出了当前可用内存。请先关闭其他插件页面后重试，或改用拆分后的小牌组。"
    } catch (e: Exception) {
        // 兜底：解析器或宿主文件层抛出的任何非预期异常都不能穿透到 UI 协程（会直接杀死宿主 Activity）。
        discardApkgDocument(document)
        apkgState.value = ApkgJobState.Idle
        return "读取文件失败（${e.javaClass.simpleName}）：${e.message ?: "未知错误"}"
    }
```

**(d) startApkgImport job 捕获扩宽（原 IAE/ISE 之后追加）：**
```kotlin
        } catch (e: OutOfMemoryError) {
            // 内存打满不能穿透 CoroutineExceptionHandler（会被计入插件崩溃归因，两次即隔离、踢回主界面）。
            apkgState.value = ApkgJobState.Failed("导入失败：内存不足。已写入的词条保留（按 guid 去重）；请重试时关闭「导入发音与图片」或改用拆分后的小牌组。")
        } catch (e: Exception) {
            apkgState.value = ApkgJobState.Failed("导入失败（${e.javaClass.simpleName}）：${e.message ?: "未知错误"}；已写入的词条保留，重新导入会按 guid 去重")
        } finally {
```

**(e) flushNotes 批次捕获（修复取消吞掉）：**
```kotlin
// old:
        } catch (e: VocabException) { failed += batch.size; err("笔记 ${batch.first().id} 起的一批导入失败：${e.message}")
        } catch (e: IllegalArgumentException) { ... "数据格式错误" ... }
        } catch (e: IllegalStateException) { ... "写入失败" ... }
// new:
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 一批失败不中断整体：记录后继续下一批（与计划 7.2 第 7 条一致）。注意 CancellationException
            // 继承自 IllegalStateException，必须先放行，否则「取消导入」会被当成批次失败吞掉。
            failed += batch.size
            err("笔记 ${batch.first().id} 起的一批导入失败（${e.javaClass.simpleName}）：${e.message ?: "未知错误"}")
        }
```

**(f) 学习进度批捕获同款修复：**
```kotlin
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                err("学习进度一批导入失败（${e.javaClass.simpleName}）：${e.message ?: "未知错误"}")
            }
```

**(g) 学习进度段加阶段回调：** 在 `if (options.importProgress && localNoteId.isNotEmpty()) {` 后加 `onProgress(ApkgProgress("扫描卡片", 0, 0))`；在 `if (wanted.isNotEmpty()) {` 后、`for (log in pkg.revlog()) {` 前加 `onProgress(ApkgProgress("扫描复习记录", 0, 0))`。

**(h) 媒体段逐条容错 + 整段兜底：** streamMedia 回调体包 `try { …原逻辑… } catch (CancellationException) { throw } catch (Exception) { mediaSkipped++; err(...) }`，外层再包 `try { streamMedia(...) } catch (CancellationException) { throw } catch (Exception) { err("媒体导入中断…；已导入的发音 / 图片保留") }`。

**(i) 词条段起始进度：** `val batch = ArrayList<ApkgNote>(APKG_BATCH)` 之后加 `onProgress(ApkgProgress(PHASE_NOTES, 0, totalNotes))`。

### 2.2 `ui/VocabUi.kt`（guarded 根因修复，覆盖全部词卡页面）

```kotlin
// 在原 catch(e: IllegalStateException) 之后追加两个分支（CancellationException 先放行已有）:
    } catch (e: OutOfMemoryError) {
        // 内存打满转成可展示文案；放任上抛会直接杀死宿主 Activity（表现为“弹回主界面”）。
        onError("内存不足：请关闭其他页面后重试，或改用更小的数据")
        null
    } catch (e: Exception) {
        // 兜底：非预期异常（解析器越界、SQL 运行时异常等）同样只提示、不掀翻宿主。
        context.logger.w("词卡学习：${e.javaClass.simpleName}: ${e.message}")
        onError("操作失败（${e.javaClass.simpleName}）：${e.message ?: "未知错误"}")
        null
    }
```

### 2.3 `ui/ApkgImportSection.kt`（前端进度 + 安全 launch，4 处 + 4 个防御性 import）

**(a) 选择按钮 launch 加护栏：**
```kotlin
scope.launch {
    try {
        error = service.pickAndInspectApkg()
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: OutOfMemoryError) {
        error = "内存不足：文件过大或结构过于复杂，请关闭其他页面后重试"
    } catch (e: Exception) {
        // 兜底：任何非预期异常都不能穿透到 Compose 协程（会直接杀死宿主 Activity，表现为“弹回主界面”）。
        error = "读取失败（${e.javaClass.simpleName}）：${e.message ?: "未知错误"}"
    } finally {
        picking = false
    }
}
```

**(b) 丢弃按钮走 guarded：** `onDiscard = { scope.launch { service.guarded({ error = it }) { discardApkg() } } },`

**(c) Inspecting 显示明细：** `is ApkgJobState.Inspecting -> Loading("正在读取 ${s.fileName}…${if (s.detail.isNotBlank()) "\n${s.detail}" else ""}")`

**(d) Running 面板加百分比与后台提示：**
```kotlin
is ApkgJobState.Running -> {
    val p = s.progress
    val percent = if (p.total > 0) (p.done * 100 / p.total) else null
    Text(
        if (p.total > 0) "${p.phase} ${p.done} / ${p.total}（$percent%）" else "${p.phase}…",
        style = MaterialTheme.typography.titleSmall,
    )
    LinearProgressIndicator(
        progress = { if (p.total > 0) p.done.toFloat() / p.total.toFloat() else 0f },
        modifier = Modifier.fillMaxWidth(),
    )
    Hint("导入在后台继续，离开此页面不会中断；大型牌组的词条、学习进度与媒体分阶段导入，可随时取消。")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { service.cancelApkgImport() }) { Text("取消导入") }
    }
}
```

**防御性 import（已存在则跳过）：** `androidx.compose.foundation.layout.Arrangement` / `.Row` / `androidx.compose.material3.MaterialTheme` / `androidx.compose.ui.unit.dp`。

### 2.4 `compat/ApkgReader.kt`（观测回调，不改现有测试签名）

```kotlin
// old 签名:
fun readPackage(input: InputStream, maxCollectionBytes: Long = MAX_COLLECTION_BYTES): ApkgPackage
// new 签名（@param onEntry 每读到一个 zip 条目回调一次条目名）:
fun readPackage(input: InputStream, maxCollectionBytes: Long = MAX_COLLECTION_BYTES, onEntry: ((String) -> Unit)? = null): ApkgPackage
// 条目循环内 MAX_ZIP_ENTRIES 检查之后加: onEntry?.invoke(entry.name)
```

---

## 三、音频 / 多模态链路调研结论

链路完整、设计为零拷贝（计划文档里的 `audio_base64` 字段已过时，实现是 BlobRef）：

1. `.apkg [sound:xxx]` → ApkgImportOps 媒体第二遍 → `audio/<sha256>.<ext>`（AudioRefs.kt 白名单 mp3/ogg/oga/opus/m4a/mp4/aac/wav/flac/3gp/amr；MAX_AUDIO_BYTES=3MB、图片 5MB）→ `audio_ref` 字段。
2. 播放：`PipePronunciationPlayer`（VocabExtension.kt:196）→ 输出口 `pronounce_out`（VocabPorts.kt:76，协议 `sky.audio.play.v1`）→ **`PipeValue.BlobRef` 加密零堆拷贝句柄**（`blobs.mintStorageBlob`；clip/label/priority/tag）。
3. 消费端：plugin-audio `AudioPlugin.kt`（402 行）`play_in`（PORT_PLAY_IN）+ `stop_in` + `playback_started/finished`；内部 `QueuedAudioJob` 优先级队列（NORMAL/HIGH/INTERRUPT）→ WarmAudioEngineHub。
4. 「音频不可播」的导入侧成因即 2.1(h)：复杂包媒体条目单条失败曾掀翻整包导入 → audio_ref 未写入。补丁后单条跳过 + 计数 `mediaSkipped`。语音播报不经宿主主体（计划 §8）。

---

## 四、构建方案

**环境**：JDK 21；Android SDK 需 **`platforms;android-37.2`**（compileSdk=37 + compileSdkMinor=2；仓库没有纯 `platforms;android-37`）+ `build-tools;37.0.0`；`local.properties` → `sdk.dir=<SDK 路径>`。AGP 9.5.2、Kotlin 2.4.21、Gradle 9.9.2。

**gradle.properties 低内存配方（仓库现状，勿轻易改）：**
`org.gradle.jvmargs=-Xmx960m -XX:MaxMetaspaceSize=480m -XX:ReservedCodeCacheSize=192m -XX:+UseSerialGC`；`kotlin.compiler.execution.strategy=in-process`；parallel=false、workers.max=1、configuration-cache=true、vfs.watch=false。

**方案 A（首选，串行分步，不降堆）：**
```bash
cd <sky-app 根目录>
./gradlew --no-daemon :plugins:plugin-vocab:compileDebugKotlin   # 第 1 步：词卡模块链
./gradlew --no-daemon :app:compileDebugKotlin                     # 第 2 步：app 模块
./gradlew --no-daemon :app:lintVitalRelease                       # 第 3 步：发布 lint
```

**方案 B（仅当 A 再次 OOM/压死机器才启用）：** gradle.properties → `-Xmx720m -XX:MaxMetaspaceSize=384m -XX:ReservedCodeCacheSize=192m`（CodeCache 不低于 192m），仍按 A 三步串行；必要时再细分到依赖模块逐个编（plugin-api → capabilities/storage → …）。

**本地出包（debug + release）见 `TASK2_LOCAL_BUILD_README.md`。**

---

## 五、未验证声明清单（诚实声明）

1. **代码可编译** —— 补丁未经编译器验证（沙盒失联）；可能存在笔误级编译错误。
2. **补丁已落盘快照** —— edit_file 返回 success，但沙盒在 turn-end 快照窗口失联；以 apply_task2_patches.py 重打为准。
3. **单测全绿** —— 未运行。
4. **lintVitalRelease 通过** —— 未运行。
5. **AnkiTextCodec 正则 O(n²) 回溯** —— 理论风险，未构造用例证实。
6. **OOM 是实际崩溃向量之一** —— 基于代码审计推断（BAOS 全量解压 ≤64MB collection + 媒体），未在真机抓到 tombstone/日志。
7. **「音频不可播」设备端成因** —— 导入侧媒体链路已修复/加固；播放侧（WarmAudioEngineHub 实际解码）未在设备验证。
8. **沙盒内 487 文件树当前状态** —— 重建完成时验证过 487/487 sha1；沙盒失联后未复查。

## 六、恢复后执行序（沙盒侧）

1. 校验 `/home/user/src/sky-app` 树（487 路径 + 补丁 grep，缺失重打）。
2. 方案 A 三步串行构建（失败则方案 B）。
3. 单测 + 修复编译错误。
4. 把本报告拷回 `src/sky-app/docs/TASK2_VOCAB_FIX_REPORT.md` 并补上构建结果。
