package com.kumhoht.sedaecha.ai

import android.util.AtomicFile
import android.util.Log
import com.anthropic.errors.AnthropicIoException
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.errors.OverloadedException
import com.anthropic.errors.PermissionDeniedException
import com.anthropic.errors.RateLimitException
import com.anthropic.errors.UnauthorizedException
import com.kumhoht.sedaecha.core.content.ContentPack
import com.kumhoht.sedaecha.core.content.WordItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDate

/** 설정 화면 'AI 새 말' 카드 */
data class AiWordsState(
    val hasKey: Boolean = false,
    val busy: Boolean = false,
    /** 최근에 받은 말이 앞 */
    val words: List<WordItem> = emptyList(),
    val message: String? = null,
    val error: Boolean = false,
)

/**
 * AI 새 말: 주차 중 사용자가 누르면 Claude 로 요즘말을 찾아 검사하고 차량에 저장한다.
 * 저장한 말은 [onChanged] 로 콘텐츠 팩에 합쳐져 편성·퀴즈·말모음에 그대로 쓰인다.
 */
class AiWords(
    dir: File,
    private val basePack: ContentPack,
    private val keys: ApiKeyStore,
    private val io: CoroutineScope,
    private val onChanged: (List<WordItem>) -> Unit,
    private val client: AiWordClient = AiWordClient(),
) {
    private val file = AtomicFile(File(dir, "ai_words.json"))
    private var items: List<JSONObject> = emptyList()
    /** 사용자가 뺀 말 (다시 받아오지 않는다) */
    private var removed: List<String> = emptyList()

    private val _state = MutableStateFlow(AiWordsState())
    val state: StateFlow<AiWordsState> = _state.asStateFlow()

    init {
        runCatching {
            if (file.baseFile.exists()) {
                val o = JSONObject(String(file.readFully()))
                items = o.getJSONArray("items").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
                removed = o.getJSONArray("removed").let { a -> (0 until a.length()).map { a.getString(it) } }
                items.forEach(AiWordPack::parse)
            }
        }.onFailure { Log.w(TAG, "저장한 새 말을 읽을 수 없음", it); items = emptyList(); removed = emptyList() }
        _state.update { it.copy(hasKey = keys.exists) }
        publish()
    }

    fun saveKey(key: String) {
        val k = key.trim()
        if (!k.startsWith("sk-ant-") || k.any { it.isWhitespace() }) { say("Claude API 키는 sk-ant- 로 시작해요. 다시 확인해 주세요.", error = true); return }
        runCatching { keys.save(k) }
            .onSuccess { _state.update { it.copy(hasKey = true, message = "키를 저장했어요.", error = false) } }
            .onFailure { Log.w(TAG, "키 저장 실패", it); say("이 기기에 키를 안전하게 저장할 수 없어요.", error = true) }
    }

    fun clearKey() {
        keys.clear()
        _state.update { it.copy(hasKey = false, message = "키를 지웠어요.", error = false) }
    }

    fun update() {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, message = null, error = false) }
        io.launch {
            val (message, error) = try {
                fetch() to false
            } catch (e: Exception) {
                Log.w(TAG, "새 말 받기 실패: ${e.javaClass.simpleName} ${e.message}")
                explain(e) to true
            }
            _state.update { it.copy(busy = false, message = message, error = error) }
        }
    }

    private fun fetch(): String {
        val key = keys.load() ?: run {
            _state.update { it.copy(hasKey = false) }
            throw MissingKeyException()
        }
        val answer = client.findWords(key, knownWords(), LocalDate.now().toString())
        val added = synchronized(this) {
            // 기다리는 동안 뺀 말까지 반영하도록 목록을 다시 읽는다
            val r = AiWordPack.build(answer.json, knownWords(), answer.sources, basePack.items.map { it.word })
            if (r.rejected.isNotEmpty()) Log.i(TAG, "검사에서 뺀 말: ${r.rejected}")
            if (r.items.isNotEmpty()) { items = r.items + items; store(); publish() }
            r.items.map { it.getString("word") }
        }
        Log.i(TAG, "새 말 ${added.size}개: $added")
        return if (added.isEmpty()) "이번에는 기준에 맞는 새 말이 없었어요." else "새 말 ${added.size}개를 받았어요. 다음 클래스에서 먼저 들려드려요."
    }

    fun remove(id: String) = synchronized(this) {
        val gone = items.firstOrNull { it.getString("id") == id } ?: return@synchronized
        items = items - gone
        removed = removed + gone.getString("word")
        store(); publish()
    }

    @Synchronized
    private fun knownWords(): List<String> =
        basePack.items.map { it.word } + basePack.excludedWords + items.map { it.getString("word") } + removed

    private fun store() {
        val out = file.startWrite()
        try {
            out.write(JSONObject().put("items", JSONArray(items)).put("removed", JSONArray(removed)).toString().toByteArray())
            file.finishWrite(out)
        } catch (e: Exception) { file.failWrite(out); throw e }
    }

    private fun publish() {
        val words = items.map(AiWordPack::parse)
        _state.update { it.copy(words = words) }
        onChanged(words)
    }

    private fun say(message: String, error: Boolean) = _state.update { it.copy(message = message, error = error) }

    private class MissingKeyException : Exception()

    private fun explain(e: Exception): String = when (e) {
        is MissingKeyException -> "API 키를 다시 입력해 주세요."
        is UnauthorizedException -> "API 키가 맞지 않아요. 키를 지우고 다시 입력해 주세요."
        is PermissionDeniedException -> "이 API 키로는 쓸 수 없어요. Claude Console 에서 권한을 확인해 주세요."
        is RateLimitException -> "사용 한도에 닿았어요. 잠시 뒤 다시 해 주세요."
        is OverloadedException -> "Claude 가 잠시 붐벼요. 잠시 뒤 다시 해 주세요."
        is AnthropicServiceException ->
            if (e.statusCode() == 402 || e.message.orEmpty().contains("credit balance")) "Claude 계정의 잔액이 부족해요. Claude Console 에서 충전해 주세요."
            else "Claude 가 요청을 처리하지 못했어요 (오류 ${e.statusCode()})."
        is AnthropicIoException -> "인터넷에 연결할 수 없어요. 연결을 확인하고 다시 해 주세요."
        is AiIncompleteException -> "Claude 가 답을 끝내지 못했어요. 다시 해 주세요."
        else -> "새 말을 받지 못했어요. 다시 해 주세요."
    }

    private companion object { const val TAG = "AiWords" }
}
