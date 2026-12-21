package com.toclient.android.ui

import android.app.Application
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Build
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.TextView
import com.toclient.android.MainActivity
import com.toclient.android.WireguardFormInput
import com.toclient.android.activeGamingProfile
import com.toclient.android.buildWireguardConfPayload
import com.toclient.android.gamingProfiles
import com.toclient.android.isAmneziaProfile
import com.toclient.android.isDetectedGamePackage
import com.toclient.android.isGamingProfile
import com.toclient.android.showQuickMtuDialog
import com.toclient.android.switchWorkspaceMode
import com.toclient.ui.bridge.UiCoreBridge
import com.toclient.ui.state.ConnectionState
import com.toclient.ui.state.PerAppMode
import com.toclient.ui.state.PerAppPolicy
import com.toclient.ui.state.ProfileId
import com.toclient.ui.state.ProfileSource
import com.toclient.ui.state.UiFixtures
import com.toclient.ui.state.VpnProfile
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowAlertDialog

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w390dp-h844dp-xhdpi")
class DualGamingModeUiTest {
    private fun get(host: Any, name: String): Any? =
        host.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(host)

    private fun set(host: Any, name: String, value: Any?) {
        host.javaClass.getDeclaredField(name).apply { isAccessible = true }.set(host, value)
    }

    private fun call(host: MainActivity, name: String, vararg args: Any?): Any? =
        MainActivity::class.java.declaredMethods
            .single { it.name.substringBefore('-') == name && it.parameterCount == args.size }
            .apply { isAccessible = true }
            .invoke(host, *args)

    private fun views(v: View): List<View> =
        listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()

    private fun labels(v: View): List<String> =
        views(v).filterIsInstance<TextView>().map { it.text.toString() }

    private fun content(h: MainActivity): ViewGroup =
        (get(h, "contentScroll") as ScrollView).getChildAt(0) as ViewGroup

    private fun host(block: (MainActivity) -> Unit) {
        MainActivity.coreInstaller = null
        MainActivity.corePreload = null
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        activity.attachCore(object : UiCoreBridge {})
        val base = UiFixtures.populated()
        val bypassProfile = base.profiles.first { it.id == base.selectedProfileId }.copy(
            name = "Germany VLESS",
            protocolLabel = "VLESS",
            transportLabel = "TCP",
            securityLabel = "Reality",
        )
        val awgProfile = bypassProfile.copy(
            id = ProfileId("awg-gaming-1"),
            name = "Frankfurt AmneziaWG",
            protocolLabel = "AmneziaWG",
            transportLabel = "UDP",
            securityLabel = "Noise + AWG",
            endpointLabel = "185.10.20.30:51820",
            mtu = 1360,
            source = ProfileSource.Manual,
            perApp = PerAppPolicy(PerAppMode.ONLY_SELECTED, setOf("com.tencent.ig")),
        )
        val wgProfile = bypassProfile.copy(
            id = ProfileId("wg-gaming-2"),
            name = "Bahrain WireGuard",
            protocolLabel = "WireGuard",
            transportLabel = "UDP",
            securityLabel = "Noise",
            endpointLabel = "198.51.100.12:51820",
            mtu = 1420,
            source = ProfileSource.Manual,
        )
        activity.applyUiSnapshot(
            base.copy(
                profiles = listOf(bypassProfile, awgProfile, wgProfile) +
                    base.profiles.filterNot { it.id == bypassProfile.id },
                selectedProfileId = bypassProfile.id,
            ),
        )
        shadowOf(Looper.getMainLooper()).idle()
        try {
            block(activity)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun `gaming palette defines distinct obsidian dark and glacier light surfaces`() {
        val dark = ToPalette.gaming(light = false)
        val light = ToPalette.gaming(light = true)
        assertFalse(dark.isLight)
        assertTrue(light.isLight)
        assertNotEquals(dark.background, light.background)
        assertNotEquals(dark.primary, ToPalette.Dark.primary)
        assertNotEquals(light.primary, ToPalette.Light.primary)
    }

    @Test
    fun `gaming icons render non-background pixels cleanly`() = host { h ->
        val palette = ToPalette.gaming(false)
        for (iconType in listOf(ToIcon.GAMEPAD, ToIcon.SHIELD, ToIcon.TUNE)) {
            val view = ToIconView(h, iconType, palette.primary)
            view.measure(
                View.MeasureSpec.makeMeasureSpec(h.dp(32), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h.dp(32), View.MeasureSpec.EXACTLY),
            )
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)
            val bmp = Bitmap.createBitmap(view.measuredWidth, view.measuredHeight, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(palette.background)
            view.draw(Canvas(bmp))
            val pixels = IntArray(bmp.width * bmp.height)
            bmp.getPixels(pixels, 0, bmp.width, 0, 0, bmp.width, bmp.height)
            assertTrue("Icon $iconType should draw pixels", pixels.any { it != palette.background })
            bmp.recycle()
        }
    }

    @Test
    fun `connection orb renders gaming mode dial without crashing and preserves motion`() = host { h ->
        val orb = ConnectionOrbView(h).apply {
            palette = ToPalette.gaming(false)
            gamingMode = true
            state = OrbState.CONNECTED
        }
        orb.measure(
            View.MeasureSpec.makeMeasureSpec(h.dp(248), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h.dp(248), View.MeasureSpec.EXACTLY),
        )
        orb.layout(0, 0, orb.measuredWidth, orb.measuredHeight)
        set(orb, "phase", 0.55f)
        val bmp = Bitmap.createBitmap(orb.measuredWidth, orb.measuredHeight, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.BLACK)
        orb.draw(Canvas(bmp))
        val pixels = IntArray(bmp.width * bmp.height)
        bmp.getPixels(pixels, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        assertTrue(pixels.any { it != Color.BLACK })
        bmp.recycle()

        val snap = orb.captureMotionSnapshot()
        val nextOrb = ConnectionOrbView(h).apply {
            gamingMode = true
            restoreMotionSnapshot(snap)
        }
        assertEquals(0.55f, get(nextOrb, "phase") as Float, 0.01f)
    }

    @Test
    fun `switching between bypass and gaming mode swaps palette, backdrop, labels, and remembers profile`() = host { h ->
        set(h, "persian", false)
        h.switchWorkspaceMode(false)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(h.isGamingMode)
        assertNotNull(h.window.decorView.findViewWithTag<View>("mode:switcher"))

        h.switchWorkspaceMode(true)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(h.isGamingMode)
        assertEquals(ProfileId("awg-gaming-1"), h.activeGamingProfile()?.id)

        val decorRoot = (h.findViewById<ViewGroup>(android.R.id.content)).getChildAt(0) as FrameLayout
        assertTrue(views(decorRoot).any { it is GamingBackdropView })
        assertNotNull(h.window.decorView.findViewWithTag<View>("home:gaming_badge"))
        assertNotNull(h.window.decorView.findViewWithTag<View>("home:gaming_quick_card"))
        val bottomNavTexts = labels(decorRoot.getChildAt(decorRoot.childCount - 1))
        assertTrue(bottomNavTexts.contains("Gaming"))
        assertTrue(bottomNavTexts.contains("WireGuard"))

        // Switch back to Bypass and verify Germany VLESS was remembered
        h.switchWorkspaceMode(false)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(h.isGamingMode)
        assertTrue(labels(content(h)).contains("Germany VLESS"))
    }

    @Test
    fun `gaming home shows opposite mode banner when bypass tunnel is active and mtu dialog updates profile`() = host { h ->
        set(h, "persian", false)
        h.switchWorkspaceMode(true)
        shadowOf(Looper.getMainLooper()).idle()

        var updatedMtu: Int? = null
        var disconnected = false
        h.attachCore(object : UiCoreBridge {
            override fun onProfileUpdated(profile: VpnProfile) {
                updatedMtu = profile.mtu
            }

            override fun onDisconnectRequested() {
                disconnected = true
            }
        })

        // Simulate active Bypass connection while in Gaming UI
        val bypass = h.gamingProfiles().let { gaming ->
            UiFixtures.populated().profiles.first().copy(
                id = ProfileId("bypass-live"),
                name = "Bypass Node",
                protocolLabel = "VLESS",
            )
        }
        val currentBase = UiFixtures.populated()
        h.applyUiSnapshot(
            currentBase.copy(
                profiles = listOf(bypass) + h.gamingProfiles(),
                runningProfile = bypass,
                connection = ConnectionState.Connected(bypass.id, System.currentTimeMillis(), 1),
            ),
        )
        shadowOf(Looper.getMainLooper()).idle()

        val banner = h.window.decorView.findViewWithTag<View>("home:opposite_mode_banner")
        assertNotNull(banner)
        assertTrue(labels(banner!!).any { it.contains("Bypass") })
        val disconnectBtn = views(banner).filterIsInstance<TextView>().first { it.text.toString() == "Disconnect" }
        disconnectBtn.performClick()
        assertTrue(disconnected)

        // Quick MTU dialog updates selected gaming profile MTU
        val gamingProf = h.activeGamingProfile()!!
        h.showQuickMtuDialog(gamingProf)
        shadowOf(Looper.getMainLooper()).idle()
        val mtuDialog = ShadowAlertDialog.getLatestAlertDialog()
        assertTrue(mtuDialog.isShowing)
        val mtu1280 = views(mtuDialog.window!!.decorView).filterIsInstance<TextView>()
            .first { it.text.toString() == "MTU 1280" }
        var clickableRow: View = mtu1280
        while (!clickableRow.isClickable) clickableRow = clickableRow.parent as View
        clickableRow.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1280, updatedMtu)
    }

    @Test
    fun `gaming profiles screen filters wireguard configs and builder formats valid amneziawg ini`() = host { h ->
        set(h, "persian", false)
        h.switchWorkspaceMode(true)
        val profilesScreen = MainActivity::class.java.declaredClasses
            .single { it.simpleName == "Screen" }
            .enumConstants!!.single { it.toString() == "PROFILES" }
        call(h, "navigateRoot", profilesScreen)
        shadowOf(Looper.getMainLooper()).idle()

        val root = content(h)
        assertNotNull(root.findViewWithTag<View>("profiles:gaming_quick_bar"))
        val allTexts = labels(root)
        assertTrue(allTexts.contains("Frankfurt AmneziaWG"))
        assertTrue(allTexts.contains("Bahrain WireGuard"))
        assertFalse(allTexts.contains("Germany VLESS"))
        assertTrue(h.isAmneziaProfile(h.gamingProfiles().first { it.id == ProfileId("awg-gaming-1") }))
        assertFalse(h.isGamingProfile(null))

        val validConf = buildWireguardConfPayload(
            WireguardFormInput(
                name = "Dubai Ping",
                privateKey = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
                address = "10.8.0.2/32",
                dns = "1.1.1.1",
                mtu = 1360,
                peerPublicKey = "BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB=",
                endpoint = "185.10.20.30:51820",
                allowedIps = "0.0.0.0/0, ::/0",
                keepalive = 15,
                presharedKey = "",
                amneziaEnabled = true,
            ),
        ).getOrThrow()
        assertTrue(validConf.contains("# Dubai Ping"))
        assertTrue(validConf.contains("[Interface]"))
        assertTrue(validConf.contains("Jc = 4"))
        assertTrue(validConf.contains("H4 = 1004"))
        assertTrue(validConf.contains("[Peer]"))
        assertTrue(validConf.contains("Endpoint = 185.10.20.30:51820"))

        val invalidConf = buildWireguardConfPayload(
            WireguardFormInput(
                name = "Bad",
                privateKey = "short",
                address = "10.8.0.2/32",
                dns = "1.1.1.1",
                mtu = 1360,
                peerPublicKey = "BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB=",
                endpoint = "bad-endpoint",
                allowedIps = "0.0.0.0/0",
                keepalive = 15,
                presharedKey = "",
                amneziaEnabled = false,
            ),
        )
        assertTrue(invalidConf.isFailure)
    }

    @Test
    fun `detected game package matcher recognizes popular mobile games and android category`() {
        assertTrue(isDetectedGamePackage("com.tencent.ig", null))
        assertTrue(isDetectedGamePackage("com.activision.callofduty.shooter", null))
        assertTrue(isDetectedGamePackage("com.mobile.legends", null))
        assertFalse(isDetectedGamePackage("com.whatsapp", null))

        if (Build.VERSION.SDK_INT >= 26) {
            val info = ApplicationInfo().apply { category = ApplicationInfo.CATEGORY_GAME }
            assertTrue(isDetectedGamePackage("com.custom.unknownengine", info))
        }
    }
}
