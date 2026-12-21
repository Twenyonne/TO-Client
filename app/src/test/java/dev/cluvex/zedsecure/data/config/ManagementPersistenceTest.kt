package dev.cluvex.zedsecure.data.config

import com.sun.net.httpserver.HttpServer
import dev.cluvex.zedsecure.domain.config.SubscriptionSchedule
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.net.InetSocketAddress

class ManagementPersistenceTest {
    private val one = "vless://id-1@one.example:443?security=tls&type=tcp#Exact%20One"
    private val two = "trojan://secret@two.example:443?security=tls#Two"

    @Test fun `legacy subscription serialization has no user override`() {
        val old = kotlinx.serialization.json.Json.decodeFromString<dev.cluvex.zedsecure.domain.config.Subscription>(
            """{"id":"legacy","name":"Old","url":"https://old.example/sub","enabled":false,"updateIntervalHours":48}""")
        assertNull(old.userUpdateIntervalHours)
        assertFalse(old.enabled)
        assertEquals(48, SubscriptionSchedule.intervalHours(old, 12))
    }

    @Test fun `subscription edit persists and preserves paused state mappings and exact data`() {
        val store = InMemoryKeyValueStore(); val repo = ConfigRepository(store)
        val sub = repo.addSubscription("Before", "https://old.example/sub")
        repo.importText("$one\n$two", sub.id).getOrThrow()
        val profiles = repo.profiles.value
        repo.setSubscriptionEnabled(sub.id, false)
        repo.editSubscription(sub.id, "After", "Custom/7", "https://new.example/sub?token=a%2Bb")
        repo.setSubscriptionUpdateInterval(sub.id, 6)
        val loaded = ConfigRepository(store)
        assertEquals(profiles, loaded.profiles.value)
        val saved = loaded.subscriptions.value.single()
        assertEquals(sub.id, saved.id); assertEquals("After", saved.name)
        assertEquals("https://new.example/sub?token=a%2Bb", saved.url)
        assertEquals("Custom/7", saved.userAgent); assertFalse(saved.enabled)
        assertEquals(6, saved.userUpdateIntervalHours)
        loaded.setSubscriptionEnabled(sub.id, true)
        assertTrue(ConfigRepository(store).subscriptions.value.single().enabled)
        loaded.setSubscriptionUpdateInterval(sub.id, null)
        assertNull(ConfigRepository(store).subscriptions.value.single().userUpdateIntervalHours)
    }

    @Test fun `refresh retains explicit interval exact URI and typed source through provider header changes`() = runBlocking<Unit> {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val agents = mutableListOf<String>()
        server.createContext("/sub") { exchange ->
            agents += exchange.requestHeaders.getFirst("User-Agent")
            val bytes = "$one\n$two".toByteArray()
            exchange.responseHeaders.add("profile-update-interval", "48")
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }; exchange.close()
        }
        server.start()
        try {
            val store = InMemoryKeyValueStore(); val repo = ConfigRepository(store)
            val sub = repo.addSubscription("S", "http://127.0.0.1:${server.address.port}/sub", "TO-Test/1")
            repo.setSubscriptionUpdateInterval(sub.id, 3)
            repo.updateSubscription(sub.id).getOrThrow()
            val first = repo.profiles.value.associateBy { it.storedOriginalUri() }
            repo.updateSubscription(sub.id).getOrThrow()
            val loaded = ConfigRepository(store)
            assertEquals(first.keys, loaded.profiles.value.map { it.storedOriginalUri() }.toSet())
            loaded.profiles.value.forEach { assertEquals(first[it.storedOriginalUri()]!!.source, it.source) }
            assertEquals(first.values.map { it.id }.toSet(), loaded.profiles.value.map { it.id }.toSet())
            assertEquals(3, SubscriptionSchedule.intervalHours(loaded.subscriptions.value.single(), 12))
            assertEquals(48, loaded.subscriptions.value.single().updateIntervalHours)
            assertTrue(agents.all { it == "TO-Test/1" })
        } finally { server.stop(0) }
    }

    @Test fun `groups move reorder rename and bulk delete preserve survivors exactly`() {
        val store = InMemoryKeyValueStore(); val repo = ConfigRepository(store)
        repo.importText("$one\n$two").getOrThrow()
        // Include a specialized typed profile as well as link-based profiles.
        repo.addIkev2(dev.cluvex.zedsecure.domain.config.Ikev2Profile(server = "vpn.example"), "IKEv2")
        val before = repo.profiles.value
        val group = repo.addGroup(" Manual ")
        repo.renameSubscription(group.id, "Renamed")
        repo.moveToGroup(before.map { it.id }, group.id)
        repo.reorder(before.reversed().map { it.id })
        val loaded = ConfigRepository(store)
        assertEquals("Renamed", loaded.subscriptions.value.single().name)
        assertEquals(before.reversed().map { it.copy(subscriptionId = group.id) }, loaded.profiles.value)
        loaded.moveToGroup(before[0].id, "")
        assertEquals(before[0], ConfigRepository(store).profile(before[0].id))
        loaded.setActive(before[1].id)
        loaded.removeAll(listOf(before[1].id))
        assertNull(ConfigRepository(store).profile(before[1].id))
        assertEquals(before[0], ConfigRepository(store).profile(before[0].id))
        assertEquals(before[2].copy(subscriptionId = group.id), ConfigRepository(store).profile(before[2].id))
        assertNotEquals(before[1].id, loaded.activeId.value)
    }

    @Test fun `cleanup is source scoped and leaves typed survivors unchanged`() {
        val store = InMemoryKeyValueStore(); val repo = ConfigRepository(store)
        repo.importText(one).getOrThrow()
        val first = repo.profiles.value.single()
        val group = repo.addGroup("Group")
        val duplicate = first.copy(id = "duplicate", subscriptionId = group.id)
        val invalid = first.copy(id = "invalid", subscriptionId = group.id, lastPingMs = -1)
        repo.restoreSnapshot(listOf(first, duplicate, invalid), listOf(group), first.id)
        assertEquals(0, repo.removeDuplicates(listOf(first.id)))
        assertEquals(1, repo.removeDuplicates(listOf(duplicate.id, invalid.id)))
        assertEquals(first, repo.profile(first.id)); assertEquals(duplicate, repo.profile(duplicate.id))
        val broken = duplicate.copy(lastPingMs = -1)
        repo.update(broken)
        assertEquals(0, repo.removeInvalid(listOf(first.id)))
        assertEquals(1, repo.removeInvalid(listOf(duplicate.id)))
        assertEquals(listOf(first), ConfigRepository(store).profiles.value)
    }

    @Test fun `manual groups never schedule and invalid intervals cannot persist`() {
        val store = InMemoryKeyValueStore(); val repo = ConfigRepository(store)
        val group = repo.addGroup("G")
        val sub = repo.addSubscription("S", "https://s.example/sub")
        repo.setSubscriptionUpdateInterval(sub.id, 168)
        assertEquals(168, SubscriptionSchedule.periodHours(repo.subscriptions.value, 12))
        assertFalse(SubscriptionSchedule.isDue(group, 12, Long.MAX_VALUE))
        repo.setSubscriptionEnabled(sub.id, false)
        assertTrue(repo.dueSubscriptions(12).isEmpty())
        for (bad in listOf(0, 169, -1)) {
            assertTrue(runCatching { repo.setSubscriptionUpdateInterval(sub.id, bad) }.isFailure)
            assertEquals(168, ConfigRepository(store).subscriptions.value.last().userUpdateIntervalHours)
        }
    }

    @Test fun `stored sorting preserves type and exact original URI`() {
        val repo = ConfigRepository(InMemoryKeyValueStore()); repo.importText("$one\n$two").getOrThrow()
        val before = repo.profiles.value
        repo.setPing(before[0].id, 300); repo.setPing(before[1].id, 50)
        val expected = repo.profiles.value.reversed()
        repo.sortByTestResults()
        assertEquals(expected, repo.profiles.value)
    }
}
