package io.github.alexeygrigorev.openscan.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.alexeygrigorev.openscan.data.DocumentsRepository
import io.github.alexeygrigorev.openscan.data.SettingsRepository
import io.github.alexeygrigorev.openscan.scan.CaptureRefine
import io.github.alexeygrigorev.openscan.scan.Images
import io.github.alexeygrigorev.openscan.scan.QuadPlausibility
import io.github.alexeygrigorev.openscan.scan.ScanPipeline
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.CoroutineContext
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * One page of an in-progress batch capture: the full camera frame on disk
 * (cache dir) plus the document quad detected on it, in frame coordinates
 * (TL, TR, BR, BL). [quad] is null when detection failed — the page still
 * ships as the raw frame and the user corrects it in the review editor.
 * [autoQuad] is the detector's original answer and never changes after
 * capture; [refinedQuad] is the post-capture refinement (item 8b, null when
 * refinement found nothing better); [quad] is the working copy the review
 * editor modifies. Together they become the training/eval triple stored on
 * the saved page (items 5+8). [needsCheck] marks refinement-flagged pages so
 * the review grid can highlight "check corners"; any manual edit clears it.
 * [userEdited] records a manual Done / full-frame choice so the saved
 * user-corners stay null when the user never touched the quad.
 * [version] bumps on every quad/rotation edit so preview thumbnails can
 * invalidate their cache.
 */
data class CapturedPage(
    val id: Long,
    val file: File,
    val frameWidth: Int,
    val frameHeight: Int,
    val quad: FloatArray?,
    val autoQuad: FloatArray? = quad,
    val refinedQuad: FloatArray? = null,
    val needsCheck: Boolean = false,
    val userEdited: Boolean = false,
    val rotation: Int = 0,
    val version: Int = 0,
    /** Shot in SCREEN mode: corners come from [ScreenDetector], not the paper detector. */
    val screen: Boolean = false,
) {
    override fun equals(other: Any?) =
        other is CapturedPage && other.id == id && other.version == version

    override fun hashCode() = (id * 31 + version).toInt()
}

/** Latest viewfinder detection, used for the overlay and the stability UI. */
data class FrameDetection(
    val quad: FloatArray?,
    val frameWidth: Int,
    val frameHeight: Int,
    val stable: Boolean,
)

/**
 * State machine behind the foss batch capture (src/foss CaptureRoute):
 * the camera streams analysis frames in via [onAnalysisFrame], pages are
 * captured automatically once the detector holds a stable document quad
 * (manual shutter always available), and the user keeps flipping pages until
 * Stop. Stop moves to the review phase, where every page can be corrected —
 * drag the quad corners, re-detect, rotate, delete — before [save] warps
 * the survivors through their final quads into a document.
 */
class BatchScanViewModel(
    private val appendTo: Long?,
    private val repository: DocumentsRepository,
    private val settings: SettingsRepository,
    context: Context,
) : ViewModel() {

    enum class Phase { CAPTURE, REVIEW }

    val phase = MutableStateFlow(Phase.CAPTURE)
    val pages = MutableStateFlow<List<CapturedPage>>(emptyList())
    val pageCount = MutableStateFlow(0)
    val savingCapture = MutableStateFlow(false)
    val detection = MutableStateFlow<FrameDetection?>(null)

    /**
     * How far the phone is turned, clockwise, snapped to 0/90/180/270 (from
     * the orientation sensor). Stills are turned upright by this, so a slide
     * shot with the phone sideways is saved the right way up even when the
     * screen's auto-rotate is off.
     */
    @Volatile
    var deviceRotation: Int = 0

    /** NyxScan capture mode: false = paper (DOC), true = slide / TV / monitor (SCREEN). */
    val screenMode = MutableStateFlow(false)

    /**
     * SCREEN mode works like CamScanner: shoot first, then this page id is
     * shown already found, straightened and enhanced, before you keep it.
     * Null while the camera is showing.
     */
    val screenResult = MutableStateFlow<Long?>(null)

    /** True while the full photo is being searched for the screen. */
    val screenWorking = MutableStateFlow(false)

    fun setScreenMode(on: Boolean) {
        if (screenMode.value == on) return
        screenMode.value = on
        lastQuad = null
        stableCount = 0
        lostSinceLastCapture = true
    }

    private fun detectFor(bitmap: Bitmap, screen: Boolean): FloatArray? =
        runCatching {
            if (screen) io.github.alexeygrigorev.openscan.scan.ScreenDetector.detect(bitmap)
            else ScanPipeline.detectQuad(bitmap)
        }.getOrNull()

    /** Bumped once per captured page: the UI flashes and buzzes on change. */
    val snapTick = MutableStateFlow(0)

    val busy = MutableStateFlow(false)
    val error = MutableStateFlow<String?>(null)

    /** (page index, total) while saving; null when idle. */
    val saveProgress = MutableStateFlow<Pair<Int, Int>?>(null)

    fun dismissError() {
        error.value = null
    }

    /** Set by the UI: fires the camera's ImageCapture use case. */
    var captureShutter: (() -> Unit)? = null

    /** The Settings auto-capture toggle (item 9) for the hint/status UI. */
    val autoCaptureEnabled: Flow<Boolean> = settings.autoCaptureEnabled

    private val batchDir: File = File(context.cacheDir, "batch-capture").apply { mkdirs() }
    private var nextId = 1L
    private var refinementJob: Job? = null
    private val pendingRefinement = mutableSetOf<Long>()

    // --- capture trigger state (detect thread + main) ---

    private val detectExecutor = Executors.newSingleThreadExecutor()
    private val detectContext: CoroutineContext = detectExecutor.asCoroutineDispatcher()

    private val analyzing = AtomicBoolean(false)
    private val capturing = AtomicBoolean(false)
    private var lastAnalysisAt = 0L
    private var lastQuad: FloatArray? = null
    private var lastQuadFrame: Pair<Int, Int>? = null
    private var stableCount = 0
    private var lostSinceLastCapture = true
    private var lastCaptureAt = 0L
    private var lastCapturedQuad: FloatArray? = null
    private var lastCapturedFrame: Pair<Int, Int>? = null

    private val thumbCache = LruCache<Pair<Long, Int>, ImageBitmap>(64)

    // Cheap gate the analyzer consults before decoding a frame at all.
    fun wantsFrame(nowElapsed: Long = SystemClock.elapsedRealtime()): Boolean =
        phase.value == Phase.CAPTURE && !capturing.get() &&
            nowElapsed - lastAnalysisAt >= ANALYSIS_INTERVAL_MS

    /**
     * Upright analysis frame from the camera. Runs detection on the detect
     * thread; when the same quad has held long enough since the last capture,
     * fires the shutter again — the user just keeps flipping pages.
     */
    fun onAnalysisFrame(bitmap: Bitmap, nowElapsed: Long = SystemClock.elapsedRealtime()) {
        lastAnalysisAt = nowElapsed
        if (!analyzing.compareAndSet(false, true)) {
            bitmap.recycle()
            return
        }
        viewModelScope.launch(detectContext) {
            try {
                // SCREEN mode finds the screen on the full photo after the
                // shot (sharper, sees the whole frame), not live.
                val quad = if (screenMode.value) null else detectFor(bitmap, false)
                val stable = quad != null && isStable(quad, lastQuad, bitmap.width, bitmap.height)
                lastQuad = quad
                lastQuadFrame = bitmap.width to bitmap.height
                if (quad == null) lostSinceLastCapture = true
                stableCount = if (stable) stableCount + 1 else 0
                val stableEnough = stableCount >= STABLE_FRAMES
                detection.value = FrameDetection(quad, bitmap.width, bitmap.height, stableEnough)
                val cooldownOver = nowElapsed - lastCaptureAt >= CAPTURE_COOLDOWN_MS
                val sceneChanged = lostSinceLastCapture ||
                    movedEnough(
                        quad, lastQuadFrame,
                        lastCapturedQuad, lastCapturedFrame,
                    )
                // Auto-capture (item 9) fires only while the Settings toggle
                // is on; otherwise the outline stays a hint and the shutter
                // is the only trigger. The toggle read is DataStore-cached.
                val autoOn = runCatching { settings.autoCaptureEnabled.first() }
                    .getOrDefault(false)
                if (autoOn && !screenMode.value && stableEnough && cooldownOver && sceneChanged &&
                    pages.value.size < AUTO_CAPTURE_MAX_PAGES
                ) {
                    withContext(Dispatchers.Main.immediate) { requestCapture() }
                }
            } finally {
                bitmap.recycle()
                analyzing.set(false)
            }
        }
    }

    /** Manual shutter or auto trigger: one full-res still through the pipeline. */
    fun requestCapture() {
        if (phase.value != Phase.CAPTURE || busy.value) return
        if (!capturing.compareAndSet(false, true)) return
        if (pages.value.size >= HARD_MAX_PAGES) {
            capturing.set(false)
            error.value = "Page limit reached (${HARD_MAX_PAGES}). Finish the batch to continue."
            return
        }
        lastCaptureAt = SystemClock.elapsedRealtime()
        val shoot = captureShutter
        if (shoot == null) {
            capturing.set(false)
            return
        }
        savingCapture.value = true
        try {
            shoot()
        } catch (e: Exception) {
            onCaptureFailed(e)
        }
    }

    /** Signals the exposure before conversion or disk work. */
    fun onExposure() {
        snapTick.update { it + 1 }
    }

    /** Commits the still first. Full-resolution detection starts in review. */
    fun onStillCaptured(stillFull: Bitmap) {
        viewModelScope.launch {
            val id = nextId++
            // Take one coherent snapshot from the analysis result.
            val liveDetection = detection.value
            val shotOnScreen = screenMode.value
            val turn = deviceRotation
            try {
                val page = withContext(Dispatchers.IO) {
                    val portrait = downscaleMax(stillFull, SAVE_MAX_DIM)
                    val portraitQuad = liveDetection?.let {
                        scaleQuad(it.quad, it.frameWidth to it.frameHeight, portrait.width, portrait.height)
                    }
                    val pw = portrait.width
                    val ph = portrait.height
                    val still = rotateClockwise(portrait, turn)
                    try {
                        val live = rotateQuadClockwise(portraitQuad, pw, ph, turn)
                        val file = File(batchDir, "page-${id}.jpg")
                        Images.saveJpeg(still, file)
                        CapturedPage(
                            id = id,
                            file = file,
                            frameWidth = still.width,
                            frameHeight = still.height,
                            quad = live,
                            needsCheck = true,
                            screen = shotOnScreen,
                        )
                    } finally {
                        still.recycle()
                    }
                }
                pendingRefinement += id
                pages.value += page
                pageCount.value = pages.value.size
                lastCapturedQuad = page.quad
                lastCapturedFrame = page.frameWidth to page.frameHeight
                lostSinceLastCapture = false
                if (page.screen) findScreenOn(page)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error.value = e.message ?: "Could not save the page"
            } finally {
                savingCapture.value = false
                capturing.set(false)
            }
        }
    }

    /** Full-photo screen search for a SCREEN-mode shot, then the result panel. */
    private suspend fun findScreenOn(page: CapturedPage) {
        screenWorking.value = true
        screenResult.value = page.id
        pendingRefinement -= page.id
        try {
            val quad = withContext(Dispatchers.Default) {
                val decoded = Images.decodeScaled(page.file, AUTODETECT_MAX_DIM) ?: return@withContext null
                try {
                    detectFor(decoded, true)
                        ?.let { scaleQuad(it, decoded.width to decoded.height, page.frameWidth, page.frameHeight) }
                } finally {
                    decoded.recycle()
                }
            }
            editPage(page.id) {
                it.copy(quad = quad ?: it.quad, autoQuad = quad ?: it.autoQuad, refinedQuad = quad, needsCheck = quad == null)
            }
        } finally {
            screenWorking.value = false
        }
    }

    /** Big enhanced preview for the SCREEN result panel. */
    suspend fun screenPreview(page: CapturedPage): ImageBitmap? = withContext(Dispatchers.IO) {
        val rendered = renderPage(page, EDITOR_MAX_DIM) ?: return@withContext null
        val enhanced = io.github.alexeygrigorev.openscan.scan.ScanFilters
            .apply(rendered, io.github.alexeygrigorev.openscan.scan.ScanFilter.SCREEN)
        if (enhanced != null && enhanced !== rendered) rendered.recycle()
        (enhanced ?: rendered).asImageBitmap()
    }

    /** Keep the shot and go back to the camera for the next slide. */
    fun keepScreenResult() {
        screenResult.value = null
    }

    /** Throw the shot away and go back to the camera. */
    fun retakeScreenResult() {
        screenResult.value?.let { deletePage(it) }
        screenResult.value = null
    }

    private fun rotateClockwise(bitmap: Bitmap, degrees: Int): Bitmap {
        if (degrees % 360 == 0) return bitmap
        val m = android.graphics.Matrix().apply { postRotate(degrees.toFloat()) }
        val out = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, m, true)
        if (out !== bitmap) bitmap.recycle()
        return out
    }

    private fun downscaleMax(bitmap: Bitmap, maxDim: Int): Bitmap {
        val longest = max(bitmap.width, bitmap.height)
        if (longest <= maxDim) return bitmap
        val scale = maxDim.toFloat() / longest
        val scaled = Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * scale).roundToInt().coerceAtLeast(1),
            (bitmap.height * scale).roundToInt().coerceAtLeast(1),
            true,
        )
        if (scaled !== bitmap) bitmap.recycle()
        return scaled
    }

    fun onCaptureFailed(t: Throwable) {
        error.value = t.message ?: "Capture failed"
        savingCapture.value = false
        capturing.set(false)
    }

    // --- phase + review edits ---

    fun stop() {
        if (pages.value.isEmpty() || capturing.get()) return
        phase.value = Phase.REVIEW
        if (refinementJob?.isActive == true) return
        refinementJob = viewModelScope.launch {
            for (page in pages.value.filter { it.id in pendingRefinement }) {
                if (phase.value != Phase.REVIEW) break
                val result = withContext(Dispatchers.Default) {
                    val bitmap = Images.decodeScaled(page.file, SAVE_MAX_DIM) ?: return@withContext null
                    try {
                        if (page.screen) {
                            // Screens: re-run the screen finder on the full still.
                            detectFor(bitmap, true)?.let { q ->
                                val scaled = scaleQuad(q, bitmap.width to bitmap.height, page.frameWidth, page.frameHeight)
                                CaptureRefine.Result(quad = scaled, initial = page.autoQuad, refined = scaled, needsCheck = false)
                            }
                        } else {
                            runCatching { CaptureRefine.refine(bitmap, page.autoQuad) }.getOrNull()
                        }
                    } finally {
                        bitmap.recycle()
                    }
                }
                val stillPending = pendingRefinement.remove(page.id)
                if (stillPending && result != null && pages.value.any { it.id == page.id && !it.userEdited && it.quad === page.quad }) {
                    editPage(page.id) {
                        it.copy(
                            quad = result.quad ?: it.quad,
                            refinedQuad = result.refined,
                            needsCheck = result.needsCheck,
                        )
                    }
                }
            }
        }
    }

    fun resumeCapture() {
        refinementJob?.cancel()
        refinementJob = null
        phase.value = Phase.CAPTURE
        lostSinceLastCapture = true
    }

    fun deletePage(id: Long) {
        val page = pages.value.firstOrNull { it.id == id } ?: return
        pendingRefinement -= id
        page.file.delete()
        pages.value = pages.value.filterNot { it.id == id }
        pageCount.value = pages.value.size
    }

    fun rotatePage(id: Long) = editPage(id) { it.copy(rotation = (it.rotation + 1) % 4) }

    /** Manual corner correction: the user takes responsibility (clears the flag). */
    fun setQuad(id: Long, quad: FloatArray) =
        editPage(id) { it.copy(quad = quad, needsCheck = false, userEdited = true) }

    fun clearQuad(id: Long) =
        editPage(id) { it.copy(quad = null, needsCheck = false, userEdited = true) }

    /** Re-runs the detector on the stored frame (review editor's Auto button). */
    fun autoDetect(id: Long) {
        val page = pages.value.firstOrNull { it.id == id } ?: return
        pendingRefinement -= id
        viewModelScope.launch {
            val quad = withContext(Dispatchers.Default) {
                val decoded = Images.decodeScaled(page.file, AUTODETECT_MAX_DIM)
                    ?: return@withContext null
                try {
                    detectFor(decoded, page.screen)
                        ?.let { scaleQuad(it, decoded.width to decoded.height, page.frameWidth, page.frameHeight) }
                } finally {
                    decoded.recycle()
                }
            }
            if (quad != null && pages.value.any { it.id == id && it.version == page.version }) {
                val flagged = !QuadPlausibility.check(quad, page.frameWidth, page.frameHeight).plausible
                editPage(id) { it.copy(quad = quad, refinedQuad = quad, needsCheck = flagged, userEdited = false) }
            }
        }
    }

    private fun editPage(id: Long, edit: (CapturedPage) -> CapturedPage) {
        pages.value = pages.value.map {
            if (it.id == id) edit(it).let { p -> p.copy(version = p.version + 1) } else it
        }
    }

    // --- previews ---

    /** Warped (and rotated) page preview for the review grid, cached by page version. */
    suspend fun thumbnail(page: CapturedPage): ImageBitmap? {
        val key = page.id to page.version
        thumbCache.get(key)?.let { return it }
        return withContext(Dispatchers.IO) {
            // The review shows the same enhancement the export will embed.
            val filter = if (page.screen) {
                io.github.alexeygrigorev.openscan.scan.ScanFilter.SCREEN
            } else {
                io.github.alexeygrigorev.openscan.scan.ScanFilter.fromId(
                    runCatching { settings.filterDefault.first() }.getOrNull()
                )
            }
            val rendered = renderPage(page, THUMB_MAX_DIM) ?: return@withContext null
            val enhanced = if (filter == io.github.alexeygrigorev.openscan.scan.ScanFilter.ORIGINAL) {
                rendered
            } else {
                io.github.alexeygrigorev.openscan.scan.ScanFilters.apply(rendered, filter)
                    ?.also { rendered.recycle() } ?: rendered
            }
            enhanced.asImageBitmap().also { thumbCache.put(key, it) }
        }
    }

    /** Full-frame bitmap for the review editor, downscaled to [maxDim]. */
    suspend fun editorFrame(page: CapturedPage, maxDim: Int = EDITOR_MAX_DIM): Bitmap? =
        withContext(Dispatchers.IO) { Images.decodeScaled(page.file, maxDim) }

    // --- save ---

    /** Warps every kept page through its final quad into the document. */
    fun save(onDone: (documentId: Long, added: Int, failed: Int) -> Unit) {
        if (busy.value) return
        busy.value = true
        error.value = null
        viewModelScope.launch {
            try {
                // The target may have been deleted while capturing; fall back
                // to a fresh document rather than orphan the pages.
                val documentId = appendTo
                    ?.takeIf { repository.getDocument(it) != null }
                    ?: repository.createDocument()
                refinementJob?.join()
                val list = pages.value
                var failed = 0
                // Read once: the original frames move into permanent storage
                // (keyed by page id) unless the user opted out of keeping them.
                val keepOriginals = runCatching { settings.keepOriginalsEnabled.first() }
                    .getOrDefault(true)
                list.forEachIndexed { index, page ->
                    saveProgress.value = index to list.size
                    try {
                        val source = Images.decodeScaled(page.file, SAVE_MAX_DIM)
                            ?: throw IllegalStateException("cannot decode ${page.file.name}")
                        val rendered = renderPageInto(source, page)
                        val entity = repository.importPageBitmap(
                            documentId,
                            rendered,
                            detected = true,
                            original = if (keepOriginals) page.file else null,
                            // Training/eval triple in still-frame coordinates:
                            // the live answer, the refined answer, and the
                            // user's correction (null when untouched, so
                            // before/after stays the detector's own delta).
                            autoCorners = page.autoQuad,
                            refinedCorners = page.refinedQuad,
                            userCorners = if (page.userEdited) page.quad else null,
                            imageWidth = page.frameWidth,
                            imageHeight = page.frameHeight,
                        )
                        if (page.screen) {
                            // Shot in SCREEN mode: the slide look, whatever the default.
                            runCatching {
                                repository.setPageFilter(entity.id, io.github.alexeygrigorev.openscan.scan.ScanFilter.SCREEN.id)
                            }
                        }
                        rendered.recycle()
                        if (rendered !== source) source.recycle()
                    } catch (_: Throwable) {
                        failed++
                    }
                }
                busy.value = false
                saveProgress.value = null
                batchDir.deleteRecursively()
                onDone(documentId, list.size - failed, failed)
            } catch (t: Throwable) {
                busy.value = false
                saveProgress.value = null
                error.value = t.message ?: "Could not create the document"
            }
        }
    }

    fun discard() {
        batchDir.deleteRecursively()
    }

    /** Warped/rotated page at [maxDim]; the raw frame when no quad is set. */
    private suspend fun renderPage(page: CapturedPage, maxDim: Int): Bitmap? =
        withContext(Dispatchers.IO) {
            val source = Images.decodeScaled(page.file, maxDim) ?: return@withContext null
            renderPageInto(source, page)
        }

    private fun renderPageInto(source: Bitmap, page: CapturedPage): Bitmap {
        val warped = page.quad
            ?.let { scaleQuad(it, page.frameWidth to page.frameHeight, source.width, source.height) }
            ?.let { runCatching { ScanPipeline.crop(source, it) }.getOrNull() }
            ?: source
        if (page.rotation == 0) return warped
        val matrix = Matrix().apply { postRotate(90f * page.rotation) }
        val rotated = Bitmap.createBitmap(warped, 0, 0, warped.width, warped.height, matrix, true)
        if (rotated !== warped && warped !== source) warped.recycle()
        return rotated
    }

    override fun onCleared() {
        // Files live in cacheDir; after save() the dir is already gone and
        // this is a no-op. Abandoned batches are wiped here.
        batchDir.deleteRecursively()
        detectExecutor.shutdown()
    }

    // --- quad geometry helpers ---

    /** Same quad (cornerwise) across consecutive frames, within [STABLE_DELTA]. */
    private fun isStable(q: FloatArray?, last: FloatArray?, w: Int, h: Int): Boolean {
        if (q == null || last == null) return false
        val norm = hypot(w.toDouble(), h.toDouble())
        for (i in 0 until 4) {
            val dx = (q[i * 2] - last[i * 2]).toDouble()
            val dy = (q[i * 2 + 1] - last[i * 2 + 1]).toDouble()
            if (hypot(dx, dy) / norm > STABLE_DELTA) return false
        }
        return areaFrac(q, w, h) >= MIN_AREA_FRAC
    }

    /**
     * A new page placement: the quad visibly moved, or detection dropped out
     * in between (the hand turning the page). Small jitter alone does not
     * re-arm, so a page left under the camera is not captured twice.
     */
    private fun movedEnough(
        q: FloatArray?,
        qFrame: Pair<Int, Int>?,
        prev: FloatArray?,
        prevFrame: Pair<Int, Int>?,
    ): Boolean {
        if (q == null || qFrame == null || prev == null || prevFrame == null) return true
        val norm = hypot(qFrame.first.toDouble(), qFrame.second.toDouble())
        var maxDelta = 0.0
        for (i in 0 until 4) {
            val dx = q[i * 2].toDouble() / qFrame.first - prev[i * 2].toDouble() / prevFrame.first
            val dy = q[i * 2 + 1].toDouble() / qFrame.second - prev[i * 2 + 1].toDouble() / prevFrame.second
            maxDelta = max(maxDelta, hypot(dx, dy))
        }
        return maxDelta / norm > RESNAP_DELTA
    }

    private fun areaFrac(q: FloatArray, w: Int, h: Int): Float {
        var a = 0f
        for (i in 0 until 4) {
            val j = (i + 1) % 4
            a += q[i * 2] * q[j * 2 + 1] - q[j * 2] * q[i * 2 + 1]
        }
        return abs(a) / 2f / (w * h)
    }

    /** Rescales a quad from one frame size to another (null-safe). */
    fun scaleQuad(
        quad: FloatArray?,
        from: Pair<Int, Int>?,
        toW: Int,
        toH: Int,
    ): FloatArray? {
        if (quad == null || from == null || from.first == 0 || from.second == 0) return null
        val sx = toW.toFloat() / from.first
        val sy = toH.toFloat() / from.second
        return FloatArray(8) { i -> if (i % 2 == 0) quad[i] * sx else quad[i] * sy }
    }

    companion object {

        /**
         * Turns a TL,TR,BR,BL quad on a [w]x[h] image the way the image is
         * turned ([degrees] clockwise), then re-orders the corners.
         */
        fun rotateQuadClockwise(quad: FloatArray?, w: Int, h: Int, degrees: Int): FloatArray? {
            if (quad == null) return null
            val d = ((degrees % 360) + 360) % 360
            if (d == 0) return quad
            val pts = (0 until 4).map { i ->
                val x = quad[2 * i]
                val y = quad[2 * i + 1]
                when (d) {
                    90 -> (h - y) to x
                    180 -> (w - x) to (h - y)
                    else -> y to (w - x)
                }
            }
            val tl = pts.minBy { it.first + it.second }
            val br = pts.maxBy { it.first + it.second }
            val tr = pts.minBy { it.second - it.first }
            val bl = pts.maxBy { it.second - it.first }
            return floatArrayOf(tl.first, tl.second, tr.first, tr.second, br.first, br.second, bl.first, bl.second)
        }

        /**
         * Detection cadence on the analysis stream (item 8a): 160 ms keeps
         * the overlay live and reaches a lock sooner on clean sheets without
         * starving the detect thread (a detect pass costs ~100-200 ms).
         */
        const val ANALYSIS_INTERVAL_MS = 160L

        /** Consecutive agreeing frames before an auto snap. */
        const val STABLE_FRAMES = 2

        /**
         * Max corner drift between frames that still counts as "held"
         * (item 8a): 4.5% of the frame diagonal tolerates normal hand shake
         * on a flat sheet; tighter values only delayed the lock.
         */
        const val STABLE_DELTA = 0.045

        /** Document must fill at least this frame fraction to auto-snap. */
        const val MIN_AREA_FRAC = 0.08f

        /** Min quiet period between auto snaps (item 8a: 1.1 s). */
        const val CAPTURE_COOLDOWN_MS = 1_100L

        /** Corner move (frame fraction) that re-arms the trigger without a dropout. */
        const val RESNAP_DELTA = 0.015

        /** Auto capture stops here; the manual shutter keeps working a while longer. */
        const val AUTO_CAPTURE_MAX_PAGES = 50

        /** Hard cap, mirroring the gallery picker's 100-image import. */
        const val HARD_MAX_PAGES = 100

        const val THUMB_MAX_DIM = 720
        const val EDITOR_MAX_DIM = 2048
        const val AUTODETECT_MAX_DIM = 1600
        /** Stored-frame bound (item 10): full enough for ~300 DPI A4 warps. */
        const val SAVE_MAX_DIM = 3200
    }
}
