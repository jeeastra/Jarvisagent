package com.example.gesture

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream

/**
 * Generates an illustrated, offline 2-page PDF manual explaining SAIM's silent Hand Gesture
 * Phone Control, Gesture Wake Word presets, Live Air Cursor, and troubleshooting checklist.
 */
object GestureTutorialPdfGenerator {

    private const val PAGE_W = 595 // A4 width in PostScript points (72 dpi)
    private const val PAGE_H = 842 // A4 height in PostScript points
    private const val FILE_NAME = "SAIM_Hand_Gesture_Tutorial.pdf"

    data class GestureSpec(
        val badge: String,
        val gestureName: String,
        val poseRule: String,
        val phoneAction: String,
        val timing: String
    )

    val FULL_GESTURE_LIST: List<GestureSpec> = listOf(
        GestureSpec("WAKE", "Gesture Wake Word", "Open Palm / Peace / Thumbs Up / Wave", "Unlocks silent phone gestures (45s window)", "0.6s - 0.8s"),
        GestureSpec("TAP", "Index + Thumb Pinch", "Touch Thumb tip to Index tip while hand open", "Tap Air Cursor point (or Play/Pause media)", "2 frames"),
        GestureSpec("HOLD", "Middle + Thumb Pinch", "Aim with Index, pinch Thumb + Middle tip", "Long-Press at Air Cursor point", "2 frames"),
        GestureSpec("SCROLL", "Swipe Up / Down", "Point Index finger up or down quickly", "Scroll screen Down / Up automatically", "< 400ms"),
        GestureSpec("NAV", "Swipe Left / Right", "Swipe pointing Index left or right", "Global BACK / Recent Apps switcher", "< 400ms"),
        GestureSpec("HOME", "Closed Fist", "Curl all 5 fingers into a fist", "Go to HOME screen, mute mic & re-lock", "0.8s hold"),
        GestureSpec("NOTIF", "Peace Sign (2 Fingers)", "Raise Index + Middle fingers (V pose)", "Open Notification Shade", "0.65s hold"),
        GestureSpec("QS", "Three Fingers Up", "Raise Index + Middle + Ring fingers", "Open Quick Settings (Wi-Fi/BT/Torch)", "0.65s hold"),
        GestureSpec("SHOT", "Four Fingers Up", "Raise 4 fingers with Thumb tucked in", "Capture System Screenshot (Android 9+)", "0.7s hold"),
        GestureSpec("VOL+", "Thumbs Up", "Point Thumb straight up, 4 fingers curled", "Raise Media Volume step", "0.6s hold"),
        GestureSpec("VOL-", "Shaka (Thumb + Pinky)", "Extend Thumb & Pinky only", "Lower Media Volume step", "0.6s hold")
    )

    fun generateTutorialPdf(
        context: Context,
        overrides: Map<String, GestureOverrideEntry> = emptyMap(),
        customRules: List<CustomGestureRule> = emptyList()
    ): File {
        val outFile = File(context.filesDir, FILE_NAME)
        val doc = PdfDocument()
        try {
            val page1 = doc.startPage(PdfDocument.PageInfo.Builder(PAGE_W, PAGE_H, 1).create())
            drawPageOne(page1.canvas)
            doc.finishPage(page1)

            val mergedSpecs = buildMergedGestureList(overrides, customRules)
            val page2 = doc.startPage(PdfDocument.PageInfo.Builder(PAGE_W, PAGE_H, 2).create())
            drawPageTwo(page2.canvas, mergedSpecs)
            doc.finishPage(page2)

            FileOutputStream(outFile).use { fos ->
                doc.writeTo(fos)
            }
        } finally {
            doc.close()
        }
        saveCopyToDownloadsIfPossible(context, outFile)
        return outFile
    }

    private fun buildMergedGestureList(
        overrides: Map<String, GestureOverrideEntry>,
        customRules: List<CustomGestureRule>
    ): List<GestureSpec> {
        val base = FULL_GESTURE_LIST.map { spec ->
            val slot = when (spec.badge) {
                "TAP" -> GesturePoseSlot.PINCH_INDEX
                "HOLD" -> GesturePoseSlot.PINCH_MIDDLE
                "HOME" -> GesturePoseSlot.CLOSED_FIST
                "NOTIF" -> GesturePoseSlot.PEACE_TWO
                "QS" -> GesturePoseSlot.THREE_FINGERS
                "SHOT" -> GesturePoseSlot.FOUR_FINGERS
                "VOL+" -> GesturePoseSlot.THUMBS_UP
                "VOL-" -> GesturePoseSlot.SHAKA
                else -> null
            }
            val ov = slot?.let { overrides[it.key] }
            val target = ov?.let { GestureTargetAction.fromKey(it.actionKey) }
            if (ov != null && target != null) {
                spec.copy(phoneAction = GestureCustomizationCodec.formatActionSummary(target, ov.payload))
            } else {
                spec
            }
        }
        val extra = customRules.filter { it.enabled }.take(4).mapNotNull { rule ->
            val pose = CustomHandPose.fromKey(rule.poseKey) ?: return@mapNotNull null
            val target = GestureTargetAction.fromKey(rule.actionKey) ?: return@mapNotNull null
            GestureSpec(
                badge = "USER",
                gestureName = rule.name.ifBlank { pose.title },
                poseRule = pose.guide,
                phoneAction = GestureCustomizationCodec.formatActionSummary(target, rule.payload),
                timing = "${rule.holdMs}ms"
            )
        }
        return base + extra
    }

    fun openTutorialPdf(
        context: Context,
        overrides: Map<String, GestureOverrideEntry> = emptyMap(),
        customRules: List<CustomGestureRule> = emptyList()
    ): Result<File> = runCatching {
        val pdfFile = generateTutorialPdf(context, overrides, customRules)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", pdfFile)
        val viewIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/pdf")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val chooser = Intent.createChooser(viewIntent, "Open SAIM Gesture Tutorial PDF").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching {
            context.startActivity(viewIntent)
        }.onFailure {
            context.startActivity(chooser)
        }
        pdfFile
    }

    fun shareTutorialPdf(
        context: Context,
        overrides: Map<String, GestureOverrideEntry> = emptyMap(),
        customRules: List<CustomGestureRule> = emptyList()
    ): Result<File> = runCatching {
        val pdfFile = generateTutorialPdf(context, overrides, customRules)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", pdfFile)
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "SAIM Silent Hand Gesture Control Tutorial")
            putExtra(Intent.EXTRA_TEXT, "Complete hand gesture guide & gesture wake word tutorial for SAIM.")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(sendIntent, "Share Gesture Tutorial PDF").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
        pdfFile
    }

    private fun saveCopyToDownloadsIfPossible(context: Context, sourceFile: File) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        runCatching {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, FILE_NAME)
                put(MediaStore.Downloads.MIME_TYPE, "application/pdf")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return
            resolver.openOutputStream(uri)?.use { os ->
                sourceFile.inputStream().use { ins -> ins.copyTo(os) }
            }
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        }
    }

    private fun drawPageOne(c: Canvas) {
        c.drawColor(Color.WHITE)

        val headerBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#0B1220") }
        val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#00C2FF") }
        val greenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#10B981") }
        val amberPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#F59E0B") }
        val cardBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#F3F6FA") }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#D6DFEC")
            style = Paint.Style.STROKE
            strokeWidth = 1.2f
        }

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 22f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val subtitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#9CC8F0")
            textSize = 11f
        }
        val h2Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0F172A")
            textSize = 14f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#334155")
            textSize = 10.5f
        }
        val boldBodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0F172A")
            textSize = 10.5f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val smallMuted = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#64748B")
            textSize = 9.5f
        }

        // Top Banner
        c.drawRect(0f, 0f, PAGE_W.toFloat(), 112f, headerBg)
        c.drawRect(0f, 108f, PAGE_W.toFloat(), 112f, accentPaint)
        c.drawText("SAIM TOUCHLESS PHONE CONTROL", 36f, 48f, titlePaint)
        c.drawText("100% Silent Hand Gesture Guide • Gesture Wake Word • Live Air Cursor", 36f, 72f, subtitlePaint)
        c.drawText("Page 1 of 2  |  Zero Voice Required  |  On-Device MediaPipe Tracking", 36f, 92f, smallMuted.apply { color = Color.parseColor("#7DD3FC") })
        smallMuted.color = Color.parseColor("#64748B")

        var y = 136f

        // Section 1: 3-Step Setup
        c.drawText("1. Quick Setup Checklist", 36f, y, h2Paint)
        y += 12f
        val setupBox = RectF(36f, y, PAGE_W - 36f, y + 112f)
        c.drawRoundRect(setupBox, 10f, 10f, cardBg)
        c.drawRoundRect(setupBox, 10f, 10f, borderPaint)

        val steps = listOf(
            "Step 1 — Camera Permission: Enable Hand Gesture Control in Settings & allow Front Camera.",
            "Step 2 — Accessibility Service: Open Settings -> SAIM Accessibility -> Turn ON so taps, back, scroll & screenshots work in every app.",
            "Step 3 — Draw Over Apps (Overlay): Allow Floating Overlay so you see the glowing Live Air Cursor reticle anywhere on screen.",
            "Tip: Keep hand 30-55 cm from front camera with good room light for crisp tracking."
        )
        var sy = y + 24f
        steps.forEach { line ->
            c.drawCircle(52f, sy - 3.5f, 3.2f, accentPaint)
            sy = drawWrappedText(c, line, 64f, sy, PAGE_W - 114f, 14f, bodyPaint)
            sy += 6f
        }
        y = setupBox.bottom + 24f

        // Section 2: Gesture Wake Word + Air Cursor Diagram
        c.drawText("2. Gesture Wake Word & Live Air Cursor", 36f, y, h2Paint)
        y += 12f
        val wakeBox = RectF(36f, y, PAGE_W - 36f, y + 178f)
        c.drawRoundRect(wakeBox, 10f, 10f, cardBg)
        c.drawRoundRect(wakeBox, 10f, 10f, borderPaint)

        c.drawText("How Silent Wake Guard Protects You:", 52f, y + 24f, boldBodyPaint)
        var wy = drawWrappedText(
            c,
            "When Gesture Wake Word Guard is ON, random hand movements won't trigger accidental taps. " +
                "First perform your chosen Gesture Wake Word to unlock phone controls for 45 seconds (timer auto-extends while you use gestures). " +
                "Show a Closed Fist (0.8s) anytime to go Home & re-lock immediately.",
            52f,
            y + 42f,
            PAGE_W - 104f,
            14f,
            bodyPaint
        )

        wy += 10f
        // Two visual color indicator cards inside wakeBox
        val leftBadge = RectF(52f, wy, 290f, wy + 52f)
        val rightBadge = RectF(304f, wy, PAGE_W - 52f, wy + 52f)
        c.drawRoundRect(leftBadge, 8f, 8f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FEF3C7") })
        c.drawRoundRect(rightBadge, 8f, 8f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#D1FAE5") })

        c.drawCircle(72f, wy + 26f, 8f, amberPaint)
        c.drawText("Amber Ring = Locked", 90f, wy + 22f, boldBodyPaint)
        c.drawText("Perform Wake Pose to unlock", 90f, wy + 38f, smallMuted)

        c.drawCircle(324f, wy + 26f, 8f, greenPaint)
        c.drawText("Emerald Ring = Unlocked", 342f, wy + 22f, boldBodyPaint)
        c.drawText("Cyan flash = Pinch Tap / Hold", 342f, wy + 38f, smallMuted)

        y = wakeBox.bottom + 24f

        // Section 3: Wake Word Presets Table
        c.drawText("3. Available Gesture Wake Word Options (Settings)", 36f, y, h2Paint)
        y += 12f
        GestureWakePreset.entries.forEachIndexed { idx, preset ->
            val rowTop = y + idx * 46f
            val rowRect = RectF(36f, rowTop, PAGE_W - 36f, rowTop + 38f)
            c.drawRoundRect(rowRect, 8f, 8f, if (idx % 2 == 0) cardBg else Paint().apply { color = Color.parseColor("#FFFFFF") })
            c.drawRoundRect(rowRect, 8f, 8f, borderPaint)
            c.drawText(preset.label, 52f, rowTop + 16f, boldBodyPaint)
            c.drawText(preset.shortGuide, 52f, rowTop + 30f, bodyPaint)
        }

        // Footer
        c.drawText("Tip: Turn off 'Gesture Wake Word Guard' in Settings for always-on instant gestures without unlocking.", 36f, PAGE_H - 36f, smallMuted)
    }

    private fun drawPageTwo(c: Canvas, specs: List<GestureSpec>) {
        c.drawColor(Color.WHITE)

        val headerBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#0B1220") }
        val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#00C2FF") }
        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 18f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val subtitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#9CC8F0")
            textSize = 10.5f
        }
        val colHeaderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0F172A")
            textSize = 10f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val cellBold = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0F172A")
            textSize = 9.5f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val cellText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#334155")
            textSize = 9.2f
        }
        val badgeBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#E0F2FE") }
        val badgeText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0369A1")
            textSize = 8.5f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val rowEven = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#F8FAFC") }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#DCE4F0")
            style = Paint.Style.STROKE
            strokeWidth = 1f
        }

        // Top Bar
        c.drawRect(0f, 0f, PAGE_W.toFloat(), 78f, headerBg)
        c.drawRect(0f, 75f, PAGE_W.toFloat(), 78f, accentPaint)
        c.drawText("COMPLETE SILENT GESTURE REFERENCE", 36f, 38f, titlePaint)
        c.drawText("Page 2 of 2  •  1.2s cooldown prevents accidental double-triggers", 36f, 58f, subtitlePaint)

        // Table Header
        var y = 100f
        val hdrRect = RectF(32f, y, PAGE_W - 32f, y + 26f)
        c.drawRoundRect(hdrRect, 6f, 6f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#E2E8F0") })
        c.drawText("CODE", 42f, y + 17f, colHeaderPaint)
        c.drawText("GESTURE", 96f, y + 17f, colHeaderPaint)
        c.drawText("HAND POSE & ACTION", 226f, y + 17f, colHeaderPaint)
        c.drawText("TIMING", 502f, y + 17f, colHeaderPaint)
        y += 32f

        val rowH = if (specs.size > 12) 44f else 52f
        specs.take(15).forEachIndexed { idx, spec ->
            val r = RectF(32f, y, PAGE_W - 32f, y + rowH)
            if (idx % 2 == 0) {
                c.drawRoundRect(r, 6f, 6f, rowEven)
            }
            c.drawRoundRect(r, 6f, 6f, borderPaint)

            val pill = RectF(38f, y + 12f, 88f, y + 32f)
            c.drawRoundRect(pill, 6f, 6f, badgeBg)
            c.drawText(spec.badge, pill.centerX(), y + 25f, badgeText)

            c.drawText(spec.gestureName.take(22), 96f, y + 20f, cellBold)
            c.drawText(spec.timing, 502f, y + 22f, cellBold)

            c.drawText(spec.poseRule.take(46), 226f, y + 17f, cellText)
            c.drawText("-> " + spec.phoneAction.take(46), 226f, y + 33f, cellBold.apply { color = Color.parseColor("#0F766E") })
            cellBold.color = Color.parseColor("#0F172A")

            y += rowH + 4f
        }

        // Bottom Safety Note
        val notePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#475569")
            textSize = 9.5f
        }
        c.drawText(
            "Pro Tip: Move your Index finger slowly to steer the Air Cursor over any button, then touch Thumb + Index to Tap.",
            36f,
            PAGE_H - 36f,
            notePaint
        )
    }

    private fun drawWrappedText(
        canvas: Canvas,
        text: String,
        x: Float,
        startY: Float,
        maxWidth: Float,
        lineHeight: Float,
        paint: Paint
    ): Float {
        val words = text.split(" ")
        var line = StringBuilder()
        var y = startY
        for (w in words) {
            val candidate = if (line.isEmpty()) w else "$line $w"
            if (paint.measureText(candidate) > maxWidth && line.isNotEmpty()) {
                canvas.drawText(line.toString(), x, y, paint)
                y += lineHeight
                line = StringBuilder(w)
            } else {
                line = StringBuilder(candidate)
            }
        }
        if (line.isNotEmpty()) {
            canvas.drawText(line.toString(), x, y, paint)
            y += lineHeight
        }
        return y
    }
}
