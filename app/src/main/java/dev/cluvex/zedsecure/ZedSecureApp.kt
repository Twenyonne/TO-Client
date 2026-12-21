package dev.cluvex.zedsecure

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.svg.SvgDecoder
import dev.cluvex.zedsecure.core.XrayController
import dev.cluvex.zedsecure.core.platform.LocaleManager
import dev.cluvex.zedsecure.data.settings.SettingsRepository
import dev.cluvex.zedsecure.di.AppContainer

class ZedSecureApp : Application(), SingletonImageLoader.Factory {
    @Volatile
    private var containerRef: AppContainer? = null
    val container: AppContainer
        get() = containerRef ?: synchronized(this) {
            containerRef ?: AppContainer(this).also { containerRef = it }
        }

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(LocaleManager.wrap(base, SettingsRepository.readLanguageTag(base)))
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        LocaleManager.reassert(SettingsRepository.readLanguageTag(this))
    }

    override fun onCreate() {
        super.onCreate()
        dev.cluvex.zedsecure.core.CrashRecorder.install(this)

        com.toclient.android.AppVersion.install(BuildConfig.VERSION_NAME)
        com.toclient.android.AppDistributionConfig.install(
            isPlayBuild = BuildConfig.IS_PLAY_BUILD,
            updateRepo = BuildConfig.UPDATE_REPO,
            isTestBuild = BuildConfig.IS_TEST_BUILD,
        )
        com.toclient.android.MainActivity.corePreload = { container }
        com.toclient.android.MainActivity.coreInstaller = { activity ->
            com.toclient.integration.ZedSecureCoreBridge(activity)
        }
        XrayController.warmUp(this)
        Thread({ runCatching { container } }, "to-container-init").apply { isDaemon = true }.start()
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components { add(SvgDecoder.Factory()) }
            .build()
}
