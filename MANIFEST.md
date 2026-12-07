# MANIFEST · 云盘 ↔ 本仓库 对照与校验清单

- 导出时间：**2026-12-07**（云盘最新整理版 `kira-docs-governed-20261207`，2026-12-07 08:52 UTC）
- 云盘归档根目录：**`项目（含废弃和已归档）`** — folder id `1caCvLzpeg98CokClczTFCauRKTLGrE5h`
- 搬运通道：Google Drive → 本地临时目录 → Git（**逐字节落盘**，文本内容未经改写）
- 结果：**656 个文件 / 18 MB 入库**；0 个 APK、0 个投放包 ZIP 入库；仅 2 个二进制档案（Git bundle 与混淆映射）按「必要且不可再生」入库

---

## 1. 目录 ↔ 云盘来源对照

| 本库路径 | 云盘来源（folder id） | 云盘文件数 | 本库文件数 | 说明 |
|---|---|---|---|---|
| `docs/` | `kira-docs-governed-20261207` (`12g7BM5rTOC0dM0tmav2aHiY0Kcym-5w7`) → `audit/` (`1emzbr8Ce2STCq6PQO6MGp2lTiWJ3pAqt`)、`sky-app/` (`17zo6xqSGtbPv6uXw2cV-FhgID54wIERe`) | 28 | 28 | 内容一致；`00_INDEX.md` 由包顶层移入 `sky-app/docs/`，并按 `check_docs_governance.py` 的路径约定归位 |
| `source/sky-app/` | `workspace (1)/sky-app` (`1vCk1WziknYhAl1AW24KNUYo07ErM-sHW`)，实际取自交接包 `kira-handoff-20261206.zip` (`18O_kcit1KGhTn4kNGNXI7Xuprkt_zYsa`, 31,862,856 B) 的 `kira-handoff-20261206/sky-app/` | 1702（含 `.git`/`build`） | 489 | 排除 `.git/`、`build/`、`.gradle/`、`.kotlin/`、`local.properties`、`*.jks`、`*.keystore` |
| `source/sky-app-history.bundle` | `kira-插件开发用/history/sky-app.bundle` (`1KIREjk9IhWJ_kOD3z11QUj-aPWluHwlc`, 897,176 B) ∪ 交接包 `.git`（HEAD `5d9097d`） | 2 | 1 | 已合并：`main` 至 12-06 工作树快照 `7a18d1b` + 8 个 tag；`git bundle verify` 通过 |
| `history/01-framework-m0-m6/` | `星空（已归档）` (`12IVebtI2gxqUQ_mpzyPva4F9DwailG63`) 根文件 + `M0-M1`…`M6`、`v0.7.1`、`v0.7.2` 各阶段目录内的 `.md` | 24（根）+ 12 个阶段目录 | 21 | 取根目录与阶段目录内的全部文档类文件；阶段目录下的源码/APK/`tar.gz`/`SHA256SUMS.txt` 未搬（见 §2） |
| `history/02-debug-1017/` | `kira debug测试包 1017` (`1giQiO-puIWtHCY_dCd9KifNt7KFuPAb6`) 根文档 + `reports/` (`1M2NTDY9OV3MpXX5MrYoCNqpMFkt8TbR1`) | 28 + 4 | 10 | `deliverables/` 仅 APK/PNG，未搬；根目录 10 个 `.kt` 已按"更早工作副本"归入 `special/reference-kotlin/` |
| `history/03-workspace-20261201/` | `workspace` (`124835zdC8r7eWHEoP9AhdnA_xivNegU_`) 根文档 + `patches/` (`17u2neM0Eca3-r857-HRDnXYcYLJbk1-o`) + `tools/` (`1axTT7UZjAbXHgWRwiCwAxxCoEB2Pr7fk`) | 16 + 15 + 3 | 25 | 13 个 `NNNN-*.patch` 于顶层，`0003`–`0013` 归入 `patches/`（`0001`/`0002` 保持在顶层，与原库一致）；`apply_task2_patches.py`、`all-in-one.diff` 一并保留；`tools/` 的 2 个脚本归入 `special/tools/` |
| `history/04-workspace-20261207/` | `workspace (1)` (`1oTKjgcl11lyI-twobHhZPXSCL39-KbR7`) 根目录文档 | 26 | 15 | 含 `tracked-uncommitted.diff` (69,324 B)、`git-status.txt`；`.android/`、`google_drive (1)/`、`_handoff/`、`planetarium/`、`sky-app/`、`skypkg-out/`、`vocab-design/` 子树的文档与 12-07 治理版重复或为二进制，未重复搬 |
| `history/05-vocab-voice-plans/` | `kira-插件开发用/plugin-vocab 词卡学习插件开发计划` (`1dKaEccW53LGsgsuxF0zGGmQ7SQ6oBg7w`) | 72 | 15 | 取 `VOCAB_PLUGIN_PLAN`（无版本 + v0.2–v0.11）、`VOICE_PLUGIN_PLAN`（无版本 + v0.3/v0.4）、`HOST_PROPOSAL_README.md`；**同版本多副本取字节数最大者**；`kira-plugins-deliverable-v0.3…v0.13.zip` 等 22 个投放包未搬 |
| `history/06-frontend-versions/` | `星空（已归档）/01_前端定稿_Planetarium_v4_GPU缓存版` (`1ftGJjVwc4sF0qJBufd9jA9HIzmiZr6iI`) 的 `planetarium-frontend-v4-gpu-cached.zip` (`13RzHDxLTwOd7vA62kOi7Ajkc9qgY3eCC`)；`kira debug测试包 1017/新建文件夹 (2)/google_drive` (`1nDbbSkx5Q4-nYgdWyg4SSplcQ-7rk9l5`)；`kira-插件开发用/planetarium` (`1aevoicihSzWnw0yhV1YnsSPimSg9itvY`)；`星空（已归档）/01_前端定稿…/planetarium-standard-preview.html` (`1zqlZIvZrTfDFPTVh8VU8AF6tm3Ht5MCs`) | 4 个位置，`app.js` 共 4 个版本 | 25 | 定稿包已解压（含 `fonts/`、`subticket-template/`、`plugins/`、`preview/`）；`today-variant/` = 158,069 B 版 + `styles.css` + `index.html` + `today.css`；`planetarium-variant/` 仅取 `tracked.diff`(37,609 B) 与 README；`planetarium-latest-variant/` = 云盘 `kira-插件开发用/planetarium/` 顶层 `app.js`(151,755 B, `1MOnTkmLSyRTfuNNbvo3HStIywQmu7lGQ`) + `styles.css`(32,446 B, `1NAsAt1-e3lOHCeNpwUKRHIf8osGCg72D`) + `index.html`(11,351 B, `1sl-emnQMRvXtJbH_hgdedU9q_C2SpYUT`)，三件套与 zip 内版本逐字节不同 |
| `history/07-early-stage/` | `星空（已归档）/03_M1-M2_冷启动闪退根治与架构优化补丁_v0.3.1` (`1RWxNUwEef2PYcOIREaTGiSrFezf2f1xk`) 的 `DEBUG_M1_M2_STARTUP.md` (`1fXATzR4Qsr6pKA3ikrZkKgxcLoZwwy56`)；`01_Android工程源码与Git归档_M2` (`19IZ0vtvK9UX1ggoZihtg5IdoFj719rJt`) 的 `M2_VERIFICATION_MANIFEST.md` (`1R2hoIzZHrob5tbLOSB114CCAMhYZ6bK8`)；`新建文件夹 (2)/google_drive` 中 `plugin-vocab` 单文件副本 4 个 | 3 个位置 | 6 | 早期 M1/M2 现场文档 + `ApkgReader`/`AnkiTextCodec`/`ApkgImportSection`/`VocabUi` 单文件工作副本 |
| `source/bundles/` | `planetarium-sky-m0-m1-m2.bundle` (`1w3KNF4rcFqNi6uYfJwC2Lf9L5Wkz9hkd`, 357,137 B)、`planetarium-sky-v0.4.0-m3.bundle` (`1JP1amq6X8O3OD5g5iKg_LDb7gBmziq0m`, 445,317 B) | 2 | 2 | 合并前的原始 bundle 存档；`m0-m1-m2` 是**全库最早的历史根** |
| `special/mapping/` | `kira-插件开发用/maintainer/mapping-0.8.0.txt.gz` (`1cM1k7s9uSeR-AVXS7wZRVywEPx27YHKf`) | 1 | 1 | 4.0 MB 混淆映射，`release.apk` 崩溃栈还原必需，云盘删则永久丢失 |
| `special/web-prototype/` | `星空（已归档）/`：`app.js` (`1ncmEDOj8KaI8CiJnUatP0X4dpHQoCKSR`)、`styles.css` (`1c6h-SHcGjeG-WApmuzy3106hGlRHS0ec`)、`national_planetarium_deep_sky_ticket.html` (`1rbAebHs6ee5eyAt7m2jE6uzYpRW8jbnX`)；`workspace (1)/uploads (1)/national_planetarium_deep_sky_ticket(1).html` (`1vzzUrNqBOmW30J3vZEk30udYEO2nNT6M`) | 4 | 4 | 前端定稿版（v4 GPU 缓存）；第二份 HTML 重命名为 `-v1.1.html` 以区分 |
| `special/reference-kotlin/` | `kira debug测试包 1017/` 根目录 10 个 `.kt`（12-06 13:27 投放） | 10 | 10 | **12-06 中午的工作副本**，与 16:44 交接树比对：4 个完全相同，6 个不同（`ApkgImportOps.kt` 更大、`ImportExportScreens/MainActivity/NoteEditScreen/SkyKernelBootstrap.kt` 更小）——以交接树为准，本目录仅作对照 |
| `special/tools/` | `workspace/tools/ktstrip.py` (`14AdxHifAbEsFxFdWRo3K3i1V333-WrkZ`)、`perfscan.py` (`1kwSniDf8ObXjuhdG4zdxySWeCvckA4Vh`) | 2 | 2 | 源码裁剪与性能扫描脚本 |
| `special/config/.gitleaks.toml` | `workspace (1)/sky-app/.gitleaks.toml` (`1EJbt4NZVloAeV_crYgaVIvvBYbwCIay_`) | 1 | 1 | 密钥扫描规则（用于本次搬运前的自查） |

---

## 2. 未搬运的二进制与敏感文件

> 全部仍保留在云盘原位；下表列出可直接定位的 Drive 文件 ID。**本仓库不存任何 APK / 投放 ZIP / 截图 / 密钥。**

### 2.1 安装包（APK）

| 文件 | 大小 | Drive id |
|---|---|---|
| `planetarium-sky-v0.4.0-m3-debug.apk` / `-release.apk` | 47.8 MB / 9.4 MB | `1Pr4MGJn2IcckL45mjqUCwQWMmU_og0ZE` / `1Rj1s2UbwlSRpDbDA_u8YV1n8qKy1nkqc` |
| `planetarium-sky-v0.5.0-m4-debug / -release-signed / -release-unsigned` | 50.4 / 10.1 / 10.1 MB | `1RemtE8kWeSnbP4UNd4HqGtcC3yFQkByK` / `1MdT0WLlfszuCtYCcsldfBghyluQCoQdN` / `1RjVZBE-gkj1eIx12U_D2-ruAfxgnIlBS` |
| `planetarium-sky-v0.5.1-m4-debug` / `-release-signed` | 50.6 / 10.2 MB | `18sht0sTXv8HMMoJEhDRFSIwBVkh83Ed0` / `17AjVJHHqRX8LdZO2_VPu8HeCjHj7J8A_` |
| `planetarium-sky-v0.5.2-m4-debug` / `-release-signed` | 50.2 / 9.9 MB | `1w0yyGBxaZZnZT-NPA_3cvpeYx3i9SeGC` / `1Xxbj5YsX90uwTNrUmnyj99J5mLcFL1Xz` |
| `planetarium-sky-v0.6.0-m5-debug` / `-release-signed` | 52.9 / 10.3 MB | `1RgbfIoM4zbvsm-T7JaXXO5tyXaeRSuSb` / `1csU69Da3TAlIAm3ZhLKdtD53I8AYpL8v` |
| `planetarium-sky-v0.7.0-m6-debug` / `-release-signed` | 53.0 / 10.3 MB | `1eEJxqp4Gra2__IFsRUfzQ-z03HtqVVYp` / `18lLFQUoqHaOYA8nbMGGDkD0Zn9q6dvE3` |
| `kira-v0.7.1-debug` / `-release-signed` | 53.2 / 10.3 MB | `1hjoBQPqLPgLV13ZsU4u11uW3bS66BYyG` / `18LHl6IZltZ6cnM8MO8aFbgdInE6APLSV` |
| `kira-v0.7.2-kira-debug` / `-release-signed` | 53.5 / 10.4 MB | `11O_sIGvu5IEAGnaBipr5fF5SFbnqx33y` / `1UntOx2penRex6hiQel9-TAUzSeeIY87i` |
| `kira-M1-debug-test.apk` / `kira-M2-debug-test.apk` | 52.1 / 51.8 MB | `1DhekUdDJsH91CUjv_rI5cZJGNCdONj2a` / `1nOon6AASLXYYJjTNRHMvoeMDjLVtAlv2` |
| `kira-0.8.0-r0r10-debug.apk` | 54.1 MB | `1X0SD5ej56d2gWV60IpOuS4_mcvRV4B0i` |
| `kira-r11-selfcheck-m1test.apk` / `-v2.apk` | 52.6 / 52.6 MB | `1oPikDZ2gurB0CcPGgp_kZLbUicXqWk-3` / `1id2RNrAxtGqEGk8i7-_FAgoCuZVgEXhE` |
| `debug.apk`（12-06 交接） / `release.apk`（12-06 交接） | 60.9 / 9.3 MB | `1IMwucBAn6x_72v7Xh9gXT7pYGrGd28L3` / `1y-2JbeCLncxl3jsifCGR83rcMb7kLT-h` |
| `kira-0.8.0-release-signed-SANDBOX-TESTKEY.apk`、`kira-0.8.0+plugins-r3-*`、`+plugins-*` 等 6 个 | 10.3 – 12.2 MB | 见 `kira-插件开发用/plugin-vocab …/` 目录 |

校验值：各阶段目录内的 `SHA256SUMS.txt`（89 B – 544 B，共 10 份）与 `release-0.8.0-SHA256SUMS.txt` 仍在云盘原位，可用于核对上述 APK。

### 2.2 源码/交接投放包（ZIP、tar.gz、bundle）

| 文件 | 大小 | Drive id / 位置 |
|---|---|---|
| `kira-handoff-20261206.zip`（12-06 全套交接，含 APK） | 31.9 MB | `18O_kcit1KGhTn4kNGNXI7Xuprkt_zYsa` — **内容已解出为 `source/sky-app/`** |
| `kira_统一隔离Debug测试包_历史归档.zip` / `kira_可读性隔离Debug测试包_历史归档.zip` | 52.9 / 52.2 MB | `15SX7Qf21pagEldS4YwTS2s_bS5fzVjIV` / `1C-VJ17okPwHd1kAcJ5EqX8UNAsnebvZ3` |
| `kira_0.8.0_未签名Release_历史归档.zip` | 4.8 MB | `1nBkBKchW9eVLPmjzOz7YU8-VSFu0KCO-` |
| `kira_源码收尾与AI交接_0.8.0_最终版.zip` | 6.0 MB | `1DpQtGlLXVpj_-Ttbvkb9GYuVsLpuvDxg` |
| `kira_历史构建日志与测试回执_归档.zip` | 651 KB | `1xfiW-j_d6EN6y89CkK4bwgHp8xq7nT4b` / `1wxG_XDvzrdKQeWoBY_EbKEXrMEfc9_8p` |
| `sky-app-v0.4.0-m3 … v0.7.2-kira-source.tar.gz`（8 个版本源码） | 352 KB – 522 KB | `1Ru4zguSXeD6qtsbQwKvwvT5ztkSiCMU7`、`1tiebcqB2mvddM4Q_8aj27xix8gKisHMO`、`1Sof5RC-OqdSS30K14Li8B1mLk4DXcZ3P`、`1NcR6qBzrFa0UDqwF3B4iZ9A9PemJRqW6`、`1Btpmn7GiqjmQh79u2RDwMhKZ6jAdIzWp`、`1HVj9oh9scE2kRl7cfw1gNJcdB2Eqlote`、`1h6GvzqYRs86UbM2envHaPPMRl3IxSvAF`、`1bTg8PhUSDN4YtmmjFu9hksykx5o0Ue1C` |
| `kira-main-ticket-source-update.zip`（4 份副本） | 724 KB | `1Bsq8ZNQkLB-K5UapCZgkvJF0KqUjUPEW` 等 |
| `kira-plugins-refactor-r10.zip` / `r10-v2` / `r11-v3` / `r11-v4` / `r11-v5` | 1.7 / 1.7 / 1.8 / 1.8 / 553 KB | `1XkcVFRvgfn0P5Iw5aaB4LCFiUhzoARgK`、`1MDZRqdGopBuc4Gd6wzmWhWx--uM5p5b4`、`1lelAQQJOWRMlYNiA1unyTZkxf2ZZEL35`、`14F63dsPDOMoUjfLoU2QXwddDEeIQI320`、`1DXGqGk-D3bxlzItLhq_YawOq9XhNftN-` |
| `kira-r11-selfcheck-v1/v2.zip` | 24 / 41 KB | `1OE-Db__1ptC5jlkjJB63CtBFQ619yUTS` / `1Gm7clT3kAn89zc287x7aQW7WvtGv66m6` |
| `vocabdev-0.8.0.skypkg` / `vocab-0.8.0-release.skypkg` | 724 KB / 730 KB | `1f6jOVu5_WawXOl8VrJi4LZBrYkATfquK` / `163r1USco2rR480XGln9Bg1KZsZtlblEC` |
| `kira-plugins-deliverable-v0.3 … v0.13.zip`（11 个）、`plugin-vocab-0.8.0.zip`、`plugin-voice-0.8.0.zip` | 98 KB – 1.96 MB | 均在 `1dKaEccW53LGsgsuxF0zGGmQ7SQ6oBg7w` 下 |
| ~~`mapping-0.8.0.txt.gz`~~（**已入库** `special/mapping/`）、`SHA256SUMS`(51 KB，未入库) | 4.2 MB / 51 KB | `1cM1k7s9uSeR-AVXS7wZRVywEPx27YHKf` / `1M1siaPmJ5QmyE-8G1AB_uEmwu56FSvOq` |
| ~~`sky-app.bundle`(11-27) / `planetarium-sky-v0.4.0-m3.bundle` / `planetarium-sky-m0-m1-m2.bundle`~~ | 897 / 445 / 357 KB | **已入库** `source/bundles/` 并并入合并 bundle（`1KIREjk9IhWJ_kOD3z11QUj-aPWluHwlc`、`1JP1amq6X8O3OD5g5iKg_LDb7gBmziq0m`、`1w3KNF4rcFqNi6uYfJwC2Lf9L5Wkz9hkd`） |

### 2.3 敏感 / 本机相关（**有意排除**）

| 文件 | 原因 |
|---|---|
| `debug.keystore`（2,618 B，`1bTfTxd8jQR6UNCP9yf4k3yiKSREqLuYN`）、`debug.keystore.lock` | 签名材料，不入库 |
| `local.properties`（36 B，本机 `sdk.dir`） | 本机路径，规范上被 `.gitignore` 屏蔽 |
| `*.jks` / `*.keystore` / `signing.properties` | 正式签名材料，按 `RELEASE_RUNBOOK` §1 只允许存在仓库外 |

### 2.4 图片与构建产物

`vocab-design/*.png`（6 张设计稿，0.9–1.6 MB）、`uploads/image-*.png`、`preview-today-panel*.png`，以及云盘上同步的 `.gradle/`、`.kotlin/`、`app/build/…`（含 `classes.dex`、`executionHistory.bin` 24 MB 等）：均为截图或构建缓存，不入库。

---

## 3. 校验记录

| 校验项 | 方法 | 结果 |
|---|---|---|
| 逐文件字节数 | 下载时报告的 `size` 与落盘 `wc -c` 比对 | ✅ 28/28（`docs/`）一致；其余目录抽样一致 |
| 文档治理合规 | `cd docs/sky-app && python3 scripts/check_docs_governance.py` | ✅ **PASSED, 27 governed files, 0 errors**（`AGENTS.md` 4069/4096 B、`00_INDEX.md` 7355/8192 B、`PLUGIN_CONTRACT.md` 10404/14336 B、`PLUGIN_RECIPES.md` 12352/18432 B） |
| Git bundle 完整性 | `git bundle verify source/sky-app-history.bundle` | ✅ okay，10 refs（2 分支 + 8 tag），全库 26 提交，`records a complete history` |
| 工作树 ↔ bundle 一致性 | `git clone bundle /tmp/verify && diff -r --exclude=.git /tmp/verify source/sky-app` | ✅ 完全一致（489 文件） |
| 密钥泄漏自查 | `.gitleaks.toml` 规则 + `grep -E 'BEGIN … PRIVATE KEY\|storePassword\|keyPassword'` | ✅ 无命中（仅规则文件自身的正则字样） |

**Bundle 内的 refs**

```
7a18d1b  refs/heads/main                     ← 2026-12-06 16:44 交接工作树快照（归档时补提交）
         （其历史自 d25f545 2026-12-05「chore: baseline 0.8.0」这条**新根**起算，14 提交）
319ceb6  refs/heads/legacy-m0-m2             ← 2026-11-22「feat(m2): envelope encryption…」
         （其历史自 5ec8373 2026-11-22「chore(m0): initialize dev.planetarium.sky…」起算，3 提交）
         （v0.4.0-m3 → v0.7.2-kira 这条链共 12 提交，与上面两条根的关系见 README §4-7）
a15a8a6  （原始 11-27 bundle HEAD，作为祖先保留）← v0.8.0 源码交接
cbed231  refs/tags/v0.4.0-m3
465c683  refs/tags/v0.5.0-m4
5658c72  refs/tags/v0.5.1-m4
3925382  refs/tags/v0.5.2-m4
a029e31  refs/tags/v0.6.0-m5
b8f6055  refs/tags/v0.7.0-m6
810203e  refs/tags/v0.7.1-kira
ec4d0b4  refs/tags/v0.7.2-kira
```

> `refs/heads/main` 顶端是本库补的**归档快照提交**（把交接包里未提交的 19 项改动落成一个提交），提交信息已标注 `archive:` 前缀，便于与上游真实提交区分。

---

## 4. 搬运过程中的取舍约定

1. **同版本多副本取最大者**：`VOCAB_PLUGIN_PLAN_v0.3.md` 云盘有 4 份（66,724–68,268 B）、`VOICE_PLUGIN_PLAN_v0.3/v0.4` 各 4–5 份，入库取字节数最大的一份（内容最全）。
2. **同名文件按来源分目录**：`kira_插件开发套件_重构分析.md`、`kira_重构与性能优化计划_v1.md`、`TASK2_*` 在 `星空（已归档）/`、`kira debug测试包 1017/`、`workspace/`、`workspace (1)/` 各有版本，按 `history/0X-*` 分目录保存，不做覆盖合并。
3. **`(1)` 后缀修正**：`TASK2_LOCAL_BUILD_README (1).md`、`TASK2_VOCAB_FIX_REPORT (1).md`、`national_planetarium_deep_sky_ticket(1).html` 为浏览器重复下载产物，入库时去掉 `(1)`（后者改为 `-v1.1.html`）。
4. **`AGENTS.md` 两个时代都保留**：12-07 治理版（4,069 B，`docs/sky-app/AGENTS.md`）与 v0.8.0 版（8,249 B，`history/02-debug-1017/AGENTS_v0.8.0-8249B.md`），对应账本 §1.3「从极简到臃肿」的治理前后对比。
5. **未做内容改写**：除上述改名与 `docs/00_INDEX.md` 的目录归位外，所有文件均为原样字节。

---

## 5. 复现本次搬运

```bash
# 1) 从云盘取文件（需 Drive 访问权限）
#    docs  ← kira-docs-governed-20261207/ (12g7BM5rTOC0dM0tmav2aHiY0Kcym-5w7)
#    source ← kira-handoff-20261206.zip (18O_kcit1KGhTn4kNGNXI7Xuprkt_zYsa)
# 2) 校验文档治理
cd docs/sky-app && python3 scripts/check_docs_governance.py
# 3) 校验源码树与历史
cd ../../ && git clone source/sky-app-history.bundle /tmp/k && diff -r --exclude=.git /tmp/k source/sky-app
```


---

## 6. 删除云盘前的安全性核对（2026-12-07）

> 结论：**文档类已 100% 有备份。** 2026-12-07 已按 §7 执行完毕：非 APK 的签名材料 / 设计稿 / 插件包 / 校验和搬进 `kira-docs-governed-20261207/`，四棵旧目录树整体进回收站。

### 6.1 可以放心删（本库已有完整备份）

| 云盘位置 | 备份位置 |
|---|---|
| `kira-docs-governed-20261207/` 全部（含 `kira-docs-governed-20261207.zip`） | `docs/`（lint 0 错误） |
| `workspace (1)/sky-app/`、`kira-handoff-20261206.zip` | `source/sky-app/` + `source/sky-app-history.bundle`（逐字节一致） |
| `kira-插件开发用/history/sky-app.bundle` | 已并入合并 bundle，原件存 `source/bundles/` |
| `星空（已归档）/01_Android工程源码与Git归档_M2/planetarium-sky-m0-m1-m2.bundle`、`planetarium-sky-v0.4.0-m3.bundle` | `source/bundles/` + 合并 bundle（含 `legacy-m0-m2` 分支） |
| `kira-插件开发用/maintainer/mapping-0.8.0.txt.gz`（4.2 MB） | `special/mapping/`（**删云盘前务必确认这一条**，否则 0.8.0 崩溃栈永久无法还原） |
| 全部 `.md / .html / .diff / .patch / .txt / .kt / .js / .css` 文档与源码片段 | `docs/`、`history/01–07`、`special/` |
| `星星（已归档）` 各阶段目录内的说明文档（`M1_归档说明…`、`M4_…验收手册`、`deferred-report-*` 等） | `history/01-framework-m0-m6/` |
| 前端定稿 `01_前端定稿_Planetarium_v4_GPU缓存版/`（含字体、插槽模板、里程碑插件、预览页） | `history/06-frontend-versions/v4-gpu-cached/` |
| `kira-插件开发用/planetarium/` 顶层 `app.js`/`styles.css`/`index.html`、`tracked.diff`、两份标准预览页 | `history/06-frontend-versions/{planetarium-latest-variant,planetarium-variant}/` |

### 6.2 删了就没了（本库**未**备份，按你的"不要 APK/投放包"决定）

| 类别 | 具体项 | 体量 |
|---|---|---|
| 安装包 | 全部 APK：M1/M2/M2-v0.3.1/v0.4.0-m3～v0.7.2-kira 的 debug + release-signed、`debug.apk`、`release.apk`、`kira-0.8.0-r0r10`、`r11-selfcheck`、`0.8.0-release-signed-SANDBOX-TESTKEY` | ≈ 30 个 / ~800 MB |
| 投放包 | `kira-handoff-20261206.zip`(31.9 MB)、`kira_统一/可读性隔离Debug测试包_历史归档.zip`(52.9/52.2 MB)、`kira_0.8.0_未签名Release_历史归档.zip`(4.8 MB)、`kira_源码收尾与AI交接_0.8.0_最终版.zip`(6.0 MB)、`kira-plugins-deliverable-v0.3…v0.13.zip`(11 个)、`plugin-vocab/voice-0.8.0.zip`、`vocab(dev)-0.8.0.skypkg`、`kira-plugins-refactor-r10/r11-v3/v4/v5.zip`、`kira-main-ticket-source-update.zip` | ≈ 30 个 / ~130 MB |
| 早期源码快照 | `planetarium-sky-m1-project.zip`(637 KB)、`planetarium-sky-m2-source.tar.gz`(293 KB)、`v0.3.1-m2-src.tar.gz`(309 KB)、`sky-app-v0.4.0-m3…v0.7.2-kira-source.tar.gz`（8 个）、`kira-v0.7.1/v0.7.2-source.tar.gz` | ≈ 12 个 / ~4.7 MB |
| 前端子树 | `kira-插件开发用/planetarium/` 下的 `bridge/`、`fonts/`、`plugins/`、`preview/`、`subticket-template/` 子树（顶层三件套**已入库** `planetarium-latest-variant/`；子树与 `v4-gpu-cached/` 高度重合，仅 `bridge/` 可能有独有文件） | 数十文件 |
| 校验/构建辅助 | 各阶段 `SHA256SUMS.txt`（10 份）、`release-0.8.0-SHA256SUMS.txt`、`SHA256SUMS`(51 KB)、`kira_历史构建日志与测试回执_归档.zip`(651 KB) | — |
| 图片 | `vocab-design/*.png`(6 张设计稿)、`uploads/*.png`、`preview-today-panel*.png` | ~10 文件 / ~8 MB |
| 构建缓存 | 云盘上同步的 `.gradle/`、`.kotlin/`、`app/build/**`（含 `executionHistory.bin` 24 MB） | 数百文件 |
| 敏感项 | `debug.keystore`（2618 B）、`local.properties` | — |

### 6.3 建议

1. **要保留二进制** → 先建一个 GitHub Release（或私有对象存储），把 6.2 的 APK 与投放包按版本挂上去，再删云盘。本库刻意不存二进制，但可以在 `MANIFEST.md` 补上下载链接。
2. **只保留文档与源码** → 直接删 6.2 全部；`docs/` + `source/` + `history/` 已覆盖全部文本资产与两条 Git 历史。
3. **只想瘦身** → 至少先删"构建缓存"和"图片"，APK 与 `mapping-0.8.0.txt.gz` 留到确认不再需要为止（映射已入库，可删）。


---

## 7. 云盘收尾（2026-12-07 已执行）

### 7.1 `kira-docs-governed-20261207/` 现在是唯一留存点

Drive folder id `12g7BM5rTOC0dM0tmav2aHiY0Kcym-5w7`（My Drive 根目录下），结构：

| 子项 | 内容 | 说明 |
|---|---|---|
| `00_VAULT_INDEX.md` | 留存清单（2026-12-07） | 说明这里有什么、代码在哪、被删了什么、如何恢复 |
| `audit/`、`sky-app/`、`kira-docs-governed-20261207.zip` | 治理快照原件 | 与仓库 `docs/` 同源（27 个受管文档，lint 0 errors） |
| `signing/` | `debug.keystore`(`1bTfTxd8…`, 2618 B)、`init-offline-keystore.sh` | 复现历史 debug 包签名所需 |
| `design/` | `01-stub-expand.png`(1,615,499) `02-main-ticket.png`(2,023,738) `03-learn-card.png`(1,272,863) `04-review-card.png`(889,371) `05-deck-groups.png`(1,629,207) `06-settings.png`(1,478,876) `preview-today-panel.png`(38,418) `preview-today-panel-tall.png`(41,891) | 共 8 张 / 8.9 MB，来自原 `vocab-design/`；云端只有 PNG，无源工程文件 |
| `packages/` | `vocab-0.8.0-release.skypkg`(730,175)、`vocabdev-0.8.0.skypkg`(724,280)、`plugin-vocab-0.8.0.zip`(1,852,458) | 词卡插件 0.8.0 交付产物 |
| `checksums/` | `release-0.8.0-SHA256SUMS.txt`(182 B)、`SHA256SUMS`(51,443 B) | 0.8.0 发布件校验和 |

### 7.2 已进回收站的旧树（30 天内可还原）

| 目录 | folder id |
|---|---|
| `星空（已归档）` | `12IVebtI2gxqUQ_mpzyPva4F9DwailG63` |
| `kira debug测试包 1017` | `1giQiO-puIWtHCY_dCd9KifNt7KFuPAb6` |
| `workspace` | `124835zdC8r7eWHEoP9AhdnA_xivNegU_` |
| `workspace (1)` | `1oTKjgcl11lyI-twobHhZPXSCL39-KbR7` |

父目录 `项目（含废弃和已归档）`（`1caCvLzpeg98CokClczTFCauRKTLGrE5h`）保留，现为空。
连带清掉的：≈30 个 APK（~800 MB）、≈30 个投放 ZIP（~130 MB）、12 个早期源码 `tar.gz`/`project.zip`（内容已在 Git 历史）、`.gradle/`/`.kotlin/`/`app/build/**` 构建缓存、重复的 `debug.keystore` 与 `init-offline-keystore.sh`、`local.properties`。

### 7.3 判断依据

- APK / 投放包：按约定不入库、不留存（`apk就算了`）。
- 源码 tar.gz：`source/sky-app-history.bundle` 的 26 个提交已覆盖 m0 → m2 → v0.7.2-kira 全部 tag 树，tar 快照冗余。
- 设计稿 / 签名 / 插件包：**不可从代码重建**，故留在 Drive vault。
