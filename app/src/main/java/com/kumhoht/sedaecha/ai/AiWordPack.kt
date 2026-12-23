package com.kumhoht.sedaecha.ai

import com.kumhoht.sedaecha.core.content.ContentPack
import com.kumhoht.sedaecha.core.content.WordItem
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * AI 가 찾아온 말을 검사하고 콘텐츠 팩과 같은 형식의 항목으로 바꾼다 (안드로이드 의존 없음, 단위 테스트 대상).
 *
 * AI 는 뜻·유래·예문 같은 재료만 쓰고, 음성 문장은 기존 팩과 같은 틀로 여기서 만든다.
 * 하나라도 기준에 맞지 않는 말은 고치지 않고 통째로 버린다.
 */
object AiWordPack {
    /** 새 말은 처음부터 열려 있는 기본 팩의 테마만 쓴다 */
    val THEMES = listOf("감정 표현", "일상", "직장")
    val LEVELS = listOf("쉬움", "보통", "어려움")

    data class Result(val items: List<JSONObject>, val rejected: List<String>)

    /**
     * @param known 이미 있는 말, 제외 목록, 사용자가 뺀 말
     * @param sourceUrls 이번 검색 결과에 실제로 나온 주소. 여기에 없는 출처를 단 말은 버린다
     * @param quizPool 그때말 퀴즈의 오답으로 쓸 다른 요즘말
     */
    fun build(answer: String, known: Collection<String>, sourceUrls: Map<String, String>, quizPool: List<String>): Result {
        val words = JSONObject(answer).getJSONArray("words")
        val seen = known.mapTo(HashSet(), ::normalize)
        val urls = sourceUrls.entries.associate { normalizeUrl(it.key) to it.value }
        val items = ArrayList<JSONObject>()
        val rejected = ArrayList<String>()
        for (i in 0 until words.length()) {
            val o = words.optJSONObject(i) ?: continue
            val word = o.text("word")
            val reason = check(o, seen, urls.keys)
            if (reason != null) { rejected += "$word: $reason"; continue }
            seen += normalize(word)
            items += toItem(o, urls.getValue(normalizeUrl(o.text("source_url"))), quizPool)
        }
        return Result(items, rejected)
    }

    fun parse(item: JSONObject): WordItem = ContentPack.parseItem(item)

    private fun check(o: JSONObject, seen: Set<String>, urls: Set<String>): String? {
        val word = o.text("word")
        val answer = o.text("meaning")
        val wrong = o.wrong()
        val pair = o.text("pair")
        val spoken = listOf(word, answer, o.text("origin"), o.text("example"), pair, o.text("pair_meaning")) + wrong
        return when {
            word.length !in 1..15 -> "말 길이"
            normalize(word) in seen -> "이미 있거나 제외한 말"
            answer.length !in 2..60 -> "뜻 길이"
            o.text("origin").length !in 4..90 -> "유래 길이"
            o.text("example").length !in 4..60 -> "예문 길이"
            pair.length > 15 -> "그때말 길이"
            pair.isNotEmpty() && o.text("pair_meaning").length !in 2..60 -> "그때말 뜻 길이"
            wrong.size != 3 || wrong.any { it.length !in 2..60 } -> "오답 개수나 길이"
            (wrong + answer).map(::normalize).toSet().size != 4 -> "정답과 오답이 겹침"
            o.text("theme") !in THEMES || o.text("level") !in LEVELS -> "테마나 난이도"
            spoken.any { !SPEAKABLE.matches(it) } -> "읽을 수 없는 글자"
            spoken.any { BLOCKED.containsMatchIn(it) } -> "부적절한 표현"
            normalizeUrl(o.text("source_url")) !in urls -> "검색 결과에 없는 출처"
            else -> null
        }
    }

    private fun toItem(o: JSONObject, sourceTitle: String, quizPool: List<String>): JSONObject {
        val word = o.text("word")
        val meaning = o.text("meaning").trimEnd('.')
        val origin = o.text("origin")
        val example = o.text("example")
        val pair = o.text("pair")
        val sentences = buildList {
            add("오늘의 말은 ‘$word’${copula(word)}.")
            add("뜻은, $meaning.")
            add(if (origin.trimEnd('.').last() in "요다") "${origin.trimEnd('.')}." else "$origin${copula(origin)}.")
            add("예를 들면 “$example” 이렇게 써요.")
            if (pair.isNotEmpty()) add("그때는 비슷하게 ‘$pair’${quote(pair)} 했죠.")
        }
        return JSONObject()
            .put("id", idOf(word)).put("ai", true).put("status", "수록").put("word", word)
            .put("meaning", meaning).put("origin", origin).put("example", example)
            .put("pair", pair).put("pair_relation", if (pair.isEmpty()) "" else "비슷한 뜻")
            .put("pair_meaning", if (pair.isEmpty()) "" else o.text("pair_meaning"))
            .put("theme", o.text("theme")).put("level", o.text("level"))
            .put("quiz", quiz("‘$word’${topic(word)} 어떤 뜻일까요?", meaning, o.wrong(), "아까 배운 ‘$word’, 무슨 뜻이었을까요?", "정답은, $meaning."))
            .put("source", o.text("source_url")).put("source_title", sourceTitle)
            .put("voice_sentences", JSONArray(sentences))
            .apply { if (pair.isNotEmpty()) thenMode(word, pair, o.text("pair_meaning").trimEnd('.'), example, quizPool)?.let { put("then_mode", it) } }
    }

    private fun thenMode(word: String, pair: String, pairMeaning: String, example: String, quizPool: List<String>): JSONObject? {
        val pool = quizPool.filter { normalize(it) != normalize(word) }.distinct()
        if (pool.size < 3) return null
        val start = Math.floorMod(word.hashCode(), pool.size)
        val wrong = (0 until 3).map { pool[(start + it) % pool.size] }
        val question = "‘$pair’, 요즘 말로 하면 무엇일까요?"
        return JSONObject()
            .put("voice_sentences", JSONArray(listOf(
                "오늘의 그때말은 ‘$pair’${copula(pair)}.",
                "‘$pairMeaning’${if (hasFinal(pairMeaning)) "이라는" else "라는"} 뜻으로 쓰던 말이죠.",
                "요즘은 비슷한 뜻으로 ‘$word’${quote(word)} 해요.",
                "예를 들면 “$example” 이렇게요.",
            )))
            .put("quiz", quiz(question, word, wrong, question, "정답은, ‘$word’${copula(word)}."))
    }

    private fun quiz(question: String, answer: String, wrong: List<String>, voiceQuestion: String, voiceAnswer: String) = JSONObject()
        .put("question", question).put("answer", answer).put("wrong", JSONArray(wrong))
        .put("voice", JSONObject().put("question", voiceQuestion).put("answer", voiceAnswer))

    /** 말이 같으면 늘 같은 번호 (다시 받아도 배운 기록이 이어진다) */
    fun idOf(word: String): String =
        "A" + MessageDigest.getInstance("SHA-1").digest(normalize(word).toByteArray()).take(6).joinToString("") { "%02x".format(it) }

    fun normalize(s: String): String = s.filter { it.isLetterOrDigit() }.lowercase()
    private fun normalizeUrl(s: String): String = s.trim().substringBefore('#').trimEnd('/')

    private fun JSONObject.text(key: String): String = if (isNull(key)) "" else optString(key).trim()
    private fun JSONObject.wrong(): List<String> = optJSONArray("wrong")?.let { a -> (0 until a.length()).map { a.optString(it).trim() } }.orEmpty()

    // ------------------------------------------------------------------ 조사

    private fun hasFinal(s: String): Boolean {
        val c = s.lastOrNull { it.isLetterOrDigit() } ?: return false
        return c in '가'..'힣' && (c - '가') % 28 != 0
    }
    private fun copula(s: String) = if (hasFinal(s)) "이에요" else "예요"
    private fun quote(s: String) = if (hasFinal(s)) "이라고" else "라고"
    private fun topic(s: String) = if (hasFinal(s)) "은" else "는"

    /** 한글·영문·숫자와 문장 부호만 (주소, 이모지, 줄바꿈은 소리로 읽을 수 없다) */
    private val SPEAKABLE = Regex("""[가-힣ㄱ-ㅎㅏ-ㅣA-Za-z0-9 .,!?~·‘’“”'"()%+\-…]*""")
    private val BLOCKED = Regex("씨발|시발|ㅅㅂ|병신|ㅂㅅ|지랄|좆|존나|졸라|새끼|섹스|자살|한남|한녀|김치녀|된장녀|맘충|급식충|틀딱|홍어|짱깨|쪽바리|깜둥이|장애인 같|일베|메갈")
}
