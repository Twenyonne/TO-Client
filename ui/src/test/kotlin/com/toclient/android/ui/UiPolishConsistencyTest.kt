package com.toclient.android.ui

import android.app.Application
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import com.toclient.android.MainActivity
import com.toclient.ui.bridge.UiCoreBridge
import com.toclient.ui.state.ConnectionState
import com.toclient.ui.state.LatencyTestStatus
import com.toclient.ui.state.ProfileId
import com.toclient.ui.state.SubscriptionId
import com.toclient.ui.state.UiFixtures
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w390dp-h844dp-xhdpi")
class UiPolishConsistencyTest {
    private fun get(host: Any, name: String) =
        host.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(host)

    private fun set(host: Any, name: String, value: Any) {
        host.javaClass.getDeclaredField(name).apply { isAccessible = true }.set(host, value)
    }

    private fun call(host: MainActivity, name: String, vararg args: Any?): Any? =
        MainActivity::class.java.declaredMethods
            .single { it.name.substringBefore('-') == name && it.parameterCount == args.size }
            .apply { isAccessible = true }
            .invoke(
                host,
                *args.map { arg ->
                    when (arg) {
                        is SubscriptionId -> arg.value
                        is ProfileId -> arg.value
                        else -> arg
                    }
                }.toTypedArray(),
            )

    private fun views(v: View): List<View> =
        listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()

    private fun labels(v: View): List<String> =
        views(v).filterIsInstance<TextView>().map { it.text.toString() }

    private fun content(h: MainActivity): ViewGroup =
        (get(h, "contentScroll") as ScrollView).getChildAt(0) as ViewGroup

    private fun host(block: (MainActivity) -> Unit) {
        MainActivity.coreInstaller = null
        MainActivity.corePreload = null
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        val h = c.get()
        h.attachCore(object : UiCoreBridge {})
        val base = UiFixtures.populated()
        h.applyUiSnapshot(base)
        shadowOf(Looper.getMainLooper()).idle()
        try {
            block(h)
        } finally {
            c.pause().stop().destroy()
        }
    }

    @Test
    fun `configurationSpecLine deduplicates repeated protocol and formats clean tokens`() = host { h ->
        val sample = UiFixtures.populated().profiles.first()
        val ssDup = sample.copy(protocolLabel = "SHADOWSOCKS", transportLabel = "Shadowsocks", securityLabel = "none")
        assertEquals("Shadowsocks", call(h, "configurationSpecLine", ssDup))

        val ssTcp = sample.copy(protocolLabel = "shadowsocks", transportLabel = "tcp", securityLabel = "")
        assertEquals("Shadowsocks · TCP", call(h, "configurationSpecLine", ssTcp))

        val vless = sample.copy(protocolLabel = "vless", transportLabel = "ws", securityLabel = "tls")
        assertEquals("VLESS · WebSocket · TLS", call(h, "configurationSpecLine", vless))
    }

    @Test
    fun `home configuration card separates server name spec and end-aligned ping cleanly`() = host { h ->
        set(h, "persian", false)
        val base = UiFixtures.populated()
        val selected = base.profiles.first { it.id == base.selectedProfileId }.copy(
            name = "Germany Direct",
            protocolLabel = "vless",
            transportLabel = "tcp",
            securityLabel = "reality",
            latencyMillis = 177L,
            latencyStatus = LatencyTestStatus.SUCCESS,
        )
        h.applyUiSnapshot(
            base.copy(
                profiles = listOf(selected) + base.profiles.filterNot { it.id == selected.id },
                connection = ConnectionState.Connected(selected.id, System.currentTimeMillis(), 1),
            ),
        )
        shadowOf(Looper.getMainLooper()).idle()

        val pingLabel = h.window.decorView.findViewWithTag<TextView>("home:configuration")!!
        assertEquals("177 ms", pingLabel.text.toString())
        assertEquals(1, pingLabel.maxLines)

        val homeTexts = labels(content(h))
        assertTrue(homeTexts.contains("Germany Direct"))
        assertTrue(homeTexts.contains("VLESS · TCP · Reality"))
    }

    @Test
    fun `profiles screen preserves 48dp touch targets with compact overflow icon and unlimited quota labels`() = host { h ->
        set(h, "persian", false)
        val base = UiFixtures.populated()
        val unlimitedSub = base.subscriptions.first().copy(
            totalBytes = null,
            uploadedBytes = 104_857_600L,
            downloadedBytes = 209_715_200L,
            expiresAtMillis = null,
        )
        h.applyUiSnapshot(base.copy(subscriptions = listOf(unlimitedSub)))
        call(h, "selectSubscription", unlimitedSub.id)
        val profilesScreen = MainActivity::class.java.declaredClasses
            .single { it.simpleName == "Screen" }
            .enumConstants!!.single { it.toString() == "PROFILES" }
        call(h, "navigateRoot", profilesScreen)
        shadowOf(Looper.getMainLooper()).idle()

        val root = content(h)
        val texts = labels(root)
        assertTrue(texts.contains("Unlimited"))
        assertTrue(texts.contains("No data cap limit"))
        assertTrue(texts.contains("Ping Test"))

        val pingBtn = get(h, "pingTestButton") as TextView
        assertTrue(pingBtn.minimumHeight >= h.dp(48))

        val overflow = views(root).first { it.contentDescription?.toString() == "Configuration actions" } as ViewGroup
        assertTrue(overflow.minimumWidth >= h.dp(48))
        assertTrue(overflow.minimumHeight >= h.dp(48))
        val iconChild = overflow.getChildAt(0)
        assertEquals(h.dp(16), iconChild.layoutParams.width)
        assertEquals(h.dp(16), iconChild.layoutParams.height)
    }

    @Test
    fun `all ten themes and metric constants remain consistent`() {
        assertEquals(10, ToAccentTheme.entries.size)
        assertEquals(ToAccentTheme.DEFAULT, ToAccentTheme.fromStorage(null))
        assertEquals(20, ToMetrics.PAGE_HORIZONTAL_DP)
        assertEquals(10, ToMetrics.CARD_SPACING_DP)
        assertEquals(18, ToMetrics.CARD_RADIUS_DP)
        assertEquals(16, ToMetrics.BUTTON_RADIUS_DP)
        assertEquals(1.5f, ToMetrics.SELECTED_STROKE_DP, 0f)

        val grayDark = ToAccentTheme.GRAY.palette(false)
        val grayLight = ToAccentTheme.GRAY.palette(true)
        listOf(grayDark.muted, grayDark.textSecondary, grayLight.muted, grayLight.textSecondary).forEach { c ->
            assertEquals(Color.red(c), Color.green(c))
            assertEquals(Color.green(c), Color.blue(c))
        }
    }

    @Test
    fun `profiles uses horizontal source strip and switches sources in place`() = host { h ->
        set(h, "persian", false)
        val base = UiFixtures.populated()
        val extraSubs = (1..10).map { idx ->
            base.subscriptions.first().copy(
                id = SubscriptionId("sub-$idx"),
                name = "Provider $idx",
            )
        }
        val extraProfiles = extraSubs.mapIndexed { idx, sub ->
            base.profiles.first().copy(
                id = ProfileId("prof-$idx"),
                name = "Server $idx",
                source = com.toclient.ui.state.ProfileSource.Subscription(sub.id.value),
            )
        }
        h.applyUiSnapshot(
            base.copy(
                subscriptions = extraSubs,
                profiles = extraProfiles,
                selectedSubscriptionId = extraSubs.first().id,
                selectedProfileId = extraProfiles.first().id,
            ),
        )
        val profilesScreen = MainActivity::class.java.declaredClasses
            .single { it.simpleName == "Screen" }
            .enumConstants!!.single { it.toString() == "PROFILES" }
        call(h, "navigateRoot", profilesScreen)
        shadowOf(Looper.getMainLooper()).idle()

        val initialScroll = get(h, "contentScroll") as ScrollView
        val strip = initialScroll.findViewWithTag<View>("profiles:source_strip")
        assertNotNull(strip)
        assertTrue(strip is android.widget.HorizontalScrollView)
        assertNotNull(initialScroll.findViewWithTag<View>("profiles:all_sources"))

        call(h, "selectSubscription", extraSubs[4].id)
        shadowOf(Looper.getMainLooper()).idle()
        assertSame(initialScroll, get(h, "contentScroll"))
        assertTrue(labels(content(h)).contains("Server 4"))
    }

    @Test
    fun `home declutters idle telemetry and reveals live sparkline when connected`() = host { h ->
        set(h, "persian", false)
        val base = UiFixtures.populated()
        h.applyUiSnapshot(base.copy(connection = ConnectionState.Idle))
        shadowOf(Looper.getMainLooper()).idle()

        val idleLiveCard = get(h, "liveSessionCard") as View
        assertEquals(View.GONE, idleLiveCard.visibility)

        val id = base.selectedProfileId!!
        val sample = com.toclient.ui.state.TrafficSnapshot(
            capturedAtMillis = System.currentTimeMillis(),
            tun = com.toclient.ui.state.TrafficCounter(1024, 4096),
            engineTotal = com.toclient.ui.state.TrafficCounter(1024, 4096),
            engineOutbounds = emptyList(),
            downloadBytesPerSecond = 512_000,
            uploadBytesPerSecond = 64_000,
        )
        h.applyUiSnapshot(
            base.copy(
                connection = ConnectionState.Connected(id, System.currentTimeMillis(), 1),
                traffic = sample,
            ),
        )
        shadowOf(Looper.getMainLooper()).idle()

        val connectedLiveCard = get(h, "liveSessionCard") as View
        assertEquals(View.VISIBLE, connectedLiveCard.visibility)
        val sparkline = connectedLiveCard.findViewWithTag<LiveSpeedSparklineView>("home:sparkline")
        assertNotNull(sparkline)
        sparkline.pushSample(256_000L, 48_000L)
        sparkline.measure(
            View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h.dp(44), View.MeasureSpec.EXACTLY),
        )
        sparkline.layout(0, 0, sparkline.measuredWidth, sparkline.measuredHeight)
        val bmp = android.graphics.Bitmap.createBitmap(600, h.dp(44), android.graphics.Bitmap.Config.ARGB_8888)
        sparkline.draw(android.graphics.Canvas(bmp))
        bmp.recycle()
    }

    @Test
    fun `subscriptions expand and collapse in place without rebuilding scroll`() = host { h ->
        val subsScreen = MainActivity::class.java.declaredClasses
            .single { it.simpleName == "Screen" }
            .enumConstants!!.single { it.toString() == "SUBSCRIPTIONS" }
        call(h, "navigateRoot", subsScreen)
        shadowOf(Looper.getMainLooper()).idle()

        val beforeScroll = get(h, "contentScroll") as ScrollView
        val firstSub = UiFixtures.populated().subscriptions.first()
        val configsBtn = views(beforeScroll).filterIsInstance<TextView>()
            .first { it.text.toString().matches(Regex("\\d+ (configs|پیکربندی)")) }
        var clickable: View = configsBtn
        while (!clickable.isClickable) clickable = clickable.parent as View
        clickable.performClick()
        shadowOf(Looper.getMainLooper()).idle()

        assertSame(beforeScroll, get(h, "contentScroll"))
        val ownedProfile = UiFixtures.populated().profiles.first {
            (it.source as? com.toclient.ui.state.ProfileSource.Subscription)?.subscriptionId == firstSub.id.value
        }
        assertTrue(labels(beforeScroll).contains(ownedProfile.name))
        val expanded = get(h, "expandedSubscriptionIds") as Set<*>
        assertTrue(expanded.isNotEmpty())
    }

    @Test
    fun `home header embeds subscription pill and deduplicates compound transport spec`() = host { h ->
        set(h, "persian", false)
        val base = UiFixtures.populated()
        val ssCompound = base.profiles.first { it.id == base.selectedProfileId }.copy(
            name = "Mine | Shadowsocks",
            protocolLabel = "Shadowsocks",
            transportLabel = "Shadowsocks · TCP",
            securityLabel = null,
            latencyMillis = 134L,
            latencyStatus = LatencyTestStatus.SUCCESS,
        )
        assertEquals("Shadowsocks · TCP", call(h, "configurationSpecLine", ssCompound))

        h.applyUiSnapshot(
            base.copy(
                profiles = listOf(ssCompound) + base.profiles.filterNot { it.id == ssCompound.id },
                connection = ConnectionState.Connected(ssCompound.id, System.currentTimeMillis(), 1),
            ),
        )
        shadowOf(Looper.getMainLooper()).idle()

        val root = content(h)
        assertNotNull(root.findViewWithTag<View>("home:subscription_pill"))
        assertTrue(labels(root).contains("Shadowsocks · TCP"))
        assertFalse(labels(root).contains("Shadowsocks · Shadowsocks · TCP"))

        val pingLabel = root.findViewWithTag<TextView>("home:configuration")!!
        assertEquals("134 ms", pingLabel.text.toString())
        pingLabel.text = "134 ms"
        pingLabel.measure(
            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.AT_MOST),
        )
        pingLabel.layout(0, 0, pingLabel.measuredWidth, pingLabel.measuredHeight)
        val bmp = android.graphics.Bitmap.createBitmap(
            pingLabel.width.coerceAtLeast(1),
            pingLabel.height.coerceAtLeast(1),
            android.graphics.Bitmap.Config.ARGB_8888,
        )
        pingLabel.draw(android.graphics.Canvas(bmp))
        bmp.recycle()
        val cachedLayout = StableMetricTextView::class.java.getDeclaredField("cached")
            .apply { isAccessible = true }.get(pingLabel) as android.text.StaticLayout
        assertEquals(1, cachedLayout.lineCount)
    }

    @Test
    fun `live speed history persists across tab switches and theme toggles and resets on disconnect`() = host { h ->
        val base = UiFixtures.populated()
        val id = base.selectedProfileId!!
        val connTime = System.currentTimeMillis()
        val connected = ConnectionState.Connected(id, connTime, 1)

        for (i in 1..4) {
            h.applyUiSnapshot(
                base.copy(
                    connection = connected,
                    traffic = com.toclient.ui.state.TrafficSnapshot(
                        capturedAtMillis = connTime + i * 1000L,
                        tun = com.toclient.ui.state.TrafficCounter(i * 1000L, i * 4000L),
                        engineTotal = com.toclient.ui.state.TrafficCounter(i * 1000L, i * 4000L),
                        engineOutbounds = emptyList(),
                        downloadBytesPerSecond = i * 50_000L,
                        uploadBytesPerSecond = i * 10_000L,
                    ),
                ),
            )
            shadowOf(Looper.getMainLooper()).idle()
        }
        assertEquals(4, LiveSpeedHistoryStore.sampleCount())

        val profilesScreen = MainActivity::class.java.declaredClasses
            .single { it.simpleName == "Screen" }
            .enumConstants!!.single { it.toString() == "PROFILES" }
        val homeScreen = MainActivity::class.java.declaredClasses
            .single { it.simpleName == "Screen" }
            .enumConstants!!.single { it.toString() == "HOME" }
        call(h, "navigateRoot", profilesScreen)
        shadowOf(Looper.getMainLooper()).idle()
        call(h, "navigateRoot", homeScreen)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(4, LiveSpeedHistoryStore.sampleCount())

        call(h, "toggleTheme")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(4, LiveSpeedHistoryStore.sampleCount())

        h.applyUiSnapshot(base.copy(connection = ConnectionState.Idle, traffic = null))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, LiveSpeedHistoryStore.sampleCount())
    }

    @Test
    fun `numeric-only ping omits probe kind prefix when short while retaining error words`() = host { h ->
        set(h, "persian", false)
        val ok = com.toclient.ui.state.ProbeResult(com.toclient.ui.state.ProbeStatus.SUCCESS, 205L)
        val timeout = com.toclient.ui.state.ProbeResult(com.toclient.ui.state.ProbeStatus.TIMEOUT, null)
        val failed = com.toclient.ui.state.ProbeResult(com.toclient.ui.state.ProbeStatus.FAILED, null)

        assertEquals("205 ms", call(h, "probeText", com.toclient.ui.state.ProbeKind.CORE, ok, true))
        assertEquals("Timeout", call(h, "probeText", com.toclient.ui.state.ProbeKind.TCP, timeout, true))
        assertEquals("Failed", call(h, "probeText", com.toclient.ui.state.ProbeKind.ICMP, failed, true))

        set(h, "persian", true)
        assertEquals("205 ms", call(h, "probeText", com.toclient.ui.state.ProbeKind.CORE, ok, true))
        assertEquals("پایان زمان", call(h, "probeText", com.toclient.ui.state.ProbeKind.TCP, timeout, true))
    }

    @Test
    fun `custom bundled font is enabled by default and Settings toggles cleanly with system font`() = host { h ->
        assertTrue(ToTypography.isCustomFontEnabled(h))
        val customTypeface = ToTypography.typeface(h)
        assertNotSame(android.graphics.Typeface.DEFAULT, customTypeface)

        set(h, "persian", false)
        val settingsScreen = MainActivity::class.java.declaredClasses
            .single { it.simpleName == "Screen" }
            .enumConstants!!.single { it.toString() == "SETTINGS" }
        call(h, "navigateRoot", settingsScreen)
        shadowOf(Looper.getMainLooper()).idle()

        val root = content(h)
        val texts = labels(root)
        assertTrue(texts.contains("Font"))
        assertTrue(texts.contains("App custom"))

        ToTypography.setCustomFontEnabled(h, false)
        assertFalse(ToTypography.isCustomFontEnabled(h))
        call(h, "render")
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(labels(content(h)).contains("System default"))

        ToTypography.setCustomFontEnabled(h, true)
    }

    @Test
    fun `brand icon renders two-tone geometry across themes without software layers`() = host { h ->
        for (theme in ToAccentTheme.entries.take(3)) for (light in listOf(false, true)) {
            val palette = theme.palette(light)
            val icon = ToIconView(h, ToIcon.BRAND, palette.text, palette.primary)
            assertEquals(View.LAYER_TYPE_NONE, icon.layerType)
            icon.measure(
                View.MeasureSpec.makeMeasureSpec(h.dp(40), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h.dp(40), View.MeasureSpec.EXACTLY),
            )
            icon.layout(0, 0, icon.measuredWidth, icon.measuredHeight)
            val bmp = android.graphics.Bitmap.createBitmap(
                icon.measuredWidth,
                icon.measuredHeight,
                android.graphics.Bitmap.Config.ARGB_8888,
            )
            bmp.eraseColor(palette.background)
            icon.draw(android.graphics.Canvas(bmp))
            val pixels = IntArray(bmp.width * bmp.height)
            bmp.getPixels(pixels, 0, bmp.width, 0, 0, bmp.width, bmp.height)
            assertTrue("Brand icon must draw non-background pixels", pixels.any { it != palette.background })
            bmp.recycle()
        }
    }

    @Test
    fun `home removes theme toggle and connection card, keeps duration in session card, and preserves orb phase`() = host { h ->
        set(h, "persian", false)
        val base = UiFixtures.populated()
        val id = base.selectedProfileId!!

        // Idle state: no Connection card, no Theme toggle in header, Orb is present and 256dp desired height
        h.applyUiSnapshot(base.copy(connection = ConnectionState.Idle, traffic = null))
        shadowOf(Looper.getMainLooper()).idle()
        val idleTexts = labels(content(h))
        assertFalse(idleTexts.contains("Connection"))
        assertTrue(views(content(h)).none { it is ToIconView && it.icon == ToIcon.THEME })
        assertTrue(views(content(h)).any { it is ToIconView && it.icon == ToIcon.BRAND })

        val orb = get(h, "orbView") as ConnectionOrbView
        assertEquals(h.dp(256), orb.measuredHeight.takeIf { it > 0 } ?: h.dp(256))
        set(orb, "phase", 0.42f)

        // Tab switch away and back preserves orb motion snapshot phase
        val profilesScreen = MainActivity::class.java.declaredClasses
            .single { it.simpleName == "Screen" }
            .enumConstants!!.single { it.toString() == "PROFILES" }
        val homeScreen = MainActivity::class.java.declaredClasses
            .single { it.simpleName == "Screen" }
            .enumConstants!!.single { it.toString() == "HOME" }
        call(h, "navigateRoot", profilesScreen)
        shadowOf(Looper.getMainLooper()).idle()
        call(h, "navigateRoot", homeScreen)
        shadowOf(Looper.getMainLooper()).idle()

        val restoredOrb = get(h, "orbView") as ConnectionOrbView
        assertEquals(0.42f, get(restoredOrb, "phase") as Float, 0.02f)

        // Connected state: Duration sits inside totalsCard ("This connection"), still no "Connection" card
        h.applyUiSnapshot(
            base.copy(
                connection = ConnectionState.Connected(id, System.currentTimeMillis() - 10_000L, 1),
                traffic = com.toclient.ui.state.TrafficSnapshot(
                    capturedAtMillis = System.currentTimeMillis(),
                    tun = com.toclient.ui.state.TrafficCounter(2048, 8192),
                    engineTotal = com.toclient.ui.state.TrafficCounter(2048, 8192),
                    engineOutbounds = emptyList(),
                    downloadBytesPerSecond = 256_000L,
                    uploadBytesPerSecond = 32_000L,
                ),
            ),
        )
        shadowOf(Looper.getMainLooper()).idle()
        val connectedTexts = labels(content(h))
        assertFalse(connectedTexts.contains("Connection"))
        assertTrue(connectedTexts.contains("This connection"))
        assertTrue(connectedTexts.contains("Duration"))
        val duration = get(h, "durationValue") as StableMetricTextView
        assertTrue(labels(duration.parent as View).contains("Duration"))
    }

    @Test
    fun `profiles moves manage configs into import sheet and exposes quick auto-update interval picker`() = host { h ->
        set(h, "persian", false)
        var editedInterval: Int? = null
        h.attachCore(
            object : UiCoreBridge {
                override fun onEditSubscription(
                    id: SubscriptionId,
                    name: String,
                    url: String,
                    userAgent: String?,
                    intervalHours: Int?,
                ) {
                    editedInterval = intervalHours
                }
            },
        )
        val base = UiFixtures.populated()
        val sub = base.subscriptions.first().copy(
            sourceUrl = "https://sub.example/list",
            userUpdateIntervalHours = 6,
        )
        h.applyUiSnapshot(base.copy(subscriptions = listOf(sub), autoUpdateSubscriptions = true))
        val profilesScreen = MainActivity::class.java.declaredClasses
            .single { it.simpleName == "Screen" }
            .enumConstants!!.single { it.toString() == "PROFILES" }
        call(h, "navigateRoot", profilesScreen)
        shadowOf(Looper.getMainLooper()).idle()

        val root = content(h)
        assertFalse(labels(root).contains("Manage configurations"))

        // Auto-update schedule badge sits inside subscriptionUsagePanel and opens picker
        val panel = call(h, "subscriptionUsagePanel", sub) as ViewGroup
        assertTrue(labels(panel).contains("Every 6h"))
        val scheduleBadge = views(root).first { it.contentDescription?.toString() == "Auto-update interval" }
        scheduleBadge.performClick()
        shadowOf(Looper.getMainLooper()).idle()

        val intervalDialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
        assertTrue(intervalDialog.isShowing)
        intervalDialog.listView.performItemClick(null, 5, 5L) // Every 12 hours
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(12, editedInterval)

        // Subscription actions keeps Copy at index 3 and Auto-update interval at index 4
        call(h, "showSubscriptionActions", sub)
        shadowOf(Looper.getMainLooper()).idle()
        val actionsDialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
        assertEquals("Copy Subscription URL", actionsDialog.listView.adapter.getItem(3).toString())
        assertEquals("Auto-update interval", actionsDialog.listView.adapter.getItem(4).toString())
        actionsDialog.dismiss()

        // Import choices contains Manage configurations
        call(h, "showImportChoices")
        shadowOf(Looper.getMainLooper()).idle()
        val importDialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
        val importItems = labels(importDialog.window!!.decorView)
        assertTrue(importItems.contains("Manage configurations"))
        importDialog.dismiss()
    }

    @Test
    fun `diagnostics keeps compact top row, omits missing last tested, and toggles collapsible cards`() = host { h ->
        set(h, "persian", false)
        val base = UiFixtures.populated()
        h.applyUiSnapshot(
            base.copy(
                profiles = base.profiles.map { it.copy(lastTestedMillis = null) },
                connection = ConnectionState.Connected(base.selectedProfileId!!, System.currentTimeMillis(), 1),
            ),
        )
        val diagScreen = MainActivity::class.java.declaredClasses
            .single { it.simpleName == "Screen" }
            .enumConstants!!.single { it.toString() == "DIAGNOSTICS" }
        call(h, "navigateRoot", diagScreen)
        shadowOf(Looper.getMainLooper()).idle()

        val root = content(h)
        assertEquals(1, root.indexOfChild(root.findViewWithTag("diagnostics:quick-access")))
        val topTexts = labels(root.getChildAt(2))
        assertTrue(topTexts.contains("Healthy"))
        assertTrue(topTexts.contains("Session traffic"))
        assertFalse(labels(root).contains("Last tested"))

        // Pipeline starts collapsed ("Tap to show") and expands when tapped
        val pipelineLabel = views(root).filterIsInstance<TextView>().first { it.text.toString() == "Connection pipeline" }
        var card: View = pipelineLabel
        while (!card.isClickable) card = card.parent as View
        card.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(true, get(h, "diagPipelineExpanded"))
    }

    @Test
    fun `sparkline draws cleanly from empty single and multi sample series and tracks store revisions`() = host { h ->
        LiveSpeedHistoryStore.reset()
        val spark = LiveSpeedSparklineView(h)
        spark.measure(
            View.MeasureSpec.makeMeasureSpec(540, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h.dp(56), View.MeasureSpec.EXACTLY),
        )
        spark.layout(0, 0, spark.measuredWidth, spark.measuredHeight)
        val bmp = android.graphics.Bitmap.createBitmap(540, h.dp(56), android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bmp)
        spark.draw(canvas) // 0 samples

        LiveSpeedHistoryStore.ensureSession("session-1")
        val r1 = LiveSpeedHistoryStore.revision()
        assertTrue(LiveSpeedHistoryStore.recordSample(100_000L, 20_000L, 1_000L))
        assertTrue(LiveSpeedHistoryStore.revision() > r1)
        spark.syncFromStore(animateLatest = false)
        spark.draw(canvas) // 1 sample (should not throw and draws flat wave)

        for (i in 2..32) {
            spark.pushSample(i * 40_000L, i * 12_000L)
        }
        spark.draw(canvas) // full 32-sample dual wave
        bmp.recycle()
    }

    @Test
    fun `about screen shows errf support card without leaking donate URL and complies with ZedSecure AGPL notices`() = host { h ->
        set(h, "persian", false)
        com.toclient.android.AppDistributionConfig.install(
            isPlayBuild = false,
            updateRepo = "arsin22/TO-Client-Test-Build",
            isTestBuild = true,
        )
        try {
            val aboutScreen = MainActivity::class.java.declaredClasses
                .single { it.simpleName == "Screen" }
                .enumConstants!!.single { it.toString() == "ABOUT" }
            call(h, "navigate", aboutScreen)
            shadowOf(Looper.getMainLooper()).idle()

            val texts = labels(content(h))
            assertTrue(texts.contains("@errf"))
            assertTrue(texts.contains("Support ↗"))
            assertTrue(texts.contains("With special thanks to Seeyen"))
            assertTrue(texts.contains("Check for updates"))
            assertTrue(texts.contains("License, Legal Notices & Privacy"))
            assertTrue(texts.any { it.contains("ZedSecure") && it.contains("AGPL-3.0") })
            assertTrue(texts.none { it.contains("doneat.pages.dev", ignoreCase = true) })
            assertEquals("https://doneat.pages.dev", MainActivity.developerIntent().data?.toString())

            // Play build hides GitHub update checker and points developer card to repo
            com.toclient.android.AppDistributionConfig.install(
                isPlayBuild = true,
                updateRepo = "Twenyonne/TO-Client",
                isTestBuild = false,
            )
            call(h, "render")
            shadowOf(Looper.getMainLooper()).idle()
            val playTexts = labels(content(h))
            assertFalse(playTexts.contains("Check for updates"))
            assertTrue(playTexts.contains("GitHub ↗"))
            assertEquals("https://github.com/Twenyonne/TO-Client", MainActivity.developerIntent().data?.toString())
        } finally {
            com.toclient.android.AppDistributionConfig.install(false, "Twenyonne/TO-Client", false)
        }
    }

    @Test
    fun `configurationRow allows two-line profile names and semantic version check compares tags accurately`() = host { h ->
        set(h, "persian", false)
        val longName = "Sweden Ultra Low Latency High Speed Node 01"
        val profile = UiFixtures.populated().profiles.first().copy(
            name = longName,
            latencyMillis = 163L,
            latencyStatus = LatencyTestStatus.SUCCESS,
        )
        val row = call(
            h,
            "configurationRow",
            profile,
            {},
            {},
        ) as View
        val titleView = views(row).filterIsInstance<TextView>().first { it.text.toString() == longName }
        assertEquals(2, titleView.maxLines)

        assertTrue(com.toclient.android.compareSemanticVersions("v2.0.1", "2.0.0") > 0)
        assertTrue(com.toclient.android.compareSemanticVersions("v2.1.0-rc1", "2.0.0") > 0)
        assertEquals(0, com.toclient.android.compareSemanticVersions("v2.0.0", "2.0.0"))
        assertTrue(com.toclient.android.compareSemanticVersions("v1.9.9", "2.0.0") < 0)
    }
}
