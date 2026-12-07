# Isolated Module: `plugin-variables` (D1 Rollback Archive)

`plugin-variables` 与配套的 M1/M2/M3 变量诊断测试已按 **D1** 拍板决策隔离至此目录：
- `plugins/_isolated/` 不以 `plugin-` 前缀命名，因此 `settings.gradle.kts` 与 `AndroidApplicationConventionPlugin` **不会将其纳入编译或 APK 打包**；
- 内核 `PluginManager` 默认将 `enableVariableServiceInput = false` 传入 `KernelServiceLocator`，彻底关闭 `VariableService` 输入与后台唤醒通道，跨插件状态与发布订阅统一由 **Event-Pipe v2 (`PortSemantics.STATE_SIGNAL`)** 接管。

## 一键回滚步骤（如需恢复）

```bash
git mv plugins/_isolated/plugin-variables/plugin-variables plugins/plugin-variables
git mv plugins/_isolated/plugin-variables/host-diagnostics/debug/* app/src/debug/kotlin/dev/planetarium/sky/
git mv plugins/_isolated/plugin-variables/host-diagnostics/testDebug/* app/src/testDebug/kotlin/dev/planetarium/sky/
```
随后在 `PluginManager` 构造参数中将 `enableVariableServiceInput` 设为 `true` 即可完整恢复旧变量插件链路。
