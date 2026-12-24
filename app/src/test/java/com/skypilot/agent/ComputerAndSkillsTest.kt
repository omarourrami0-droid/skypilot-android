package com.skypilot.agent

import com.skypilot.agent.mcp.ComputerAccessService
import com.skypilot.agent.mcp.McpProtocol
import com.skypilot.agent.mcp.McpServer
import com.skypilot.agent.skills.Skill
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.Socket

class ComputerAndSkillsTest {
    private val called = ArrayList<String>()
    private val protocol = McpProtocol("3.6.0", { JSONArray().put(JSONObject().put("name", "see_screen")) }) { name, _ ->
        called.add(name)
        McpProtocol.Result("{\"ok\":true}", isError = false, jpegBase64 = "abcd")
    }

    private fun ask(method: String, params: String = "{}") =
        runBlocking { protocol.handle("""{"jsonrpc":"2.0","id":7,"method":"$method","params":$params}""") }!!

    @Test
    fun `the protocol says hello, lists tools and calls one`() {
        val hello = ask("initialize", """{"protocolVersion":"2025-03-26"}""").getJSONObject("result")
        assertEquals("2025-03-26", hello.getString("protocolVersion"))
        assertEquals("an unknown version gets ours", "2025-06-18", ask("initialize", """{"protocolVersion":"1999"}""").getJSONObject("result").getString("protocolVersion"))
        assertEquals("see_screen", ask("tools/list").getJSONObject("result").getJSONArray("tools").getJSONObject(0).getString("name"))
        val result = ask("tools/call", """{"name":"see_screen"}""")
        assertEquals(7, result.getInt("id"))
        assertEquals("image", result.getJSONObject("result").getJSONArray("content").getJSONObject(1).getString("type"))
        assertNull("no answer to a notification", runBlocking { protocol.handle("""{"jsonrpc":"2.0","method":"notifications/initialized"}""") })
    }

    @Test
    fun `an unknown or left out tool never reaches the phone`() {
        assertTrue(ask("tools/call", """{"name":"run_shell"}""").has("error"))
        assertTrue(called.isEmpty())
        for (tool in listOf("run_shell", "wake_and_unlock", "send_sms", "make_call", "whatsapp_send", "read_notifications", "device_control", "recall_notes", "create_automation", "read_document", "read_file")) {
            assertFalse(tool, tool in ComputerAccessService.ALLOWED)
        }
        val names = ComputerAccessService.tools().let { a -> (0 until a.length()).map { a.getJSONObject(it).getString("name") } }
        assertEquals(ComputerAccessService.ALLOWED, names.toSet())
    }

    private fun http(port: Int, head: String, body: String = """{"jsonrpc":"2.0","id":1,"method":"ping"}"""): String =
        Socket("127.0.0.1", port).use { s ->
            s.soTimeout = 5_000
            s.getOutputStream().write("$head\r\nContent-Length: ${body.length}\r\n\r\n$body".toByteArray())
            s.getInputStream().bufferedReader().readLine()
        }

    @Test
    fun `the server answers only with the token, and never to a web page`() {
        val server = McpServer(0, "right-token", protocol).also { it.start() }
        try {
            val p = server.address
            val ok = "POST /mcp HTTP/1.1\r\nHost: 127.0.0.1:$p\r\nAuthorization: Bearer right-token"
            assertEquals("HTTP/1.1 200 OK", http(p, ok))
            assertTrue("no token", http(p, "POST /mcp HTTP/1.1\r\nHost: 127.0.0.1:$p").contains("401"))
            assertTrue("wrong token", http(p, "POST /mcp HTTP/1.1\r\nHost: 127.0.0.1:$p\r\nAuthorization: Bearer wrong").contains("401"))
            assertTrue("from a web page", http(p, "$ok\r\nOrigin: https://example.com").contains("403"))
            assertTrue("a name that points here", http(p, ok.replace("127.0.0.1:$p", "evil.example:$p")).contains("403"))
            assertTrue(http(p, ok.replace("POST", "GET")).contains("405"))
        } finally {
            server.stop()
        }
    }

    @Test
    fun `a skill needs a name, a description and a text of reasonable length`() {
        val good = "---\nname: my-app\ndescription: Does it\napp: com.example.app\n---\nTap the button."
        assertEquals(Skill("my-app", "Does it", "com.example.app", "Tap the button."), Skill.parse(good))
        assertNotNull("Windows line ends", Skill.parse(good.replace("\n", "\r\n")))
        assertNull(Skill.parse("Tap the button."))
        assertNull("no path in a name", Skill.parse(good.replace("my-app", "../keys")))
        assertNull(Skill.parse(good.replace("com.example.app", "not a package")))
        assertNull(Skill.parse(good + "x".repeat(Skill.MAX_TEXT)))
    }

    @Test
    fun `every skill in the repository is valid and named like its file`() {
        val files = File("src/main/assets/skills").listFiles { f -> f.extension == "md" }!!
        assertTrue(files.size >= 5)
        for (f in files) assertEquals(f.name, f.nameWithoutExtension, Skill.parse(f.readText())?.name)
    }
}
