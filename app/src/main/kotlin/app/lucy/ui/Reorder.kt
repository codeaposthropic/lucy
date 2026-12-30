package app.lucy.ui

import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.zIndex

/** Drag-to-reorder for a LazyColumn with stable keys. Rows swap as the dragged one passes their middle. */
class Reorder(private val list: LazyListState, private val move: () -> (Int, Int) -> Unit, private val first: Int) {
    private var held by mutableStateOf<Any?>(null)
    private var shift by mutableFloatStateOf(0f)

    fun item(key: Any): Modifier = Modifier.zIndex(if (held == key) 1f else 0f).graphicsLayer { if (held == key) { translationY = shift; alpha = 0.92f; scaleX = 1.02f; scaleY = 1.02f } }

    fun handle(key: Any): Modifier = Modifier.pointerInput(key) {
        detectVerticalDragGestures(
            onDragStart = { held = key; shift = 0f }, onDragEnd = { held = null; shift = 0f }, onDragCancel = { held = null; shift = 0f },
        ) { change, dy ->
            change.consume()
            shift += dy
            val rows = list.layoutInfo.visibleItemsInfo
            val me = rows.firstOrNull { it.key == key } ?: return@detectVerticalDragGestures
            val middle = me.offset + shift + me.size / 2f
            val over = rows.firstOrNull { it.key != key && it.index >= first && middle > it.offset && middle < it.offset + it.size } ?: return@detectVerticalDragGestures
            if (over.index > me.index && middle > over.offset + over.size / 2f || over.index < me.index && middle < over.offset + over.size / 2f) {
                move()(me.index - first, over.index - first)
                shift += me.offset - over.offset
            }
        }
    }
}

/** [first] is how many header items come before the rows. */
@Composable
fun rememberReorder(list: LazyListState, first: Int = 0, move: (Int, Int) -> Unit): Reorder {
    val latest by rememberUpdatedState(move)
    return remember(list, first) { Reorder(list, { latest }, first) }
}
