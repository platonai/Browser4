package ai.platon.pulsar.protocol.browser.attach.single

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.util.function.Consumer

/**
 * Routing rules of the single-socket mux: request ids are rewritten per channel, page frames
 * carry their `sessionId`, and browser events are delivered exactly once.
 */
class SingleSocketCdpMuxTest {

    private fun mux(responder: (String) -> List<String> = ::respondEcho): Pair<SingleSocketCdpMux, FakeCdpTransport> {
        val transport = FakeCdpTransport(responder)
        return SingleSocketCdpMux(transport, ownsTransport = false) to transport
    }

    private fun collect(channel: SingleSocketSessionChannel): MutableList<String> {
        val received = mutableListOf<String>()
        channel.addMessageHandler(Consumer { received += it })
        return received
    }

    /**
     * 帧投递在通道自己的线程上完成（读线程只解析与路由，见 [SingleSocketSessionChannel.deliver]），
     * 所以断言前要等投递落地，而不是假定 `push` 返回时消费者已经跑过。
     */
    private fun awaitSize(received: List<String>, expected: Int, timeoutMillis: Long = 3_000): Int {
        val deadline = System.currentTimeMillis() + timeoutMillis
        while (System.currentTimeMillis() < deadline && received.size < expected) {
            Thread.sleep(10)
        }
        return received.size
    }

    @Test
    @DisplayName("two sessions sending id=1 each get their own response")
    fun sessionsDoNotCrossResponses() {
        val (mux, _) = mux()
        val first = mux.sessionChannel("S-1")
        val second = mux.sessionChannel("S-2")
        val firstReceived = collect(first)
        val secondReceived = collect(second)

        runBlocking {
            first.send("""{"id":1,"method":"Runtime.evaluate","params":{}}""")
            second.send("""{"id":1,"method":"Runtime.evaluate","params":{}}""")
        }

        assertEquals(1, awaitSize(firstReceived, 1), "first session must get exactly one response: $firstReceived")
        assertEquals(1, awaitSize(secondReceived, 1), "second session must get exactly one response: $secondReceived")
        assertTrue(firstReceived.single().contains("\"session\":\"S-1\""), firstReceived.single())
        assertTrue(secondReceived.single().contains("\"session\":\"S-2\""), secondReceived.single())
        // The original id is restored for the client library's own pending map.
        assertEquals(1L, idOf(firstReceived.single()))
        assertEquals(1L, idOf(secondReceived.single()))
    }

    @Test
    @DisplayName("page commands carry their sessionId and browser commands do not")
    fun sessionFramesAreTagged() {
        val (mux, transport) = mux(::respondEmpty)
        runBlocking {
            mux.sessionChannel("S-9").send("""{"id":1,"method":"Page.enable"}""")
            mux.browserChannel().send("""{"id":1,"method":"Target.getTargets"}""")
        }

        val page = transport.sent.first { methodOf(it) == "Page.enable" }
        val browser = transport.sent.first { methodOf(it) == "Target.getTargets" }
        assertEquals("S-9", sessionIdOf(page), "a page command must name its flattened session")
        assertEquals(null, sessionIdOf(browser), "a browser command must stay browser-level")
    }

    @Test
    @DisplayName("browser events go to the primary browser channel only")
    fun browserEventsAreNotBroadcast() {
        val (mux, transport) = mux()
        val primary = mux.browserChannel()
        val secondary = mux.browserChannel()
        val primaryReceived = collect(primary)
        val secondaryReceived = collect(secondary)

        transport.push("""{"method":"Target.targetCreated","params":{"targetInfo":{"type":"page"}}}""")

        assertEquals(1, awaitSize(primaryReceived, 1), "the primary browser channel must see the event")
        assertEquals(0, secondaryReceived.size, "a second tab must not see the same browser event")
    }

    @Test
    @DisplayName("a control channel never becomes the primary browser-event target")
    fun controlChannelIsNotPrimary() {
        val (mux, transport) = mux()
        val control = mux.browserChannel(control = true)
        val devtools = mux.browserChannel()
        val controlReceived = collect(control)
        val devtoolsReceived = collect(devtools)

        transport.push("""{"method":"Target.targetCreated","params":{"targetInfo":{"type":"page"}}}""")

        assertEquals(0, controlReceived.size, "the control RPC drops events without an id")
        assertEquals(1, awaitSize(devtoolsReceived, 1), "the first devtools channel must receive browser events")
    }

    @Test
    @DisplayName("closing a session channel fails its in-flight request instead of leaving it to time out")
    fun closingChannelFailsPendingRequests() {
        val transport = FakeCdpTransport { emptyList() }
        val mux = SingleSocketCdpMux(transport, ownsTransport = false)
        val session = mux.sessionChannel("S-1")
        val received = collect(session)

        runBlocking { session.send("""{"id":7,"method":"Page.enable"}""") }
        session.close()

        assertEquals(1, awaitSize(received, 1), "the pending request must fail immediately: $received")
        assertTrue(received.single().contains("\"error\""), received.single())
        assertEquals(7L, idOf(received.single()), "the original id must be restored on the error")
    }

    @Test
    @DisplayName("a session event reaches only its session channel")
    fun sessionEventsAreRoutedBySessionId() {
        val (mux, transport) = mux()
        val first = mux.sessionChannel("S-1")
        val second = mux.sessionChannel("S-2")
        val firstReceived = collect(first)
        val secondReceived = collect(second)

        transport.push("""{"method":"Page.loadEventFired","sessionId":"S-2","params":{}}""")

        assertEquals(0, firstReceived.size)
        assertEquals(1, awaitSize(secondReceived, 1))
    }

    @Test
    @DisplayName("Target.detachedFromTarget closes the named session")
    fun detachedTargetClosesSession() {
        val (mux, transport) = mux()
        val session = mux.sessionChannel("S-1")

        transport.push("""{"method":"Target.detachedFromTarget","params":{"sessionId":"S-1"}}""")

        assertFalse(session.isOpen, "a detached flattened session must be closed")
        assertFalse(mux.attachedSessionIds.contains("S-1"))
    }

    @Test
    @DisplayName("the control RPC runs over a browser channel and returns the result")
    fun controlRpcIsBrowserLevel() {
        val (mux, transport) = mux()
        val rpc = SingleSocketCdpChannelRpc(mux.browserChannel(), "wss://provider/browser-run")
        try {
            val result = rpc.command("Browser.getVersion")
            assertEquals("browser", result.path("session").asText(), "control commands are browser-level")
        } finally {
            rpc.close()
        }
        assertEquals(null, sessionIdOf(transport.sent.single()), transport.sent.single())
    }
}