package app.andy.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DeviceLockParsingTest {
    @Test
    fun unlockedAwakeKeyguardServiceDelegateReturnsFalse() {
        val output = """
            WINDOW MANAGER POLICY STATE (dumpsys window policy)
                mSafeMode=false mSystemReady=true mSystemBooted=true
                mKeyguardDelegate:
                  KeyguardServiceDelegate
                    showing=false
                    inputRestricted=false
                    occluded=false
                    secure=true
                    dreaming=false
                    systemIsReady=true
                    deviceHasKeyguard=true
                    enabled=true
                    offReason=OFF_BECAUSE_OF_USER
                    currentUser=0
                    bootCompleted=true
                    screenState=SCREEN_STATE_ON
                    interactiveState=INTERACTIVE_STATE_AWAKE
        """.trimIndent()

        assertEquals(false, parseAndroidDeviceLocked(output))
    }

    @Test
    fun lockedScreenOffReturnsTrue() {
        val output = """
            mKeyguardDelegate:
              KeyguardServiceDelegate
                showing=true
                inputRestricted=true
                occluded=false
                secure=true
                dreaming=false
                systemIsReady=true
                deviceHasKeyguard=true
                enabled=true
                screenState=SCREEN_STATE_OFF
                interactiveState=INTERACTIVE_STATE_SLEEP
        """.trimIndent()

        assertEquals(true, parseAndroidDeviceLocked(output))
    }

    @Test
    fun awakeLockScreenShowingWallpaperOrPinKeepsDisplayVisible() {
        val output = """
            mKeyguardDelegate:
              KeyguardServiceDelegate
                showing=true
                inputRestricted=true
                occluded=false
                secure=true
                dreaming=false
                systemIsReady=true
                deviceHasKeyguard=true
                enabled=true
                screenState=SCREEN_STATE_ON
                interactiveState=INTERACTIVE_STATE_AWAKE
        """.trimIndent()

        assertEquals(false, parseAndroidDeviceLocked(output))
    }

    @Test
    fun screenTurningOffBeforeKeyguardShowsReturnsTrue() {
        val output = """
            mKeyguardDelegate:
              KeyguardServiceDelegate
                showing=false
                inputRestricted=false
                systemIsReady=true
                deviceHasKeyguard=true
                enabled=true
                bootCompleted=true
                screenState=SCREEN_STATE_TURNING_OFF
                interactiveState=INTERACTIVE_STATE_GOING_TO_SLEEP
        """.trimIndent()

        assertEquals(true, parseAndroidDeviceLocked(output))
    }

    @Test
    fun screenOffWithNoKeyguardStillReturnsTrue() {
        val output = """
            mKeyguardDelegate:
              KeyguardServiceDelegate
                showing=false
                inputRestricted=false
                systemIsReady=true
                deviceHasKeyguard=false
                enabled=false
                bootCompleted=true
                screenState=SCREEN_STATE_OFF
                interactiveState=INTERACTIVE_STATE_SLEEP
        """.trimIndent()

        assertEquals(true, parseAndroidDeviceLocked(output))
    }

    @Test
    fun screenAwakeWithNoKeyguardReturnsFalseEvenIfShowingBitStale() {
        val output = """
            mKeyguardDelegate:
              KeyguardServiceDelegate
                showing=true
                inputRestricted=false
                systemIsReady=true
                deviceHasKeyguard=false
                enabled=false
                bootCompleted=true
                screenState=SCREEN_STATE_ON
                interactiveState=INTERACTIVE_STATE_AWAKE
        """.trimIndent()

        assertEquals(false, parseAndroidDeviceLocked(output))
    }

    @Test
    fun inlineKeyguardServiceDelegateLineIsParsed() {
        val lockedAwakeLine = "KeyguardServiceDelegate showing=true screenState=SCREEN_STATE_ON interactiveState=INTERACTIVE_STATE_AWAKE"
        val unlockedAwakeLine = "KeyguardServiceDelegate showing=false screenState=SCREEN_STATE_ON interactiveState=INTERACTIVE_STATE_AWAKE"
        val asleepLine = "KeyguardServiceDelegate showing=false screenState=SCREEN_STATE_OFF interactiveState=INTERACTIVE_STATE_ASLEEP"

        assertFalse(parseAndroidDeviceLocked(lockedAwakeLine) == true)
        assertFalse(parseAndroidDeviceLocked(unlockedAwakeLine) == true)
        assertTrue(parseAndroidDeviceLocked(asleepLine) == true)
    }

    @Test
    fun bootingDeviceReturnsNull() {
        val output = """
            mKeyguardDelegate:
              KeyguardServiceDelegate
                showing=true
                systemIsReady=false
                bootCompleted=false
                screenState=SCREEN_STATE_ON
                interactiveState=INTERACTIVE_STATE_AWAKE
        """.trimIndent()

        assertNull(parseAndroidDeviceLocked(output))
    }

    @Test
    fun legacyPolicyAndPowerFallbacksWork() {
        // Legacy lock flags describe keyguard, not display power: screen-on lock screens stay visible.
        assertEquals(false, parseAndroidDeviceLocked("mShowingLockscreen=true mScreenOnFully=true mAwake=true"))
        assertEquals(false, parseAndroidDeviceLocked("isStatusBarKeyguard=true mAwake=true"))
        assertEquals(true, parseAndroidDeviceLocked("mShowingLockscreen=false mScreenOnEarly=false mScreenOnFully=false"))
        assertEquals(true, parseAndroidDeviceLocked("mWakefulness=Dozing\nDisplay Power: state=DOZE"))
        assertNull(parseAndroidDeviceLocked("User \"Owner\" (id=0): trusted=0, deviceLocked=1"))
        assertEquals(false, parseAndroidDeviceLocked("mShowingLockscreen=false mScreenOnEarly=true mScreenOnFully=true mAwake=true"))
        assertEquals(false, parseAndroidDeviceLocked("mWakefulness=Awake\nDisplay Power: state=ON"))
    }

    @Test
    fun blankOrUnrecognizedOutputReturnsNull() {
        assertNull(parseAndroidDeviceLocked(""))
        assertNull(parseAndroidDeviceLocked("   \n  "))
        assertNull(parseAndroidDeviceLocked("error: device offline"))
    }
}
