package dev.planetarium.sky.capabilities.scheduler

import dev.planetarium.sky.pluginapi.BackgroundPolicy
import dev.planetarium.sky.pluginapi.DeferredFeatureException
import dev.planetarium.sky.pluginapi.ExactScheduleOutcome
import dev.planetarium.sky.pluginapi.ForegroundTask
import dev.planetarium.sky.pluginapi.PluginManifestMeta
import dev.planetarium.sky.pluginapi.TaskResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class M5TaskSchedulerAndBootRestoreTest {

    @get:Rule
    val tmpFolder = TemporaryFolder()

    private class FakeSchedulerPlatformDriver(
        var canExact: Boolean = true,
    ) : SchedulerPlatformDriver {
        val oneOffEnqueued = mutableListOf<Triple<String, String, Long>>()
        val periodicEnqueued = mutableListOf<Triple<String, String, Long>>()
        val cancelledTasks = mutableListOf<Pair<String, String>>()
        val cancelledPlugins = mutableListOf<String>()
        val scheduledAlarms = linkedMapOf<String, Pair<Long, Boolean>>() // "$pluginId:$alarmId" -> (triggerAt, exact)

        override fun canScheduleExactAlarms(): Boolean = canExact

        override fun enqueueOneOffWork(
            pluginId: String,
            taskId: String,
            taskType: String,
            initialDelayMs: Long,
            params: Map<String, String>,
            replaceExisting: Boolean,
        ) {
            oneOffEnqueued += Triple(pluginId, taskId, initialDelayMs)
        }

        override fun enqueuePeriodicWork(
            pluginId: String,
            taskId: String,
            taskType: String,
            intervalMinutes: Long,
            params: Map<String, String>,
            replaceExisting: Boolean,
        ) {
            periodicEnqueued += Triple(pluginId, taskId, intervalMinutes)
        }

        override fun cancelWorkForTask(pluginId: String, taskId: String) {
            cancelledTasks += (pluginId to taskId)
        }

        override fun cancelAllWorkForPlugin(pluginId: String) {
            cancelledPlugins += pluginId
        }

        override fun setAlarm(
            pluginId: String,
            alarmId: String,
            taskType: String,
            triggerAtEpochMillis: Long,
            params: Map<String, String>,
            exact: Boolean,
        ) {
            scheduledAlarms["$pluginId:$alarmId"] = (triggerAtEpochMillis to exact)
        }

        override fun cancelAlarm(pluginId: String, alarmId: String) {
            scheduledAlarms.remove("$pluginId:$alarmId")
        }
    }

    private fun meta(id: String, policy: BackgroundPolicy) = PluginManifestMeta(
        id = id,
        displayName = id,
        packageName = "dev.planetarium.sky.plugin.$id",
        dataVersion = 1,
        sensitive = false,
        background = policy,
        permissions = emptySet(),
    )

    @Test
    fun `policy enforcement blocks undeclared tasks, enforces 15min periodic minimum, and guards D-06`() = runTest {
        val stateFile = File(tmpFolder.newFolder("sched1"), "ledger.json")
        val driver = FakeSchedulerPlatformDriver()
        val mgr = KernelTaskSchedulerManager(stateFile = stateFile, driver = driver)

        val noneSched = mgr.schedulerForPlugin(meta("p_none", BackgroundPolicy.None))
        try {
            noneSched.scheduleOneOff("t1", "sync")
            fail("Expected BackgroundPolicy.None to reject scheduleOneOff")
        } catch (_: IllegalStateException) {
        }

        val defSched = mgr.schedulerForPlugin(meta("p_def", BackgroundPolicy.Deferrable))
        try {
            defSched.schedulePeriodic("p1", "sync", intervalMinutes = 10L)
            fail("Expected < 15m periodic interval to fail")
        } catch (_: IllegalArgumentException) {
        }
        defSched.schedulePeriodic("p1", "sync", intervalMinutes = 15L)
        assertEquals(1, driver.periodicEnqueued.size)

        try {
            defSched.scheduleExact("a1", "remind", triggerAtEpochMillis = 999_000L)
            fail("Expected Deferrable plugin to reject scheduleExact")
        } catch (_: IllegalStateException) {
        }

        try {
            defSched.submitForeground(object : ForegroundTask {})
            fail("Expected D-06 ForegroundTask to throw DeferredFeatureException")
        } catch (e: DeferredFeatureException) {
            assertEquals("D-06", e.deferredId)
        }
    }

    @Test
    fun `checkpoint resume, quota accounting, and BOOT_COMPLETED exact alarm restoration`() = runTest {
        val dir = tmpFolder.newFolder("sched_boot")
        val stateFile = File(dir, "ledger.bin")
        var nowMs = 1_000_000L
        val eligiblePlugins = mutableSetOf("p_exact")

        val driver1 = FakeSchedulerPlatformDriver(canExact = true)
        var observedPrevCheckpoint: String? = null
        val executedAlarms = mutableListOf<String>()

        val mgr1 = KernelTaskSchedulerManager(
            stateFile = stateFile,
            driver = driver1,
            clockEpochMs = { nowMs },
            isPluginEligibleToRun = { it in eligiblePlugins },
            taskExecutor = { pid, tid, _, attempt, isExact, _, ctx ->
                if (isExact) {
                    executedAlarms += "$pid:$tid"
                    nowMs += 15L
                    TaskResult.SUCCESS
                } else {
                    if (attempt == 0) {
                        assertNull(ctx.readCheckpoint())
                        ctx.saveCheckpoint("cursor=42")
                        nowMs += 25L
                        TaskResult.RETRY
                    } else {
                        observedPrevCheckpoint = ctx.readCheckpoint()
                        nowMs += 35L
                        TaskResult.SUCCESS
                    }
                }
            },
        )

        val exactPlugin = meta("p_exact", BackgroundPolicy.Exact)
        val deadPlugin = meta("p_disabled", BackgroundPolicy.Exact)
        eligiblePlugins += "p_disabled"

        val sched = mgr1.schedulerForPlugin(exactPlugin)
        sched.scheduleOneOff("job_cp", "import_batch")

        // First attempt saves checkpoint and returns RETRY
        val r0 = mgr1.handleTriggeredTask("p_exact", "job_cp", "import_batch", 0, false, emptyMap())
        assertEquals(TaskResult.RETRY, r0)

        // Second attempt resumes from checkpoint, succeeds, and clears checkpoint
        val r1 = mgr1.handleTriggeredTask("p_exact", "job_cp", "import_batch", 1, false, emptyMap())
        assertEquals(TaskResult.SUCCESS, r1)
        assertEquals("cursor=42", observedPrevCheckpoint)

        // Schedule 3 exact alarms: 1 future, 1 overdue at reboot, and 1 belonging to disabled plugin
        assertEquals(
            ExactScheduleOutcome.SCHEDULED_EXACT,
            sched.scheduleExact("future_1", "remind", triggerAtEpochMillis = 2_000_000L),
        )
        assertEquals(
            ExactScheduleOutcome.SCHEDULED_EXACT,
            sched.scheduleExact("overdue_1", "remind", triggerAtEpochMillis = 1_100_000L),
        )
        mgr1.schedulerForPlugin(deadPlugin).scheduleExact("dead_1", "remind", triggerAtEpochMillis = 2_500_000L)

        // Simulate device reboot at t = 1_200_000L with `p_disabled` now disabled
        eligiblePlugins.remove("p_disabled")
        nowMs = 1_200_000L
        val driverAfterBoot = FakeSchedulerPlatformDriver(canExact = true)

        val mgrAfterBoot = KernelTaskSchedulerManager(
            stateFile = stateFile,
            driver = driverAfterBoot,
            clockEpochMs = { nowMs },
            isPluginEligibleToRun = { it in eligiblePlugins },
            taskExecutor = { pid, tid, _, _, _, _, _ ->
                executedAlarms += "$pid:$tid"
                nowMs += 10L
                TaskResult.SUCCESS
            },
        )

        val restoredCount = mgrAfterBoot.restoreExactAlarmsOnBoot()
        assertEquals(1, restoredCount)
        assertTrue("Future alarm must be re-registered on boot", driverAfterBoot.scheduledAlarms.containsKey("p_exact:future_1"))
        assertFalse("Disabled plugin alarm must be dropped", driverAfterBoot.scheduledAlarms.containsKey("p_disabled:dead_1"))
        assertEquals(listOf("p_exact:overdue_1"), executedAlarms)

        val quota = mgrAfterBoot.quotaForPlugin("p_exact")
        assertEquals(2L, quota.deferrableRunCount)
        assertEquals(1L, quota.exactRunCount)
        assertTrue(quota.totalDurationMs >= 70L)
        assertEquals(1, quota.activeScheduledCount)
    }

    @Test
    fun `M5 15-minute background self-test records both WorkManager and ExactAlarm drift`() = runTest {
        val stateFile = File(tmpFolder.newFolder("sched_self"), "ledger.bin")
        var nowMs = 10_000_000L
        val driver = FakeSchedulerPlatformDriver(canExact = true)
        var completedCallbackCount = 0

        val mgr = KernelTaskSchedulerManager(
            stateFile = stateFile,
            driver = driver,
            clockEpochMs = { nowMs },
            onSelfTestMilestone = { _, finishedBoth ->
                if (finishedBoth) completedCallbackCount += 1
            },
        )

        val started = mgr.startBackgroundSelfTest(delayMinutes = 15L)
        assertEquals("RUNNING", started.status)
        val expectedTarget = 10_000_000L + 15L * 60_000L
        assertEquals(expectedTarget, started.deferrableTargetEpochMs)
        assertEquals(expectedTarget, started.exactTargetEpochMs)

        // Exact alarm triggers 1 second after target
        nowMs = expectedTarget + 1_000L
        mgr.handleTriggeredTask(
            pluginId = KernelTaskSchedulerManager.SELF_TEST_PLUGIN_ID,
            taskId = KernelTaskSchedulerManager.SELF_TEST_TASK_ID,
            taskType = KernelTaskSchedulerManager.SELF_TEST_TASK_TYPE,
            runAttemptCount = 0,
            isExactAlarm = true,
            params = emptyMap(),
        )
        assertEquals(0, completedCallbackCount)

        // WorkManager task triggers 14 seconds after target
        nowMs = expectedTarget + 14_000L
        mgr.handleTriggeredTask(
            pluginId = KernelTaskSchedulerManager.SELF_TEST_PLUGIN_ID,
            taskId = KernelTaskSchedulerManager.SELF_TEST_TASK_ID,
            taskType = KernelTaskSchedulerManager.SELF_TEST_TASK_TYPE,
            runAttemptCount = 0,
            isExactAlarm = false,
            params = emptyMap(),
        )
        assertEquals(1, completedCallbackCount)

        val finalState = mgr.currentSelfTestState()
        assertEquals("COMPLETED", finalState.status)
        val reportNote = finalState.formatReportNote()
        assertTrue(reportNote.contains("+14s"))
        assertTrue(reportNote.contains("准时"))
    }
}
