package app.andy.domain

/**
 * Parses Android `dumpsys window policy` (and fallback keyguard/power/trust dumps) to determine
 * whether the mirrored device is currently locked or its screen is off/asleep.
 *
 * Returns:
 * - `true` when keyguard is showing/restricting input or the display is off/asleep.
 * - `false` when the output definitively indicates the device is awake and unlocked.
 * - `null` when the output is empty, unrecognized, or indicates the device is still booting.
 */
fun parseAndroidDeviceLocked(output: String): Boolean? {
    if (output.isBlank()) return null

    extractKeyguardDelegateBlock(output)?.let { block ->
        val systemIsReady = parseBooleanField(block, "systemIsReady")
        val bootCompleted = parseBooleanField(block, "bootCompleted")
        if (systemIsReady == false || bootCompleted == false) return null

        val screenState = parseTokenField(block, "screenState")?.uppercase()
        val interactiveState = parseTokenField(block, "interactiveState")?.uppercase()
        val deviceHasKeyguard = parseBooleanField(block, "deviceHasKeyguard")
        val enabled = parseBooleanField(block, "enabled")
        val showing = parseBooleanField(block, "showing")
        val inputRestricted = parseBooleanField(block, "inputRestricted")

        val screenOff = screenState == "SCREEN_STATE_OFF" ||
            screenState == "SCREEN_STATE_TURNING_OFF"
        val asleep = interactiveState == "INTERACTIVE_STATE_SLEEP" ||
            interactiveState == "INTERACTIVE_STATE_ASLEEP" ||
            interactiveState == "INTERACTIVE_STATE_GOING_TO_SLEEP"
        val keyguardActive = (deviceHasKeyguard != false && enabled != false) &&
            (showing == true || inputRestricted == true)

        if (screenOff || asleep || keyguardActive) return true

        val sawRecognizedField = showing != null ||
            inputRestricted != null ||
            screenState != null ||
            interactiveState != null
        if (sawRecognizedField) {
            return hasAdditionalLockedSignal(output)
        }
    }

    return parseFallbackLockState(output)
}

private fun extractKeyguardDelegateBlock(output: String): String? {
    val lines = output.lines()
    val headerIndex = lines.indexOfFirst { it.contains("KeyguardServiceDelegate") }
    if (headerIndex < 0) return null

    val headerLine = lines[headerIndex]
    val headerIndent = leadingSpaces(headerLine)
    val collected = StringBuilder()
    val inlineTail = headerLine.substringAfter("KeyguardServiceDelegate").trim()
    if (inlineTail.isNotEmpty()) {
        collected.appendLine(inlineTail)
    }
    for (index in (headerIndex + 1) until lines.size) {
        val line = lines[index]
        if (line.isBlank()) break
        if (leadingSpaces(line) <= headerIndent) break
        collected.appendLine(line)
    }
    return collected.toString().takeIf { it.isNotBlank() }
}

private fun leadingSpaces(line: String): Int {
    var count = 0
    while (count < line.length && (line[count] == ' ' || line[count] == '\t')) {
        count += if (line[count] == '\t') 4 else 1
    }
    return count
}

private fun hasAdditionalLockedSignal(output: String): Boolean {
    if (parseBooleanField(output, "mShowingLockscreen") == true) return true
    if (parseBooleanField(output, "isStatusBarKeyguard") == true) return true
    if (parseBooleanField(output, "mKeyguardShowing") == true) return true
    if (parseBooleanField(output, "mDreamingLockscreen") == true) return true
    if (parseDeviceLockedToken(output) == true) return true
    return false
}

private fun parseFallbackLockState(output: String): Boolean? {
    val showingLockscreen = parseBooleanField(output, "mShowingLockscreen")
    val statusBarKeyguard = parseBooleanField(output, "isStatusBarKeyguard")
    val keyguardShowing = parseBooleanField(output, "mKeyguardShowing")
    val dreamingLockscreen = parseBooleanField(output, "mDreamingLockscreen")
    val deviceLocked = parseDeviceLockedToken(output)
    val awake = parseBooleanField(output, "mAwake")
    val screenOnEarly = parseBooleanField(output, "mScreenOnEarly")
    val screenOnFully = parseBooleanField(output, "mScreenOnFully")
    val wakefulness = parseTokenField(output, "mWakefulness")?.uppercase()
    val displayPowerState = DISPLAY_POWER_STATE_REGEX.find(output)?.groupValues?.getOrNull(1)?.uppercase()

    val screenOff = screenOnEarly == false ||
        (screenOnFully == false && screenOnEarly != true) ||
        displayPowerState == "OFF" ||
        displayPowerState == "DOZE" ||
        displayPowerState == "DOZE_SUSPEND"
    val asleep = awake == false ||
        wakefulness == "ASLEEP" ||
        wakefulness == "DOZING"
    val locked = showingLockscreen == true ||
        statusBarKeyguard == true ||
        keyguardShowing == true ||
        dreamingLockscreen == true ||
        deviceLocked == true

    if (locked || screenOff || asleep) return true

    val sawAny = showingLockscreen != null ||
        statusBarKeyguard != null ||
        keyguardShowing != null ||
        dreamingLockscreen != null ||
        deviceLocked != null ||
        awake != null ||
        screenOnEarly != null ||
        screenOnFully != null ||
        wakefulness != null ||
        displayPowerState != null
    return if (sawAny) false else null
}

private fun parseBooleanField(text: String, name: String): Boolean? =
    Regex("""\b$name=(true|false)\b""", RegexOption.IGNORE_CASE)
        .find(text)
        ?.groupValues
        ?.getOrNull(1)
        ?.lowercase()
        ?.toBooleanStrictOrNull()

private fun parseTokenField(text: String, name: String): String? =
    Regex("""\b$name=([A-Za-z0-9_]+)\b""")
        .find(text)
        ?.groupValues
        ?.getOrNull(1)

private fun parseDeviceLockedToken(text: String): Boolean? {
    val raw = Regex("""\bdeviceLocked=(0|1|true|false)\b""", RegexOption.IGNORE_CASE)
        .find(text)
        ?.groupValues
        ?.getOrNull(1)
        ?.lowercase()
        ?: return null
    return when (raw) {
        "1", "true" -> true
        "0", "false" -> false
        else -> null
    }
}

private val DISPLAY_POWER_STATE_REGEX =
    Regex("""Display Power:\s*state=([A-Za-z0-9_]+)""", RegexOption.IGNORE_CASE)
