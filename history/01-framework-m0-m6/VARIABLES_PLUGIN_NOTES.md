# kira v0.7.2-kira — 内置默认可卸载插件「物品与变量」

## 版本
- 包名: `dev.planetarium.sky`
- versionCode: `12`
- versionName: `0.7.2-kira`
- Git: `ec4d0b4` / tag `v0.7.2-kira`
- 插件: `variables` / 显示名「物品与变量」

## 本次新增
- `:plugins:plugin-variables` 内置默认可卸载插件（`defaultEnabled=true`，`BackgroundPolicy.None`，零权限）
- 5 分类: `CURRENCY` / `CONSUMABLE` / `COUNTER` / `GAUGE` / `BADGE`
- 3 级图标: `SYS_ICON` / `BUNDLED_ICON` / `USER_MEDIA`
- SQLCipher 3 表: `variable_definitions` / `variable_balances` / `variable_ledger_log`（WAL，`inTransaction` ACID，ledger 每物品保留 500 条）
- 输入端口: `register_item` / `apply_delta` / `set_value`
- 输出端口: `balance_changed` / `threshold_reached`
- UI: `SUB_TICKET` Compose（列表/筛选/+1/-1/新建/详情含 ledger 与媒体导入/联动说明）
- 纯 JVM 测试 12/12 通过；数据库测试使用假数据库及内存实现，不能代替真实 SQLCipher 或设备端集成测试

## 门禁
- `deferredReport`: `plugin-variables total=1018 B [vector=5]`
- `testDebugUnitTest` 全模块通过
- `PluginIndex` 包含 `variables` 条目
- `checkPluginManifestPermissions` / `checkDebugPluginForbiddenApis` / `checkPluginRawAssetsYaml` 通过
- `:app:assembleDebug` 52M 通过
- `:app:assembleRelease` (R8) 10M 通过，`apksigner verify` v3 通过
- `:app:lintVitalRelease` + `:plugins:plugin-variables:lintVitalAnalyzeRelease` 在版本号调整前通过；调整仅涉及应用版本号
- `gitleaks`: no leaks found

## APK
- Release: `kira-v0.7.2-kira-release-signed.apk` (10M, v3 签名)
- Debug: `kira-v0.7.2-kira-debug.apk` (52M)
- 源码: `kira-v0.7.2-kira-source.tar.gz`

## 安装与验收提醒
- Release 包使用本次沙箱临时密钥签名，仅供测试，不是正式发布签名。与先前不同密钥签名的安装包不能直接覆盖安装；卸载可能删除应用数据，请先备份。
- 未进行 Android 真机或模拟器验收；请检查插件启停、卸载与恢复、界面操作、真实数据库及联动。
- 除插件目录外，为交付区分版本修改了 `app/build.gradle.kts` 的版本号；前端 shell 未修改。
