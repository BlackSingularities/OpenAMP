package com.blacksingularities.openamp.ui

import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.blacksingularities.openamp.i18n.tr

/**
 * Zmiana kolejności przeciąganiem za uchwyt. [order] – indeksy elementów źródłowej listy w kolejności na ekranie;
 * klucz wiersza to indeks źródłowy, więc podczas przeciągania wiersz pozostaje ten sam.
 */
class Reorder(val state: LazyListState, count: Int, private val header: Int) {
    val order = mutableStateListOf<Int>().apply { addAll(0 until count) }
    var dragged by mutableStateOf<Int?>(null)
        private set
    var offset by mutableFloatStateOf(0f)
        private set

    fun start(item: Int) { dragged = item; offset = 0f }

    fun drag(dy: Float) { offset += dy; settle() }

    /** Koniec przeciągania; zwraca parę (skąd, dokąd) w źródłowej liście. */
    fun stop(): Pair<Int, Int>? {
        val item = dragged ?: return null
        dragged = null
        offset = 0f
        return (item to order.indexOf(item)).takeIf { it.first != it.second }
    }

    private fun settle() {
        val item = dragged ?: return
        val visible = state.layoutInfo.visibleItemsInfo
        val me = visible.firstOrNull { it.key == item } ?: return
        val pos = order.indexOf(item)
        // Układ z poprzedniej zamiany jeszcze się nie przeliczył.
        if (me.index != pos + header) return
        val middle = me.offset + offset + me.size / 2f
        val over = visible.firstOrNull { it.key is Int && it.key != item && middle >= it.offset && middle < it.offset + it.size } ?: return
        val to = order.indexOf(over.key as Int)
        if (to < 0) return
        // Lista trzyma się pierwszego widocznego wiersza – bez tego zamiana z nim przewijałaby widok.
        val first = state.firstVisibleItemIndex
        if (me.index == first || over.index == first) state.requestScrollToItem(first, state.firstVisibleItemScrollOffset)
        order.add(to, order.removeAt(pos))
        offset += me.offset - if (to > pos) over.offset + over.size - me.size else over.offset
    }

    /** Przewijanie, gdy przeciągany wiersz jest przy krawędzi. */
    suspend fun edgeScroll(speed: Float) {
        val item = dragged ?: return
        val info = state.layoutInfo
        val me = info.visibleItemsInfo.firstOrNull { it.key == item } ?: return
        val top = me.offset + offset
        val d = when {
            top < info.viewportStartOffset -> -speed
            top + me.size > info.viewportEndOffset - info.afterContentPadding -> speed
            else -> return
        }
        offset += state.scrollBy(d)
        settle()
    }
}

/** [source] – lista, której kolejność się zmienia; po jej zmianie układ zaczyna się od nowa. [header] – liczba wierszy przed nią. */
@Composable
fun rememberReorder(state: LazyListState, source: List<Any>, header: Int = 0): Reorder {
    val r = remember(state, source, header) { Reorder(state, source.size, header) }
    LaunchedEffect(r, r.dragged) { while (r.dragged != null) withFrameNanos { }.also { r.edgeScroll(14f) } }
    return r
}

fun Modifier.reorderItem(r: Reorder, item: Int): Modifier =
    if (r.dragged != item) this else zIndex(1f).graphicsLayer { translationY = r.offset; shadowElevation = 12f; alpha = 0.95f }

@Composable
fun DragHandle(r: Reorder, item: Int, onMove: (Int, Int) -> Unit) {
    val haptic = LocalHapticFeedback.current
    val move by rememberUpdatedState(onMove)
    val label = tr("Przeciągnij, aby zmienić kolejność")
    Box(
        Modifier.size(40.dp)
            .semantics {
                contentDescription = label
                customActions = listOfNotNull(
                    if (item > 0) CustomAccessibilityAction(tr("Przesuń wyżej")) { move(item, item - 1); true } else null,
                    if (item < r.order.size - 1) CustomAccessibilityAction(tr("Przesuń niżej")) { move(item, item + 1); true } else null,
                )
            }
            .pointerInput(r, item) {
                detectDragGestures(
                    onDragStart = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); r.start(item) },
                    onDragEnd = { r.stop()?.let { (a, b) -> move(a, b) } },
                    onDragCancel = { r.stop()?.let { (a, b) -> move(a, b) } },
                ) { c, d -> c.consume(); r.drag(d.y) }
            },
        contentAlignment = Alignment.Center,
    ) { Icon(Icons.Rounded.DragHandle, null, tint = Flat.Dim, modifier = Modifier.size(20.dp)) }
}
