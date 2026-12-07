# 下一步开发计划：内置默认插件「变量与物品框架」（`:plugins:plugin-variables`）

> **阶段说明**：本计划对应两步走中的**第二步（插件开发计划）**。待第一阶段（`kira` v0.7.1 框架收尾与管道开放性升级）验证确认后，即可严格遵循 `AGENTS.md` 在不改动内核的前提下独立落地本内置默认插件。

---

## 1. 插件定位与核心边界

- **模块路径与标识**：`plugins/plugin-variables/`（`id = "variables"`，`displayName = "物品与变量"`）
- **默认开启且可卸载（DeepSeek Harness 模式）**：
  - 在 `kernelPlugin {}` 中声明 `defaultEnabled.set(true)`：作为 `kira` 的首个**内置默认插件**，开箱即启用；
  - 用户如不需要该体系，随时可在「高级设置 -> 插件管理」中将其**停用或彻底卸载**（一切曾连接到它的上游插件自动跳过管道投递，继续独立正常工作，零报错、零崩溃）。
- **管理对象定义（领域物品/状态，绝非编程语言变量）**：
  面向用户日常记录、激励、打卡、收藏与跨模块联动场景的**领域实体（Domain Item / Variable）**，统一支持**图标展示 + 加密存储 + 增减变动请求 + 变动流水审计**：
  1. **数值积分/货币类（`CURRENCY`）**：如星辉币、专注点数、心愿券（支持整数/小数、上下限如最低 `0` 防透支）；
  2. **消耗品/库存物品类（`CONSUMABLE`）**：如补签卡、免打扰券、兑换礼券（支持获取入库、消耗扣减与库存不足拦截）；
  3. **累计计数器类（`COUNTER`）**：如累计观星次数、连续达成天数、里程碑计数；
  4. **状态槽/属性条类（`GAUGE`）**：如能量值 `0..100`、心情指数、充能进度（支持上限封顶与满额触发下游输出端口）；
  5. **徽章/解锁标记类（`BADGE`）**：如纪念印章、成就解锁开关（布尔或稀有度等级 + 首次达成时间）。

---

## 2. 图标与视觉承载方案

每个注册的变量/物品条目均绑定一个结构化图标描述 `ItemIconSpec`，按以下三级无损来源渲染（零联网、100% 离线）：

1. **系统公共矢量图标库（`SYS_ICON`）**：直接复用 `:default-assets` 提供的 `SysAsset.Icon.*`（星芒、奖杯、书签、日历、护盾等）；
2. **插件内置专属精致矢量图标（`BUNDLED_ICON`）**：在 `plugins/plugin-variables/src/main/plugin-assets/icons/` 下内置一套星币、礼券、能量晶石、纪念徽章、沙漏等精简 SVG/VectorDrawable（全部登记 `assets.yaml` 并经编译期管线转换）；
3. **用户自定义图片图标（`USER_MEDIA`）**：支持用户通过 `context.mediaStore.pickAndImportImage()` 从本机相册选图导入（经 Tink Streaming AEAD 加密存储于插件私有媒体库），实现完全个性化的专属物品图标！

---

## 3. 加密持久化模型（SQLCipher 实时事务存储）

依托 `context.database`（SQLCipher 4 加密库，`dataVersion = 1`），每次定义或数值变动均在单次 ACID 事务中实时落盘（遵守 `deactivate()` 不保证执行的铁律）：

1. **`variable_definitions`（物品/变量定义表）**：
   - `item_key TEXT PRIMARY KEY`（唯一键，如 `star_coin` 或插件注册命名空间 `focus.pomodoro_ticket`）
   - `display_name TEXT NOT NULL`、`category TEXT NOT NULL`（`CURRENCY` / `CONSUMABLE` / `COUNTER` / `GAUGE` / `BADGE`）
   - `unit_label TEXT`（单位，如 `枚`、`张`、`点`）
   - `icon_type TEXT` + `icon_ref TEXT` + `accent_hex TEXT`（图标来源与主题色）
   - `min_value REAL`、`max_value REAL`、`allow_negative INTEGER`（边界约束，默认货币/消耗品不允许扣成负数）
   - `owner_source TEXT`（`"USER"` 用户自建 或 `"PIPE:<pluginId>"` 外部模块注册）
   - `sort_order INTEGER`、`archived INTEGER`、`created_at_ms INTEGER`
2. **`variable_balances`（当前余额/状态表）**：
   - `item_key TEXT PRIMARY KEY`
   - `numeric_value REAL NOT NULL DEFAULT 0`、`flag_unlocked INTEGER NOT NULL DEFAULT 0`
   - `updated_at_ms INTEGER NOT NULL`
3. **`variable_ledger_log`（追加式不可篡改变动流水表，参照 DeepSeek Harness Append-Only Trajectory）**：
   - `tx_id INTEGER PRIMARY KEY AUTOINCREMENT`
   - `item_key TEXT NOT NULL`、`op_type TEXT NOT NULL`（`ADD` / `SUBTRACT` / `SET` / `CONSUME` / `UNLOCK`）
   - `delta_value REAL`、`before_value REAL`、`after_value REAL`
   - `source_plugin_id TEXT`（`"user_manual"` 或管道来源模块 ID）、`reason TEXT`、`created_at_ms INTEGER`
   - 自动保留最近 N 条（如每个物品最近 500 条）可审计流水，便于用户随时核对「每一枚代币/道具从哪里获得、消耗到了哪里」。

---

## 4. 统一管道端口设计（与其他模块按用户显式连线交互）

`plugin-variables` 在 `register(registry)` 中声明标准化的**输入端口（接收外部模块的注册与增减请求）**与**输出端口（在物品达成阈值或消耗成功时驱动下游模块）**：

### 4.1 输入端口（`InputPortSpec`）

| 端口 ID | 名称 | 字段定义（`PortFieldSpec`） | 行为与返回回执 |
|---|---|---|---|
| `register_item` | 注册物品定义 | `item_key` (TEXT, 必填), `display_name` (TEXT, 必填), `category` (TEXT, 默认 `"CURRENCY"`), `unit_label` (TEXT), `initial_value` (DECIMAL, 默认 `0`), `min_value` (DECIMAL) | 幂等注册：若 `item_key` 尚未存在则创建定义与初始值；已存在则保留用户已有余额与自定义图标，不覆盖用户数据 |
| `apply_delta` | 增减物品数值 | `item_key` (TEXT, 必填), `delta` (DECIMAL, 默认 `1`), `reason` (TEXT, 默认 `"模块联动"`), `auto_create_name` (TEXT, 可选) | 在事务内校验上下限并原子增减；若库存不足（如 `delta = -1` 且余额为 `0` 且禁透支），返回 `{accepted = BoolVal(false), balance = DecimalVal(0)}`；成功则返回 `{accepted = BoolVal(true), balance = DecimalVal(after)}` |
| `set_value` | 设定物品数值/状态 | `item_key` (TEXT, 必填), `value` (DECIMAL), `unlocked` (BOOL), `reason` (TEXT) | 适用于属性条校准或徽章点亮，原子更新并记录流水 |

### 4.2 输出端口（`OutputPortSpec`）

| 端口 ID | 名称 | 载荷字段 | 典型用户连线场景 |
|---|---|---|---|
| `balance_changed` | 物品数量变动 | `item_key`, `display_name`, `delta`, `after_value`, `reason` | 用户可将其连线至手记/统计/提醒模块，记录重要道具变动 |
| `threshold_reached` | 达到目标上限/里程碑 | `item_key`, `display_name`, `after_value` | 例如「充能晶石」满 100 点时，按用户连线自动触发奖励模块或纪念册解锁 |

> **零耦合验证**：
> - 未连线时：用户在「物品与变量」内可独立新建星辉币、补签卡、收藏章，自定义图标并手动加减查看流水；其他业务插件即使发出了完成事件，也不会产生任何变量读写。
> - 用户建立连线后：例如将「专注模块 : `session_done`」连向「物品与变量 : `apply_delta`」并绑定静态参数 `item_key = "star_coin", delta = 10`——每次专注结束即自动入账 `+10 星辉币` 并写入来源流水！

---

## 5. 界面与交互承载规划

- **侧边副券入口（`SUB_TICKET` 功能型分流）**：
  - 主入口：`物品与变量`（副标题：`管理代币、消耗品、计数与联动流水`，`target = PluginSurfaceTarget.SUB_TICKET`）
- **原生 Compose 页面结构（严格适配深浅色、动态字号、窗口边衬与预测性返回）**：
  1. **分类网格/列表总览页**：按「全部 / 货币积分 / 消耗道具 / 计数与状态 / 徽章」筛选卡片，展示精致图标、名称、当前数值+单位、快捷 `+1 / -1 / 自定义变动` 按钮；
  2. **新建/编辑物品弹窗**：设置名称、类别、单位、上下限、选择内置图标或导入自定义相册图标；
  3. **物品详情与变动流水抽屉**：展示该物品的完整获取/消耗时间线（精确显示「手动调整」或「来自管道：<源模块名称>」）及归档/删除操作；
  4. **模块联动快捷向导页**：直接列出当前已安装其他模块暴露的 `OutputPortSpec`，让用户一键配置「当某模块触发某端口时 -> 为指定物品增加/扣减 N」，底层直接写入 `PipelineWire`（带 `staticBindings`）！

---

## 6. 测试与验收标准（Step 2 执行门禁）

1. **纯 JVM 单元测试（`VariablesPluginTest.kt`，`< 200ms`）**：
   - 使用 `FakePluginRegistry` + `FakePluginContext` 覆盖：五类物品 CRUD、防负数扣减边界、并发增减事务一致性、流水记录裁剪、`register_item` 幂等保护、`apply_delta` / `set_value` 输入端口与 `threshold_reached` 输出端口触发、以及 `migrateData` 预留测试；
2. **内核管道集成验证**：
   - 验证外部插件通过 `PipelineWire` 驱动 `variables:apply_delta`，以及将 `variables` **卸载**后上游插件零异常降级、**重新安装**后数据与配置完好恢复；
3. **全量构建门禁**：
   - `./gradlew check deferredReport`、`assembleDebug`、`assembleRelease`（R8 混淆与 16 KB 对齐）、`gitleaks` 全绿。
