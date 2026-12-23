package com.skypilot.agent

import com.skypilot.agent.config.LiveModel
import com.skypilot.agent.config.OpenAiLiveSettings
import com.skypilot.agent.config.ThinkingLevel
import com.skypilot.agent.live.LiveSessionConfig
import com.skypilot.agent.live.OpenAILiveClient
import com.skypilot.agent.live.ToolDefinitions
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenAILiveClientTest {
    private val config = LiveSessionConfig(
        apiKey = "secret-key", model = LiveModel.OPENAI_GPT_LIVE_1_2, thinkingLevel = ThinkingLevel.MINIMAL, voiceName = "", languageCode = "en",
        systemInstruction = "RULES OF THE PHONE", googleSearchEnabled = false, proactiveVideo = false, openaiLive = OpenAiLiveSettings("gpt-6.2-sol", "priority", "low")
    )

    @Test
    fun `the voice model gets the voice and the second model gets the phone`() {
        val session = OpenAILiveClient.session(config, "priority")
        assertEquals("gpt-live-1.2", session.getString("model"))
        assertFalse("the voice model does not need the long rules", session.getString("instructions").contains("RULES OF THE PHONE"))
        val delegation = session.getJSONObject("delegation")
        assertEquals("responses", delegation.getString("type"))
        val work = delegation.getJSONObject("responses")
        assertEquals("gpt-6.2-sol", work.getString("model"))
        assertEquals("priority", work.getString("service_tier"))
        assertTrue(work.getString("instructions").startsWith("RULES OF THE PHONE"))
        val tools = work.getJSONArray("tools")
        assertEquals(ToolDefinitions.toOpenAiRealtimeToolsJson().length(), tools.length())
        assertFalse(tools.getJSONObject(0).getBoolean("strict"))
        assertFalse("the key travels in the header only", session.toString().contains("secret-key"))
    }

    @Test
    fun `text and usage of an answer are read`() {
        assertEquals("Done.", OpenAILiveClient.textOf(JSONObject("""{"content":[{"type":"output_text","text":"Done."}]}""")))
        assertEquals("", OpenAILiveClient.textOf(JSONObject("{}")))
        assertEquals(
            "in 900, cached 700, out 12",
            OpenAILiveClient.usageOf(JSONObject("""{"usage":{"input_tokens":900,"input_tokens_details":{"cached_tokens":700},"output_tokens":12}}"""))
        )
        assertNull(OpenAILiveClient.usageOf(null))
    }
}
