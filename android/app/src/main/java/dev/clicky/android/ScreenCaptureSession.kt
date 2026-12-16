package dev.clicky.android

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import kotlinx.coroutines.delay
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/** One screenshot ready to send, plus what is needed to map points back onto the real screen. */
class CapturedScreenFrame(
    val jpegBytes: ByteArray,
    val screenshotWidthInPixels: Int,
    val screenshotHeightInPixels: Int,
    val screenWidthInPixels: Int,
    val screenHeightInPixels: Int,
)

/**
 * Mirrors the whole display into a small ImageReader for as long as Clicky is
 * on, and hands out a JPEG only when the user asks something.
 *
 * Why it stays open: Android allows one VirtualDisplay per screen-sharing
 * consent, so the mirror is created once and reused for every question. Frames
 * that arrive in between are dropped immediately: nothing is kept, encoded or
 * sent unless the user is asking (the Mac app's "only sees your screen when you
 * press the hotkey" promise).
 */
class ScreenCaptureSession(
    context: Context,
    private val mediaProjection: MediaProjection,
    private val onScreenSharingStoppedBySystemOrUser: () -> Unit,
) {
    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val captureThread = HandlerThread("clicky-screen-capture").apply { start() }
    private val captureHandler = Handler(captureThread.looper)

    private val newestFrameLock = Any()
    private var newestFrameImage: Image? = null
    private var newestFrameArrivalUptimeMillis = 0L

    private var imageReader: ImageReader? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var mirroredScreenshotWidth = 0
    private var mirroredScreenshotHeight = 0

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            Log.i(LOG_TAG, "Screen sharing stopped")
            onScreenSharingStoppedBySystemOrUser()
        }
    }

    fun start() {
        // Android 14+ requires the callback before the virtual display exists.
        mediaProjection.registerCallback(projectionCallback, captureHandler)
        val (screenshotWidth, screenshotHeight) = screenshotSizeForCurrentScreen()
        val newImageReader = createImageReader(screenshotWidth, screenshotHeight)
        imageReader = newImageReader
        mirroredScreenshotWidth = screenshotWidth
        mirroredScreenshotHeight = screenshotHeight
        virtualDisplay = mediaProjection.createVirtualDisplay(
            "clicky-screen-mirror",
            screenshotWidth,
            screenshotHeight,
            screenshotDensityDpi(screenshotWidth),
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            newImageReader.surface,
            null,
            captureHandler,
        )
    }

    /**
     * Returns a frame that arrived after [notBeforeUptimeMillis] (the moment
     * Clicky hid its own bubble), so the screenshot shows the app underneath
     * and not Clicky.
     *
     * It also waits for the screen to stop changing, because a fixed delay
     * isn't enough: when a typed question is sent, the keyboard is still
     * sliding away and would end up in the screenshot. The mirror only
     * delivers frames when something on screen changes, so "no new frame for
     * [SCREEN_QUIET_MILLIS]" means the screen has settled. Animated content
     * never settles, so this gives up after [maximumWaitMillis] and uses the
     * newest frame.
     */
    suspend fun captureFrame(notBeforeUptimeMillis: Long, maximumWaitMillis: Long = 1_200): CapturedScreenFrame {
        resizeMirrorIfScreenRotated()

        val waitDeadline = SystemClock.uptimeMillis() + maximumWaitMillis
        while (SystemClock.uptimeMillis() < waitDeadline) {
            val (newestFrameIsFreshEnough, newestFrameArrival) = synchronized(newestFrameLock) {
                (newestFrameImage != null && newestFrameArrivalUptimeMillis >= notBeforeUptimeMillis) to
                    newestFrameArrivalUptimeMillis
            }
            val screenHasSettled = SystemClock.uptimeMillis() - newestFrameArrival >= SCREEN_QUIET_MILLIS
            if (newestFrameIsFreshEnough && screenHasSettled) break
            delay(16)
        }

        val screenshotBitmap = synchronized(newestFrameLock) {
            val frameImage = newestFrameImage ?: throw IllegalStateException("No screen frame yet")
            copyImageToBitmap(frameImage)
        }

        val screenBounds = windowManager.maximumWindowMetrics.bounds
        val jpegOutputStream = ByteArrayOutputStream()
        screenshotBitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, jpegOutputStream)
        val capturedScreenFrame = CapturedScreenFrame(
            jpegBytes = jpegOutputStream.toByteArray(),
            screenshotWidthInPixels = screenshotBitmap.width,
            screenshotHeightInPixels = screenshotBitmap.height,
            screenWidthInPixels = screenBounds.width(),
            screenHeightInPixels = screenBounds.height(),
        )
        screenshotBitmap.recycle()
        return capturedScreenFrame
    }

    fun stop() {
        virtualDisplay?.release()
        virtualDisplay = null
        synchronized(newestFrameLock) {
            newestFrameImage?.close()
            newestFrameImage = null
        }
        imageReader?.close()
        imageReader = null
        mediaProjection.unregisterCallback(projectionCallback)
        mediaProjection.stop()
        captureThread.quitSafely()
    }

    private fun createImageReader(screenshotWidth: Int, screenshotHeight: Int): ImageReader {
        val newImageReader = ImageReader.newInstance(screenshotWidth, screenshotHeight, PixelFormat.RGBA_8888, 3)
        newImageReader.setOnImageAvailableListener({ readerWithNewFrame ->
            // Keep only the single newest frame and free the rest right away,
            // so the mirror never stalls waiting for buffers.
            val arrivedImage = try {
                readerWithNewFrame.acquireLatestImage()
            } catch (illegalStateException: IllegalStateException) {
                null
            } ?: return@setOnImageAvailableListener
            synchronized(newestFrameLock) {
                newestFrameImage?.close()
                newestFrameImage = arrivedImage
                newestFrameArrivalUptimeMillis = SystemClock.uptimeMillis()
            }
        }, captureHandler)
        return newImageReader
    }

    /** Portrait and landscape need different mirror sizes, or the screenshot comes back letterboxed. */
    private fun resizeMirrorIfScreenRotated() {
        val (screenshotWidth, screenshotHeight) = screenshotSizeForCurrentScreen()
        if (screenshotWidth == mirroredScreenshotWidth && screenshotHeight == mirroredScreenshotHeight) return
        val currentVirtualDisplay = virtualDisplay ?: return

        val replacementImageReader = createImageReader(screenshotWidth, screenshotHeight)
        currentVirtualDisplay.surface = replacementImageReader.surface
        currentVirtualDisplay.resize(screenshotWidth, screenshotHeight, screenshotDensityDpi(screenshotWidth))
        synchronized(newestFrameLock) {
            newestFrameImage?.close()
            newestFrameImage = null
        }
        imageReader?.close()
        imageReader = replacementImageReader
        mirroredScreenshotWidth = screenshotWidth
        mirroredScreenshotHeight = screenshotHeight
    }

    /** Scales the screen down so its longest side is [SCREENSHOT_LONGEST_SIDE_PIXELS], like the Mac app's ~1280px captures. */
    private fun screenshotSizeForCurrentScreen(): Pair<Int, Int> {
        val screenBounds = windowManager.maximumWindowMetrics.bounds
        val screenLongestSide = max(screenBounds.width(), screenBounds.height())
        val downscaleFactor = minOf(1f, SCREENSHOT_LONGEST_SIDE_PIXELS.toFloat() / screenLongestSide)
        // Even sizes keep some GPU drivers happy.
        val screenshotWidth = ((screenBounds.width() * downscaleFactor).roundToInt() / 2) * 2
        val screenshotHeight = ((screenBounds.height() * downscaleFactor).roundToInt() / 2) * 2
        return screenshotWidth to screenshotHeight
    }

    private fun screenshotDensityDpi(screenshotWidth: Int): Int {
        val screenBounds = windowManager.maximumWindowMetrics.bounds
        val realDensityDpi = windowManager.currentWindowMetrics.density * 160f
        return max(1, (realDensityDpi * screenshotWidth / screenBounds.width()).roundToInt())
    }

    /** RGBA rows can be padded past the image width; copy, then crop the padding off. */
    private fun copyImageToBitmap(frameImage: Image): Bitmap {
        val imagePlane = frameImage.planes[0]
        val pixelStride = imagePlane.pixelStride
        val rowPaddedWidth = imagePlane.rowStride / pixelStride
        val paddedBitmap = Bitmap.createBitmap(rowPaddedWidth, frameImage.height, Bitmap.Config.ARGB_8888)
        val planeBuffer = imagePlane.buffer
        planeBuffer.rewind()
        paddedBitmap.copyPixelsFromBuffer(planeBuffer)
        if (rowPaddedWidth == frameImage.width) return paddedBitmap
        val croppedBitmap = Bitmap.createBitmap(paddedBitmap, 0, 0, frameImage.width, frameImage.height)
        paddedBitmap.recycle()
        return croppedBitmap
    }

    private companion object {
        const val LOG_TAG = "ClickyScreen"
        const val SCREENSHOT_LONGEST_SIDE_PIXELS = 1280
        const val JPEG_QUALITY = 80
        const val SCREEN_QUIET_MILLIS = 180L
    }
}
