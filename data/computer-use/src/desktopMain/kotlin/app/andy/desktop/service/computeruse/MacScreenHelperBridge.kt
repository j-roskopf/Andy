package app.andy.desktop.service.computeruse

/**
 * Public read-only bridge exposing macOS Accessibility focus & display geometry
 * from `:data:computer-use` to `:data:agents` (for Network Access Screen Sharing helper routes).
 */
object MacScreenHelperBridge {
    fun isMacOs(): Boolean = MacOsComputerUseNative.isSupported()

    fun isAccessibilityTrusted(): Boolean =
        isMacOs() && MacOsComputerUseNative.isAccessibilityTrusted()

    fun displayGeometryJson(): String =
        if (isMacOs()) MacOsComputerUseNative.displayGeometryJson() else "[]"

    fun focusedElementJson(): String =
        if (isMacOs()) MacOsComputerUseNative.focusedAppInfo() else """{"error":"unsupported"}"""
}
