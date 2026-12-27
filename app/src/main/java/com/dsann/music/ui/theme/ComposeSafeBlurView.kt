package com.dsann.music.ui.theme

import android.content.Context
import android.view.ViewGroup
import eightbitlab.com.blurview.BlurView

/**
 * BlurView snapshots its root ViewGroup to a bitmap. Its stock onSizeChanged()
 * immediately calls updateBlurViewSize(), which initializes the blur controller
 * and draws that root while AndroidView/Compose may still be measuring it.
 *
 * That can re-enter Compose's measure/layout pass and crash with
 * "performMeasureAndLayout called during measure layout". Defer controller
 * initialization and size updates to a normal View.post callback, after the
 * current ViewRoot traversal has finished.
 */
internal class ComposeSafeBlurView(context: Context) : BlurView(context) {

    private data class SizeChange(
        val width: Int,
        val height: Int,
        val oldWidth: Int,
        val oldHeight: Int
    )

    private var backdropRoot: ViewGroup? = null
    private var requestedBlurRadius = 24f
    private var requestedOverlayColor = android.graphics.Color.TRANSPARENT

    private var configured = false
    private var configurationPosted = false
    private var sizeDispatchPosted = false
    private var pendingSizeChange: SizeChange? = null

    /**
     * Called by Compose from AndroidView factory/update. It only stores values
     * synchronously; setupWith() is deliberately performed after layout.
     */
    fun configureBackdrop(
        rootView: ViewGroup,
        blurRadius: Float,
        overlayColor: Int
    ) {
        backdropRoot = rootView
        requestedBlurRadius = blurRadius
        requestedOverlayColor = overlayColor

        if (configured) {
            setBlurRadius(requestedBlurRadius)
            setOverlayColor(requestedOverlayColor)
        } else {
            scheduleConfiguration()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!configured) scheduleConfiguration()
    }

    override fun onSizeChanged(
        w: Int,
        h: Int,
        oldw: Int,
        oldh: Int
    ) {
        if (!configured) {
            // The default NoOpController is safe here. The real controller will
            // be installed from a posted callback after this layout has ended.
            super.onSizeChanged(w, h, oldw, oldh)
            scheduleConfiguration()
            return
        }

        // Do not let BlurView initialize/draw the Compose root inside setFrame()
        // or onSizeChanged(). Coalesce intermediate sizes during animations.
        pendingSizeChange = SizeChange(w, h, oldw, oldh)
        if (sizeDispatchPosted) return

        sizeDispatchPosted = true
        post {
            sizeDispatchPosted = false
            val change = pendingSizeChange ?: return@post
            pendingSizeChange = null
            dispatchBlurViewSizeChange(change)
        }
    }

    private fun scheduleConfiguration() {
        if (configured || configurationPosted) return
        configurationPosted = true
        post {
            configurationPosted = false
            if (configured) return@post

            val root = backdropRoot ?: return@post
            // Wait until AndroidView has a real on-screen size. onAttachedToWindow
            // and every pre-configuration size change retry this after traversal.
            if (!isAttachedToWindow || width <= 0 || height <= 0) return@post

            // Mark the view as deferred before setupWith(): its initial root
            // snapshot can itself trigger Compose work and a size callback.
            configured = true
            try {
                setupWith(root)
                    .setBlurRadius(requestedBlurRadius)
                    .setOverlayColor(requestedOverlayColor)
            } catch (error: Throwable) {
                configured = false
                throw error
            }
        }
    }

    private fun dispatchBlurViewSizeChange(change: SizeChange) {
        // This method runs from View.post, outside the active measure/layout pass.
        super.onSizeChanged(
            change.width,
            change.height,
            change.oldWidth,
            change.oldHeight
        )
    }
}
