package app.andy.ui.components

internal actual fun currentButtonPlatform(): AndyButtonPlatform = hostButtonPlatform

private val hostButtonPlatform: AndyButtonPlatform by lazy {
    val os = System.getProperty("os.name").orEmpty().lowercase()
    when {
        os.contains("mac") || os.contains("darwin") -> AndyButtonPlatform.MacOs
        os.contains("win") -> AndyButtonPlatform.Windows
        else -> AndyButtonPlatform.Linux
    }
}
