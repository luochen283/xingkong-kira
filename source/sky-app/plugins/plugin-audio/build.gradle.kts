plugins {
    id("mk.plugin")
}

// 内置无头音频播报插件（D2 Option A + 用户约束：彻底移除前端侧栏入口，仅后台管道调用）：
// 通过 Event-Pipe v2 `sky.audio.play.v1` 默认系统 Sink 自动承接各插件发音与提示音请求。
kernelPlugin {
    id.set("audio")
    displayName.set("音频播报引擎")
    dataVersion.set(1)
    sensitive.set(false)
    defaultEnabled.set(true)
    background.set(BackgroundPolicy.None)
}
