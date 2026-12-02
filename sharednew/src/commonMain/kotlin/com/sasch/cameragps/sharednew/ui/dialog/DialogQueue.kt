package com.sasch.cameragps.sharednew.ui.dialog

import androidx.compose.runtime.mutableStateListOf

/**
 * A FIFO queue observed by Compose. Use stable dialog keys (for example, an enum).
 * Enqueuing an existing key leaves its position unchanged. Call from the UI thread.
 */
class DialogQueue<T : Any> {
    internal class Request<T>(val dialog: T)

    private val dialogs = mutableStateListOf<Request<T>>()

    internal val activeRequest: Request<T>? get() = dialogs.firstOrNull()
    val activeDialog: T? get() = activeRequest?.dialog
    val isEmpty: Boolean get() = dialogs.isEmpty()

    operator fun contains(dialog: T): Boolean = dialogs.any { it.dialog == dialog }

    fun enqueue(dialog: T) {
        if (dialog !in this) dialogs.add(Request(dialog))
    }

    /** Removes an active or waiting dialog; removing the head reveals the next one. */
    fun remove(dialog: T) {
        dialogs.removeAll { it.dialog == dialog }
    }

    /** Cancels requests whose underlying condition is no longer valid. */
    fun removeAll(predicate: (T) -> Boolean) {
        dialogs.removeAll { predicate(it.dialog) }
    }

    /** A callback for an old dialog must not close the next dialog. */
    fun dismiss(dialog: T) {
        activeRequest?.takeIf { it.dialog == dialog }?.let(::dismiss)
    }

    /** The dismiss callback from a composition names one enqueue, even if its key returns. */
    internal fun dismiss(request: Request<T>) {
        if (activeRequest === request) dialogs.removeAt(0)
    }
}
