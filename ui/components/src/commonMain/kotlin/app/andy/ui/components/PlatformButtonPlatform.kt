package app.andy.ui.components

/** Host platform family used to pick native-feeling button chrome. */
internal enum class AndyButtonPlatform {
    MacOs,
    Windows,
    Linux,
    Android,
    Web,
}

internal expect fun currentButtonPlatform(): AndyButtonPlatform
