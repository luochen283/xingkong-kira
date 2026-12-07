# 天文馆前端 · 151,755 B 版本（云盘 `kira-插件开发用/planetarium/` 顶层三件套）

> 归档时间：2026-12-07。此目录只保存云盘上**与 `v4-gpu-cached/` 不同**的顶层三件套，
> 用于把"4 个互不相同的 `app.js`"全部落地。

| 文件 | 大小 | 云盘 Drive ID |
|---|---|---|
| `app.js` | 151,755 B | `1MOnTkmLSyRTfuNNbvo3HStIywQmu7lGQ` |
| `styles.css` | 32,446 B | `1NAsAt1-e3lOHCeNpwUKRHIf8osGCg72D` |
| `index.html` | 11,351 B（云盘元数据标 11,065 B） | `1sl-emnQMRvXtJbH_hgdedU9q_C2SpYUT` |

## 与其它版本的关系

同目录 `../v4-gpu-cached/planetarium/` 是**定稿压缩包**（`planetarium-frontend-v4-gpu-cached.zip`）
解压结果，其顶层三件套为 139,146 / 32,211 / 9,904 B —— 与本目录三件套**逐字节不同**，
说明云盘 `kira-插件开发用/planetarium/` 是定稿包之后的另一次改动，但**未同步进 zip**。

`app.js` 四个版本按体积排序（各自独立，非包含关系）：

| 体积 | 位置 | 备注 |
|---|---|---|
| 109,520 B | `special/web-prototype/app.js` | 最早可运行原型 |
| 139,146 B | `history/06-frontend-versions/v4-gpu-cached/planetarium/app.js` | v4 GPU 缓存定稿包（附 Astral 字体、插槽模板、里程碑插件） |
| **151,755 B** | **本目录** | 云盘 `kira-插件开发用/planetarium/` 顶层，zip 之外的后续改动 |
| 158,069 B | `history/06-frontend-versions/today-variant/app.js` | 最大版本，配套 `today.css` |

体积递增但**不是简单追加**（`styles.css` 定稿包 32,211 B → 本目录 32,446 B → today 变体 32,620 B）。
若要判定"哪个是最终上线版"，需结合实际部署记录；本库只做留存，不做判断。

## 同目录未搬运的部分

云盘 `kira-插件开发用/planetarium/` 下还有 `bridge/`、`fonts/`、`plugins/`、`preview/`、
`subticket-template/` 子树，与 `v4-gpu-cached/planetarium/` 内容高度重合（字体、插件、模板均已在
`../v4-gpu-cached/planetarium/` 中保留），故未重复搬运。若日后发现 `bridge/` 有独有文件，
按 `MANIFEST.md` §2 的 folder id 重新取一次即可。
