package app.andy.desktop.service.mirror

import app.andy.desktop.service.CommandRunner
import app.andy.model.AndroidDevice
import app.andy.model.MdnsService
import app.andy.model.SdkDiscovery
import app.andy.service.CommandResult
import app.andy.service.DeviceService
import app.andy.service.MirrorFrame
import app.andy.service.MirrorInput
import app.andy.service.MirrorRendererMode
import app.andy.service.MirrorVideoConfig
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopMirrorLockStateTest {
    @Test
    fun lockMonitorPublishesLockAndUnlockTransitionsAndClearsCpuPixels() = runBlocking {
        val policyOutput = AtomicReference(LOCKED_POLICY)
        val policyQueries = AtomicInteger(0)
        val runner = CommandRunner { command, _ ->
            if (command.contains("dumpsys") && command.contains("policy")) {
                policyQueries.incrementAndGet()
                CommandResult.success(policyOutput.get())
            } else {
                // Fail scrcpy setup cleanly so the test exercises only the lock-state monitor.
                CommandResult.failure("stub")
            }
        }
        val engine = DesktopMirrorEngine(
            runner = runner,
            devices = StubDeviceService(adb = "/usr/bin/true"),
            lockStatePollMillis = 25L,
        )
        try {
            val result = engine.connect(
                serial = "device-lock-test",
                config = MirrorVideoConfig(rendererMode = MirrorRendererMode.Legacy),
            )
            assertTrue(result.isSuccess, result.stderr)

            // Connecting to an already-locked device publishes deviceLocked=true immediately.
            val lockedSession = withTimeout(5_000) {
                engine.session.first { it?.deviceLocked == true }
            }
            assertEquals("device-lock-test", lockedSession?.serial)

            // Unlock transitions deviceLocked back to false.
            policyOutput.set(UNLOCKED_POLICY)
            val unlockedSession = withTimeout(5_000) {
                engine.session.first { it != null && !it.deviceLocked }
            }
            assertFalse(unlockedSession!!.deviceLocked)

            // Seed a non-black CPU frame, then lock again — pixels must be cleared to opaque black.
            val redPixel = 0xffff0000.toInt()
            engine.frames.value = MirrorFrame(4, 4, IntArray(16) { redPixel }, frameNumber = 10)
            policyOutput.set(LOCKED_POLICY)
            withTimeout(5_000) {
                engine.session.first { it?.deviceLocked == true }
            }
            val cleared = engine.frames.value
            assertEquals(4, cleared.width)
            assertEquals(4, cleared.height)
            assertTrue(cleared.argb.all { it == 0xff000000.toInt() }, "CPU frame pixels must be wiped on lock")

            // Sending Power triggers prompt re-polling.
            val queriesBeforePower = policyQueries.get()
            policyOutput.set(UNLOCKED_POLICY)
            engine.sendInput(MirrorInput.Power)
            withTimeout(5_000) {
                engine.session.first { it != null && !it.deviceLocked }
            }
            assertTrue(policyQueries.get() > queriesBeforePower)
        } finally {
            engine.disconnect(immediate = true)
        }
    }

    @Test
    fun screenOnLockScreenStaysVisibleInsteadOfPublishingLockedState() = runBlocking {
        val policyQueries = AtomicInteger(0)
        val runner = CommandRunner { command, _ ->
            if (command.contains("dumpsys") && command.contains("policy")) {
                policyQueries.incrementAndGet()
                CommandResult.success(SCREEN_ON_LOCKED_POLICY)
            } else {
                CommandResult.failure("stub")
            }
        }
        val engine = DesktopMirrorEngine(
            runner = runner,
            devices = StubDeviceService(adb = "/usr/bin/true"),
            lockStatePollMillis = 25L,
        )
        try {
            val result = engine.connect(
                serial = "device-lockscreen-test",
                config = MirrorVideoConfig(rendererMode = MirrorRendererMode.Legacy),
            )
            assertTrue(result.isSuccess, result.stderr)
            withTimeout(5_000) { engine.session.first { it != null } }

            val redPixel = 0xffff0000.toInt()
            engine.frames.value = MirrorFrame(4, 4, IntArray(16) { redPixel }, frameNumber = 10)
            withTimeout(5_000) {
                while (policyQueries.get() < 3) delay(10)
            }

            assertFalse(engine.session.value?.deviceLocked ?: true)
            assertTrue(
                engine.frames.value.argb.all { it == redPixel },
                "A screen-on lock screen must keep streaming instead of wiping pixels",
            )
        } finally {
            engine.disconnect(immediate = true)
        }
    }

    private class StubDeviceService(private val adb: String) : DeviceService {
        override suspend fun discoverSdk(): SdkDiscovery = SdkDiscovery(
            sdkPath = null,
            adbPath = adb,
            emulatorPath = null,
            sdkManagerPath = null,
            avdManagerPath = null,
        )
        override suspend fun listDevices(): List<AndroidDevice> = emptyList()
        override suspend fun shell(serial: String, command: List<String>): CommandResult = CommandResult.success("")
        override suspend fun emu(serial: String, command: List<String>): CommandResult = CommandResult.success("")
        override suspend fun pair(host: String, port: Int, code: String): CommandResult = CommandResult.success("")
        override suspend fun connect(host: String, port: Int): CommandResult = CommandResult.success("")
        override suspend fun disconnect(serial: String): CommandResult = CommandResult.success("")
        override suspend fun listMdnsServices(): List<MdnsService> = emptyList()
        override suspend fun mdnsAvailable(): Boolean = false
        override suspend fun generatePairingQr(content: String): ByteArray? = null
    }

    private companion object {
        val LOCKED_POLICY = """
            mKeyguardDelegate:
              KeyguardServiceDelegate
                showing=true
                inputRestricted=true
                systemIsReady=true
                deviceHasKeyguard=true
                enabled=true
                bootCompleted=true
                screenState=SCREEN_STATE_OFF
                interactiveState=INTERACTIVE_STATE_SLEEP
        """.trimIndent()

        val SCREEN_ON_LOCKED_POLICY = """
            mKeyguardDelegate:
              KeyguardServiceDelegate
                showing=true
                inputRestricted=true
                systemIsReady=true
                deviceHasKeyguard=true
                enabled=true
                bootCompleted=true
                screenState=SCREEN_STATE_ON
                interactiveState=INTERACTIVE_STATE_AWAKE
        """.trimIndent()

        val UNLOCKED_POLICY = """
            mKeyguardDelegate:
              KeyguardServiceDelegate
                showing=false
                inputRestricted=false
                systemIsReady=true
                deviceHasKeyguard=true
                enabled=true
                bootCompleted=true
                screenState=SCREEN_STATE_ON
                interactiveState=INTERACTIVE_STATE_AWAKE
        """.trimIndent()
    }
}
