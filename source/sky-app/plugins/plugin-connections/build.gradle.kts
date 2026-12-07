plugins {
    id("mk.plugin")
}

kernelPlugin {
    id.set("connections")
    displayName.set("连接配置")
    dataVersion.set(1)
    sensitive.set(false)
    defaultEnabled.set(true) // 内置基础设施，仍可由用户停用或卸载
    background.set(BackgroundPolicy.None)
    // 如需系统权限，在此处与 src/main/AndroidManifest.xml 同步声明：
    // permissions(Permission.POST_NOTIFICATIONS)
}
