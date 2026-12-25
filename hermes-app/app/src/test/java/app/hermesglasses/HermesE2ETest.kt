package app.hermesglasses

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

/** The app's own client against a real Hermes with a stand-in AI model. tools/e2e/run.sh starts it; skipped otherwise. */
class HermesE2ETest {
    private class Memory : Store {
        val map = ConcurrentHashMap<String, String>()
        override fun get(name: String) = map[name]
        override fun set(name: String, value: String?) { if (value == null) map.remove(name) else map[name] = value }
    }

    private val base = System.getenv("HERMES_E2E").orEmpty()
    private val login = System.getenv("HERMES_E2E_LOGIN").orEmpty()
    private val store = Memory()
    private val hermes = HermesClient(store) { println("app: $it") }

    private fun signedIn(test: suspend () -> Unit) {
        assumeTrue(base.isNotEmpty())
        store["address"] = base
        runBlocking {
            withTimeout(170_000) {
                hermes.signIn { url -> ProcessBuilder("python3", login, url).inheritIO().start() }
                test()
            }
        }
    }

    @Test fun asksInTextAndWithAPhoto() = signedIn {
        val chat = hermes.openChat()
        assertEquals("Stub answer from Hermes.", chat.ask("What's the weather?", "User: hello"))
        val pixel = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==")
        assertEquals("Stub answer from Hermes.", chat.ask("What am I looking at?", "", pixel))
        chat.close()
        try { chat.ask("Still there?", ""); fail("a closed chat answered") } catch (e: HermesError) { assertTrue(e.message!!.contains("dropped")) }
    }

    @Test fun renewsAnExpiredSignInOnceEvenWhenAskedTwiceAtOnce() = signedIn {
        val old = store["access"]
        store["expires"] = "1"
        val chats = coroutineScope { List(3) { async { hermes.openChat() } }.awaitAll() }
        assertNotEquals(old, store["access"])
        assertTrue(hermes.signedIn)
        chats.forEach { it.close() }
    }

    @Test fun recoversFromARefusedToken() = signedIn {
        store["access"] = "not-a-token"
        hermes.openChat().close()
        assertTrue(hermes.signedIn)
    }

    @Test fun asksForANewSignInWhenItEnded() = signedIn {
        store["access"] = "x"
        store["refresh"] = "y"
        try { hermes.openChat(); fail("opened without a sign-in") } catch (e: HermesError) { assertTrue(e.message, e.message!!.contains("sign in again")) }
        assertEquals(false, hermes.signedIn)
    }

    @Test fun explainsAMissingVoiceAccount() = signedIn {
        try { hermes.openVoiceCall("v=0\r\n", "Keep it short."); fail("no voice account, yet a call opened") }
        catch (e: HermesError) { println("voice without an account: ${e.status} ${e.message}"); assertTrue(e.status in 400..599) }
    }

    @Test fun listsCorrectsAndForgetsMemories() = signedIn {
        val file = java.io.File(System.getenv("HERMES_E2E_HOME"), "memories/USER.md")
        file.parentFile!!.mkdirs()
        file.writeText("Likes filter coffee\n§\nPlays cricket on weekends")
        assertEquals(listOf("Likes filter coffee", "Plays cricket on weekends"), hermes.memories().map { it.text })
        hermes.correctMemory(hermes.memories()[0].id, "Likes strong filter coffee")
        hermes.forgetMemory(hermes.memories()[1].id)
        assertEquals(listOf("Likes strong filter coffee"), hermes.memories().map { it.text })
        assertEquals("stub", hermes.models().thinking)
        assertEquals(false, hermes.models().voiceReady)
        val group = hermes.choices().also { println("models: $it") }.first { "stub" in it.models }
        val chat = hermes.openChat("${group.provider}|stub")
        assertEquals("Stub answer from Hermes.", chat.ask("Hello", ""))
        chat.close()
    }

    @Test fun signInCanBeCancelled() {
        assumeTrue(base.isNotEmpty())
        store["address"] = base
        runBlocking {
            withTimeout(20_000) {
                val job = launch { try { hermes.signIn { } } catch (e: CancellationException) { throw e } }
                delay(2_000)
                job.cancel()
                job.join()
            }
        }
        assertEquals(false, hermes.signedIn)
    }

    @Test fun addresses() {
        assertEquals("https://my-agent.agents.nousresearch.com", HermesClient.normalise(" my-agent "))
        assertEquals("https://my-agent.agents.nousresearch.com", HermesClient.normalise("https://my-agent.agents.nousresearch.com/chat#x"))
        assertEquals("https://hermes.example.org", HermesClient.normalise("http://hermes.example.org"))
        assertEquals("", HermesClient.normalise("  "))
    }
}
