package dev.h82.evenrealities.example

import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.layout.LocalPinnableContainer

/**
 * An item that stays alive off screen while its page is open. A list drops other items there, and with
 * them a draft, running work, or the result of a file picker that is still open.
 */
internal fun LazyListScope.panel(content: @Composable LazyItemScope.() -> Unit) = item {
    val container = LocalPinnableContainer.current
    DisposableEffect(container) {
        val pin = container?.pin()
        onDispose { pin?.release() }
    }
    content()
}
