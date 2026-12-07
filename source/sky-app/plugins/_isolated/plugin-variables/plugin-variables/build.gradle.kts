plugins {
    id("mk.plugin")
}

// 无界面基础服务：默认可用，不包含业务数据、页面或自动连线。
kernelPlugin {
    id.set("variables")
    displayName.set("变量服务")
    dataVersion.set(2)
    sensitive.set(false)
    defaultEnabled.set(true)
    background.set(BackgroundPolicy.None)
}
