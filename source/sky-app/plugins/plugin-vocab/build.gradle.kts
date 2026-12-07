plugins {
    id("mk.plugin")
}

// 词卡学习：普通业务插件，可随时停用 / 卸载（AGENTS.md 红线 1）。
// defaultEnabled = true（用户 2026-11-30 决定）：内核对 defaultEnabled = false 的插件在首次安装时直接置为 DISABLED，
// 连 register() 都不调用，副票目录里不会出现任何入口，只能到「设置 → 隐私与高级设置 → 插件开关」手动打开；
// 用户要求打进 APK 后副票就能看到入口，因此改为默认启用（仍可停用 / 卸载）。
// v0.9 起为「每日提醒」（计划第 9 节）声明可延迟后台任务 + 通知权限：
//   - 只用 scheduler.scheduleOneOff（WorkManager），不用 Exact / 前台；
//   - POST_NOTIFICATIONS 与 src/main/AndroidManifest.xml 的 <uses-permission> 1:1（checkPluginManifestPermissions 会核对）。
kernelPlugin {
    id.set("vocab")
    displayName.set("词卡学习")
    dataVersion.set(1)
    sensitive.set(false)
    defaultEnabled.set(true)
    background.set(BackgroundPolicy.Deferrable)
    permissions(Permission.POST_NOTIFICATIONS)
}

dependencies {
    // 仅测试：真实 SQLite 上跑仓储 SQL（src/test/.../verification/）。不进 APK；
    // 约定插件（KernelPluginConventionPlugin）的第三方依赖检查只覆盖生产配置，testImplementation 不在其列。
    testImplementation("org.xerial:sqlite-jdbc:3.47.2.0")
}
