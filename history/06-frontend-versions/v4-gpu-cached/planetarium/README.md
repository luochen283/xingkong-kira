# NATIONAL PLANETARIUM — Deep Sky Ticket 前端工程包 (定稿基线)

本目录为已完成定稿确认的纯净前端基线，直接作为 Android APP（基础包名 `dev.planetarium.sky`，插件包名规范 `dev.planetarium.sky.plugin.<id>`）的壳层首页接入 `PLAN.md`（`星空.md`）里程碑开发。

---

## 1. 目录结构说明

```text
planetarium/
├── index.html                                 # 模块化主页（原版深空视差与阻尼参数）
├── styles.css                                 # 票面样式与原版 .stellar-node 星等/光谱 CSS 库
├── app.js                                     # 核心星空、擦雾观察窗与毛玻璃物理引擎
├── fonts/                                     # 原创天文与票券几何无衬线字体 (.ttf / .woff)
├── subticket-template/                        # 独立通用副票展开联票模板包（暗卡纸盲压齿孔 + 横滑手势）
├── plugins/                                   # 独立剥离的可选示例插件包（milestone-plugin.js）
└── preview/
    └── planetarium-standard-preview.html      # 单文件免服务内联预览版
```

---

## 2. 定稿特性摘要

1. **恒星渲染采用原版质感**：
   - 保持 `StellarCatalogLib.magnitudeScale`、`StarfieldEngine.drawStarNode` 与 `.stellar-node` 原版渐变及十字/对角星芒结构，并修复 `mag: 0`（织女一 Vega）星等判定问题。
2. **原版深空视差 + 擦雾观察窗与毛玻璃全时段自由推拉**：
   - 保持原版深空卷轴与星层视差手感。
   - **初擦显雾、透明显框**：擦拭初段（`CREATING`）与雾气消散期（`AWAKENING`）仅呈现柔和羽化的指腹擦拭水雾；仅当清晰度抵达透明锁定态（`LOCKED`）时平滑浮现切角矩形观察窗边框与目镜刻度。
   - **解除 8.5s 手柄锁定**：观察窗显示期间可随时上下推拉 `#glassPullHandle`；推拉期间自动冻结 8.5s 倒计时、实时钳制窗口纵向中心并同步平移雾层掩膜、自动重算卡片滚动边界，且支持在观察窗外直接滚动毛玻璃卡片或重新擦拭新位置。
3. **纯净生产态目录**：
   - 无顶部演示切换栏与预设演示卡片。
   - 左侧副票目录仅保留 **「系统设置」**（委托 `SubTicketTemplate` 展开），并预留 `#stubPluginNavSlot` 与 `#glassContentSlot` 供插件动态注册。

---

## 3. 预留扩展接口一览

- `window.planetariumApp.mountUpperRightSlot(htmlOrNode)`：挂载右上角自定义挂件
- `window.planetariumApp.mountGlassCards(cards)` / `clearGlassCards()`：向毛玻璃注入卡片（自动接入观察窗二阶避让物理）
- `window.planetariumApp.registerStubChapter(config)` / `clearStubChapters()`：向左侧副票目录动态注册一级章节与二级子菜单
- `window.StellarLib.registerChart(manifest)`：注册自定义竖向/横向/双向星图
- `window.planetariumApp.subTicket.registerPage(id, config)`：注册通用副票展开联票页面
