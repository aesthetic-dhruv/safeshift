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
import android.widget.ImageView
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
 * SafeShift - OTG phone-to-phone backup and restore after reset.
 * Created by Raj Chauhan. Version 1.1.0.
 *
 * The customer phone (or an OTG pendrive / memory card) is selected through
 * the Android system folder picker (Storage Access Framework), so the app
 * needs no root, no internet, no account and no broad storage permission.
 *
 * Honest limit: photos, videos, documents and files are backed up.
 * App data and WhatsApp chats are not included without root.
 *
 * Visual design: SafeShift design system - light high-contrast theme,
 * crimson primary, ink secondary, pill actions, flat white cards with
 * hairline borders. Headings use a bold geometric system sans in place of
 * Space Grotesk, body text a clean system sans in place of Commissioner,
 * and monospace for paths, speeds and technical numbers.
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

    private var ringView: RingView? = null
    private var progressPhase: TextView? = null
    private var progressFiles: TextView? = null
    private var speedValue: TextView? = null
    private var etaValue: TextView? = null
    private var currentValue: TextView? = null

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

        // SafeShift design system (light theme)
        private const val BG = "#F9F9FB"
        private const val CARD = "#FFFFFF"
        private const val SURFACE_LOW = "#F3F3F5"
        private const val OUTLINE = "#E2E2E4"
        private const val OUTLINE_STRONG = "#C6C6C8"
        private const val ON_SURFACE = "#1A1C1D"
        private const val ON_VARIANT = "#454749"
        private const val PRIMARY = "#93000B"
        private const val PRIMARY_CONTAINER = "#B91C1C"
        private const val INK = "#1E293B"
        private const val SECONDARY = "#545F73"
        private const val SECONDARY_CONTAINER = "#D5E0F8"
        private const val TERTIARY = "#00497F"
        private const val TERTIARY_CONTAINER = "#EAF1FF"
        private const val SUCCESS = "#15803D"
        private const val SUCCESS_CONTAINER = "#DCFCE7"
        private const val WARNING = "#B45309"
        private const val WARNING_CONTAINER = "#FEF3C7"
        private const val ERROR = "#BA1A1A"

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

    private fun rounded(color: String, radiusDp: Int = 16, strokeColor: String? = OUTLINE, strokeDp: Int = 1): GradientDrawable =
        GradientDrawable().apply {
            setColor(Color.parseColor(color))
            cornerRadius = dp(radiusDp).toFloat()
            if (strokeColor != null) setStroke(dp(strokeDp), Color.parseColor(strokeColor))
        }

    private fun label(text: String, size: Float, color: String, bold: Boolean = false, mono: Boolean = false): TextView =
        TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(Color.parseColor(color))
            if (mono) typeface = Typeface.MONOSPACE
            if (bold) setTypeface(typeface, Typeface.BOLD)
            setLineSpacing(0f, 1.18f)
            fontFeatureSettings = "tnum"
        }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(CARD, 16)
        setPadding(dp(18), dp(16), dp(18), dp(16))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(16) }
    }

    private fun row(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
    }

    private fun divider(): View = View(this).apply {
        setBackgroundColor(Color.parseColor(OUTLINE))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(1)
        ).apply { topMargin = dp(4); bottomMargin = dp(4) }
    }

    private fun badge(text: String, bg: String, fg: String): TextView =
        label(text, 12f, fg, bold = true).apply {
            background = rounded(bg, 999, strokeColor = null)
            setPadding(dp(10), dp(4), dp(10), dp(4))
        }

    private fun iconTile(iconRes: Int, bg: String, tint: String): FrameLayout {
        val tile = FrameLayout(this).apply {
            background = rounded(bg, 12, strokeColor = null)
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
        }
        tile.addView(ImageView(this).apply {
            setImageResource(iconRes)
            setColorFilter(Color.parseColor(tint))
            layoutParams = FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER)
        })
        return tile
    }

    private fun textTile(text: String, bg: String, fg: String): TextView =
        label(text, 13f, fg, bold = true, mono = true).apply {
            gravity = Gravity.CENTER
            background = rounded(bg, 12, strokeColor = null)
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
        }

    private fun pillButton(text: String, bg: String, fg: String, border: String? = null): Button = Button(this).apply {
        this.text = text
        textSize = 17f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(Color.parseColor(fg))
        isAllCaps = false
        background = rounded(bg, 999, strokeColor = border)
        minHeight = dp(56)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(60)
        ).apply { topMargin = dp(16) }
    }

    private fun page(root: LinearLayout): ScrollView = ScrollView(this).apply {
        setBackgroundColor(Color.parseColor(BG))
        isFillViewport = true
        addView(root)
    }

    private fun screenRoot(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(24), dp(20), dp(28))
        setBackgroundColor(Color.parseColor(BG))
    }

    private fun circleButton(symbol: String, onClick: () -> Unit): TextView =
        label(symbol, 20f, INK, bold = true).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor(CARD))
                setStroke(dp(1), Color.parseColor(OUTLINE))
            }
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
            isClickable = true
            setOnClickListener { onClick() }
        }

    private fun topBar(root: LinearLayout, title: String, subtitle: String) {
        val bar = row()
        bar.addView(circleButton("\u2190") { if (!busy) showHome() })
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        texts.addView(label(title, 22f, ON_SURFACE, bold = true))
        if (subtitle.isNotEmpty()) texts.addView(label(subtitle, 14f, ON_VARIANT).apply {
            setPadding(0, dp(2), 0, 0)
        })
        bar.addView(texts)
        root.addView(bar)
    }

    private fun infoRow(name: String, value: String, monoValue: Boolean = false): LinearLayout {
        val r = row()
        r.setPadding(0, dp(10), 0, dp(10))
        r.addView(label(name, 15f, ON_VARIANT).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        r.addView(label(value, 15f, INK, bold = true, mono = monoValue).apply {
            gravity = Gravity.END
        })
        return r
    }

    private fun toast(text: String) {
        ui.post { Toast.makeText(this, text, Toast.LENGTH_LONG).show() }
    }

    // -------------------------------------------------------------- Home

    private fun showHome() {
        currentScreen = "home"
        val root = screenRoot()

        val brand = row()
        brand.addView(label("\u2713", 24f, "#FFFFFF", bold = true).apply {
            gravity = Gravity.CENTER
            background = rounded(PRIMARY, 14, strokeColor = null)
            layoutParams = LinearLayout.LayoutParams(dp(52), dp(52))
        })
        val brandTexts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        brandTexts.addView(label("SafeShift", 28f, ON_SURFACE, bold = true))
        brandTexts.addView(label("Offline OTG phone-to-phone backup", 14f, ON_VARIANT))
        brand.addView(brandTexts)
        val gear = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor(CARD))
                setStroke(dp(1), Color.parseColor(OUTLINE))
            }
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
            isClickable = true
            setOnClickListener { showInfo() }
        }
        gear.addView(ImageView(this).apply {
            setImageResource(android.R.drawable.ic_menu_preferences)
            setColorFilter(Color.parseColor(INK))
            layoutParams = FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER)
        })
        brand.addView(gear)
        root.addView(brand)

        val status = card()
        val statusHead = row()
        statusHead.addView(textTile("USB", TERTIARY_CONTAINER, TERTIARY))
        statusHead.addView(label("Device Status", 18f, ON_SURFACE, bold = true).apply {
            setPadding(dp(12), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        statusHead.addView(badge("Not connected", WARNING_CONTAINER, WARNING))
        status.addView(statusHead)
        status.addView(divider().apply {
            (layoutParams as LinearLayout.LayoutParams).topMargin = dp(14)
        })
        val last = latestBackup()
        status.addView(infoRow("Customer phone", "Not selected"))
        status.addView(divider())
        status.addView(infoRow("Free space on this phone", formatSize(freeBytes()), monoValue = true))
        status.addView(divider())
        status.addView(infoRow("Last backup", if (last == null) "None yet" else formatDate(last.lastModified())))
        root.addView(status)

        val create = pillButton("Create Backup", PRIMARY_CONTAINER, "#FFFFFF")
        create.setOnClickListener { showBackupSelect() }
        root.addView(create)

        val restore = pillButton("Restore Backup", INK, "#FFFFFF")
        restore.setOnClickListener { selectedRestore = null; showRestoreList() }
        root.addView(restore)

        val note = card()
        val noteRow = row()
        noteRow.gravity = Gravity.TOP
        noteRow.addView(iconTile(android.R.drawable.ic_dialog_info, TERTIARY_CONTAINER, TERTIARY))
        noteRow.addView(label(
            "Photos, videos, documents and files are backed up. App data and WhatsApp chats are not included.",
            14f, ON_VARIANT
        ).apply {
            setPadding(dp(12), dp(2), 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        note.addView(noteRow)
        root.addView(note)
        setContentView(page(root))
    }

    // --------------------------------------------------- Create backup

    private fun categoryRow(
        iconRes: Int, bg: String, tint: String, name: String, checked: Boolean
    ): Pair<LinearLayout, CheckBox> {
        val r = row()
        r.setPadding(0, dp(10), 0, dp(10))
        val check = CheckBox(this).apply {
            isChecked = checked
            buttonTintList = ColorStateList.valueOf(Color.parseColor(PRIMARY_CONTAINER))
            minWidth = dp(44)
            minHeight = dp(44)
        }
        r.addView(check)
        r.addView(iconTile(iconRes, bg, tint))
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        texts.addView(label(name, 16f, ON_SURFACE, bold = true))
        texts.addView(label("Select storage to scan", 13f, ON_VARIANT))
        r.addView(texts)
        r.addView(label("\u2014", 15f, ON_VARIANT, mono = true))
        r.isClickable = true
        r.setOnClickListener { check.isChecked = !check.isChecked }
        return Pair(r, check)
    }

    private fun showBackupSelect() {
        currentScreen = "backup"
        val root = screenRoot()
        topBar(root, "Select customer phone storage", "Customer phone \u2022 USB-OTG")

        root.addView(label("Customer name", 14f, ON_VARIANT, bold = true).apply {
            setPadding(0, dp(20), 0, dp(8))
        })
        val nameInput = EditText(this).apply {
            hint = "e.g. Rohit Sharma"
            setSingleLine(true)
            textSize = 16f
            setTextColor(Color.parseColor(ON_SURFACE))
            setHintTextColor(Color.parseColor(ON_VARIANT))
            background = rounded(CARD, 12, OUTLINE_STRONG)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(56)
            )
        }
        root.addView(nameInput)

        root.addView(label("Backup categories", 18f, ON_SURFACE, bold = true).apply {
            setPadding(0, dp(22), 0, 0)
        })
        val categories = card()
        val photos = categoryRow(android.R.drawable.ic_menu_gallery, TERTIARY_CONTAINER, TERTIARY, "Photos", catPhotos)
        val videos = categoryRow(android.R.drawable.ic_media_play, WARNING_CONTAINER, WARNING, "Videos", catVideos)
        val docs = categoryRow(android.R.drawable.ic_menu_edit, SECONDARY_CONTAINER, SECONDARY, "Documents", catDocuments)
        val downloads = categoryRow(android.R.drawable.ic_menu_save, SUCCESS_CONTAINER, SUCCESS, "Downloads", catDownloads)
        val whatsapp = categoryRow(android.R.drawable.ic_dialog_email, SUCCESS_CONTAINER, SUCCESS, "WhatsApp Media", catWhatsApp)
        val rows = listOf(photos, videos, docs, downloads, whatsapp)
        rows.forEachIndexed { index, pair ->
            if (index > 0) categories.addView(divider())
            categories.addView(pair.first)
        }
        root.addView(categories)

        val total = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(SURFACE_LOW, 16)
            setPadding(dp(18), dp(16), dp(18), dp(16))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(16) }
        }
        total.addView(label("Total selected", 16f, ON_SURFACE, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        total.addView(label("Select storage to scan", 14f, ON_VARIANT, mono = true))
        root.addView(total)

        val start = pillButton("Start Backup", PRIMARY_CONTAINER, "#FFFFFF")
        start.setOnClickListener {
            catPhotos = photos.second.isChecked
            catVideos = videos.second.isChecked
            catDocuments = docs.second.isChecked
            catDownloads = downloads.second.isChecked
            catWhatsApp = whatsapp.second.isChecked
            if (!catPhotos && !catVideos && !catDocuments && !catDownloads && !catWhatsApp) {
                toast("Select at least one category to back up.")
                return@setOnClickListener
            }
            val name = nameInput.text.toString().trim()
            customerName = if (name.isEmpty()) "customer" else name
            launchTreePicker(REQ_BACKUP_SOURCE, write = false)
        }
        root.addView(start)
        setContentView(page(root))
    }

    // ------------------------------------------------------ Restore list

    private fun showRestoreList() {
        currentScreen = "restore"
        val root = screenRoot()
        topBar(root, "Select a backup", "Target: customer phone (after reset)")

        val backups = savedBackups()
        if (backups.isEmpty()) {
            val empty = card()
            empty.addView(label("No saved backups on this phone yet.", 16f, ON_SURFACE, bold = true))
            empty.addView(label("Create a backup first, or choose a backup folder from a pendrive below.", 14f, ON_VARIANT).apply {
                setPadding(0, dp(8), 0, 0)
            })
            root.addView(empty)
        }
        for (backup in backups) {
            val selected = selectedRestore?.absolutePath == backup.absolutePath
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = rounded(CARD, 16, if (selected) PRIMARY_CONTAINER else OUTLINE, if (selected) 2 else 1)
                setPadding(dp(16), dp(16), dp(16), dp(16))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(16) }
                isClickable = true
                setOnClickListener { selectedRestore = backup; showRestoreList() }
            }
            item.addView(iconTile(android.R.drawable.ic_menu_save, TERTIARY_CONTAINER, TERTIARY))
            val texts = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), 0, 0, 0)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            texts.addView(label(backup.name, 16f, ON_SURFACE, bold = true))
            texts.addView(label(formatDate(backup.lastModified()), 13f, ON_VARIANT))
            texts.addView(label(formatSize(folderSize(backup)), 13f, ON_VARIANT, mono = true))
            item.addView(texts)
            item.addView(label(
                if (selected) "\u2713" else "\u25CB",
                if (selected) 16f else 22f,
                if (selected) "#FFFFFF" else OUTLINE_STRONG,
                bold = true
            ).apply {
                gravity = Gravity.CENTER
                if (selected) background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor(PRIMARY_CONTAINER))
                }
                layoutParams = LinearLayout.LayoutParams(dp(28), dp(28))
            })
            root.addView(item)
        }

        val start = pillButton("Start Restore", PRIMARY_CONTAINER, "#FFFFFF")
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

        val external = pillButton("Choose Backup Folder from Pendrive", CARD, INK, border = OUTLINE_STRONG)
        external.setOnClickListener {
            pendingRestoreLocal = null
            pendingRestoreSource = null
            launchTreePicker(REQ_RESTORE_SOURCE, write = false)
        }
        root.addView(external)
        setContentView(page(root))
    }

    // ------------------------------------------------------------ Info

    private fun showInfo() {
        currentScreen = "info"
        val root = screenRoot()
        topBar(root, "Settings and Info", "")

        val storage = card()
        val storageRow = row()
        storageRow.gravity = Gravity.TOP
        storageRow.addView(iconTile(android.R.drawable.ic_menu_save, TERTIARY_CONTAINER, TERTIARY))
        val storageTexts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        storageTexts.addView(label("Backup storage location", 16f, ON_SURFACE, bold = true))
        storageTexts.addView(label(backupRoot().absolutePath, 12f, ON_VARIANT, mono = true).apply {
            setPadding(0, dp(4), 0, 0)
        })
        storageTexts.addView(label(formatSize(freeBytes()) + " free on this phone", 14f, ON_VARIANT).apply {
            setPadding(0, dp(4), 0, 0)
        })
        storageRow.addView(storageTexts)
        storage.addView(storageRow)
        root.addView(storage)

        val help = card()
        val helpHead = row()
        helpHead.addView(textTile("USB", TERTIARY_CONTAINER, TERTIARY))
        helpHead.addView(label("How to connect with OTG", 18f, ON_SURFACE, bold = true).apply {
            setPadding(dp(12), 0, 0, 0)
        })
        help.addView(helpHead)
        val steps = listOf(
            "Plug the OTG adapter into your shop phone.",
            "Connect the USB cable to the customer phone.",
            "On the customer phone, tap File Transfer / MTP when prompted.",
            "Keep both phones unlocked until the transfer finishes."
        )
        steps.forEachIndexed { index, step ->
            val stepRow = row()
            stepRow.gravity = Gravity.TOP
            stepRow.setPadding(0, dp(12), 0, 0)
            stepRow.addView(label((index + 1).toString(), 13f, PRIMARY, bold = true).apply {
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor(WARNING_CONTAINER))
                }
                layoutParams = LinearLayout.LayoutParams(dp(26), dp(26))
            })
            stepRow.addView(label(step, 15f, ON_VARIANT).apply {
                setPadding(dp(12), dp(2), 0, 0)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            help.addView(stepRow)
        }
        root.addView(help)

        val privacy = card()
        val privacyRow = row()
        privacyRow.gravity = Gravity.TOP
        privacyRow.addView(iconTile(android.R.drawable.ic_lock_lock, SUCCESS_CONTAINER, SUCCESS))
        val privacyTexts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        privacyTexts.addView(label("Works fully offline. No data leaves the phones.", 15f, ON_SURFACE, bold = true))
        privacyTexts.addView(label(
            "Photos, videos, documents and files are backed up. App data and WhatsApp chats are not included. " +
            "Customer permission is required, and the backup should be deleted in front of the customer.",
            14f, ON_VARIANT
        ).apply { setPadding(0, dp(6), 0, 0) })
        privacyRow.addView(privacyTexts)
        privacy.addView(privacyRow)
        root.addView(privacy)

        root.addView(label("SafeShift \u2014 Created by Raj Chauhan", 14f, INK, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(28), 0, 0)
        })
        root.addView(label("Version 1.1.0", 13f, ON_VARIANT, mono = true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, 0)
        })
        setContentView(page(root))
    }

    // -------------------------------------------------------- Progress

    private inner class RingView : View(this@MainActivity) {
        var percent = 0f
        var subText = ""
        private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(14).toFloat()
            color = Color.parseColor(SURFACE_LOW)
            strokeCap = Paint.Cap.ROUND
        }
        private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(14).toFloat()
            color = Color.parseColor(PRIMARY_CONTAINER)
            strokeCap = Paint.Cap.ROUND
        }
        private val percentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor(ON_SURFACE)
            textSize = dp(44).toFloat()
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor(ON_VARIANT)
            textSize = dp(14).toFloat()
            typeface = Typeface.MONOSPACE
            textAlign = Paint.Align.CENTER
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val size = min(width, height).toFloat()
            val pad = dp(12).toFloat()
            val rect = RectF(pad, pad, size - pad, size - pad)
            canvas.drawArc(rect, -90f, 360f, false, track)
            canvas.drawArc(rect, -90f, 360f * percent.coerceIn(0f, 1f), false, arc)
            val pct = (percent.coerceIn(0f, 1f) * 100).toInt().toString() + "%"
            canvas.drawText(pct, size / 2f, size / 2f + dp(8), percentPaint)
            if (subText.isNotEmpty()) {
                canvas.drawText(subText, size / 2f, size / 2f + dp(34), subPaint)
            }
        }
    }

    private fun showProgress(isBackup: Boolean) {
        currentScreen = "progress"
        val root = screenRoot()
        root.addView(label(
            if (isBackup) "Backing up files" else "Restoring files",
            28f, ON_SURFACE, bold = true
        ).apply { gravity = Gravity.CENTER })
        root.addView(label("Keep OTG cable connected", 15f, ON_VARIANT).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, 0)
        })
        val badgeRow = row()
        badgeRow.gravity = Gravity.CENTER
        badgeRow.setPadding(0, dp(12), 0, 0)
        badgeRow.addView(badge("USB-OTG", TERTIARY_CONTAINER, TERTIARY))
        root.addView(badgeRow)

        val ring = RingView().apply {
            layoutParams = LinearLayout.LayoutParams(dp(240), dp(240)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(20)
            }
        }
        ringView = ring
        root.addView(FrameLayout(this).apply { addView(ring) })

        progressFiles = label("Scanning files...", 16f, INK, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(14), 0, 0)
        }
        root.addView(progressFiles)
        progressPhase = label("", 13f, ON_VARIANT).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, 0)
        }
        root.addView(progressPhase)

        val details = card()
        val speedRow = row()
        speedRow.setPadding(0, dp(10), 0, dp(10))
        speedRow.addView(label("Transfer speed", 15f, ON_VARIANT).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        speedValue = label("\u2014", 15f, INK, bold = true, mono = true)
        speedRow.addView(speedValue)
        details.addView(speedRow)
        details.addView(divider())
        val etaRow = row()
        etaRow.setPadding(0, dp(10), 0, dp(10))
        etaRow.addView(label("Time remaining", 15f, ON_VARIANT).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        etaValue = label("\u2014", 15f, INK, bold = true, mono = true)
        etaRow.addView(etaValue)
        details.addView(etaRow)
        details.addView(divider())
        details.addView(label("Current file", 15f, ON_VARIANT).apply {
            setPadding(0, dp(10), 0, 0)
        })
        currentValue = label("\u2014", 12f, INK, mono = true).apply {
            setPadding(0, dp(4), 0, dp(10))
        }
        details.addView(currentValue)
        root.addView(details)

        val cancel = pillButton("Cancel", CARD, ERROR, border = OUTLINE_STRONG)
        cancel.setOnClickListener {
            cancelRequested = true
            progressPhase?.text = "Cancelling..."
        }
        root.addView(cancel)
        setContentView(page(root))
    }

    private fun updateProgress(stats: Stats, phase: String, isBackup: Boolean, force: Boolean = false) {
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
            ringView?.subText = formatSize(stats.bytes) + " / " + formatSize(stats.totalBytes)
            ringView?.invalidate()
            progressPhase?.text = phase + "  \u2022  Skipped " + stats.skipped + "  \u2022  Failed " + stats.failed
            progressFiles?.text = stats.copied.toString() + " of " + stats.totalFiles +
                if (isBackup) " files copied" else " files restored"
            speedValue?.text = formatSize(speed.toLong()) + "/s"
            etaValue?.text = formatEta(etaSec)
            currentValue?.text = if (current.isEmpty()) "\u2014" else current
        }
    }

    // -------------------------------------------------------- Complete

    private fun showComplete(
        isBackup: Boolean, stats: Stats, backupName: String, location: String,
        localBackup: File?, cancelled: Boolean, error: String?
    ) {
        currentScreen = "complete"
        val success = !cancelled && error == null && stats.copied > 0
        val root = screenRoot()

        root.addView(label(if (success) "\u2713" else "!", 40f,
            if (success) SUCCESS else WARNING, bold = true).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor(if (success) SUCCESS_CONTAINER else WARNING_CONTAINER))
            }
            layoutParams = LinearLayout.LayoutParams(dp(88), dp(88)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(16)
            }
        })
        val title = when {
            cancelled -> if (isBackup) "Backup Cancelled" else "Restore Cancelled"
            error != null -> if (isBackup) "Backup Incomplete" else "Restore Incomplete"
            stats.copied == 0 -> "Nothing Copied"
            isBackup -> "Backup Complete"
            else -> "Restore Complete"
        }
        root.addView(label(title, 28f, ON_SURFACE, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(18), 0, 0)
        })
        val message = when {
            cancelled -> "The operation was cancelled. Do not reset the customer phone until a complete backup is done."
            error != null -> "Something went wrong: " + error
            stats.copied == 0 && isBackup -> "No matching files were found. Check that the customer phone is unlocked, File Transfer is allowed, and the correct storage was selected."
            stats.copied == 0 -> "No files were restored. Files that already exist are skipped, never overwritten."
            isBackup -> "All selected customer files are safely saved on this phone."
            else -> "Customer files have been restored to the selected phone."
        }
        root.addView(label(message, 15f, ON_VARIANT).apply {
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(8), dp(8), 0)
        })

        val summary = card()
        val summaryHead = row()
        summaryHead.addView(label(
            if (isBackup) "Backup Summary" else "Restore Summary",
            18f, ON_SURFACE, bold = true
        ).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        summaryHead.addView(badge(
            when {
                success && isBackup -> "Verified"
                success -> "Complete"
                else -> "Incomplete"
            },
            if (success) SUCCESS_CONTAINER else WARNING_CONTAINER,
            if (success) SUCCESS else WARNING
        ))
        summary.addView(summaryHead)
        summary.addView(divider().apply {
            (layoutParams as LinearLayout.LayoutParams).topMargin = dp(12)
        })
        if (isBackup) {
            summary.addView(infoRow("Backup name", backupName))
            summary.addView(divider())
        }
        summary.addView(infoRow(
            if (isBackup) "Total files" else "Total files restored",
            stats.copied.toString() + " files", monoValue = true
        ))
        summary.addView(divider())
        summary.addView(infoRow("Total size", formatSize(stats.bytes), monoValue = true))
        summary.addView(divider())
        summary.addView(infoRow("Date & time", formatDate(System.currentTimeMillis())))
        if (stats.skipped > 0 || stats.failed > 0) {
            summary.addView(divider())
            summary.addView(infoRow("Skipped / Failed", stats.skipped.toString() + " / " + stats.failed, monoValue = true))
        }
        if (location.isNotEmpty()) {
            summary.addView(divider())
            summary.addView(label("Location", 15f, ON_VARIANT).apply { setPadding(0, dp(10), 0, 0) })
            summary.addView(label(location, 12f, INK, mono = true).apply { setPadding(0, dp(4), 0, dp(10)) })
        }
        root.addView(summary)

        if (isBackup && success) {
            val ready = pillButton("Ready to Reset", PRIMARY_CONTAINER, "#FFFFFF")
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
            val home = pillButton("Go Home", CARD, INK, border = OUTLINE_STRONG)
            home.setOnClickListener { showHome() }
            root.addView(home)
        } else if (!isBackup && localBackup != null) {
            val deleteCard = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = rounded(CARD, 16)
                setPadding(dp(16), dp(14), dp(16), dp(14))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(16) }
                isClickable = true
                setOnClickListener { confirmDelete(localBackup) }
            }
            deleteCard.addView(iconTile(android.R.drawable.ic_menu_delete, WARNING_CONTAINER, ERROR))
            val deleteTexts = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), 0, 0, 0)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            deleteTexts.addView(label("Delete Backup", 16f, ERROR, bold = true))
            deleteTexts.addView(label("Delete in front of the customer", 13f, WARNING))
            deleteCard.addView(deleteTexts)
            root.addView(deleteCard)
            val home = pillButton("Go Home", PRIMARY_CONTAINER, "#FFFFFF")
            home.setOnClickListener { showHome() }
            root.addView(home)
        } else {
            val home = pillButton("Go Home", PRIMARY_CONTAINER, "#FFFFFF")
            home.setOnClickListener { showHome() }
            root.addView(home)
        }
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
        showProgress(isBackup = true)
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
                updateProgress(stats, "Copying files", isBackup = true, force = true)
                copyTreeToLocal(source, dest, 0, stats, HashSet(), "")
            } catch (e: Exception) {
                error = e.message ?: e.javaClass.simpleName
            }
            writeManifest(dest, stats, cancelRequested, error)
            updateProgress(stats, "Done", isBackup = true, force = true)
            setBusy(false)
            ui.post {
                showComplete(true, stats, dest.name, dest.absolutePath, dest, cancelRequested, error)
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
                        updateProgress(stats, "Scanning files", isBackup = forBackup)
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
                    stats.current = relPath + name
                    updateProgress(stats, "Copying files", isBackup = true)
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
                    updateProgress(stats, "Copying files", isBackup = true)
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
        val json = "{\"app\":\"SafeShift\",\"version\":\"1.1.0\"," +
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
        showProgress(isBackup = false)
        val stats = Stats()
        executor.execute {
            var error: String? = null
            try {
                val dest = DocumentFile.fromTreeUri(this, destUri)
                    ?: throw IllegalStateException("The destination storage could not be opened")
                if (local != null) {
                    scanLocal(local, 0, stats)
                    stats.startMs = System.currentTimeMillis()
                    updateProgress(stats, "Restoring files", isBackup = false, force = true)
                    copyLocalToTree(local, dest, 0, stats)
                } else if (sourceUri != null) {
                    val source = DocumentFile.fromTreeUri(this, sourceUri)
                        ?: throw IllegalStateException("The backup folder could not be opened")
                    scanTree(source, 0, stats, HashSet(), "", forBackup = false)
                    stats.startMs = System.currentTimeMillis()
                    updateProgress(stats, "Restoring files", isBackup = false, force = true)
                    copyTreeToTree(source, dest, 0, stats, HashSet())
                }
            } catch (e: Exception) {
                error = e.message ?: e.javaClass.simpleName
            }
            updateProgress(stats, "Done", isBackup = false, force = true)
            setBusy(false)
            ui.post {
                showComplete(false, stats, local?.name ?: "", local?.absolutePath ?: "", local, cancelRequested, error)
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
                updateProgress(stats, "Scanning files", isBackup = false)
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
                    updateProgress(stats, "Restoring files", isBackup = false)
                    val created = destDir.createFile(mimeFor(child.name), child.name)
                    if (created == null) { stats.failed++; continue }
                    val output = contentResolver.openOutputStream(created.uri)
                    if (output == null) { stats.failed++; continue }
                    val written = FileInputStream(child).use { ins ->
                        output.use { out -> streamCopy(ins, out) }
                    }
                    if (written < 0) { if (!cancelRequested) stats.failed++ }
                    else { stats.copied++; stats.bytes += written }
                    updateProgress(stats, "Restoring files", isBackup = false)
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
                    updateProgress(stats, "Restoring files", isBackup = false)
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
                    updateProgress(stats, "Restoring files", isBackup = false)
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
        if (seconds <= 0) return "\u2014"
        val m = seconds / 60
        val s = seconds % 60
        return if (m > 0) m.toString() + "m " + s + "s" else s.toString() + "s"
    }

    private fun formatDate(ms: Long): String =
        SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.US).format(Date(ms))

    override fun onDestroy() {
        cancelRequested = true
        executor.shutdownNow()
        super.onDestroy()
    }
}
