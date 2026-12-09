import kotlin.experimental.ExperimentalNativeApi
import platform.UIKit.UIDevice

@OptIn(ExperimentalNativeApi::class)
actual fun isDebugMode(): Boolean = kotlin.native.Platform.isDebugBinary

actual fun getPlatform(): Platform = IOSPlatform()

class IOSPlatform : Platform {
    override val name: String = UIDevice.currentDevice.systemName() + " " + UIDevice.currentDevice.systemVersion
}
