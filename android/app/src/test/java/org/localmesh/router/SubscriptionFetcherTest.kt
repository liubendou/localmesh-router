package org.localmesh.router

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.localmesh.router.bridge.BridgeResult
import org.localmesh.router.core.SubscriptionFetcher
import java.nio.charset.StandardCharsets
import java.util.Base64

class SubscriptionFetcherTest {

    @Test
    fun rejectNonHttpsSubscriptionUrls() {
        assertFalse(SubscriptionFetcher.isStrictHttpsUrl("http://example.com/sub"))
        assertFalse(SubscriptionFetcher.isStrictHttpsUrl("file:///etc/passwd"))
        assertFalse(SubscriptionFetcher.isStrictHttpsUrl(""))
        assertFalse(SubscriptionFetcher.isStrictHttpsUrl("https://"))
        assertTrue(SubscriptionFetcher.isStrictHttpsUrl("https://sub.example.com/api/v1/subscribe?token=abc"))

        val err = SubscriptionFetcher.fetch("http://example.com/sub")
        assertTrue(err is BridgeResult.Err)
        assertTrue((err as BridgeResult.Err).message.contains("https://"))
    }

    @Test
    fun parseBase64SubscriptionFiltersRealityXhttpAndInfoLines() {
        val rawLines = listOf(
            "vless://00000000-0000-0000-0000-000000000001@info.example.com:443?security=reality&type=xhttp&sni=a.com&pbk=pk1#%E5%89%A9%E4%BD%99%E6%B5%81%E9%87%8F%EF%BC%9A88.5%20GB",
            "vless://00000000-0000-0000-0000-000000000002@info.example.com:443?security=reality&type=xhttp&sni=a.com&pbk=pk1#%E5%A5%97%E9%A4%90%E5%88%B0%E6%9C%9F%EF%BC%9A2027-01-01",
            "vless://11111111-1111-1111-1111-111111111111@jp.example.com:443?encryption=none&security=reality&type=xhttp&sni=jp.cdn.test&pbk=JP_KEY&sid=01ab&host=jp.cdn.test&path=%2Fxhttp#%E6%97%A5%E6%9C%AC6-Gemini",
            "vless://22222222-2222-2222-2222-222222222222@us.example.com:8443?security=reality&type=xhttp&sni=us.cdn.test&pbk=US_KEY&sid=02cd&path=%2Fapi#%E7%BE%8E%E5%9B%BD7-Gemini",
            "vless://44444444-4444-4444-4444-444444444444@hk.example.com:443?security=reality&type=xhttp&sni=hk.cdn.test&pbk=HK_KEY&sid=03ef&path=%2F#%E9%A6%99%E6%B8%AF2-%E5%AE%98%E7%BD%91%3Aexample.com",
            "vless://33333333-3333-3333-3333-333333333333@tcp.example.com:443?security=reality&type=tcp&sni=t.test#TCP-ShouldSkip",
            "hysteria2://pass@hy.example.com:443/?sni=hy.test#HY2-ShouldSkip",
        ).joinToString("\n")

        val b64 = Base64.getEncoder().encodeToString(rawLines.toByteArray(StandardCharsets.UTF_8))
        val parsed = SubscriptionFetcher.parseSubscriptionBody(b64)

        assertEquals(7, parsed.totalLines)
        assertEquals(3, parsed.nodes.size)
        assertEquals(2, parsed.skippedUnsupported)
        assertEquals(2, parsed.summaryLines.size)
        assertTrue(parsed.summaryLines[0].contains("剩余流量"))
        assertTrue(parsed.summaryLines[1].contains("套餐到期"))

        assertEquals("jp.example.com", parsed.nodes[0].server)
        assertEquals("日本6-Gemini", parsed.nodes[0].remark)
        assertEquals("/xhttp", parsed.nodes[0].xhttpPath)

        assertEquals("us.example.com", parsed.nodes[1].server)
        assertEquals(8443, parsed.nodes[1].port)
        assertEquals("美国7-Gemini", parsed.nodes[1].remark)

        assertEquals("hk.example.com", parsed.nodes[2].server)
        assertEquals("香港2-官网:example.com", parsed.nodes[2].remark)
    }

    @Test
    fun encodeAndDecodeSubscriptionNodesRoundTrip() {
        val sample = SubscriptionFetcher.parseSubscriptionBody(
            "vless://aaaa-bbbb@node.example.com:443?security=reality&type=xhttp&sni=s.test&pbk=pk&sid=12&host=h.test&path=%2Fp#HK-1"
        ).nodes
        val json = SubscriptionFetcher.encodeNodesJson(sample)
        val restored = SubscriptionFetcher.decodeNodesJson(json)
        assertEquals(1, restored.size)
        assertEquals("node.example.com", restored[0].server)
        assertEquals("HK-1", restored[0].remark)
        assertEquals("/p", restored[0].xhttpPath)
    }
}
