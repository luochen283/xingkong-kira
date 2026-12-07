# 词卡插件外置为 `.skypkg`：框架改动清单（待审核）

> 目标：让 `plugin-vocab` 不再编进 APK，改成「构建一个 `.skypkg` → 应用内导入 → 重启生效」，
> 改插件不用重出这两个 61 MB / 10 MB 的包。本文只列**要动哪些框架代码、为什么、风险**，等你批准后再实施。

## 0. 现状盘点（已核对代码，不是推测）

| 事实 | 位置 |
|---|---|
| `plugin-vocab` 是 Gradle 子模块，随 APK 编译 | `settings.gradle.kts` 的 `include(":plugins:${dir.name}")` |
| 外部插件加载器**已存在**（`.skypkg` → 校验 → `DexClassLoader` → `PluginIndexEntry`） | `plugin-loader/src/main/kotlin/.../ExternalPluginSource.kt`、`SkypkgVerifier.kt`、`SkypkgManifest.kt` |
| 但**当前工作树里没有接线**：`MainActivity` 只用了 `PluginIndex.entries + DebugPluginEntries…`，没有 `+ externalPluginEntries(applicationContext)` | `app/src/main/kotlin/.../MainActivity.kt:171-176`（对比 HEAD 版本） |
| 没有任何 Gradle 任务能产出 `.skypkg`（`grep skypkg *.kts` 无结果） | 全仓库 |
| 外部插件**拿不到自己的静态资源**：`KernelAssetService` 只会 `appContext.assets.open(...)`（APK 内 `assets/plugins/<id>/`） | `capabilities/media/.../KernelAssetService.kt:60-68` |
| 外部插件的 UI 注册路径本身是通的：`registerScreen(route) { @Composable … }` 由插件在 `register()` 里注册，宿主按 route 取回 Composable | `plugin-api/.../Plugin.kt:69`、`kernel/.../PluginManager.kt:790,943` |
| 插件代码/资源隔离靠「插件只管 `:plugin-api`」+ 字节码扫描；外部包是**可执行代码**，只能靠签名 + TOFU | `build-logic/.../CheckPluginForbiddenApisTask.kt`、`SkypkgVerifier` |

结论：**加载器有一半，打包与资源两处是断的**，`MainActivity` 的接线也丢了。

## 1. 框架改动清单

### A. 打包（新能力，必须新增）

| 文件 | 改动 | 理由 | 风险 |
|---|---|---|---|
| `build-logic/.../tasks/PackageSkypkgTask.kt`（新增） | 把 `classes.dex`（由 D8 从该插件 module 的 class 输出生成）+ `manifest.json` + `assets/`（走现有 `ProcessPluginAssetsTask` 的产物）+ `sha256sums` 打成一个 zip，再按 `.skypkg` 约定签名 | 现在没有打包入口，手工打 zip 不可复现、还会漏 sha256/签名，等于把风险留给用户 | 中：D8 需要把 `:plugin-api` 作为 `--classpath`（不打进 dex），否则类重复 |
| `build-logic/.../KernelPluginConventionPlugin.kt` | 注册 `packageSkypkg` 任务；`kernelPlugin { skypkg { signer = …; includeAssets = true } }` | 让插件 module 一条命令出包 | 低 |
| `build-logic/.../GeneratePluginManifestTask.kt` | 复用现有 manifest 生成，补 `entryClass` / `apiVersion` / `dataVersion` / `permissions` / `sha256sums` 到 `.skypkg` 的 `manifest.json` | `.skypkg` 与内置插件用同一份元数据，避免两套真值 | 低 |
| `tools/skypkg-signer`（或 `scripts/`） | 生成/复用开发签名密钥；签名格式与 `SkypkgVerifier` 期望一致 | 没有证书就没法导入 | 低（私钥不入库） |

### B. 资源根（必须新增，否则外部插件的 HTML/CSS/图片全部读不到）

| 文件 | 改动 | 理由 | 风险 |
|---|---|---|---|
| `plugin-loader/.../ExternalPluginSource.kt` | 校验通过后把包内 `assets/` 解到 `filesDir/plugins-external/<id>/assets/`（`AtomicFileIo` 原子写、条目白名单、单文件/总量上限、拒绝 `..`、解完做 canonical 校验） | 外部插件的资源必须落在宿主可读、插件不可写的位置 | 中：解包 = 攻击面（zip 炸弹/路径穿越），必须复用 `BoundedIo` 与现有配额 |
| `kernel/.../PluginCapabilityProvider.kt` | `assetsFor(meta)` / `rawAssetsFor(meta)` 增加「先查外部根，再回落 APK」的分支（不改接口签名，只改实现） | 让同一份 `PluginAssets` 引用在两种来源下都能解析 | 低 |
| `capabilities/media/.../KernelAssetService.kt` | 抽出 `AssetRoot`：`ApkAssets` / `DirectoryRoot`；所有 `open()` 走它，并保持「只允许本插件命名空间」 | 唯一改动点，避免在 6 个调用方各写一份 | 中：必须保证 `DirectoryRoot` 也做 canonical + 前缀校验 |
| `capabilities/media/.../PluginWebViewSandboxAndPool.kt` | `shouldInterceptRequest` 用同一个 `AssetRoot` 解析；URL 命名空间仍是 `/assets/plugins/<id>/…` | 卡面/今日票面都走这条链路，不改 URL 语义插件就零改动 | 中：隔离策略必须仍是「严格前缀 + 403」，不能因为换了实现放宽 |

### C. 接线与索引（小改）

| 文件 | 改动 | 理由 |
|---|---|---|
| `app/.../MainActivity.kt` | `entries = PluginIndex.entries + DebugPluginEntries… + externalPluginEntries(applicationContext)` | 现在外部包根本不会出现在索引里 |
| `settings.gradle.kts` | 去掉 `:plugins:plugin-vocab` | 不再随 APK 编译 |
| `app/build.gradle.kts` | 去掉对 `:plugins:plugin-vocab` 的依赖（若存在） | 同上 |
| `GeneratePluginIndexTask` | 无需改，自动只索引剩下的 `:plugins:*` | — |
| `plugins-external/plugin-vocab/`（新目录，独立 Gradle build） | 复用同一套 `mk.plugin` 约定，产出 `.skypkg`；`--project-dir` 独立构建 | 改插件只跑这一条命令 |
| `scripts/build-skypkg.ps1` + `adb push` 说明 | 开发循环：`build-skypkg` → 推到 `Android/data/<pkg>/files/plugin-staging/`（或应用内导入）→ 重启 | 现在全靠 APK 安装 |

### D. 数据连续性（必须显式保证，否则用户丢词书）

* 外部包 id 仍是 `vocab`、`dataVersion` 不变 → 数据目录还是 `plugins/vocab/…`，**卸载内置插件不会删数据**。
* 需要确认：`PluginManager` 的「卸载插件」路径会调 `wipePluginData`，而「移除内置索引项」不会。方案里会加一条**验收用例**：
  内置版有数据 → 换成外部包 → 词书/复习记录/发音全在。
* 迁移方向只能是 `dataVersion` 升不降（`SkypkgVerifier` 已有降级拒绝逻辑）。

### E. 我不打算改的（避免踩红线）

* 不改 `plugin-api` 的 `PluginIndexEntry` 结构（外部资源根由宿主侧按 `meta.id` 查，插件完全无感）。
* 不放宽 `checkDebugPluginForbiddenApis` 等任何门禁。
* 不改 `plugin-loader` 的签名/TOFU 模型；**不提供「跳过签名」开关**（要快就换开发证书，不是关校验）。

## 2. 分期与验收

| 期 | 内容 | 验收 |
|---|---|---|
| P1 | `packageSkypkg` + 签名 + `MainActivity` 接线 | 能产出一个可导入的 `.skypkg`；导入后重启，`vocab` 出现在插件列表 |
| P2 | 外部资源根（解包 + `AssetRoot` + 拦截器） | 外部版「今日票面」HTML/CSS 正常渲染；跨插件 URL 仍 403 |
| P3 | 从 `settings.gradle.kts` 移除内置模块 + 数据连续性用例 | 卸载内置、导入外部包后，词书/进度/发音都在 |
| P4 | 开发循环脚本 + 文档 | `scripts/build-skypkg.ps1` 一条命令出包；`adb` 推送后重启即生效 |

## 3. 需要你确认

1. **外部包怎么进场**：只走「应用内导入（SAF 选 `.skypkg`）」，还是也允许 `adb push` 到 staging 目录（更快，但等于绕过 UI 的导入确认）？
2. **签名**：用一套「开发证书」（仓库里只放公钥指纹）可以吗？我建议 `dev_trust` 首次导入时明示指纹，之后锁定。
3. **是否接受 P3 的窗口期**：移除内置模块后，如果外部包首次导入失败，用户会暂时**没有**词卡插件（数据还在）。要不要保留一个「内置兜底版本」到外部包验通为止？

---

## 4. P1 已落地（2026-12-07）：脚本先出包，验证结构

新增 `scripts/build-skypkg.ps1`（不碰 Gradle 构建图，风险最低）：

```
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\build-skypkg.ps1 -Variant release
```

流程：`compileReleaseKotlin`/`processReleasePluginAssets` → class 目录压 jar → `d8 --release
--min-api 28 --lib android.jar --classpath plugin-api.jar` → 生成 `manifest.json`（含每个资源的
sha256）→ 打包 `manifest.json + classes.dex + assets/plugins/vocab/**`。

**实测产物**：`D:\workspace\skypkg-out\vocab-0.8.0-release.skypkg`，730,175 B，
`sha256 071fd1c9…005367`。按 `SkypkgVerifier` 的规则逐条核对：

| 检查 | 结果 |
|---|---|
| 条目数 / 安全路径 / 重复条目 | 5 条，全部安全，无重复 |
| 压缩比 ≤ 100×、总解压 ≤ 128 MB | 最大 4.0×，总计 1.98 MB |
| 无 `res/`、无 `AndroidManifest.xml`、无 `.so` | 通过 |
| `manifest.json` 唯一且 ≤ 16 KB | 981 B |
| `classes.dex` 存在、dex 039 | 1,965,060 B |
| `sha256sums` 与内容一致 | 3/3 一致 |
| dex 里**没有**宿主命名空间的定义 | 1441 个类定义，`dev/planetarium/sky/{pluginapi,kernel,capabilities,pluginloader}` 零定义 |
| 入口类存在 | `Ldev/planetarium/sky/plugin/vocab/VocabPlugin;` ✔ |

## 5. 三个必须先解决的发现（比打包本身更关键）

### 5.1 `SkypkgVerifier` **不验签**

`SkypkgVerifier.verifyFile` 只做：zip 结构、路径安全、压缩比、`manifest.json` 字段、
**自报的 `sha256sums`**（在同一份包里，可被同时改写）、dex 命名空间。
`signerSha256` 只被校验「是不是 64 位十六进制」，**从未与任何东西比对**。

后果：任何人可以伪造一个 `id=vocab` 的包，用户导入后即获得 `PluginContext` 的全部能力。
「dev_trust」实际上只是「用户点了一次导入」。

建议（新增，不是放宽）：
* `.skypkg` 增加 `signature.bin`：对「按路径排序的 条目名+sha256」做 Ed25519 签名；
* `SkypkgVerifier` 增加验签阶段；公钥指纹首次导入时展示并 TOFU 锁定；
* 密钥指纹存在 installed index 里，版本升级必须同指纹（防替换攻击）。

### 5.2 `id=vocab` 目前一定被拒

`SkypkgManifestParser`：`if (id in reservedIds) return Rejected("id 与内置/已安装插件冲突")`，
而 `reservedIds` = 内置 `PluginIndex` 的 id 集合。所以**只要 vocab 还在 `settings.gradle.kts` 里，
这个包就导不进去**。

两条路：
* **A（干净）**：先执行 P3 摘掉内置模块，再导入外部包；
* **B（过渡）**：先用 `id = "vocab2"` 打一个并行验证包，验通后再切回 `vocab`（数据不共享，只能验证渲染/交互）。

### 5.3 上一轮我的说法要修正

`SkyApplication` 其实**已经**接了 `externalPluginEntries(this)`；漏的是 `MainActivity` 里那份列表
（`PluginIndex.entries + DebugPluginEntries…`）。因为 `initializeWithContext` 会复用已建好的
manager，正常启动不受影响；但**安全模式切换会 forceRecreate，重建时外部插件就消失了**。
P1 收尾时统一成同一个 helper 即可。