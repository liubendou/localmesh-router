package org.localmesh.router

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.localmesh.router.bridge.MeshRouterBridge
import org.localmesh.router.core.MiniJson

class MeshRouterBridgeTest {

    @Test
    fun parseDiscoveredAndTrustedPeersMatchRustContract() {
        val json = """
            {
              "discovered": [
                {
                  "device_id": "dev-disc-001",
                  "device_name": "Kali-Laptop",
                  "platform": "linux",
                  "quic_port": 7777,
                  "web_port": 7788,
                  "addresses": ["192.168.43.20"],
                  "source_ip": "192.168.43.20",
                  "last_seen_ms": 1734750000000
                },
                {
                  "device_id": "dev-disc-v6",
                  "device_name": "IPv6-Node",
                  "platform": "android",
                  "quic_port": 7780,
                  "addresses": ["fe80::1"],
                  "source_ip": "",
                  "last_seen_ms": 1734750000000
                }
              ],
              "trusted": [
                {
                  "device_id": "dev-trust-001",
                  "device_name": "MacBook-Air",
                  "platform": "macos",
                  "paired_at_ms": 1734740000000,
                  "last_addr": "192.168.43.55:7777"
                }
              ]
            }
        """.trimIndent()

        val snapshot = MeshRouterBridge.parseMeshPeers(MiniJson.parseObject(json))
        assertEquals(2, snapshot.discovered.size)
        assertEquals("192.168.43.20:7777", snapshot.discovered[0].addr)
        assertEquals("Kali-Laptop", snapshot.discovered[0].name)
        assertEquals("[fe80::1]:7780", snapshot.discovered[1].addr)

        assertEquals(1, snapshot.trusted.size)
        assertEquals("192.168.43.55:7777", snapshot.trusted[0].addr)
        assertTrue(snapshot.trusted[0].trusted)
    }

    @Test
    fun parseMeshEventsMatchRustTransferEventContract() {
        val json = """
            {
              "events": [
                {
                  "direction": "send",
                  "peer_id": "abcdef1234567890",
                  "relative_path": "docs/report.pdf",
                  "total_size": 2097152,
                  "bytes_transferred": 2097152,
                  "skipped_existing": false,
                  "resumed": true,
                  "batched": false,
                  "p2p_relayed_chunks": 4,
                  "timestamp_ms": 1734750000000
                }
              ]
            }
        """.trimIndent()

        val events = MeshRouterBridge.parseMeshEvents(MiniJson.parseObject(json))
        assertEquals(1, events.size)
        val ev = events[0]
        assertEquals("发送 · docs/report.pdf", ev.title)
        assertTrue(ev.detail.contains("2.00 MB"))
        assertTrue(ev.detail.contains("断点续传"))
        assertTrue(ev.detail.contains("P2P 中继 4 块"))
        assertTrue(ev.detail.contains("abcdef12"))
        assertTrue(ev.timestamp.isNotBlank())
        assertEquals("send", ev.kind)
    }

    @Test
    fun parseSendAndBroadcastSummariesHandleArrayAndObject() {
        val sendArray = MiniJson.parse(
            """
            [
              {"relative_path":"a.bin","bytes_transferred":1024,"total_size":1024,"p2p_relayed_chunks":0},
              {"relative_path":"b.bin","bytes_transferred":2048,"total_size":2048,"p2p_relayed_chunks":2}
            ]
            """.trimIndent()
        )
        val sendText = MeshRouterBridge.parseSendSummary(sendArray)
        assertTrue(sendText.contains("2 项"))
        assertTrue(sendText.contains("3.0 KB"))
        assertTrue(sendText.contains("P2P 中继 2 块"))

        val broadcastObj = MiniJson.parseObject(
            """
            {
              "peer_count": 3,
              "total_logical_bytes": 3145728,
              "source_bytes_uploaded": 1048576,
              "p2p_relayed_chunks": 8,
              "peers": []
            }
            """.trimIndent()
        )
        val broadcastText = MeshRouterBridge.parseBroadcastSummary(broadcastObj)
        assertTrue(broadcastText.contains("广播至 3 台"))
        assertTrue(broadcastText.contains("3.00 MB"))
        assertTrue(broadcastText.contains("1.00 MB"))
        assertTrue(broadcastText.contains("P2P 中继 8 块"))
    }

    @Test
    fun parseRouterStatusIncludesConnectedClientsAndVerseOnlineCount() {
        val json = """
            {
              "proxy_running": true,
              "pac_running": true,
              "proxy_listen": "0.0.0.0:1080",
              "pac_listen": "0.0.0.0:8088",
              "node_configured": true,
              "node_server": "edge.test",
              "active_connections": 2,
              "total_connections": 15,
              "bytes_up": 1024,
              "bytes_down": 8192,
              "last_error": "",
              "recent_logs": ["ready"],
              "verse_online_count": 2,
              "connected_clients": [
                {"ip": "10.42.0.10", "source": "web", "label": "CyberFox-42"},
                {"ip": "10.42.0.18", "source": "proxy", "label": ""}
              ]
            }
        """.trimIndent()

        val status = MeshRouterBridge.parseRouterStatus(MiniJson.parseObject(json))
        assertEquals(2, status.verseOnlineCount)
        assertEquals(2, status.connectedClients.size)
        assertEquals("10.42.0.10", status.connectedClients[0].ip)
        assertEquals("web", status.connectedClients[0].source)
        assertEquals("CyberFox-42", status.connectedClients[0].label)
        assertEquals("10.42.0.18", status.connectedClients[1].ip)
        assertEquals("proxy", status.connectedClients[1].source)
    }
}
