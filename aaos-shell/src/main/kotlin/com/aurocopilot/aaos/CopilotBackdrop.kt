package com.aurocopilot.aaos

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.Resources
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.util.Log
import android.view.Surface
import android.view.TextureView
import android.view.View
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.aurocopilot.domain.UxMode
import com.aurocopilot.ui.HandsFreePhase
import com.aurocopilot.ui.UiTurnPhase
import com.aurocopilot.ui.analytics.liveShowsFullView
import java.io.IOException

/**
 * ADR-156: the launch screen's background video — decoration only, and only for a parked car.
 *
 * The clip is a silent loop packaged in the APK (`res/raw/copilot_backdrop.mp4`), so nothing is
 * downloaded. It carries no information: every state it does not play in is the plain background the
 * screen always had, and a clip that cannot play leaves exactly that background.
 */
internal enum class BackdropMode { HIDDEN, PAUSED, PLAYING }

/**
 * The whole rule, pure, so the JVM tests pin every row.
 *
 * HIDDEN unless the car is observed PARKED (the [liveShowsFullView] rule every other motion follows;
 * DRIVING and UNKNOWN never show it, bench mode included), the launch card is what the screen shows, no
 * problem is being stated, no panel is open over it, and the device allows animations. PAUSED — the
 * current frame stays — while the app listens, thinks or speaks: the decoder must not compete with
 * the on-device models.
 */
internal fun backdropMode(
    drivingMode: UxMode,
    launchCardShown: Boolean,
    problemStated: Boolean,
    panelOpen: Boolean,
    turnPhase: UiTurnPhase,
    handsFreePhase: HandsFreePhase?,
    animationsEnabled: Boolean,
    aspect: Float,
): BackdropMode = when {
    !liveShowsFullView(drivingMode) -> BackdropMode.HIDDEN
    !launchCardShown || problemStated || panelOpen -> BackdropMode.HIDDEN
    !animationsEnabled -> BackdropMode.HIDDEN
    !(aspect <= BACKDROP_MAX_ASPECT) -> BackdropMode.HIDDEN
    turnPhase == UiTurnPhase.IN_FLIGHT || handsFreePhase != null -> BackdropMode.PAUSED
    else -> BackdropMode.PLAYING
}

/**
 * Wider than this, the bottom-anchored crop would lift the glow up behind the status pills. In practice
 * that is a window the on-screen keyboard has shortened.
 */
internal const val BACKDROP_MAX_ASPECT: Float = 2.2f

/**
 * How much of the plain background covers the clip. Measured on the shipped clip: the quietest bare text
 * (`outline`) keeps at least 4.5:1 above the glow and below the horizon. The glow itself does not, so
 * bare text that can land there gets a plate (see the mic status line in [AuroCopilotScreen]).
 */
internal const val BACKDROP_SCRIM_ALPHA: Float = 0.55f

/**
 * How solid the launch card stays while a frame is really showing. On the measured AAOS pane (893x554 dp)
 * the card covers nearly all of the glow, so an opaque card would hide the clip it sits on. The suggestion
 * chips stay opaque, and the card's own words keep 4.5:1 over the clip's brightest pixel.
 */
internal const val BACKDROP_CARD_ALPHA: Float = 0.65f

internal const val BACKDROP_TEST_TAG = "copilot-backdrop"

private const val BACKDROP_FADE_MS: Int = 600

/**
 * The cover starts opaque and thins only once a frame is really on the surface ([frameShown], held by the
 * caller because the launch card follows it too), so a slow or failed start is never a black rectangle or
 * a half-drawn picture.
 */
@Composable
internal fun CopilotBackdrop(
    mode: BackdropMode,
    frameShown: Boolean,
    onFrameShown: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (mode == BackdropMode.HIDDEN) return
    val report by rememberUpdatedState(onFrameShown)
    val cover by animateFloatAsState(
        targetValue = if (frameShown) BACKDROP_SCRIM_ALPHA else 1f,
        animationSpec = tween(BACKDROP_FADE_MS),
    )
    val background = MaterialTheme.colorScheme.background
    Box(modifier.fillMaxSize().testTag(BACKDROP_TEST_TAG)) {
        AndroidView(
            factory = { context -> BackdropVideoView(context).also { it.onFrameShown = { shown -> report(shown) } } },
            modifier = Modifier.fillMaxSize(),
            update = { view -> view.playing = mode == BackdropMode.PLAYING },
            onRelease = { view -> view.release() },
        )
        Box(Modifier.fillMaxSize().background(background.copy(alpha = cover)))
    }
}

/** A dark plate a little wider than the text it sits behind; drawn only, so it changes no measurement. */
internal fun Modifier.backdropPlate(color: Color): Modifier = drawBehind {
    val outX = 8.dp.toPx()
    val outY = 2.dp.toPx()
    drawRoundRect(
        color = color,
        topLeft = Offset(-outX, -outY),
        size = Size(size.width + outX * 2, size.height + outY * 2),
        cornerRadius = CornerRadius(8.dp.toPx()),
    )
}

/** The device's "remove animations" setting switches the clip off too. */
internal fun deviceAnimationsEnabled(): Boolean = ValueAnimator.areAnimatorsEnabled()

/**
 * The scale that turns TextureView's stretch-to-fill into a centre-crop: (x, y), each at least 1.
 * An unknown size gives (1, 1).
 */
internal fun backdropCropScale(viewWidth: Int, viewHeight: Int, videoWidth: Int, videoHeight: Int): Pair<Float, Float> {
    if (viewWidth <= 0 || viewHeight <= 0 || videoWidth <= 0 || videoHeight <= 0) return 1f to 1f
    val view = viewWidth.toFloat() / viewHeight
    val video = videoWidth.toFloat() / videoHeight
    return if (video > view) (video / view) to 1f else 1f to (view / video)
}

/**
 * A silent looping clip on the platform's own [MediaPlayer] (no player library). It holds a decoder only
 * while its surface exists, plays only while [playing] AND the window is visible, and any failure
 * releases the player and reports "no frame" — it never reaches the driver as an error, because nothing
 * the driver needs has been lost.
 */
internal class BackdropVideoView(context: Context) : TextureView(context), TextureView.SurfaceTextureListener {

    /** True once a frame is on the surface, false once the player is gone. */
    var onFrameShown: (Boolean) -> Unit = {}

    private var player: MediaPlayer? = null
    private var surface: Surface? = null
    private var prepared = false
    private var windowShown = false
    private var frameReported = false

    var playing: Boolean = false
        set(value) {
            field = value
            applyPlayback()
        }

    init {
        surfaceTextureListener = this
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) = open(texture)

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = applyCrop()

    // Not the "a frame arrived" signal: a resize or a visibility change calls this with no new frame.
    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        release()
        return true
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        windowShown = visibility == View.VISIBLE
        applyPlayback()
    }

    fun release() {
        prepared = false
        player?.release()
        player = null
        surface?.release()
        surface = null
        if (frameReported) {
            frameReported = false
            onFrameShown(false)
        }
    }

    private fun open(texture: SurfaceTexture) {
        release()
        val next = MediaPlayer()
        player = next
        try {
            resources.openRawResourceFd(R.raw.copilot_backdrop).use { clip ->
                next.setDataSource(clip.fileDescriptor, clip.startOffset, clip.length)
            }
            surface = Surface(texture).also(next::setSurface)
            next.isLooping = true
            next.setOnPreparedListener {
                prepared = true
                applyCrop()
                applyPlayback()
            }
            next.setOnInfoListener { _, what, _ ->
                if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START && player === next && !frameReported) {
                    frameReported = true
                    onFrameShown(true)
                }
                false
            }
            next.setOnErrorListener { _, what, extra ->
                fail("player error $what/$extra")
                true
            }
            next.prepareAsync()
        } catch (e: IOException) {
            fail(e.javaClass.simpleName)
        } catch (e: IllegalStateException) {
            fail(e.javaClass.simpleName)
        } catch (e: IllegalArgumentException) {
            fail(e.javaClass.simpleName)
        } catch (e: Resources.NotFoundException) {
            fail(e.javaClass.simpleName)
        }
    }

    private fun fail(reason: String) {
        Log.w(TAG, "background clip not shown: $reason")
        release()
    }

    private fun applyPlayback() {
        val current = player ?: return
        if (!prepared) return
        val shouldPlay = playing && windowShown
        try {
            if (shouldPlay && !current.isPlaying) current.start()
            if (!shouldPlay && current.isPlaying) current.pause()
        } catch (e: IllegalStateException) {
            fail(e.javaClass.simpleName)
        }
    }

    /** Centred across, anchored to the bottom, so the horizon stays under the input row. */
    private fun applyCrop() {
        val current = player ?: return
        if (!prepared) return
        val (x, y) = backdropCropScale(width, height, current.videoWidth, current.videoHeight)
        setTransform(Matrix().apply { setScale(x, y, width / 2f, height.toFloat()) })
        invalidate()
    }

    private companion object {
        const val TAG = "CopilotBackdrop"
    }
}
