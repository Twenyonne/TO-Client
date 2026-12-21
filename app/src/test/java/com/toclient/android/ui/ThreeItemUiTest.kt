package com.toclient.android.ui

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.toclient.android.MainActivity
import com.toclient.ui.bridge.UiCoreBridge
import com.toclient.ui.state.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w360dp-h800dp-xxhdpi")
class ThreeItemUiTest {
    private fun get(h: MainActivity, n: String) = MainActivity::class.java.getDeclaredField(n).apply { isAccessible = true }.get(h)
    private fun set(h: MainActivity, n: String, v: Any) = MainActivity::class.java.getDeclaredField(n).apply { isAccessible = true }.set(h, v)
    private fun call(h: MainActivity, n: String, vararg args: Any?): Any? = MainActivity::class.java.declaredMethods
        .single { it.name.substringBefore('-') == n && it.parameterCount == args.size }
        .apply { isAccessible = true }.invoke(h, *args.map { if (it is SubscriptionId) it.value else it }.toTypedArray())
    private fun screen(h: MainActivity, name: String) {
        val f = MainActivity::class.java.getDeclaredField("screen").apply { isAccessible = true }
        f.set(h, f.type.enumConstants.single { (it as Enum<*>).name == name });call(h, "render")
    }
    private fun views(v: View): List<View> = listOf(v) + if (v is ViewGroup)
        (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()
    private fun labels(v: View) = views(v).filterIsInstance<TextView>().map { it.text.toString() }
    private fun content(h: MainActivity) = (get(h, "contentScroll") as android.widget.ScrollView).getChildAt(0) as ViewGroup
    private fun clickLabel(root: View, label: String) {
        var v: View = views(root).filterIsInstance<TextView>().first { it.text.toString() == label }
        while (!v.isClickable) v = v.parent as View
        assertTrue(v.isEnabled);assertTrue(v.performClick())
    }
    private fun host(block: (MainActivity, UiSnapshot) -> Unit) {
        MainActivity.coreInstaller = null;MainActivity.corePreload = null
        val c = Robolectric.buildActivity(MainActivity::class.java).setup();val h = c.get()
        h.attachCore(object : UiCoreBridge {})
        val s = UiFixtures.populated()
        h.applyUiSnapshot(s);shadowOf(Looper.getMainLooper()).idle()
        try { block(h, s) } finally { c.pause().stop().destroy() }
    }
    private fun localRows(s: UiSnapshot): List<VpnProfile> {
        val a = s.profiles.first().copy(id = ProfileId("local-a"), name = "Local A", source = ProfileSource.Manual)
        return listOf(a, a.copy(id = ProfileId("local-b"), name = "Local B"),
            a.copy(id = ProfileId(SourceSelectionPreferences.LOCAL_AUTO), name = "AUTO"))
    }

    @Test fun `Local B survives source visits and subscription publication without relabeling running A`() = host { h, base ->
        val locals = localRows(base);val running = base.profiles.first()
        val s = base.copy(profiles = base.profiles + locals, runningProfile = running,
            connection = ConnectionState.Connected(running.id, System.currentTimeMillis(), 1))
        h.applyUiSnapshot(s);shadowOf(Looper.getMainLooper()).idle()
        call(h, "selectProfile", locals[1])
        call(h, "selectSubscription", base.subscriptions.first().id)
        call(h, "selectSubscription", null)
        assertEquals("local-b", get(h, "selectedProfileId"))
        h.applyUiSnapshot(s.copy(selectedProfileId = base.profiles.first().id))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("local-b", get(h, "selectedProfileId"))
        assertEquals(running, get(h, "runningProfile"));assertEquals(s.connection, get(h, "connectionState"))
    }

    @Test fun `deleted or disabled Local selection repairs only Local cursor`() = host { h, base ->
        val locals = localRows(base);val originalRows = base.profiles.filterNot { it.source is ProfileSource.Manual }
        val s = base.copy(profiles = originalRows + locals)
        h.applyUiSnapshot(s);call(h, "selectProfile", locals[1])
        h.applyUiSnapshot(s.copy(profiles = originalRows + locals.map { if (it.id == locals[1].id) it.copy(enabled = false) else it }))
        assertEquals("local-a", get(h, "selectedProfileId"))
        h.applyUiSnapshot(s);call(h, "selectProfile", locals[1])
        h.applyUiSnapshot(s.copy(profiles = originalRows + locals.filterNot { it.id == locals[1].id }))
        assertEquals("local-a", get(h, "selectedProfileId"))
        assertEquals(locals[0].id.value, h.getSharedPreferences("to_client_ui", 0).getString(SourceSelectionPreferences.LOCAL, null))
    }

    @Test fun `Diagnostics top card opens both existing destinations in every theme and language`() = host { h, s ->
        for (theme in ToAccentTheme.entries) for (light in listOf(false, true)) for (rtl in listOf(false, true)) {
            set(h, "accentTheme", theme);set(h, "lightTheme", light);set(h, "persian", rtl)
            h.applyUiSnapshot(s.copy(connection = ConnectionState.Connected(s.selectedProfileId!!, System.currentTimeMillis(), 1)))
            screen(h, "DIAGNOSTICS")
            val root = content(h);val card = root.findViewWithTag<View>("diagnostics:quick-access") as ViewGroup
            assertEquals(2, views(card).count { it.isClickable })
            assertEquals(1, root.indexOfChild(card)) // page header precedes content cards
            var status: View = views(root).filterIsInstance<TextView>().first {
                it.text.toString() == if (rtl) "سالم" else "Healthy"
            }
            while (status.parent !== root) status = status.parent as View
            assertTrue(root.indexOfChild(card) < root.indexOfChild(status))
            val expected = if (rtl) listOf("آزمایش سرعت", "مسیر اتصال") else listOf("Speed Test", "Connection Journey")
            assertTrue(labels(card).containsAll(expected))
            card.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.AT_MOST))
            for (row in views(card).filter { it.isClickable }) {
                row.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                assertTrue("touch height=${row.measuredHeight}, required=${h.dp(48)}", row.measuredHeight >= h.dp(48))
            }
            for ((label, destination) in expected.zip(listOf(ConnectionToolEntry.SPEED, ConnectionToolEntry.JOURNEY))) {
                clickLabel(card, label)
                val intent = shadowOf(h).nextStartedActivity
                assertEquals("com.toclient.android.tools.EngineToolsActivity", intent.component!!.className)
                assertEquals(destination, intent.getStringExtra(ConnectionToolEntry.EXTRA))
            }
            assertEquals(if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR, root.layoutDirection)
        }
    }

    @Test fun `Settings Engines and Tools remains available without forcing a tool destination`() = host { h, _ ->
        screen(h, "SETTINGS");clickLabel(content(h), "Engines and tools")
        val intent = shadowOf(h).nextStartedActivity
        assertEquals("com.toclient.android.tools.EngineToolsActivity", intent.component!!.className)
        assertFalse(intent.hasExtra(ConnectionToolEntry.EXTRA))
    }

    @Test fun `Profiles reuses correct subscription panel after actions before configuration rows`() = host { h, base ->
        for (theme in ToAccentTheme.entries) for (light in listOf(false, true)) for (rtl in listOf(false, true)) {
            set(h, "accentTheme", theme);set(h, "lightTheme", light);set(h, "persian", rtl)
            val sub = base.subscriptions.first().copy(totalBytes = 8_589_934_592L, uploadedBytes = 268_435_456L,
                downloadedBytes = 2_147_483_648L, expiresAtMillis = System.currentTimeMillis() + 86_400_000L)
            h.applyUiSnapshot(base.copy(subscriptions = listOf(sub) + base.subscriptions.drop(1)))
            call(h, "selectSubscription", sub.id);screen(h, "PROFILES")
            val root = content(h);val wave = views(root).filterIsInstance<SubscriptionUsageView>().single()
            val panel = wave.parent as View
            val expected = call(h, "subscriptionUsagePanel", sub) as View
            assertEquals(labels(expected), labels(panel))
            assertEquals(sub.totalBytes, wave.totalBytes);assertEquals(sub.uploadedBytes!! + sub.downloadedBytes!!, wave.usedBytes)
            val overflow = views(root).single { it.contentDescription?.toString() ==
                if (rtl) "عملیات اشتراک" else "Subscription actions" }
            var actions: View = overflow
            while (actions.parent !== root) actions = actions.parent as View
            assertTrue(root.indexOfChild(actions) < root.indexOfChild(panel))
            assertTrue(overflow.performClick())
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            assertTrue(dialog.isShowing)
            assertEquals(if (rtl) "کپی نشانی اشتراک" else "Copy Subscription URL",
                dialog.listView.adapter.getItem(3).toString())
            dialog.dismiss()
            val config = views(root).filterIsInstance<TextView>().first { it.text.toString() == base.profiles.first().name }
            var row: View = config
            while (row.parent !== root) row = row.parent as View
            assertTrue(root.indexOfChild(panel) < root.indexOfChild(row))
            screen(h, "SUBSCRIPTIONS")
            assertTrue(views(content(h)).filterIsInstance<SubscriptionUsageView>().any { it.totalBytes == sub.totalBytes && it.usedBytes == wave.usedBytes })
        }
    }

    @Test fun `unavailable usage matches original panel and no wave or numbers are fabricated`() = host { h, base ->
        val sub = base.subscriptions.first().copy(totalBytes = null, uploadedBytes = null, downloadedBytes = null, expiresAtMillis = null)
        h.applyUiSnapshot(base.copy(subscriptions = listOf(sub)));call(h, "selectSubscription", sub.id);screen(h, "PROFILES")
        val root = content(h)
        assertTrue(views(root).none { it is SubscriptionUsageView })
        val expected = labels(call(h, "subscriptionUsagePanel", sub) as View)
        assertTrue(expected.contains("Unlimited / Unknown"))
        assertEquals(1, expected.count { it == "Unlimited" })
        assertEquals(1, expected.count { it == "Not provided" })
        assertTrue(labels(root).containsAll(expected))
    }

    @Test fun `subscription update and copy actions remain functional with added usage panel`() = host { h, base ->
        var refreshes = 0
        h.attachCore(object : UiCoreBridge { override fun onRefreshSubscription(id: SubscriptionId) { refreshes++ } })
        val sub = base.subscriptions.first().copy(sourceUrl = "https://controlled.example/subscription")
        h.applyUiSnapshot(base.copy(subscriptions = listOf(sub)))
        call(h, "selectSubscription", sub.id);screen(h, "PROFILES")
        clickLabel(content(h), "Update subscription");assertEquals(1, refreshes)
        val overflow = views(content(h)).single { it.contentDescription?.toString() == "Subscription actions" }
        assertTrue(overflow.performClick())
        val menu = ShadowAlertDialog.getLatestAlertDialog()
        assertEquals("Copy Subscription URL", menu.listView.adapter.getItem(3).toString())
        menu.listView.performItemClick(null, 3, 3L)
        val clip = h.getSystemService(android.content.ClipboardManager::class.java).primaryClip
        assertEquals(sub.sourceUrl, clip!!.getItemAt(0).text.toString())
    }

    @Test fun `Local cursor survives actual activity recreation with subscription selected in snapshot`() {
        MainActivity.coreInstaller = null;MainActivity.corePreload = null
        val base = UiFixtures.populated();val locals = localRows(base)
        val snapshot = base.copy(profiles = base.profiles + locals)
        val first = Robolectric.buildActivity(MainActivity::class.java).setup()
        first.get().attachCore(object : UiCoreBridge {})
        first.get().applyUiSnapshot(snapshot)
        call(first.get(), "selectProfile", locals[1])
        call(first.get(), "selectSubscription", base.subscriptions.first().id)
        first.pause().stop().destroy()
        val reloaded = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            reloaded.get().attachCore(object : UiCoreBridge {})
            reloaded.get().applyUiSnapshot(snapshot)
            call(reloaded.get(), "selectSubscription", null)
            assertEquals("local-b", get(reloaded.get(), "selectedProfileId"))
        } finally { reloaded.pause().stop().destroy() }
    }

    @Test fun queuedPingUsesOnlyReplacementIdsOnceAndSkipsAuto() = host { h, base ->
        val sub = base.subscriptions.first()
        val old = base.profiles.take(2)
        val fresh = old[0].copy(id = ProfileId("updated-id"))
        val hits = mutableListOf<List<ProfileId>>()
        var updates = 0
        h.attachCore(object : UiCoreBridge {
            override fun onRefreshSubscription(id: SubscriptionId) { updates++ }
            override fun onSubscriptionPing(profileIds: List<ProfileId>, kind: String, generation: Int, selectFastest: Boolean) {
                assertEquals("core", kind); assertTrue(selectFastest); hits.add(profileIds)
            }
        })
        repeat(2) { call(h, "refreshSubscription", sub) }
        assertEquals(1, updates)
        call(h, "startSubscriptionPing", old, ProbeKind.CORE, true, false)
        assertTrue(hits.isEmpty())
        h.applyUiSnapshot(base.copy(profiles = listOf(fresh, fresh.copy(id=ProfileId("auto:sub:sub-alpha"))), selectedProfileId = fresh.id))
        repeat(2) { h.completeSourceRefresh(sub.id.value, true) }
        assertEquals(listOf(listOf(fresh.id)), hits)
        h.finishLatencyTest()
        // The dialog might still be holding a reference to the previous rows.
        call(h, "startSubscriptionPing", old, ProbeKind.CORE, true, false)
        assertEquals(listOf(fresh.id), hits.last()); assertEquals(2, hits.size)
    }
    @Test fun failedUpdateDoesNotTestStaleRowsAndUnlocksSubsequentRequests() = host { h, base ->
        val sub = base.subscriptions.first(); var updates = 0
        h.attachCore(object : UiCoreBridge { override fun onRefreshSubscription(id: SubscriptionId) { updates++ } })
        call(h, "refreshSubscription", sub)
        call(h, "startSubscriptionPing", base.profiles.take(2), ProbeKind.TCP, false, false)
        h.completeSourceRefresh(sub.id.value, false)
        assertEquals(false, get(h, "latencyTesting"))
        call(h, "refreshSubscription", sub)
        assertEquals(2, updates)
    }
    @Test fun orbIgnoresRepeatedStops() = host { h, _ ->
        var calls = 0
        h.attachCore(object : UiCoreBridge { override fun onDisconnectRequested() { calls++ } })
        h.applyUiSnapshot(UiFixtures.snapshot("stopping"))
        repeat(30) { call(h, "connectOrDisconnect") }
        assertEquals(0, calls)
        h.applyUiSnapshot(UiFixtures.snapshot("connected")); call(h, "connectOrDisconnect")
        assertEquals(1, calls)
    }

    @Test fun cancelButtonFreesUiAndRejectsOldResultOnSameKindRestart() = host { h, base ->
        set(h, "persian", false); screen(h, "PROFILES")
        var cancels = 0; val ids = mutableListOf<Int>()
        h.attachCore(object : UiCoreBridge {
            override fun onCancelLatencyTest() { cancels++ }
            override fun onSubscriptionPing(profileIds: List<ProfileId>, kind: String, generation: Int, selectFastest: Boolean) {
                ids.add(generation)
            }
        })
        fun start() { call(h, "startSubscriptionPing", base.profiles.take(2), ProbeKind.CORE, true, false) }
        start()
        val button = get(h, "pingTestButton") as View
        assertTrue(button.performClick()); assertEquals(1,cancels)
        assertEquals(false,get(h,"latencyTesting")); assertTrue("Ping Test" in labels(content(h)))
        start(); assertEquals(2,ids.size); assertNotEquals(ids.first(), ids.last())
        val first = base.profiles.first().id.value
        h.applyProbeResult(first,"core",ids.first(),"ok",1L)
        h.noteProbeFinished(first,"core",ids.first())
        assertEquals(0,get(h,"latencyTestCompleted"));assertTrue(h.isCurrentProbe("core",ids.last()))
        h.applyProbeResult(first,"core",ids.last(),"ok",87L)
        assertEquals(1,get(h,"latencyTestCompleted")); assertEquals(87L,h.fastestProbe("core")?.second)
    }
    @Test fun cancelQueuedTestWhileUpdatingDoesNotCancelRefreshOrStartProbe() = host { h, base ->
        set(h,"persian",false); screen(h,"PROFILES")
        val sub = base.subscriptions.first(); var tests = 0
        h.attachCore(object : UiCoreBridge {
            override fun onSubscriptionPing(profileIds: List<ProfileId>, kind: String, generation: Int, selectFastest: Boolean) { tests++ }
        })
        call(h,"refreshSubscription",sub);call(h,"startSubscriptionPing",base.profiles.take(2),ProbeKind.CORE,true,false)
        clickLabel(content(h),"Cancel · Waiting for update")
        assertEquals(false,get(h,"latencyTesting")); assertNull(get(h,"afterUpdate"))
        h.completeSourceRefresh(sub.id.value,true); assertEquals(0,tests)
    }
}
