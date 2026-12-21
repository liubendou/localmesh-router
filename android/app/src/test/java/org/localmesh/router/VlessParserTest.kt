package org.localmesh.router

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.localmesh.router.core.MiniJson
import org.localmesh.router.core.RouterNodeConfig
import org.localmesh.router.core.RoutingMode
import org.localmesh.router.core.VlessParseResult
import org.localmesh.router.core.VlessParser
import org.localmesh.router.core.optBoolean
import org.localmesh.router.core.optInt
import org.localmesh.router.core.optObject
import org.localmesh.router.core.optString

class VlessParserTest {

    @Test
    fun parseFullVlessRealityXhttpUri() {
        val uri = "vless://550e8400-e29b-41d4-a716-446655440000@edge.example.com:8443" +
            "?encryption=none&security=reality&sni=www.cloudflare.com" +
            "&pbk=ABCDEF123456&sid=a1b2c3d4&type=xhttp&host=cdn.example.com&path=%2Fapi%2Fv2#HK-%E4%B8%93%E7%BA%BF"

        val result = VlessParser.parse(uri)
        assertTrue(result is VlessParseResult.Success)
        val node = (result as VlessParseResult.Success).node
        assertEquals("edge.example.com", node.server)
        assertEquals(8443, node.port)
        assertEquals("550e8400-e29b-41d4-a716-446655440000", node.uuid)
        assertEquals("www.cloudflare.com", node.sni)
        assertEquals("ABCDEF123456", node.pubkey)
        assertEquals("a1b2c3d4", node.shortId)
        assertEquals("cdn.example.com", node.xhttpHost)
        assertEquals("/api/v2", node.xhttpPath)
        assertEquals("HK-专线", node.remark)
    }

    @Test
    fun parseIpv6VlessUriWithDefaultPort() {
        val uri = "vless://11111111-2222-3333-4444-555555555555@[2001:db8::1]?sni=example.org&pbk=KEY"
        val result = VlessParser.parse(uri)
        assertTrue(result is VlessParseResult.Success)
        val node = (result as VlessParseResult.Success).node
        assertEquals("2001:db8::1", node.server)
        assertEquals(443, node.port)
        assertEquals("example.org", node.xhttpHost)
        assertEquals("/", node.xhttpPath)
    }

    @Test
    fun parseFullRouterConfigJson() {
        val json = """
            {
              "proxy_listen": "0.0.0.0:1080",
              "pac_listen": "0.0.0.0:8088",
              "node": {
                "server": "198.51.100.22",
                "port": 443,
                "uuid": "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee",
                "sni": "dl.google.com",
                "pubkey": "pub_key_xyz",
                "short_id": "0f1e2d",
                "xhttp_host": "dl.google.com",
                "xhttp_path": "stream-one"
              }
            }
        """.trimIndent()

        val result = VlessParser.parse(json)
        assertTrue(result is VlessParseResult.Success)
        val success = result as VlessParseResult.Success
        assertEquals("0.0.0.0:1080", success.proxyListen)
        assertEquals("0.0.0.0:8088", success.pacListen)
        assertEquals("198.51.100.22", success.node.server)
        assertEquals(443, success.node.port)
        assertEquals("/stream-one", success.node.xhttpPath)
    }

    @Test
    fun serializeRouterConfigJsonMatchesContract() {
        val node = RouterNodeConfig(
            server = "203.0.113.10",
            port = 443,
            uuid = "u-1234",
            sni = "sni.test",
            pubkey = "pk",
            shortId = "sid",
            xhttpHost = "xh.test",
            xhttpPath = "/path",
        )
        val encoded = VlessParser.toRouterConfigJson(
            proxyListen = "0.0.0.0:1080",
            pacListen = "0.0.0.0:8088",
            node = node,
            routingMode = RoutingMode.GLOBAL,
            blockAds = true,
            customRules = "DIRECT:campus.edu.cn\nPROXY:openai.com",
            portalHost = "Connect.Rom.MIUI.com.",
            appApkPath = "/data/app/org.localmesh.router/base.apk",
        )
        val obj = MiniJson.parseObject(encoded)
        assertEquals("0.0.0.0:1080", obj.optString("proxy_listen"))
        assertEquals("0.0.0.0:8088", obj.optString("pac_listen"))
        assertEquals("global", obj.optString("routing_mode"))
        assertTrue(obj.optBoolean("block_ads"))
        assertEquals("DIRECT:campus.edu.cn\nPROXY:openai.com", obj.optString("custom_rules"))
        assertEquals("connect.rom.miui.com", obj.optString("portal_host"))
        assertEquals("/data/app/org.localmesh.router/base.apk", obj.optString("app_apk_path"))
        val nodeObj = obj.optObject("node")!!
        assertEquals("203.0.113.10", nodeObj.optString("server"))
        assertEquals(443, nodeObj.optInt("port"))
        assertEquals("sid", nodeObj.optString("short_id"))
        assertEquals("xh.test", nodeObj.optString("xhttp_host"))
        assertEquals("/path", nodeObj.optString("xhttp_path"))
    }

    @Test
    fun parseRoutingFieldsAndExtractPortalHost() {
        val json = """
            {
              "proxy_listen": "0.0.0.0:1080",
              "pac_listen": "0.0.0.0:8088",
              "routing_mode": "direct",
              "block_ads": true,
              "custom_rules": "REJECT:ads.example.com",
              "portal_host": "wifi.vivo.com.cn",
              "node": {
                "server": "198.51.100.22",
                "port": 443,
                "uuid": "uuid-test"
              }
            }
        """.trimIndent()
        val parsed = VlessParser.parse(json) as VlessParseResult.Success
        assertEquals(RoutingMode.DIRECT, parsed.routingMode)
        assertEquals(true, parsed.blockAds)
        assertEquals("REJECT:ads.example.com", parsed.customRules)
        assertEquals("wifi.vivo.com.cn", parsed.portalHost)

        assertEquals(
            "connect.rom.miui.com",
            VlessParser.extractHostFromUrl("http://Connect.Rom.MIUI.com./generate_204"),
        )
        assertEquals(
            "2001:db8::1",
            VlessParser.extractHostFromUrl("https://[2001:db8::1]:8443/check"),
        )
        assertEquals(RoutingMode.FOREIGN_APPS, RoutingMode.fromKey(null))
        assertEquals(RoutingMode.FOREIGN_APPS, RoutingMode.fromKey("unknown_mode"))
        assertEquals("foreign_apps", RoutingMode.FOREIGN_APPS.key)
        assertEquals(RoutingMode.BYPASS_CN, RoutingMode.fromKey("bypass_cn"))
    }

    @Test
    fun invalidInputsReturnFailure() {
        assertTrue(VlessParser.parse("") is VlessParseResult.Failure)
        assertTrue(VlessParser.parse("ss://abc") is VlessParseResult.Failure)
        assertTrue(VlessParser.parse("vless://missing-at-sign") is VlessParseResult.Failure)
        assertTrue(VlessParser.parse("vless://uuid@host:99999") is VlessParseResult.Failure)
        assertTrue(VlessParser.parse("{bad json") is VlessParseResult.Failure)
        assertTrue(VlessParser.parse("{\"server\":\"a.com\"}") is VlessParseResult.Failure)
    }
}
