package com.raj.safeshift

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.webkit.MimeTypeMap
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.min

/**
 * SafeShift V1 - OTG phone-to-phone backup and restore after reset.
 * Created by Raj Chauhan.
 *
 * The customer phone (or an OTG pendrive / memory card) is selected through
 * the Android system folder picker (Storage Access Framework), so the app
 * needs no root, no internet, no account and no broad storage permission.
 *
 * Honest limit: photos, videos, documents and files are backed up.
 * App data and WhatsApp chats are not included without root.
 *
 * Visual design: SafeShift design system (dark green/cyan, 16dp cards).
 */
class MainActivity : Activity() {

    private val executor = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())

    @Volatile private var busy = false
    @Volatile private var cancelRequested = false
    private var currentScreen = "home"

    private var customerName = "customer"
    private var catPhotos = true
    private var catVideos = true
    private var catDocuments = true
    private var catDownloads = true
    private var catWhatsApp = true
    private var catAudioOther = true

    private var selectedRestore: File? = null
    private var pendingRestoreLocal: File? = null
    private var pendingRestoreSource: Uri? = null

    // Progress screen widgets (rebuilt per operation)
    private var ringView: RingView? = null
    private var progressDetail: TextView? = null
    private var progressCounts: TextView? = null
    private var progressPhase: TextView? = null

    private class Stats {
        var copied = 0
        var skipped = 0
        var failed = 0
        var bytes = 0L
        var totalFiles = 0
        var totalBytes = 0L
        var current = ""
        var startMs = System.currentTimeMillis()
        var lastUiMs = 0L
    }

    companion object {
        private const val REQ_BACKUP_SOURCE = 101
        private const val REQ_RESTORE_SOURCE = 102
        private const val REQ_RESTORE_DEST = 103
        private const val MAX_DEPTH = 14

        // SafeShift design system
        private const val BG = "#0E1511"
        private const val SURFACE_LOW = "#161D19"
        private const val SURFACE = "#1A211D"
        private const val SURFACE_HIGH = "#242C27"
        private const val ON_SURFACE = "#DDE4DD"
        private const val ON_VARIANT = "#BBCABF"
        private const val OUTLINE = "#3C4A42"
        private const val PRIMARY = "#4EDEA3"
        private const val PRIMARY_CONTAINER = "#10B981"
        private const val ON_PRIMARY = "#003824"
        private const val SECONDARY = "#4CD7F6"
        private const val SECONDARY_CONTAINER = "#03B5D3"
        private const val ON_SECONDARY = "#003640"
        private const val ERROR = "#FFB4AB"

        private val PHOTO_EXT = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif", "dng")
        private val VIDEO_EXT = setOf("mp4", "mkv", "mov", "avi", "3gp", "webm", "m4v", "ts")
        private val DOC_EXT = setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "csv", "rtf", "odt", "vcf")
        private val AUDIO_OTHER_EXT = setOf("mp3", "m4a", "aac", "wav", "ogg", "opus", "flac", "amr", "zip", "rar", "7z")
        private val ALL_EXT = PHOTO_EXT + VIDEO_EXT + DOC_EXT + AUDIO_OTHER_EXT
        private val SKIP_DIRS = setOf(
            "android", "cache", "obb", ".cache", ".thumbnails", ".trash",
            "lost.dir", "system volume information"
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        showHome()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (busy) return
        if (currentScreen != "home") showHome() else super.onBackPressed()
    }

    // ------------------------------------------------------------ UI kit

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun rounded(color: String, radiusDp: Int = 16, strokeColor: String? = null): GradientDrawable =
        GradientDrawable().apply {
            setColor(Color.parseColor(color))
            cornerRadius = dp(radiusDp).toFloat()
            if (strokeColor != null) setStroke(dp(1), Color.parseColor(strokeColor))
        }

    private fun label(text: String, size: Float, color: String, bold: Boolean = false, mono: Boolean = false): TextView =
        TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(Color.parseColor(color))
            if (mono) typeface = Typeface.MONOSPACE
            if (bold) setTypeface(typeface, Typeface.BOLD)
            setLineSpacing(0f, 1.18f)
        }

    private fun card(highlight: Boolean = false): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(SURFACE, 16, if (highlight) SECONDARY else OUTLINE)
        setPadding(dp(18), dp(16), dp(18), dp(16))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(16) }
    }

    private fun bigButton(text: String, bg: String, fg: String): Button = Button(this).apply {
        this.text = text
        textSize = 20f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(Color.parseColor(fg))
        isAllCaps = false
        background = rounded(bg, 20)
        minHeight = dp(64)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(68)
        ).apply { topMargin = dp(16) }
    }

    private fun ghostButton(text: String): Button = Button(this).apply {
        this.text = text
        textSize = 16f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(Color.parseColor(ON_SURFACE))
        isAllCaps = false
        background = rounded(SURFACE_HIGH, 16, OUTLINE)
        minHeight = dp(56)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(56)
        ).apply { topMargin = dp(16) }
    }

    private fun page(root: LinearLayout): ScrollView = ScrollView(this).apply {
        setBackgroundColor(Color.parseColor(BG))
        isFillViewport = true
        addView(root)
    }

    private fun screenRoot(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(28), dp(20), dp(28))
        setBackgroundColor(Color.parseColor(BG))
    }

    private fun header(root: LinearLayout, title: String, subtitle: String) {
        root.addView(label(title, 30f, ON_SURFACE, bold = true))
        root.addView(label(subtitle, 15f, ON_VARIANT).apply { setPadding(0, dp(6), 0, 0) })
    }

    private fun circleBadge(symbol: String, bg: String, fg: String, sizeDp: Int = 88): TextView =
        label(symbol, 42f, fg, bold = true).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor(bg))
            }
            layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(8)
            }
        }

    private fun toast(text: String) {
        ui.post { Toast.makeText(this, text, Toast.LENGTH_LONG).show() }
    }

    // -------------------------------------------------------------- Home

    private fun showHome() {
        currentScreen = "home"
        val root = screenRoot()
        root.addView(circleBadge("\uD83D\uDEE1", SURFACE_HIGH, PRIMARY))
        root.addView(label("SafeShift", 36f, ON_SURFACE, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(14), 0, 0)
        })
        root.addView(label("OTG backup. Restore after reset.", 16f, ON_VARIANT).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, 0)
        })

        val create = bigButton("Create Backup", PRIMARY_CONTAINER, ON_PRIMARY)
        create.setOnClickListener { showBackupSelect() }
        root.addView(create)

        val restore = bigButton("Restore Backup", SECONDARY_CONTAINER, ON_SECONDARY)
        restore.setOnClickListener { selectedRestore = null; showRestoreList() }
        root.addView(restore)

        val status = card()
        status.addView(label("Status", 18f, ON_SURFACE, bold = true))
        val last = latestBackup()
        val lastText = if (last == null) "None yet"
            else last.name + "  (" + formatDate(last.lastModified()) + ")"
        status.addView(label(
            "Customer phone: Not selected yet. Connect it with an OTG cable, unlock it, and allow File Transfer.\n\n" +
            "Free space on this phone: " + formatSize(freeBytes()) + "\n\n" +
            "Last backup: " + lastText,
            15f, ON_VARIANT
        ).apply { setPadding(0, dp(10), 0, 0) })
        root.addView(status)

        val note = card()
        note.addView(label("Please note", 18f, PRIMARY, bold = true))
        note.addView(label(
            "Photos, videos, documents and files are backed up. App data and WhatsApp chats are not included. " +
            "Check the WhatsApp backup before resetting the customer phone. Customer permission is required, " +
            "and the backup should be deleted in front of the customer when the work is done.",
            15f, ON_VARIANT
        ).apply { setPadding(0, dp(10), 0, 0) })
        root.addView(note)

        val info = ghostButton("Settings / Info")
        info.setOnClickListener { showInfo() }
        root.addView(info)

        root.addView(label("SafeShift v1.0.0  -  com.raj.safeshift  -  Offline, no account", 12f, ON_VARIANT).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(22), 0, 0)
        })
        setContentView(page(root))
    }

    // --------------------------------------------------- Backup selection

    private fun categoryCheck(text: String, checked: Boolean): CheckBox = CheckBox(this).apply {
        this.text = text
        isChecked = checked
        textSize = 17f
        setTextColor(Color.parseColor(ON_SURFACE))
        buttonTintList = ColorStateList.valueOf(Color.parseColor(PRIMARY))
        minHeight = dp(56)
        setPadding(dp(6), dp(8), 0, dp(8))
    }

    private fun showBackupSelect() {
        currentScreen = "backup"
        val root = screenRoot()
        header(root, "Create Backup", "Connect the customer phone with an OTG cable, unlock it, and allow File Transfer. Then choose what to back up.")

        val nameCard = card()
        nameCard.addView(label("Customer name", 17f, ON_SURFACE, bold = true))
        val nameInput = EditText(this).apply {
            hint = "e.g. Ramesh"
            setSingleLine(true)
            textSize = 17f
            setTextColor(Color.parseColor(ON_SURFACE))
            setHintTextColor(Color.parseColor(ON_VARIANT))
            background = rounded(SURFACE_HIGH, 12, OUTLINE)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(56)
            ).apply { topMargin = dp(10) }
        }
        nameCard.addView(nameInput)
        root.addView(nameCard)

        val select = card()
        select.addView(label("What to back up", 17f, ON_SURFACE, bold = true))
        select.addView(label("Counts and sizes are shown on the progress screen after the storage is selected.", 13f, ON_VARIANT).apply {
            setPadding(0, dp(6), 0, dp(4))
        })
        val cbPhotos = categoryCheck("Photos", catPhotos)
        val cbVideos = categoryCheck("Videos", catVideos)
        val cbDocs = categoryCheck("Documents", catDocuments)
        val cbDownloads = categoryCheck("Downloads", catDownloads)
        val cbWhatsApp = categoryCheck("WhatsApp Media", catWhatsApp)
        val cbAudio = categoryCheck("Audio and other files", catAudioOther)
        select.addView(cbPhotos); select.addView(cbVideos); select.addView(cbDocs)
        select.addView(cbDownloads); select.addView(cbWhatsApp); select.addView(cbAudio)
        root.addView(select)

        val start = bigButton("Start Backup", PRIMARY_CONTAINER, ON_PRIMARY)
        start.setOnClickListener {
            catPhotos = cbPhotos.isChecked; catVideos = cbVideos.isChecked
            catDocuments = cbDocs.isChecked; catDownloads = cbDownloads.isChecked
            catWhatsApp = cbWhatsApp.isChecked; catAudioOther = cbAudio.isChecked
            if (!catPhotos && !catVideos && !catDocuments && !catDownloads && !catWhatsApp && !catAudioOther) {
                toast("Select at least one category to back up.")
                return@setOnClickListener
            }
            val name = nameInput.text.toString().trim()
            customerName = if (name.isEmpty()) "customer" else name
            launchTreePicker(REQ_BACKUP_SOURCE, write = false)
        }
        root.addView(start)

        val back = ghostButton("Back")
        back.setOnClickListener { showHome() }
        root.addView(back)
        setContentView(page(root))
    }

    // ------------------------------------------------------ Restore list

    private fun showRestoreList() {
        currentScreen = "restore"
        val root = screenRoot()
        header(root, "Restore Backup", "Connect the customer phone with an OTG cable, unlock it, and allow File Transfer. Select a saved backup, then choose the destination storage.")

        val backups = savedBackups()
        if (backups.isEmpty()) {
            val empty = card()
            empty.addView(label("No saved backups on this phone yet.", 16f, ON_SURFACE, bold = true))
            empty.addView(label("Create a backup first, or choose a backup folder from a pendrive below.", 15f, ON_VARIANT).apply {
                setPadding(0, dp(8), 0, 0)
            })
            root.addView(empty)
        }
        for (backup in backups) {
            val item = card(highlight = selectedRestore?.absolutePath == backup.absolutePath)
            item.addView(label(backup.name, 17f, ON_SURFACE, bold = true))
            item.addView(label(
                formatDate(backup.lastModified()) + "   -   " + formatSize(folderSize(backup)),
                14f, ON_VARIANT, mono = true
            ).apply { setPadding(0, dp(6), 0, 0) })
            item.isClickable = true
            item.setOnClickListener { selectedRestore = backup; showRestoreList() }
            root.addView(item)
        }

        val start = bigButton("Start Restore", SECONDARY_CONTAINER, ON_SECONDARY)
        start.setOnClickListener {
            val chosen = selectedRestore
            if (chosen == null) {
                toast("Select a backup first.")
            } else {
                pendingRestoreLocal = chosen
                pendingRestoreSource = null
                launchTreePicker(REQ_RESTORE_DEST, write = true)
            }
        }
        root.addView(start)

        val external = ghostButton("Choose Backup Folder from Pendrive")
        external.setOnClickListener {
            pendingRestoreLocal = null
            pendingRestoreSource = null
            launchTreePicker(REQ_RESTORE_SOURCE, write = false)
        }
        root.addView(external)

        val back = ghostButton("Back")
        back.setOnClickListener { showHome() }
        root.addView(back)
        setContentView(page(root))
    }

    // ------------------------------------------------------------ Info

    private fun showInfo() {
        currentScreen = "info"
        val root = screenRoot()
        header(root, "Settings / Info", "SafeShift works fully offline. No account, no analytics.")

        val location = card()
        location.addView(label("Backup location", 17f, ON_SURFACE, bold = true))
        location.addView(label(backupRoot().absolutePath, 13f, ON_VARIANT, mono = true).apply {
            setPadding(0, dp(8), 0, 0)
        })
        location.addView(label("Free space on this phone: " + formatSize(freeBytes()), 15f, ON_VARIANT).apply {
            setPadding(0, dp(10), 0, 0)
        })
        root.addView(location)

        val help = card()
        help.addView(label("Help - OTG steps", 17f, ON_SURFACE, bold = true))
        help.addView(label(
            "1. Connect the customer phone to this phone with an OTG cable. An OTG pendrive or memory card also works.\n" +
            "2. Unlock the customer phone and allow File Transfer / Transfer files.\n" +
            "3. Tap Create Backup and select the customer phone storage in the system picker.\n" +
            "4. After the reset, connect the phone again, tap Restore Backup, select the saved backup, then select the customer phone storage.",
            15f, ON_VARIANT
        ).apply { setPadding(0, dp(10), 0, 0) })
        root.addView(help)

        val limits = card()
        limits.addView(label("Honest limits", 17f, PRIMARY, bold = true))
        limits.addView(label(
            "Photos, videos, documents and files are backed up. App data and WhatsApp chats are not included without root. " +
            "For contacts, export a .vcf file on the customer phone first; it will be copied as a document. " +
            "Version 1 has no PIN or encryption, so delete the backup in front of the customer when the work is done.",
            15f, ON_VARIANT
        ).apply { setPadding(0, dp(10), 0, 0) })
        root.addView(limits)

        val about = card()
        about.addView(label("About", 17f, ON_SURFACE, bold = true))
        about.addView(label("SafeShift - Created by Raj Chauhan\nVersion 1.0.0  -  com.raj.safeshift", 15f, ON_VARIANT).apply {
            setPadding(0, dp(10), 0, 0)
        })
        root.addView(about)

        val back = ghostButton("Back")
        back.setOnClickListener { showHome() }
        root.addView(back)
        setContentView(page(root))
    }

    // -------------------------------------------------------- Progress

    private inner class RingView : View(this@MainActivity) {
        var percent = 0f
        var ringColor = Color.parseColor(PRIMARY)
        private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(16).toFloat()
            color = Color.parseColor(SURFACE_HIGH)
            strokeCap = Paint.Cap.ROUND
        }
        private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(16).toFloat()
            strokeCap = Paint.Cap.ROUND
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor(ON_SURFACE)
            textSize = dp(40).toFloat()
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val size = min(width, height).toFloat()
            val pad = dp(14).toFloat()
            val rect = RectF(pad, pad, size - pad, size - pad)
            canvas.drawArc(rect, -90f, 360f, false, track)
            arc.color = ringColor
            canvas.drawArc(rect, -90f, 360f * percent.coerceIn(0f, 1f), false, arc)
            val pct = (percent.coerceIn(0f, 1f) * 100).toInt().toString() + "%"
            canvas.drawText(pct, size / 2f, size / 2f + dp(14), textPaint)
        }
    }

    private fun showProgress(title: String, subtitle: String, isBackup: Boolean) {
        currentScreen = "progress"
        val root = screenRoot()
        header(root, title, subtitle)

        val ring = RingView().apply {
            ringColor = Color.parseColor(if (isBackup) PRIMARY else SECONDARY)
            layoutParams = LinearLayout.LayoutParams(dp(220), dp(220)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(24)
            }
        }
        ringView = ring
        val ringHolder = FrameLayout(this).apply { addView(ring) }
        root.addView(ringHolder)

        progressPhase = label("Scanning files...", 17f, ON_SURFACE, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(18), 0, 0)
        }
        root.addView(progressPhase)

        val card = card()
        progressCounts = label("", 15f, ON_SURFACE, mono = true)
        card.addView(progressCounts)
        progressDetail = label("", 13f, ON_VARIANT, mono = true).apply { setPadding(0, dp(10), 0, 0) }
        card.addView(progressDetail)
        root.addView(card)

        root.addView(label("Do not remove the cable and do not switch off either phone.", 14f, ON_VARIANT).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, 0)
        })

        val cancel = Button(this).apply {
            text = "Cancel"
            textSize = 17f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor(ERROR))
            isAllCaps = false
            background = rounded("#93000A", 16, OUTLINE)
            minHeight = dp(56)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(60)
            ).apply { topMargin = dp(16) }
            setOnClickListener {
                cancelRequested = true
                progressPhase?.text = "Cancelling..."
            }
        }
        root.addView(cancel)
        setContentView(page(root))
    }

    private fun updateProgress(stats: Stats, phase: String, force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - stats.lastUiMs < 300) return
        stats.lastUiMs = now
        val percent = when {
            stats.totalBytes > 0 -> stats.bytes.toFloat() / stats.totalBytes.toFloat()
            stats.totalFiles > 0 -> stats.copied.toFloat() / stats.totalFiles.toFloat()
            else -> 0f
        }
        val elapsedSec = ((now - stats.startMs) / 1000.0).coerceAtLeast(0.1)
        val speed = stats.bytes / elapsedSec
        val etaSec = if (speed > 0 && stats.totalBytes > stats.bytes)
            ((stats.totalBytes - stats.bytes) / speed).toLong() else 0L
        val current = if (stats.current.length > 64) "..." + stats.current.takeLast(61) else stats.current
        ui.post {
            ringView?.percent = percent
            ringView?.invalidate()
            progressPhase?.text = phase
            progressCounts?.text =
                "Files: " + stats.copied + " / " + stats.totalFiles + "\n" +
                "Copied: " + formatSize(stats.bytes) + " / " + formatSize(stats.totalBytes) + "\n" +
                "Speed: " + formatSize(speed.toLong()) + "/s   ETA: " + formatEta(etaSec) + "\n" +
                "Skipped: " + stats.skipped + "   Failed: " + stats.failed
            progressDetail?.text = if (current.isEmpty()) "" else "Current: " + current
        }
    }

    // -------------------------------------------------------- Complete

    private fun showComplete(
        isBackup: Boolean, stats: Stats, location: String,
        localBackup: File?, cancelled: Boolean, error: String?
    ) {
        currentScreen = "complete"
        val success = !cancelled && error == null && stats.copied > 0
        val root = screenRoot()
        root.addView(circleBadge(
            if (success) "\u2713" else "!",
            if (success) PRIMARY_CONTAINER else "#93000A",
            if (success) ON_PRIMARY else ERROR
        ))
        val title = when {
            cancelled -> if (isBackup) "Backup Cancelled" else "Restore Cancelled"
            error != null -> if (isBackup) "Backup Incomplete" else "Restore Incomplete"
            stats.copied == 0 -> "Nothing Copied"
            isBackup -> "Backup Complete"
            else -> "Restore Complete"
        }
        root.addView(label(title, 30f, ON_SURFACE, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, 0)
        })
        val message = when {
            cancelled -> "The operation was cancelled. Files copied so far are listed below. Do not reset the customer phone until a complete backup is done."
            error != null -> "Something went wrong: " + error
            stats.copied == 0 && isBackup -> "No matching files were found. Check that the customer phone is unlocked, File Transfer is allowed, and the correct storage was selected."
            stats.copied == 0 -> "No files were restored. Files that already exist are skipped, never overwritten. Check that the phone is unlocked and File Transfer is allowed."
            isBackup -> "The backup is saved on this phone. WhatsApp chats and app data are not included - check those before resetting."
            else -> "Files are back on the customer phone. Open a few photos and videos with the customer to confirm, then delete the backup in front of the customer."
        }
        root.addView(label(message, 15f, ON_VARIANT).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, 0)
        })

        val summary = card()
        summary.addView(label("Summary", 17f, ON_SURFACE, bold = true))
        summary.addView(label(
            "Files copied: " + stats.copied + "\n" +
            "Size: " + formatSize(stats.bytes) + "\n" +
            "Skipped: " + stats.skipped + "\n" +
            "Failed: " + stats.failed +
            (if (location.isNotEmpty()) "\n\nLocation:\n" + location else ""),
            14f, ON_VARIANT, mono = true
        ).apply { setPadding(0, dp(10), 0, 0) })
        root.addView(summary)

        if (isBackup && success) {
            val ready = bigButton("Ready to Reset", PRIMARY_CONTAINER, ON_PRIMARY)
            ready.setOnClickListener {
                AlertDialog.Builder(this)
                    .setTitle("Before you reset")
                    .setMessage(
                        "1. Confirm the backup summary with the customer.\n" +
                        "2. Check WhatsApp backup separately - chats are not in this backup.\n" +
                        "3. Export contacts as a .vcf file if needed.\n" +
                        "4. Only then reset the customer phone."
                    )
                    .setPositiveButton("Understood", null)
                    .show()
            }
            root.addView(ready)
        }
        if (!isBackup && localBackup != null) {
            val delete = Button(this).apply {
                text = "Delete Backup"
                textSize = 17f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(Color.parseColor(ERROR))
                isAllCaps = false
                background = rounded("#93000A", 16, OUTLINE)
                minHeight = dp(56)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(60)
                ).apply { topMargin = dp(16) }
                setOnClickListener { confirmDelete(localBackup) }
            }
            root.addView(delete)
            root.addView(label("Delete in front of the customer.", 13f, ERROR).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(8), 0, 0)
            })
        }
        val home = ghostButton("Go Home")
        home.setOnClickListener { showHome() }
        root.addView(home)
        setContentView(page(root))
    }

    private fun confirmDelete(backup: File) {
        AlertDialog.Builder(this)
            .setTitle("Delete this backup?")
            .setMessage(backup.name + "\n\nDelete in front of the customer. This cannot be undone.")
            .setPositiveButton("Delete") { _, _ ->
                executor.execute {
                    val ok = try { backup.deleteRecursively() } catch (e: Exception) { false }
                    ui.post {
                        toast(if (ok) "Backup deleted." else "Could not delete the backup.")
                        showHome()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ------------------------------------------------------------ Pickers

    private fun backupRoot(): File {
        val base = getExternalFilesDir(null) ?: filesDir
        return File(base, "SafeShift").apply { mkdirs() }
    }

    private fun savedBackups(): List<File> =
        (backupRoot().listFiles()?.filter { it.isDirectory } ?: emptyList())
            .sortedByDescending { it.lastModified() }

    private fun latestBackup(): File? = savedBackups().firstOrNull()

    private fun launchTreePicker(requestCode: Int, write: Boolean) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (write) addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            addFlags(Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, requestCode)
        } catch (e: Exception) {
            toast("Could not open the folder picker: " + (e.message ?: "unknown error"))
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) {
            toast("Cancelled. No files were copied.")
            if (currentScreen == "progress") showHome()
            return
        }
        try {
            val flags = data.flags and
                (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            if (flags != 0) contentResolver.takePersistableUriPermission(uri, flags)
        } catch (e: Exception) {
            // Some MTP devices do not allow persisted permission; the session grant still works.
        }
        when (requestCode) {
            REQ_BACKUP_SOURCE -> startBackup(uri)
            REQ_RESTORE_SOURCE -> {
                pendingRestoreSource = uri
                toast("Backup folder selected. Now select the destination storage.")
                launchTreePicker(REQ_RESTORE_DEST, write = true)
            }
            REQ_RESTORE_DEST -> startRestore(uri)
        }
    }

    private fun setBusy(value: Boolean) {
        busy = value
        ui.post {
            if (value) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    // ------------------------------------------------------------- Backup

    private fun startBackup(sourceUri: Uri) {
        if (busy) return
        cancelRequested = false
        setBusy(true)
        showProgress("Creating Backup", "Copying from the customer phone to this phone.", isBackup = true)
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        var dest = File(backupRoot(), sanitize(customerName) + "-" + stamp)
        var n = 1
        while (dest.exists()) {
            dest = File(backupRoot(), sanitize(customerName) + "-" + stamp + "-" + n)
            n++
        }
        dest.mkdirs()
        val stats = Stats()
        executor.execute {
            var error: String? = null
            try {
                val source = DocumentFile.fromTreeUri(this, sourceUri)
                    ?: throw IllegalStateException("The selected storage could not be opened")
                scanTree(source, 0, stats, HashSet(), "", forBackup = true)
                stats.startMs = System.currentTimeMillis()
                updateProgress(stats, "Copying files...", force = true)
                copyTreeToLocal(source, dest, 0, stats, HashSet(), "")
            } catch (e: Exception) {
                error = e.message ?: e.javaClass.simpleName
            }
            writeManifest(dest, stats, cancelRequested, error)
            updateProgress(stats, "Done", force = true)
            setBusy(false)
            ui.post {
                showComplete(true, stats, dest.absolutePath, dest, cancelRequested, error)
            }
        }
    }

    private fun scanTree(
        source: DocumentFile, depth: Int, stats: Stats,
        visited: MutableSet<String>, relPath: String, forBackup: Boolean
    ) {
        if (cancelRequested || depth > MAX_DEPTH) return
        if (!visited.add(source.uri.toString())) return
        val children = try { source.listFiles() } catch (e: Exception) { return }
        for (child in children) {
            if (cancelRequested) return
            val name = child.name ?: continue
            try {
                if (child.isDirectory) {
                    if (isSkippedDir(name)) continue
                    scanTree(child, depth + 1, stats, visited, relPath + name + "/", forBackup)
                } else if (child.isFile) {
                    val include = if (forBackup) matchesCategories(name, relPath)
                        else !(depth == 0 && (name == "manifest.txt" || name == "manifest.json"))
                    if (include) {
                        stats.totalFiles++
                        stats.totalBytes += child.length().coerceAtLeast(0)
                        stats.current = name
                        updateProgress(stats, "Scanning files...")
                    }
                }
            } catch (e: Exception) {
                // Scanning is best-effort; copy phase reports real failures.
            }
        }
    }

    private fun copyTreeToLocal(
        source: DocumentFile, destDir: File, depth: Int, stats: Stats,
        visited: MutableSet<String>, relPath: String
    ) {
        if (cancelRequested || depth > MAX_DEPTH) return
        if (!visited.add(source.uri.toString())) return
        val children = try { source.listFiles() } catch (e: Exception) { stats.failed++; return }
        for (child in children) {
            if (cancelRequested) return
            val name = child.name ?: continue
            try {
                if (child.isDirectory) {
                    if (isSkippedDir(name)) { stats.skipped++; continue }
                    val sub = File(destDir, sanitize(name))
                    sub.mkdirs()
                    copyTreeToLocal(child, sub, depth + 1, stats, visited, relPath + name + "/")
                } else if (child.isFile) {
                    if (!matchesCategories(name, relPath)) { stats.skipped++; continue }
                    stats.current = name
                    updateProgress(stats, "Copying files...")
                    val target = uniqueFile(destDir, sanitize(name))
                    val input = contentResolver.openInputStream(child.uri)
                    if (input == null) { stats.failed++; continue }
                    val written = input.use { ins ->
                        FileOutputStream(target).use { out -> streamCopy(ins, out) }
                    }
                    if (written < 0) {
                        target.delete()
                        if (!cancelRequested) stats.failed++
                    } else {
                        stats.copied++
                        stats.bytes += written
                    }
                    updateProgress(stats, "Copying files...")
                }
            } catch (e: Exception) {
                stats.failed++
            }
        }
    }

    private fun writeManifest(dest: File, stats: Stats, cancelled: Boolean, error: String?) {
        val date = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val txt = StringBuilder()
            .append("SafeShift backup manifest\n")
            .append("Customer: ").append(customerName).append("\n")
            .append("Date: ").append(date).append("\n")
            .append("Files copied: ").append(stats.copied).append("\n")
            .append("Total bytes: ").append(stats.bytes)
            .append(" (").append(formatSize(stats.bytes)).append(")\n")
            .append("Skipped: ").append(stats.skipped).append("\n")
            .append("Failed: ").append(stats.failed).append("\n")
            .append("Cancelled: ").append(cancelled).append("\n")
            .append("Error: ").append(error ?: "none").append("\n")
            .append("Note: Photos, videos, documents and files only. App data and WhatsApp chats are NOT in this backup.\n")
            .toString()
        val json = "{\"app\":\"SafeShift\",\"version\":\"1.0.0\"," +
            "\"customer\":\"" + jsonEscape(customerName) + "\"," +
            "\"date\":\"" + date + "\"," +
            "\"filesCopied\":" + stats.copied + "," +
            "\"totalBytes\":" + stats.bytes + "," +
            "\"skipped\":" + stats.skipped + "," +
            "\"failed\":" + stats.failed + "," +
            "\"cancelled\":" + cancelled + "}"
        try { File(dest, "manifest.txt").writeText(txt) } catch (e: Exception) { }
        try { File(dest, "manifest.json").writeText(json) } catch (e: Exception) { }
    }

    // ------------------------------------------------------------ Restore

    private fun startRestore(destUri: Uri) {
        if (busy) return
        val local = pendingRestoreLocal
        val sourceUri = pendingRestoreSource
        if (local == null && sourceUri == null) {
            toast("Select a backup first.")
            return
        }
        cancelRequested = false
        setBusy(true)
        showProgress("Restoring Backup", "Copying back to the customer phone. Existing files are skipped, never overwritten.", isBackup = false)
        val stats = Stats()
        executor.execute {
            var error: String? = null
            try {
                val dest = DocumentFile.fromTreeUri(this, destUri)
                    ?: throw IllegalStateException("The destination storage could not be opened")
                if (local != null) {
                    scanLocal(local, 0, stats)
                    stats.startMs = System.currentTimeMillis()
                    updateProgress(stats, "Restoring files...", force = true)
                    copyLocalToTree(local, dest, 0, stats)
                } else if (sourceUri != null) {
                    val source = DocumentFile.fromTreeUri(this, sourceUri)
                        ?: throw IllegalStateException("The backup folder could not be opened")
                    scanTree(source, 0, stats, HashSet(), "", forBackup = false)
                    stats.startMs = System.currentTimeMillis()
                    updateProgress(stats, "Restoring files...", force = true)
                    copyTreeToTree(source, dest, 0, stats, HashSet())
                }
            } catch (e: Exception) {
                error = e.message ?: e.javaClass.simpleName
            }
            updateProgress(stats, "Done", force = true)
            setBusy(false)
            ui.post {
                showComplete(false, stats, local?.absolutePath ?: "", local, cancelRequested, error)
            }
        }
    }

    private fun scanLocal(dir: File, depth: Int, stats: Stats) {
        if (cancelRequested || depth > MAX_DEPTH) return
        val children = dir.listFiles() ?: return
        for (child in children) {
            if (cancelRequested) return
            if (child.isDirectory) {
                scanLocal(child, depth + 1, stats)
            } else {
                if (depth == 0 && (child.name == "manifest.txt" || child.name == "manifest.json")) continue
                stats.totalFiles++
                stats.totalBytes += child.length().coerceAtLeast(0)
                stats.current = child.name
                updateProgress(stats, "Scanning files...")
            }
        }
    }

    private fun copyLocalToTree(sourceDir: File, destDir: DocumentFile, depth: Int, stats: Stats) {
        if (cancelRequested || depth > MAX_DEPTH) return
        val children = sourceDir.listFiles() ?: return
        for (child in children) {
            if (cancelRequested) return
            try {
                if (child.isDirectory) {
                    val sub = findOrCreateDir(destDir, child.name)
                    if (sub == null) { stats.failed++; continue }
                    copyLocalToTree(child, sub, depth + 1, stats)
                } else {
                    if (depth == 0 && (child.name == "manifest.txt" || child.name == "manifest.json")) {
                        stats.skipped++; continue
                    }
                    if (destDir.findFile(child.name) != null) { stats.skipped++; continue }
                    stats.current = child.name
                    updateProgress(stats, "Restoring files...")
                    val created = destDir.createFile(mimeFor(child.name), child.name)
                    if (created == null) { stats.failed++; continue }
                    val output = contentResolver.openOutputStream(created.uri)
                    if (output == null) { stats.failed++; continue }
                    val written = FileInputStream(child).use { ins ->
                        output.use { out -> streamCopy(ins, out) }
                    }
                    if (written < 0) { if (!cancelRequested) stats.failed++ }
                    else { stats.copied++; stats.bytes += written }
                    updateProgress(stats, "Restoring files...")
                }
            } catch (e: Exception) {
                stats.failed++
            }
        }
    }

    private fun copyTreeToTree(
        source: DocumentFile, destDir: DocumentFile, depth: Int, stats: Stats, visited: MutableSet<String>
    ) {
        if (cancelRequested || depth > MAX_DEPTH) return
        if (!visited.add(source.uri.toString())) return
        val children = try { source.listFiles() } catch (e: Exception) { stats.failed++; return }
        for (child in children) {
            if (cancelRequested) return
            val name = child.name ?: continue
            try {
                if (child.isDirectory) {
                    if (isSkippedDir(name)) { stats.skipped++; continue }
                    val sub = findOrCreateDir(destDir, sanitize(name))
                    if (sub == null) { stats.failed++; continue }
                    copyTreeToTree(child, sub, depth + 1, stats, visited)
                } else if (child.isFile) {
                    if (depth == 0 && (name == "manifest.txt" || name == "manifest.json")) {
                        stats.skipped++; continue
                    }
                    val safeName = sanitize(name)
                    if (destDir.findFile(safeName) != null) { stats.skipped++; continue }
                    stats.current = name
                    updateProgress(stats, "Restoring files...")
                    val created = destDir.createFile(mimeFor(name), safeName)
                    if (created == null) { stats.failed++; continue }
                    val input = contentResolver.openInputStream(child.uri)
                    val output = contentResolver.openOutputStream(created.uri)
                    if (input == null || output == null) {
                        input?.close(); output?.close(); stats.failed++; continue
                    }
                    val written = input.use { ins -> output.use { out -> streamCopy(ins, out) } }
                    if (written < 0) { if (!cancelRequested) stats.failed++ }
                    else { stats.copied++; stats.bytes += written }
                    updateProgress(stats, "Restoring files...")
                }
            } catch (e: Exception) {
                stats.failed++
            }
        }
    }

    private fun findOrCreateDir(parent: DocumentFile, name: String): DocumentFile? {
        val existing = parent.findFile(name)
        if (existing != null) return if (existing.isDirectory) existing else null
        return parent.createDirectory(name)
    }

    // ------------------------------------------------------------- Helpers

    /** Streaming copy. Returns -1 if cancelled, otherwise total bytes. */
    private fun streamCopy(input: InputStream, output: OutputStream): Long {
        val buffer = ByteArray(128 * 1024)
        var total = 0L
        while (true) {
            if (cancelRequested) return -1
            val read = input.read(buffer)
            if (read <= 0) break
            output.write(buffer, 0, read)
            total += read
        }
        output.flush()
        return total
    }

    private fun matchesCategories(name: String, relPath: String): Boolean {
        if (name.startsWith(".")) return false
        val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
        if (ext !in ALL_EXT) return false
        val path = relPath.lowercase(Locale.US)
        if (catDownloads && (path.contains("download/") || path.contains("downloads/"))) return true
        if (catWhatsApp && path.contains("whatsapp")) return true
        return when (ext) {
            in PHOTO_EXT -> catPhotos
            in VIDEO_EXT -> catVideos
            in DOC_EXT -> catDocuments
            else -> catAudioOther
        }
    }

    private fun isSkippedDir(name: String): Boolean {
        val lower = name.lowercase(Locale.US)
        return lower in SKIP_DIRS || name.startsWith(".")
    }

    private fun sanitize(name: String): String {
        val cleaned = name.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().trim('.')
        return if (cleaned.isEmpty()) "file" else cleaned.take(120)
    }

    private fun uniqueFile(dir: File, name: String): File {
        var candidate = File(dir, name)
        if (!candidate.exists()) return candidate
        val base = name.substringBeforeLast('.', name)
        val ext = name.substringAfterLast('.', "")
        var i = 1
        while (candidate.exists()) {
            candidate = File(dir, if (ext.isEmpty()) base + " (" + i + ")" else base + " (" + i + ")." + ext)
            i++
        }
        return candidate
    }

    private fun mimeFor(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
            ?: "application/octet-stream"
    }

    private fun jsonEscape(text: String): String =
        text.replace("\\", "\\\\").replace("\"", "\\\"")

    private fun freeBytes(): Long = try {
        StatFs(backupRoot().absolutePath).availableBytes
    } catch (e: Exception) { 0L }

    private fun folderSize(dir: File): Long {
        var total = 0L
        var count = 0
        try {
            dir.walkTopDown().forEach { file ->
                if (file.isFile && count < 50000) {
                    total += file.length()
                    count++
                }
            }
        } catch (e: Exception) {
            // Best effort only, for display.
        }
        return total
    }

    private fun formatSize(bytes: Long): String {
        if (bytes < 1024) return bytes.toString() + " B"
        val kb = bytes / 1024.0
        if (kb < 1024) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024) return String.format(Locale.US, "%.1f MB", mb)
        return String.format(Locale.US, "%.2f GB", mb / 1024.0)
    }

    private fun formatEta(seconds: Long): String {
        if (seconds <= 0) return "--"
        val m = seconds / 60
        val s = seconds % 60
        return if (m > 0) m.toString() + "m " + s + "s" else s.toString() + "s"
    }

    private fun formatDate(ms: Long): String =
        SimpleDateFormat("dd MMM yyyy, h:mm a", Locale.US).format(Date(ms))

    override fun onDestroy() {
        cancelRequested = true
        executor.shutdownNow()
        super.onDestroy()
    }
}
