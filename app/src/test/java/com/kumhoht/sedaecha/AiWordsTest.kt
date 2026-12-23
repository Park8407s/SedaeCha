package com.kumhoht.sedaecha

import com.anthropic.errors.UnauthorizedException
import com.kumhoht.sedaecha.ai.AiIncompleteException
import com.kumhoht.sedaecha.ai.AiWordClient
import com.kumhoht.sedaecha.ai.AiWordPack
import com.kumhoht.sedaecha.core.ClassPlanner
import com.kumhoht.sedaecha.core.Direction
import com.kumhoht.sedaecha.core.LearnedInfo
import com.kumhoht.sedaecha.core.PlannerInput
import com.kumhoht.sedaecha.core.Rules
import com.kumhoht.sedaecha.core.content.ContentPack
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** AI 새 말: 검사, 음성 문장 만들기, 편성, Claude API 요청·응답 (가짜 서버) */
class AiWordsTest {
    private val pack = ContentPack.parse(File("src/main/assets/sedae_radio_content_pack_v0.5.json").readText())
    private val url = "https://example.com/a"
    private val sources = mapOf(url to "기사 제목")

    private fun word(word: String, vararg change: Pair<String, Any?>) = JSONObject(
        mapOf(
            "word" to word, "meaning" to "아주 만족스럽다", "origin" to "두 말을 붙여 만든 말", "example" to "오늘 점심 정말 좋았어.",
            "wrong" to listOf("몹시 피곤하다", "길을 잃다", "약속에 늦다"), "pair" to JSONObject.NULL, "pair_meaning" to JSONObject.NULL,
            "theme" to "일상", "level" to "쉬움", "source_url" to url,
        ) + change
    )
    private fun answer(vararg words: JSONObject) = JSONObject().put("words", JSONArray(words.toList())).toString()
    private fun build(vararg words: JSONObject) =
        AiWordPack.build(answer(*words), pack.items.map { it.word } + pack.excludedWords, sources, pack.items.map { it.word })

    @Test
    fun buildsSpokenSentencesLikeThePack() {
        val r = build(word("가나둠", "pair" to "왔다", "pair_meaning" to "최고로 좋다"), word("가나다"))
        assertEquals(emptyList<String>(), r.rejected)
        val (a, b) = r.items.map(AiWordPack::parse)
        assertEquals(
            listOf("오늘의 말은 ‘가나둠’이에요.", "뜻은, 아주 만족스럽다.", "두 말을 붙여 만든 말이에요.", "예를 들면 “오늘 점심 정말 좋았어.” 이렇게 써요.", "그때는 비슷하게 ‘왔다’라고 했죠."),
            a.sentences,
        )
        assertEquals("‘최고로 좋다’라는 뜻으로 쓰던 말이죠.", a.thenMode!!.sentences[1])
        assertEquals("요즘은 비슷한 뜻으로 ‘가나둠’이라고 해요.", a.thenMode!!.sentences[2])
        assertEquals(3, a.thenMode!!.quiz.wrong.toSet().size)
        assertEquals("정답은, 아주 만족스럽다.", a.quiz.voiceAnswer)
        assertEquals("오늘의 말은 ‘가나다’예요.", b.sentences[0])
        assertNull(b.thenMode)
        assertTrue(a.ai)
        assertEquals("기사 제목", a.sourceTitle)
    }

    @Test
    fun rejectsWordsThatBreakTheRules() {
        val r = build(
            word("킹 받다"), word("감다뒤"), word("가나", "source_url" to "https://example.com/made-up"),
            word("나다", "meaning" to "병신 같다"), word("다라", "wrong" to listOf("하나", "둘둘")),
            word("라마", "example" to "보기 https://a.b"), word("마바", "wrong" to listOf("아주 만족스럽다", "길을 잃다", "약속에 늦다")),
            word("바사", "theme" to "정치"), word("사아"), word("사아"),
        )
        assertEquals(listOf("사아"), r.items.map { it.getString("word") })
        assertEquals(9, r.rejected.size)
    }

    @Test
    fun newWordsComeFirstOnlyWhenTheyCanBeSpoken() {
        val items = build(word("가나"), word("다라")).items.map(AiWordPack::parse)
        val merged = pack.withAiWords(items)
        assertEquals(pack.items.size + 2, merged.items.size)
        assertEquals(pack.items, merged.withAiWords(emptyList()).items)
        fun plan(speaks: Boolean, input: PlannerInput) =
            ClassPlanner({ merged }, canSpeak = { !it.ai || speaks }).plan(input, Direction.NOW, Rules.DEMO, 0L)
        assertEquals(listOf("W015", items[0].id, items[1].id), plan(true, PlannerInput(carryOver = listOf("W015"))).words.map { it.item.id })
        val learned = PlannerInput(learned = items.associate { it.id to LearnedInfo(it.id, 1L, true) }, carryOver = listOf(items[0].id))
        val silent = plan(false, learned)
        assertTrue(silent.words.none { it.item.ai })
        assertTrue(silent.fallbackQuiz.isEmpty())
        assertEquals(2, plan(true, learned).fallbackQuiz.size)
    }

    // ------------------------------------------------------------------ Claude API

    private fun sse(stop: String, vararg blocks: JSONObject): MockResponse {
        val out = StringBuilder()
        fun send(type: String, o: JSONObject) { out.append("event: $type\ndata: ${o.put("type", type)}\n\n") }
        val usage = JSONObject().put("input_tokens", 1).put("output_tokens", 1)
        send("message_start", JSONObject().put("message", JSONObject().put("id", "msg_1").put("type", "message").put("role", "assistant")
            .put("model", AiWordClient.MODEL).put("content", JSONArray()).put("stop_reason", JSONObject.NULL).put("stop_sequence", JSONObject.NULL).put("usage", usage)))
        blocks.forEachIndexed { i, b ->
            val text = if (b.getString("type") == "text") b.getString("text") else null
            send("content_block_start", JSONObject().put("index", i).put("content_block", if (text != null) JSONObject().put("type", "text").put("text", "") else b))
            if (text != null) send("content_block_delta", JSONObject().put("index", i).put("delta", JSONObject().put("type", "text_delta").put("text", text)))
            send("content_block_stop", JSONObject().put("index", i))
        }
        send("message_delta", JSONObject().put("delta", JSONObject().put("stop_reason", stop).put("stop_sequence", JSONObject.NULL)).put("usage", usage))
        send("message_stop", JSONObject())
        return MockResponse().setHeader("content-type", "text/event-stream").setBody(out.toString())
    }
    private fun text(s: String) = JSONObject().put("type", "text").put("text", s)
    private val search = JSONObject().put("type", "web_search_tool_result").put("tool_use_id", "srvtoolu_1").put("content", JSONArray().put(
        JSONObject().put("type", "web_search_result").put("url", url).put("title", "기사 제목").put("encrypted_content", "x").put("page_age", JSONObject.NULL)))
    private val searchCall = JSONObject().put("type", "server_tool_use").put("id", "srvtoolu_1").put("name", "web_search").put("input", JSONObject())

    private fun withServer(vararg responses: MockResponse, test: (MockWebServer, AiWordClient) -> Unit) {
        MockWebServer().use { s ->
            responses.forEach(s::enqueue)
            s.start()
            test(s, AiWordClient(s.url("/").toString().trimEnd('/')))
        }
    }

    @Test
    fun resumesPausedSearchAndReturnsAnswerWithSources() =
        withServer(sse("pause_turn", searchCall, search), sse("end_turn", text("찾았어요."), text(answer(word("가나"))))) { server, client ->
            val a = client.findWords("test-key", listOf("킹받다"), "2026-12-23")
            assertEquals(sources, a.sources)
            assertEquals(1, AiWordPack.build(a.json, emptyList(), a.sources, emptyList()).items.size)

            val first = server.takeRequest()
            assertEquals("/v1/messages", first.path!!.substringBefore("?"))
            assertTrue("요청에 넣은 키가 그대로 실려야 한다", first.getHeader("Authorization") == "Bearer test-key")
            assertTrue(first.headers.toString(), "server-side-fallback-2026-07-01" in first.headers.values("anthropic-beta").joinToString())
            val body = JSONObject(first.body.readUtf8())
            assertEquals("claude-opus-5-6", body.getString("model"))
            assertEquals("default", body.getString("fallbacks"))
            assertTrue(body.getBoolean("stream"))
            val tool = body.getJSONArray("tools").getJSONObject(0)
            assertEquals("web_search_20260318", tool.getString("type"))
            assertEquals("direct", tool.getJSONArray("allowed_callers").getString(0))
            val format = body.getJSONObject("output_config").getJSONObject("format")
            assertEquals("json_schema", format.getString("type"))
            assertFalse(format.getJSONObject("schema").getBoolean("additionalProperties"))
            assertTrue(body.getJSONArray("messages").toString().contains("킹받다"))

            val resumed = JSONObject(server.takeRequest().body.readUtf8()).getJSONArray("messages")
            assertEquals(2, resumed.length())
            assertEquals("assistant", resumed.getJSONObject(1).getString("role"))
            assertEquals(2, resumed.getJSONObject(1).getJSONArray("content").length())
        }

    @Test
    fun unfinishedAnswerIsNotUsed() {
        for (stop in listOf("refusal", "max_tokens", "schema_enforcement_failed")) withServer(sse(stop, text("{\"words\":[]}"))) { _, client ->
            assertEquals(stop, assertThrows(AiIncompleteException::class.java) { client.findWords("k", emptyList(), "2026-12-23") }.reason)
        }
    }

    @Test
    fun wrongKeyIsReported() {
        val body = """{"type":"error","error":{"type":"authentication_error","message":"invalid x-api-key"}}"""
        withServer(MockResponse().setResponseCode(401).setHeader("content-type", "application/json").setBody(body)) { _, client ->
            assertThrows(UnauthorizedException::class.java) { client.findWords("k", emptyList(), "2026-12-23") }
        }
    }
}
