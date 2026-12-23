package com.kumhoht.sedaecha.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kumhoht.sedaecha.ai.AiWordsState
import com.kumhoht.sedaecha.audio.VoiceStatus
import com.kumhoht.sedaecha.core.content.WordItem
import com.kumhoht.sedaecha.ui.components.ConfirmDialog
import com.kumhoht.sedaecha.ui.components.OutlineButton
import com.kumhoht.sedaecha.ui.components.PrimaryButton
import com.kumhoht.sedaecha.ui.components.SdCard
import com.kumhoht.sedaecha.ui.components.SoftButton
import com.kumhoht.sedaecha.ui.components.card
import com.kumhoht.sedaecha.ui.theme.Sd
import com.kumhoht.sedaecha.ui.theme.SdType

class AiActions(
    val onSaveKey: (String) -> Unit,
    val onClearKey: () -> Unit,
    val onUpdate: () -> Unit,
    val onPlay: (WordItem) -> Unit,
    val onRemove: (WordItem) -> Unit,
)

/** 설정 › AI 새 말: Claude 로 요즘말을 찾아 클래스에 더한다 */
@Composable
fun AiWordsCard(state: AiWordsState, actions: AiActions, voice: VoiceStatus, playingKey: String?) {
    var key by remember { mutableStateOf("") }
    var confirmKey by remember { mutableStateOf(false) }

    SdCard(Modifier.fillMaxWidth(), radius = 28.dp, padding = PaddingValues(horizontal = 40.dp, vertical = 36.dp)) {
        Text("AI 새 말", style = SdType.Title.copy(fontSize = 32.sp))
        Text(
            "Claude 가 요즘 새로 쓰이는 말을 웹에서 찾아 클래스에 더해요. 이미 있는 말의 목록만 보내고, 학습 기록과 차량 정보는 보내지 않아요.",
            style = SdType.Label,
        )
        if (!voice.readsNewText && voice != VoiceStatus.CHECKING) {
            Text(
                "이 기기에는 한국어 음성 엔진이 없어 새 말을 소리로 읽을 수 없어요. 새 말을 받아도 클래스에는 나오지 않아요.",
                style = SdType.Label.copy(color = Sd.Warn),
            )
        }
        if (state.hasKey) {
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                PrimaryButton(if (state.busy) "찾는 중이에요. 몇 분 걸릴 수 있어요" else "새 말 받아오기", actions.onUpdate, Modifier.weight(2f), height = 84.dp, enabled = !state.busy)
                OutlineButton("API 키 지우기", { confirmKey = true }, Modifier.weight(1f), height = 84.dp, enabled = !state.busy)
            }
            Text("받아올 때마다 키 주인의 Claude 계정에 사용료가 나와요.", style = SdType.Small)
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = key, onValueChange = { key = it }, modifier = Modifier.weight(2f), singleLine = true,
                    placeholder = { Text("Claude API 키 (sk-ant-…)", style = SdType.Label) }, textStyle = SdType.Label.copy(color = Sd.Text),
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Sd.Accent, unfocusedBorderColor = Sd.Line, cursorColor = Sd.Accent),
                )
                PrimaryButton("키 저장", { actions.onSaveKey(key); key = "" }, Modifier.weight(1f), height = 84.dp, enabled = key.isNotBlank())
            }
            Text("Claude Console 에서 만든 키를 한 번만 넣으면 돼요. 이 기기에만 암호화해 저장해요.", style = SdType.Small)
        }
        state.message?.let { Text(it, style = SdType.Label.copy(color = if (state.error) Sd.Warn else Sd.Blue)) }

        state.words.forEach { w ->
            val playing = playingKey == "word:${w.id}"
            Row(
                Modifier.fillMaxWidth().card(Sd.Card2, 20.dp).padding(horizontal = 28.dp, vertical = 22.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(w.word, style = SdType.Item)
                    Text(w.meaning, style = SdType.Label)
                    if (w.sourceTitle.isNotBlank()) Text("출처: ${w.sourceTitle}", style = SdType.Small, maxLines = 1)
                }
                SoftButton(if (playing) "멈추기" else "듣기", { actions.onPlay(w) }, height = 76.dp, enabled = voice.readsNewText, active = playing)
                OutlineButton("빼기", { actions.onRemove(w) }, height = 76.dp)
            }
        }
        if (state.words.isNotEmpty()) Text("AI 가 쓴 설명이라 틀릴 수 있어요. 이상한 말은 빼면 다시 나오지 않아요.", style = SdType.Small)
    }

    if (confirmKey) ConfirmDialog(
        "API 키를 지울까요?", "이미 받은 말은 그대로 남아요. 새 말을 더 받으려면 키를 다시 넣어야 해요.", "지우기",
        onConfirm = { confirmKey = false; actions.onClearKey() }, onCancel = { confirmKey = false },
    )
}
