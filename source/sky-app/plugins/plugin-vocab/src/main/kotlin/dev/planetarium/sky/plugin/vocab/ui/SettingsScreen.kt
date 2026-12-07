package dev.planetarium.sky.plugin.vocab.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.planetarium.sky.plugin.vocab.VocabPlugin
import dev.planetarium.sky.plugin.vocab.core.ReminderStatus
import dev.planetarium.sky.plugin.vocab.core.VocabService
import dev.planetarium.sky.plugin.vocab.core.openNotificationSettings
import dev.planetarium.sky.plugin.vocab.core.reminderStatus
import dev.planetarium.sky.plugin.vocab.core.requestReminderPermission
import dev.planetarium.sky.plugin.vocab.core.rescheduleAllCards
import dev.planetarium.sky.plugin.vocab.core.sendTestReminder
import dev.planetarium.sky.plugin.vocab.core.setReminder
import dev.planetarium.sky.plugin.vocab.data.LearnMode
import dev.planetarium.sky.plugin.vocab.data.LeechAction
import dev.planetarium.sky.plugin.vocab.data.VocabSchema
import dev.planetarium.sky.plugin.vocab.data.VocabSettings
import dev.planetarium.sky.plugin.vocab.data.VocabSettingsSnapshot
import dev.planetarium.sky.plugin.vocab.fsrs.FsrsParameters
import dev.planetarium.sky.plugin.vocab.session.LearnOrder
import dev.planetarium.sky.plugin.vocab.session.ListColumn
import dev.planetarium.sky.plugin.vocab.session.MaskMode
import dev.planetarium.sky.plugin.vocab.session.ReviewOrder
import dev.planetarium.sky.pluginapi.NotificationSendResult
import dev.planetarium.sky.pluginapi.PermissionGrantState
import dev.planetarium.sky.pluginapi.PluginScreenContext
import kotlinx.coroutines.launch

/** 设置页（附录 A / 第 6.4 节）：额度、保留率、学习模式、FSRS 参数、日界、难词、重排。 */
@Composable
internal fun SettingsScreen(screen: PluginScreenContext, service: VocabService) {
    val scope = rememberCoroutineScope()
    var loaded by remember { mutableStateOf<VocabSettingsSnapshot?>(null) }
    var s by remember { mutableStateOf(VocabSettingsSnapshot()) }
    var paramsText by remember { mutableStateOf("") }
    var paramsError by remember { mutableStateOf<String?>(null) }
    var learningSteps by remember { mutableStateOf("") }
    var relearningSteps by remember { mutableStateOf("") }
    var maxInterval by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var confirmReschedule by remember { mutableStateOf(false) }
    var reminder by remember { mutableStateOf<ReminderStatus?>(null) }

    LaunchedEffect(service) {
        service.ensureSchema()
        val cur = service.guarded({ error = it }) { settings() } ?: return@LaunchedEffect
        loaded = cur
        s = cur
        paramsText = cur.fsrsParams.toAnkiString()
        learningSteps = VocabSettings.describeSteps(cur.learningStepsSeconds).replace("（无）", "")
        relearningSteps = VocabSettings.describeSteps(cur.relearningStepsSeconds).replace("（无）", "")
        maxInterval = cur.maxIntervalDays.toString()
        reminder = service.guarded({ error = it }) { reminderStatus() }
    }

    VocabPage("设置", screen) {
        Message(error, isError = true)
        Message(message)
        if (loaded == null) {
            if (error == null) Loading()
            return@VocabPage
        }
        SectionTitle("每日")
        NumberStepper("每日新词额度", s.newPerDay, 0, 200, 5) { s = s.copy(newPerDay = it) }
        NumberStepper("每日复习上限（0 不限）", s.reviewLimit, 0, 2000, 50) { s = s.copy(reviewLimit = it) }
        NumberStepper("日界（几点算新的一天）", s.dayCutoffHour, 0, 23) { s = s.copy(dayCutoffHour = it) }

        SectionTitle("学习")
        NumberStepper("批大小", s.batchSize, VocabSettingsSnapshot.MIN_BATCH, VocabSettingsSnapshot.MAX_BATCH) { s = s.copy(batchSize = it) }
        OptionPicker("词卡默认遮盖", MaskMode.entries, s.defaultMask, Format::mask) { s = s.copy(defaultMask = it) }
        Text("列式自测默认可见列")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ListColumn.entries.forEach { c ->
                FilterChip(selected = c in s.listColumns, onClick = { s = s.copy(listColumns = if (c in s.listColumns) (s.listColumns - c).ifEmpty { setOf(c) } else s.listColumns + c) }, label = { Text(Format.column(c)) })
            }
        }
        OptionPicker("学习排序", LearnOrder.entries, s.learnOrder, Format::learnOrder) { s = s.copy(learnOrder = it) }
        OptionPicker("学习毕业模式", LearnMode.entries, s.learnMode, Format::learnMode) { s = s.copy(learnMode = it) }
        Hint("直接毕业：列式自测已承担“短时间内再看一次”的作用，评分后立即进入复习队列。Anki 学习步：首次评分后先走 1m/10m 阶梯。")
        if (s.learnMode == LearnMode.ANKI_STEPS) {
            OutlinedTextField(value = learningSteps, onValueChange = { learningSteps = it }, label = { Text("学习步（如 1m 10m）") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        }

        SectionTitle("复习与算法（FSRS-6）")
        OptionPicker("复习排序", ReviewOrder.entries, s.reviewOrder, Format::reviewOrder) { s = s.copy(reviewOrder = it) }
        Text("期望保留率 ${Format.percent(s.desiredRetention)}")
        Slider(
            value = s.desiredRetention.toFloat(),
            onValueChange = { s = s.copy(desiredRetention = (Math.round(it * 100) / 100.0).coerceIn(VocabSettingsSnapshot.MIN_RETENTION, VocabSettingsSnapshot.MAX_RETENTION)) },
            valueRange = VocabSettingsSnapshot.MIN_RETENTION.toFloat()..VocabSettingsSnapshot.MAX_RETENTION.toFloat(),
        )
        Hint("越高复习越频繁；Anki 建议 0.80–0.95。")
        OutlinedTextField(value = relearningSteps, onValueChange = { relearningSteps = it }, label = { Text("重学步（如 10m）") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = maxInterval, onValueChange = { maxInterval = it.filter { c -> c.isDigit() } }, label = { Text("最大间隔（天）") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        LabeledSwitch("间隔模糊", s.fuzz, hint = "把间隔随机前后挪动少量天数，避免同日卡片扎堆") { s = s.copy(fuzz = it) }
        OutlinedTextField(
            value = paramsText,
            onValueChange = {
                paramsText = it
                paramsError = if (FsrsParameters.parse(it) == null) "需要 21 个（或 Anki 23.10–24.11 的 19 个）数字，且在合法区间内" else null
            },
            label = { Text("FSRS 参数（可从 Anki 或 fsrs-optimizer 粘贴）") },
            isError = paramsError != null,
            modifier = Modifier.fillMaxWidth(),
        )
        Message(paramsError, isError = true)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { paramsText = FsrsParameters.DEFAULT.toAnkiString(); paramsError = null }) { Text("恢复默认参数") }
            TextButton(onClick = { confirmReschedule = true }, enabled = !busy) { Text("按日志重排所有卡片") }
        }
        Hint("优化参数：统计页导出复习日志 → 电脑上运行 python -m fsrs_optimizer revlog.csv → 粘贴回这里 → 可选重排。")

        SectionTitle("难词")
        NumberStepper("难词阈值（遗忘次数）", s.leechThreshold, 1, 30) { s = s.copy(leechThreshold = it) }
        OptionPicker("达到阈值后", LeechAction.entries, s.leechAction, Format::leechAction) { s = s.copy(leechAction = it) }

        SectionTitle("发音")
        LabeledSwitch("显示词卡时自动播放发音", s.autoPlayAudio, hint = "只对带发音文件的词条生效；遮盖单词时不自动播放；复习反向卡在显示答案后播放") { s = s.copy(autoPlayAudio = it) }
        Hint(service.pronunciation.statusHint())
        Hint("发音文件来自 Anki 牌组（.apkg）导入（计划 V2，依赖文件选择器契约）；文本粘贴导入只保留 [sound:…] 文件名，没有声音。")

        SectionTitle("复习操作")
        LabeledSwitch("滑动卡面评分", s.gestureGrading, hint = "点一下卡面显示答案；← 重来 · 良好 → · ↑ 简单 · ↓ 困难（抽查：← 不认识 · 认识 →）。按钮仍然可用") { s = s.copy(gestureGrading = it) }
        LabeledSwitch("音量键翻面 / 评分", s.volumeKeyGrading, hint = "任一音量键显示答案；上 = 良好 / 认识，下 = 重来 / 不认识。开启后复习页内音量键不再调节音量") { s = s.copy(volumeKeyGrading = it) }

        SectionTitle("每日提醒")
        val rs = reminder
        when {
            rs == null -> Hint("正在读取提醒状态…")
            !rs.backgroundAllowed -> Hint("宿主未开放后台任务，暂时无法提醒。")
            else -> {
                LabeledSwitch(
                    "每天提醒我复习",
                    rs.enabled,
                    hint = "到点时如果有待复习的卡片就发一条通知，点开直达复习页；没有待复习就不打扰",
                ) { on ->
                    scope.launch {
                        val next = service.guarded({ error = it }) { setReminder(on, rs.hour) } ?: return@launch
                        reminder = next
                        s = s.copy(reminderEnabled = on, reminderHour = next.hour)
                        message = if (on) reminderMessage(next) else "已关闭每日提醒"
                    }
                }
                NumberStepper("提醒时间（点）", rs.hour, 0, 23) { h ->
                    scope.launch {
                        val next = service.guarded({ error = it }) { setReminder(rs.enabled, h) } ?: return@launch
                        reminder = next
                        s = s.copy(reminderHour = h)
                    }
                }
                KeyValueRow("通知权限", permissionLabel(rs))
                if (rs.enabled) KeyValueRow("下次提醒", rs.nextAtMs?.let { Format.dateTime(it) } ?: "—")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (rs.permission == PermissionGrantState.DENIED) {
                        TextButton(onClick = {
                            scope.launch {
                                service.requestReminderPermission()
                                reminder = service.guarded({ error = it }) { reminderStatus() }
                            }
                        }) { Text("申请通知权限") }
                    }
                    if (rs.permission == PermissionGrantState.PERMANENTLY_DENIED || !rs.systemEnabled) {
                        TextButton(onClick = { service.openNotificationSettings() }) { Text("打开系统通知设置") }
                    }
                    TextButton(onClick = {
                        scope.launch {
                            val r = service.guarded({ error = it }) { sendTestReminder() } ?: return@launch
                            message = when (r) {
                                NotificationSendResult.SENT -> "测试提醒已发出"
                                NotificationSendResult.PERMISSION_DENIED -> "没有通知权限，请先授权"
                                NotificationSendResult.SYSTEM_OR_CHANNEL_DISABLED -> "系统已关闭本应用的通知，请到系统设置里打开"
                            }
                            reminder = service.guarded({ error = it }) { reminderStatus() }
                        }
                    }) { Text("发一条测试提醒") }
                }
                Hint("提醒由系统后台任务触发，部分手机会推迟几十分钟；推迟超过 4 小时就跳过当天。首次开启后，宿主可能显示后台保活引导。")
            }
        }

        Button(onClick = {
            val params = FsrsParameters.parse(paramsText)
            val ls = VocabSettings.parseSteps(learningSteps)
            val rs = VocabSettings.parseSteps(relearningSteps)
            val mi = maxInterval.toIntOrNull()
            when {
                params == null -> error = "FSRS 参数无法解析"
                ls == null -> error = "学习步格式不正确（示例：1m 10m）"
                rs == null -> error = "重学步格式不正确（示例：10m）"
                mi == null || mi < 1 -> error = "最大间隔需为正整数"
                else -> {
                    error = null
                    val next = s.copy(fsrsParams = params, learningStepsSeconds = ls.ifEmpty { listOf(60L, 600L) }, relearningStepsSeconds = rs, maxIntervalDays = mi)
                    busy = true
                    scope.launch {
                        try {
                            val ok = service.guarded({ error = it }) { saveSettings(next); true }
                            if (ok == true) {
                                s = next
                                loaded = next
                                message = "设置已保存"
                            }
                        } finally {
                            busy = false
                        }
                    }
                }
            }
        }, enabled = !busy && paramsError == null) { Text("保存设置") }
        OutlinedButton(onClick = { loaded?.let { cur -> s = cur; paramsText = cur.fsrsParams.toAnkiString(); paramsError = null; message = "已还原为上次保存的设置" } }, enabled = !busy) { Text("还原") }
        Hint("词卡学习 ${VocabPlugin.VERSION} · 数据版本 ${VocabSchema.DATA_VERSION}")
    }

    if (confirmReschedule) {
        ConfirmDialog(
            title = "按日志重排所有卡片？",
            text = "用当前已保存的参数重放每张卡的复习记录，重新计算记忆状态与到期日。卡片多时需要几秒钟，过程中请勿退出。",
            confirmLabel = "重排",
            onConfirm = {
                confirmReschedule = false
                busy = true
                scope.launch {
                    try {
                        val n = service.guarded({ error = it }) { rescheduleAllCards() }
                        if (n != null) message = "已重排 $n 张卡片"
                    } finally {
                        busy = false
                    }
                }
            },
            onDismiss = { confirmReschedule = false },
        )
    }
}

/** 通知权限四态的用户文案（计划第 9 节：GRANTED / PARTIAL / DENIED / PERMANENTLY_DENIED 都要明确处理）。 */
private fun permissionLabel(rs: ReminderStatus): String {
    val p = when (rs.permission) {
        PermissionGrantState.GRANTED -> "已授权"
        PermissionGrantState.PARTIAL -> "部分授权"
        PermissionGrantState.DENIED -> "未授权（可再次申请）"
        PermissionGrantState.PERMANENTLY_DENIED -> "已被系统禁止弹窗，需到系统设置里开启"
        null -> "插件清单未声明通知权限"
    }
    return if (rs.systemEnabled) p else "$p · 系统已关闭本应用的通知"
}

private fun reminderMessage(rs: ReminderStatus): String = when {
    rs.canNotify -> "已开启，每天 ${rs.hour} 点提醒"
    rs.permission == PermissionGrantState.PERMANENTLY_DENIED -> "已开启，但通知权限被系统禁止，请到系统设置里开启后才能收到提醒"
    !rs.systemEnabled -> "已开启，但系统关闭了本应用的通知，请到系统设置里打开"
    else -> "已开启，但还没有通知权限，暂时收不到提醒"
}
