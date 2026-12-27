package app.andy.domain

/**
 * Parses Android `dumpsys window policy` (and fallback keyguard/power dumps) to determine
 * whether the mirrored device's display is off/asleep.
 *
 * A locked device with the display on returns `false`: the lock screen is still visible, so the
 * mirror must keep streaming it. The "Device locked" placeholder is reserved for a display that is
 * actually off, where the stream has no visible pixels to show.
 *
 * Returns:
 * - `true` when the display is off/asleep/dozing.
 * - `false` when the output definitively indicates the display is on, regardless of keyguard.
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

        val screenOff = screenState == "SCREEN_STATE_OFF" ||
            screenState == "SCREEN_STATE_TURNING_OFF" ||
            screenState == "SCREEN_STATE_DOZE" ||
            screenState == "SCREEN_STATE_DOZING" ||
            screenState == "SCREEN_STATE_DOZE_SUSPEND"
        val asleep = interactiveState == "INTERACTIVE_STATE_SLEEP" ||
            interactiveState == "INTERACTIVE_STATE_ASLEEP" ||
            interactiveState == "INTERACTIVE_STATE_GOING_TO_SLEEP" ||
            interactiveState == "INTERACTIVE_STATE_DOZE" ||
            interactiveState == "INTERACTIVE_STATE_DOZING"

        if (screenOff || asleep) return true

        val screenOn = screenState == "SCREEN_STATE_ON" ||
            screenState == "SCREEN_STATE_TURNING_ON" ||
            interactiveState == "INTERACTIVE_STATE_AWAKE" ||
            interactiveState == "INTERACTIVE_STATE_WAKING_UP"
        if (screenOn) return false
    }

    return parseFallbackDisplayOff(output)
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

private fun parseFallbackDisplayOff(output: String): Boolean? {
    val awake = parseBooleanField(output, "mAwake")
    val screenOnEarly = parseBooleanField(output, "mScreenOnEarly")
    val screenOnFully = parseBooleanField(output, "mScreenOnFully")
    val wakefulness = parseTokenField(output, "mWakefulness")?.uppercase()
    val displayPowerState = DISPLAY_POWER_STATE_REGEX.find(output)?.groupValues?.getOrNull(1)?.uppercase()

    val screenOff = screenOnEarly == false ||
        (screenOnFully == false && screenOnEarly != true) ||
        displayPowerState == "OFF" ||
        displayPowerState == "DOZE" ||
        displayPowerState == "DOZING" ||
        displayPowerState == "DOZE_SUSPEND"
    val asleep = awake == false ||
        wakefulness == "ASLEEP" ||
        wakefulness == "DOZE" ||
        wakefulness == "DOZING"
    if (screenOff || asleep) return true

    val displayOn = screenOnEarly == true ||
        screenOnFully == true ||
        displayPowerState == "ON" ||
        awake == true ||
        wakefulness == "AWAKE"
    return if (displayOn) false else null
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

private val DISPLAY_POWER_STATE_REGEX =
    Regex("""Display Power:\s*state=([A-Za-z0-9_]+)""", RegexOption.IGNORE_CASE)
