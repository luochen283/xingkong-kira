package dev.planetarium.sky.plugin.vocab.ui

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.planetarium.sky.plugin.vocab.data.ImageRefs
import dev.planetarium.sky.plugin.vocab.data.Note
import dev.planetarium.sky.pluginapi.AssetImage

/** 卡面 / 编辑页共用：词条图片（`image_ref` 里的 MediaRef JSON）；没有或解析失败时什么都不画。 */
@Composable
internal fun NoteImage(note: Note, pluginId: String, size: Dp = 160.dp) {
    val ref = ImageRefs.decode(note.imageRef, pluginId) ?: return
    AssetImage(ref = ref, contentDescription = note.word, modifier = Modifier.size(size))
}
