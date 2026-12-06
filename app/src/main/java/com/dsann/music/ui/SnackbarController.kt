package com.dsann.music.ui

import com.dsann.music.ui.theme.SnackbarDuration
import com.dsann.music.ui.theme.SnackbarVisuals
import androidx.compose.ui.graphics.vector.ImageVector
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow

data class SnackbarEvent(
    val message: String,
    val duration: SnackbarDuration = SnackbarDuration.Short,
    val iconResId: Int? = null,
    val iconVector: ImageVector? = null,
    val actionLabel: String? = null,
    val action: Runnable? = null
)

class CustomSnackbarVisuals(
    override val message: String,
    override val actionLabel: String? = null,
    override val withDismissAction: Boolean = false,
    override val duration: SnackbarDuration = SnackbarDuration.Short,
    val iconResId: Int? = null,
    val iconVector: ImageVector? = null,
    val onAction: Runnable? = null
) : SnackbarVisuals

object SnackbarController {
    private val _events = Channel<SnackbarEvent>(Channel.CONFLATED)
    val events = _events.receiveAsFlow()

    fun sendEvent(event: SnackbarEvent) {
        _events.trySend(event)
    }

    fun showMessageWithAction(message: String, actionLabel: String, action: Runnable) {
        sendEvent(
            SnackbarEvent(
                message = message,
                actionLabel = actionLabel,
                action = action
            )
        )
    }

    @kotlin.jvm.JvmOverloads
    fun showMessage(
        message: String,
        iconResId: Int? = null,
        iconVector: ImageVector? = null
    ) {
        sendEvent(
            SnackbarEvent(
                message = message,
                duration = SnackbarDuration.Short,
                iconResId = iconResId,
                iconVector = iconVector
            )
        )
    }
}
