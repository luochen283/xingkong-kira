plugins {
    id("mk.plugin")
}

// 框架最小示例模板插件（PLAN.md 第 3 节 & 第 8/9.5 节）：
// 不携带业务功能、不向主页注入入口；声明 BackgroundPolicy.Exact 以验证精确定时/可延迟调度与真机定时检查。
kernelPlugin {
    id.set("sample")
    displayName.set("示例模块")
    dataVersion.set(1)
    sensitive.set(false)
    defaultEnabled.set(true)
    background.set(BackgroundPolicy.Exact)
}
