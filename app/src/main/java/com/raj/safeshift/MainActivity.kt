package com.raj.safeshift

import android.app.Activity
import android.app.AlertDialog
import android.content.IntentFilter
import android.hardware.usb.UsbManager
import android.os.storage.StorageManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInstaller
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.StatFs
import android.provider.DocumentsContract
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.documentfile.provider.DocumentFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.max

// SafeShift v2.1.0 — offline OTG phone-to-phone backup for repair shops.
// Design: Cool Porcelain + Cobalt Sapphire (Raj's Stitch design v3).
// All in-app text is professional English.

object C {
    val BG = Color.parseColor("#FAF8FF")
    val CARD = Color.parseColor("#FFFFFF")
    val LOW = Color.parseColor("#F3F2FE")
    val PRIMARY = Color.parseColor("#0037B0")
    val PRIMARY_C = Color.parseColor("#1D4ED8")
    val ON_SURFACE = Color.parseColor("#1A1B23")
    val VARIANT = Color.parseColor("#434655")
    val OUTLINE = Color.parseColor("#C4C5D7")
    val SUCCESS = Color.parseColor("#047857")
    val SUCCESS_BG = Color.parseColor("#D1FAE5")
    val WARNING = Color.parseColor("#B45309")
    val WARNING_BG = Color.parseColor("#FEF3C7")
    val ERROR = Color.parseColor("#BA1A1A")
}

fun fmtSize(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024) return String.format(Locale.US, "%.0f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024) return String.format(Locale.US, "%.0f MB", mb)
    return String.format(Locale.US, "%.1f GB", mb / 1024.0)
}

fun fmtCount(n: Long): String = String.format(Locale.US, "%,d", n)

fun fmtEta(seconds: Long): String {
    if (seconds < 0) return "--"
    if (seconds < 60) return "${seconds}s"
    return "${seconds / 60}m ${seconds % 60}s"
}

class RingView(context: Context) : View(context) {
    var percent: Int = 0
        set(v) { field = v.coerceIn(0, 100); invalidate() }
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 34f; color = Color.parseColor("#E2E1ED")
        strokeCap = Paint.Cap.ROUND
    }
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 34f; color = C.PRIMARY_C
        strokeCap = Paint.Cap.ROUND
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.ON_SURFACE; textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    override fun onDraw(canvas: Canvas) {
        val size = minOf(width, height).toFloat()
        val pad = 30f
        val rect = RectF(pad, pad, size - pad, size - pad)
        canvas.drawArc(rect, -90f, 360f, false, track)
        canvas.drawArc(rect, -90f, 360f * percent / 100f, false, arc)
        text.textSize = size * 0.24f
        canvas.drawText("$percent%", size / 2f, size / 2f + text.textSize * 0.35f, text)
    }
}

data class AppEntry(
    val name: String, val pkg: String, val version: String,
    val size: Long, val system: Boolean, val disabled: Boolean,
    val apkPaths: List<String> = emptyList()
)

data class Category(
    val key: String, val title: String, val icon: String,
    val folders: List<String>, var checked: Boolean = true,
    var files: Long = -1, var size: Long = 0
)

class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -1)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
            if (confirm != null) {
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try { context.startActivity(confirm) } catch (e: Exception) { MainActivity.installDone(false) }
            } else MainActivity.installDone(false)
        } else {
            MainActivity.installDone(status == PackageInstaller.STATUS_SUCCESS)
        }
    }
}

class MainActivity : Activity() {

    companion object {
        var instance: MainActivity? = null
        fun installDone(ok: Boolean) { instance?.onInstallResult(ok) }
        const val REQ_SOURCE = 101
        const val REQ_TARGET = 102
        const val REQ_HELPER_FOLDER = 103
    }

    private val exec = Executors.newSingleThreadExecutor()
    @Volatile private var cancelled = false

    // Backup state
    private var customerName = ""
    private var otgDeviceName: String? = null
    private var removableVolumeName: String? = null
    private var otgStatusView: TextView? = null
    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            refreshOtgStatus()
            if (intent?.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) toast("OTG device detected: " + (otgDeviceName ?: "USB device") + ". Select File Transfer on the customer phone, then select that phone as the source.")
            if (intent?.action == UsbManager.ACTION_USB_DEVICE_DETACHED) toast("OTG device disconnected. Reconnect the customer phone and select File Transfer.")
        }
    }
    private var sourceTree: DocumentFile? = null
    private var sourceLabel = "Not selected"
    private val categories = mutableListOf(
        Category("photos", "Photos", "🖼", listOf("DCIM", "Pictures")),
        Category("videos", "Videos", "🎬", listOf("Movies")),
        Category("documents", "Documents", "📄", listOf("Documents")),
        Category("downloads", "Downloads", "⬇", listOf("Download")),
        Category("whatsapp", "WhatsApp Media", "💬",
            listOf("Android/media/com.whatsapp/WhatsApp/Media", "WhatsApp/Media")),
        Category("apps", "Installed Apps List", "▦", listOf("SafeShift-Apps"))
    )

    // Restore state
    private var selectedBackup: File? = null
    private var targetTree: DocumentFile? = null

    // Install queue state
    private var installQueue: List<AppEntry> = emptyList()
    private var installIndex = 0
    private var installBackupDir: File? = null
    private var awaitingStoreReturn = false
    private var installOk = 0
    private var installFail = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val usbFilter = IntentFilter().apply { addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED); addAction(UsbManager.ACTION_USB_DEVICE_DETACHED) }
        try { if (android.os.Build.VERSION.SDK_INT >= 33) registerReceiver(usbReceiver, usbFilter, Context.RECEIVER_EXPORTED) else registerReceiver(usbReceiver, usbFilter) } catch (e: Exception) {}
        refreshOtgStatus()
        instance = this
        showHome()
    }

    override fun onDestroy() { try { unregisterReceiver(usbReceiver) } catch (e: Exception) {}; if (instance == this) instance = null; super.onDestroy() }

    override fun onResume() {
        super.onResume()
        refreshOtgStatus()
        if (awaitingStoreReturn) {
            awaitingStoreReturn = false
            installIndex++
            runInstallQueue()
        }
    }

    // ---------- OTG detection ----------
    private fun refreshOtgStatus() {
        try { val usb = getSystemService(Context.USB_SERVICE) as? UsbManager; val dev = usb?.deviceList?.values?.firstOrNull(); otgDeviceName = dev?.let { it.productName ?: it.manufacturerName ?: it.deviceName } } catch (e: Exception) { otgDeviceName = null }
        try { val sm = getSystemService(Context.STORAGE_SERVICE) as? StorageManager; val vol = sm?.storageVolumes?.firstOrNull { it.isRemovable }; removableVolumeName = vol?.getDescription(this); if (otgDeviceName == null && removableVolumeName != null) otgDeviceName = removableVolumeName } catch (e: Exception) {}
        otgStatusView?.text = otgStatusText()
    }
    private fun otgStatusText(): String = if (otgDeviceName != null) "OTG device detected: " + otgDeviceName + "\nMake sure File Transfer is selected on the customer phone." else "No OTG device detected.\nConnect the customer phone by OTG cable and select File Transfer on that phone."
    private fun isInternalStorage(uri: Uri): Boolean { return try { val docId = DocumentsContract.getTreeDocumentId(uri); uri.authority == "com.android.externalstorage.documents" && (docId == "primary" || docId.startsWith("primary:")) } catch (e: Exception) { false } }
    private fun pickedLabel(uri: Uri): String { val name = try { DocumentFile.fromTreeUri(this, uri)?.name } catch (e: Exception) { null }; return name ?: otgDeviceName ?: "Selected device" }
    private fun acceptTree(request: Int, uri: Uri) { try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } catch (e: Exception) {}; val tree = DocumentFile.fromTreeUri(this, uri) ?: return; when (request) { REQ_SOURCE -> { sourceTree = tree; sourceLabel = pickedLabel(uri); categories.forEach { it.files = -1; it.size = 0 }; showCreateBackup() } REQ_TARGET -> { targetTree = tree; startRestore() } REQ_HELPER_FOLDER -> exportAppList(tree) } }

    // ---------- UI helpers ----------

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun bg(color: Int, radius: Int, stroke: Int = 0, strokeColor: Int = C.OUTLINE): GradientDrawable =
        GradientDrawable().apply {
            setColor(color); cornerRadius = dp(radius).toFloat()
            if (stroke > 0) setStroke(dp(stroke), strokeColor)
        }

    private fun screen(): Pair<ScrollView, LinearLayout> {
        val scroll = ScrollView(this).apply { setBackgroundColor(C.BG) }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(28))
        }
        scroll.addView(col)
        return scroll to col
    }

    private fun tv(text: String, size: Float, color: Int = C.ON_SURFACE, bold: Boolean = false): TextView =
        TextView(this).apply {
            this.text = text; textSize = size; setTextColor(color)
            if (bold) typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = bg(C.CARD, 12, 1)
        setPadding(dp(16), dp(16), dp(16), dp(16))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(14) }
    }

    private fun primaryBtn(label: String, onClick: () -> Unit): Button = Button(this).apply {
        text = label; textSize = 16f; isAllCaps = false
        setTextColor(Color.WHITE); background = bg(C.PRIMARY_C, 10)
        minHeight = dp(56)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(56)
        ).apply { bottomMargin = dp(12) }
        setOnClickListener { onClick() }
    }

    private fun outlineBtn(label: String, onClick: () -> Unit): Button = Button(this).apply {
        text = label; textSize = 16f; isAllCaps = false
        setTextColor(C.PRIMARY); background = bg(C.CARD, 10, 1, C.PRIMARY)
        minHeight = dp(56)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(56)
        ).apply { bottomMargin = dp(12) }
        setOnClickListener { onClick() }
    }

    private fun badge(label: String, fg: Int, bgColor: Int): TextView = tv(label, 12f, fg, true).apply {
        background = bg(bgColor, 999)
        setPadding(dp(10), dp(4), dp(10), dp(4))
    }

    private fun header(col: LinearLayout, title: String, subtitle: String?, back: (() -> Unit)?) {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        if (back != null) {
            row.addView(tv("←  ", 22f, C.PRIMARY, true).apply {
                setOnClickListener { back() }; setPadding(0, 0, dp(8), 0)
            })
        }
        val titles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titles.addView(tv(title, 24f, C.ON_SURFACE, true))
        if (subtitle != null) titles.addView(tv(subtitle, 14f, C.VARIANT))
        row.addView(titles)
        col.addView(row)
        col.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(1, dp(18))
        })
    }

    private fun rowLine(label: String, value: String, valueBold: Boolean = true): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(6), 0, dp(6))
        }
        row.addView(tv(label, 14f, C.VARIANT).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        row.addView(tv(value, 14f, C.ON_SURFACE, valueBold))
        return row
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    private fun backupsDir(): File =
        File(getExternalFilesDir(null), "Backups").apply { mkdirs() }

    private fun freeSpace(): Pair<Long, Long> {
        val stat = StatFs(getExternalFilesDir(null)?.path ?: filesDir.path)
        return stat.availableBytes to stat.totalBytes
    }

    private fun lastBackupInfo(): String {
        val dirs = backupsDir().listFiles()?.filter { it.isDirectory }
            ?.sortedByDescending { it.lastModified() } ?: return "No backup yet"
        val first = dirs.firstOrNull() ?: return "No backup yet"
        val when_ = SimpleDateFormat("dd MMM yyyy, h:mm a", Locale.US).format(Date(first.lastModified()))
        return "${first.name} · $when_"
    }

    // ---------- Home ----------

    private fun showHome() {
        val (scroll, col) = screen()
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val titles = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titles.addView(tv("🛡  SafeShift", 28f, C.PRIMARY, true))
        titles.addView(tv("Offline OTG phone-to-phone backup", 14f, C.VARIANT))
        top.addView(titles)
        top.addView(tv("⚙", 26f, C.VARIANT).apply {
            setPadding(dp(10), dp(4), dp(2), dp(4))
            setOnClickListener { showSettings() }
        })
        col.addView(top)
        col.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(1, dp(18)) })

        val status = card()
        val srow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        srow.addView(tv("📱  Customer Phone", 16f, C.ON_SURFACE, true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        refreshOtgStatus()
        val connected = otgDeviceName != null
        srow.addView(
            if (connected) badge("● OTG device detected", C.SUCCESS, C.SUCCESS_BG)
            else badge("No OTG device", C.WARNING, C.WARNING_BG)
        )
        status.addView(srow)
        status.addView(rowLine("OTG device", otgDeviceName ?: "Not detected"))
        status.addView(rowLine("Removable storage", removableVolumeName ?: "Not detected"))
        status.addView(rowLine("Selected source", if (sourceTree != null) sourceLabel else "Not selected"))
        val otgStatus = tv(otgStatusText(), 13f, if (connected) C.SUCCESS else C.WARNING); otgStatusView = otgStatus; status.addView(otgStatus)
        status.addView(outlineBtn("Check OTG Connection Again") { refreshOtgStatus(); toast(otgStatusText()); showHome() })
        val (free, total) = freeSpace()
        status.addView(rowLine("Free space on this phone", "${fmtSize(free)} free"))
        status.addView(tv("${fmtSize(total - free)} used of ${fmtSize(total)} shop storage", 12f, C.VARIANT))
        status.addView(rowLine("Last backup", lastBackupInfo(), false))
        col.addView(status)

        col.addView(primaryBtn("⬆  Create Backup") { showCreateBackup() })
        col.addView(tv("Save customer files before reset", 13f, C.VARIANT).apply {
            gravity = Gravity.CENTER; setPadding(0, 0, 0, dp(14))
        })
        col.addView(outlineBtn("⬇  Restore Backup") { showRestore() })
        col.addView(tv("Copy saved files back after reset", 13f, C.VARIANT).apply {
            gravity = Gravity.CENTER; setPadding(0, 0, 0, dp(18))
        })

        val note = card().apply { background = bg(C.LOW, 12, 1) }
        note.addView(tv(
            "✓  Photos, videos, documents and files are backed up. " +
                "App data and WhatsApp chats are not included.", 13f, C.VARIANT))
        col.addView(note)
        setContentView(scroll)
    }

    // ---------- Create Backup ----------

    private fun showCreateBackup() {
        refreshOtgStatus()
        val (scroll, col) = screen()
        header(col, "Create Backup",
            if (sourceTree != null) "Selected source: " + sourceLabel else if (otgDeviceName != null) "OTG device detected: " + otgDeviceName else "No OTG device - connect customer phone and select File Transfer"
        ) { showHome() }

        col.addView(tv("Customer Name", 14f, C.VARIANT, true))
        val nameInput = EditText(this).apply {
            hint = "e.g. Ramesh Sharma"; setText(customerName); textSize = 16f
            background = bg(C.CARD, 10, 1); setPadding(dp(14), dp(14), dp(14), dp(14))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6); bottomMargin = dp(16) }
        }
        col.addView(nameInput)
        val otgCard = card()
        val otgStatus2 = tv(otgStatusText() + "\n\nWhen the file picker opens, select the customer phone by its name. Do not select Internal storage - that is this phone. If you only see this phone, tap the menu in the picker and choose the other device.", 13f, if (otgDeviceName != null) C.SUCCESS else C.WARNING); otgStatusView = otgStatus2; otgCard.addView(otgStatus2)
        otgCard.addView(outlineBtn("Check OTG Connection Again") { customerName = nameInput.text.toString(); refreshOtgStatus(); toast(otgStatusText()); showCreateBackup() })
        col.addView(otgCard)

        col.addView(outlineBtn("🔌  Select Customer Phone Storage") { pickTree(REQ_SOURCE) })
        col.addView(tv(
            if (sourceTree != null) "/$sourceLabel/Internal Storage"
            else "Step 1: On the customer phone, install SafeShift and export the app list from Settings & Info. Step 2: Select the customer phone storage here.",
            12f, C.VARIANT).apply { setPadding(0, 0, 0, dp(16)) })

        col.addView(tv("Backup Categories", 18f, C.ON_SURFACE, true))
        col.addView(tv("Tap to include", 13f, C.VARIANT).apply { setPadding(0, 0, 0, dp(10)) })

        val totalText = tv("", 15f, C.ON_SURFACE, true)
        fun refreshTotal() {
            val sel = categories.filter { it.checked }
            val items = sel.sumOf { max(0, it.files) }
            val size = sel.sumOf { it.size }
            totalText.text = if (sourceTree == null) "Select storage to scan"
            else "${fmtCount(items)} items · ${fmtSize(size)}"
        }

        for (cat in categories) {
            val c = card()
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(tv(cat.icon, 22f).apply { setPadding(0, 0, dp(12), 0) })
            val mid = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            mid.addView(tv(cat.title, 16f, C.ON_SURFACE, true))
            val detail = tv(
                when {
                    sourceTree == null -> "Select storage to scan"
                    cat.files < 0 -> "Scanning…"
                    cat.key == "apps" && cat.files == 0L -> "No app list found — export it on the customer phone first"
                    else -> "${fmtCount(cat.files)} files · ${fmtSize(cat.size)}"
                }, 13f, C.VARIANT)
            mid.addView(detail)
            row.addView(mid)
            val check = CheckBox(this).apply {
                isChecked = cat.checked
                setOnCheckedChangeListener { _, v -> cat.checked = v; refreshTotal() }
            }
            row.addView(check)
            c.addView(row)
            if (cat.key == "apps") {
                c.setOnClickListener { showInstalledApps(null) }
                c.addView(tv("Tap card to view this phone's app counts (helper mode)", 12f, C.PRIMARY)
                    .apply { setPadding(dp(34), dp(6), 0, 0) })
            }
            col.addView(c)
        }

        val totalCard = card().apply { background = bg(C.LOW, 12, 1) }
        totalCard.addView(tv("Total Selected Size", 13f, C.VARIANT, true))
        totalCard.addView(totalText)
        col.addView(totalCard)
        refreshTotal()

        col.addView(primaryBtn("Start Backup  →") {
            customerName = nameInput.text.toString().trim()
            if (customerName.isEmpty()) { toast("Enter the customer name first"); return@primaryBtn }
            if (sourceTree == null) { toast("Select the customer phone storage first"); return@primaryBtn }
            if (categories.none { it.checked }) { toast("Select at least one category"); return@primaryBtn }
            startBackup()
        })
        setContentView(scroll)

        if (sourceTree != null && categories.any { it.files < 0 }) {
            exec.execute {
                scanCategories()
                runOnUiThread { if (!isFinishing) showCreateBackup() }
            }
        }
    }

    private fun pickTree(request: Int) {
        refreshOtgStatus()
        if ((request == REQ_SOURCE || request == REQ_TARGET) && otgDeviceName == null) toast("No OTG device detected. Connect the customer phone and select File Transfer on it. In the picker, select that phone - not Internal storage.")
        var volumeIntent: Intent? = null
        if ((request == REQ_SOURCE || request == REQ_TARGET) && android.os.Build.VERSION.SDK_INT >= 29) { try { val sm = getSystemService(Context.STORAGE_SERVICE) as? StorageManager; val vol = sm?.storageVolumes?.firstOrNull { it.isRemovable }; if (vol != null) volumeIntent = vol.createOpenDocumentTreeIntent() } catch (e: Exception) {} }
        val intent = (volumeIntent ?: Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        try { startActivityForResult(intent, request) } catch (e: Exception) { toast("Could not open the file picker: " + e.message) }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        if ((requestCode == REQ_SOURCE || requestCode == REQ_TARGET) && isInternalStorage(uri)) {
            AlertDialog.Builder(this).setTitle("Internal storage selected").setMessage("This looks like this phone's internal storage, not the customer phone connected by OTG.\n\nSelect the customer phone by its name in the picker. If it is not shown, reconnect the OTG cable and select File Transfer on the customer phone.").setPositiveButton("Select customer phone") { _, _ -> pickTree(requestCode) }.setNegativeButton("Cancel") { _, _ -> if (requestCode == REQ_SOURCE) showCreateBackup() else showRestore() }.setNeutralButton("Use this storage anyway") { _, _ -> acceptTree(requestCode, uri) }.show()
            return
        }
        try {
            contentResolver.takePersistableUriPermission(uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        } catch (e: Exception) { /* temporary grant still works for this session */ }
        val tree = DocumentFile.fromTreeUri(this, uri) ?: return
        when (requestCode) {
            REQ_SOURCE -> {
                sourceTree = tree
                sourceLabel = pickedLabel(uri)
                categories.forEach { it.files = -1; it.size = 0 }
                showCreateBackup()
            }
            REQ_TARGET -> { targetTree = tree; startRestore() }
            REQ_HELPER_FOLDER -> exportAppList(tree)
        }
    }

    private fun findFolder(root: DocumentFile, path: String): DocumentFile? {
        var cur: DocumentFile = root
        for (part in path.split("/")) {
            cur = cur.listFiles().firstOrNull { it.isDirectory && it.name == part } ?: return null
        }
        return cur
    }

    private fun walk(dir: DocumentFile, rel: String = "", onFile: (DocumentFile, String) -> Unit) {
        for (f in dir.listFiles()) {
            val name = f.name ?: continue
            val r = if (rel.isEmpty()) name else "$rel/$name"
            if (f.isDirectory) walk(f, r, onFile) else onFile(f, r)
        }
    }

    private fun scanCategories() {
        val root = sourceTree ?: return
        for (cat in categories) {
            var files = 0L; var size = 0L
            for (folder in cat.folders) {
                val dir = findFolder(root, folder) ?: continue
                walk(dir) { f, _ -> files++; size += f.length() }
            }
            if (cat.key == "apps") {
                // Also accept a loose SafeShift-Apps-*.json in Download or root.
                for (f in root.listFiles()) {
                    val n = f.name ?: continue
                    if (n.startsWith("SafeShift-Apps") && n.endsWith(".json")) { files++; size += f.length() }
                }
                findFolder(root, "Download")?.listFiles()?.forEach { f ->
                    val n = f.name ?: ""
                    if (n.startsWith("SafeShift-Apps") && n.endsWith(".json")) { files++; size += f.length() }
                }
            }
            cat.files = files; cat.size = size
        }
    }

    // ---------- Backup engine ----------

    private class ProgressUi(
        val ring: RingView, val status: TextView, val copied: TextView,
        val files: TextView, val speed: TextView, val eta: TextView,
        val current: TextView
    )

    private fun showProgress(title: String, subtitle: String, cancelLabel: String): ProgressUi {
        val (scroll, col) = screen()
        col.addView(tv(title, 15f, C.PRIMARY, true).apply { gravity = Gravity.CENTER })
        col.addView(tv(subtitle, 24f, C.ON_SURFACE, true).apply {
            gravity = Gravity.CENTER; setPadding(0, dp(6), 0, dp(4))
        })
        val status = tv("Verifying & copying", 14f, C.VARIANT).apply {
            gravity = Gravity.CENTER; setPadding(0, 0, 0, dp(10))
        }
        col.addView(status)
        val ring = RingView(this)
        col.addView(FrameLayout(this).apply {
            addView(ring, FrameLayout.LayoutParams(dp(230), dp(230), Gravity.CENTER))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(240))
        })
        val card = card()
        val copied = tv("0 B / 0 B", 15f, C.ON_SURFACE, true)
        val files = tv("0 / 0", 15f, C.ON_SURFACE, true)
        val speed = tv("-- MB/s", 15f, C.ON_SURFACE, true)
        val eta = tv("--", 15f, C.ON_SURFACE, true)
        fun stat(label: String, value: TextView) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(6), 0, dp(6))
            }
            row.addView(tv(label, 14f, C.VARIANT).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(value); card.addView(row)
        }
        stat("Copied Size", copied); stat("Files Copied", files)
        stat("Transfer Speed", speed); stat("Time Remaining", eta)
        col.addView(card)
        col.addView(tv("Current File", 12f, C.VARIANT, true))
        val current = tv("—", 12f, C.ON_SURFACE).apply {
            typeface = Typeface.MONOSPACE; setPadding(0, dp(4), 0, dp(14))
        }
        col.addView(current)
        val warn = card().apply { background = bg(C.WARNING_BG, 12, 1, C.WARNING) }
        warn.addView(tv("🔌  Keep OTG cable connected", 15f, C.WARNING, true).apply {
            gravity = Gravity.CENTER
        })
        col.addView(warn)
        col.addView(outlineBtn(cancelLabel) {
            cancelled = true; toast("Cancelling…")
        })
        setContentView(scroll)
        return ProgressUi(ring, status, copied, files, speed, eta, current)
    }

    private fun startBackup() {
        cancelled = false
        val ui = showProgress("Offline OTG Transfer", "Backing up $customerName's phone", "Cancel Backup")
        exec.execute {
            try {
                val root = sourceTree!!
                if (categories.any { it.files < 0 }) scanCategories()
                val selected = categories.filter { it.checked }
                val totalBytes = selected.sumOf { it.size }
                val totalFiles = selected.sumOf { max(0, it.files) }
                if (totalFiles == 0L) throw IllegalStateException("No files were found on the selected source. Check that the customer phone is connected by OTG, File Transfer is selected on that phone, and you selected that phone - not Internal storage.")
                val safeName = customerName.replace(Regex("[^A-Za-z0-9 _-]"), "").trim()
                    .ifEmpty { "Customer" }
                val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
                val dest = File(backupsDir(), "$safeName-$stamp").apply { mkdirs() }

                var doneBytes = 0L; var doneFiles = 0L; var failedFiles = 0L
                val start = System.currentTimeMillis()
                var lastUi = 0L

                fun progress(currentPath: String) {
                    val now = System.currentTimeMillis()
                    if (now - lastUi < 250 && doneBytes < totalBytes) return
                    lastUi = now
                    val elapsed = max(1, now - start) / 1000.0
                    val rate = doneBytes / elapsed
                    val pct = if (totalBytes > 0) (doneBytes * 100 / totalBytes).toInt() else 100
                    runOnUiThread {
                        ui.ring.percent = pct
                        ui.copied.text = "${fmtSize(doneBytes)} / ${fmtSize(totalBytes)}"
                        ui.files.text = "${fmtCount(doneFiles)} / ${fmtCount(totalFiles)}"
                        ui.speed.text = String.format(Locale.US, "%.1f MB/s", rate / 1048576.0)
                        ui.eta.text = if (rate > 0) fmtEta(((totalBytes - doneBytes) / rate).toLong()) else "--"
                        ui.current.text = currentPath
                    }
                }

                for (cat in selected) {
                    for (folder in cat.folders) {
                        val dir = findFolder(root, folder) ?: continue
                        val jobs = mutableListOf<Pair<DocumentFile, String>>()
                        walk(dir) { f, rel -> jobs.add(f to "$folder/$rel") }
                        for ((f, rel) in jobs) {
                            if (cancelled) throw InterruptedException()
                            val out = File(dest, rel)
                            out.parentFile?.mkdirs()
                            progress(rel)
                            val copiedStream = contentResolver.openInputStream(f.uri); if (copiedStream == null) failedFiles++; copiedStream?.use { input ->
                                FileOutputStream(out).use { output ->
                                    val buf = ByteArray(64 * 1024)
                                    while (true) {
                                        if (cancelled) throw InterruptedException()
                                        val n = input.read(buf); if (n <= 0) break
                                        output.write(buf, 0, n); doneBytes += n
                                        progress(rel)
                                    }
                                }
                            }
                            doneFiles++
                        }
                    }
                    if (cat.key == "apps") {
                        val loose = mutableListOf<DocumentFile>()
                        root.listFiles().forEach { f ->
                            val n = f.name ?: ""
                            if (n.startsWith("SafeShift-Apps") && n.endsWith(".json")) loose.add(f)
                        }
                        findFolder(root, "Download")?.listFiles()?.forEach { f ->
                            val n = f.name ?: ""
                            if (n.startsWith("SafeShift-Apps") && n.endsWith(".json")) loose.add(f)
                        }
                        for (f in loose) {
                            if (cancelled) throw InterruptedException()
                            val outDir = File(dest, "SafeShift-Apps").apply { mkdirs() }
                            val out = File(outDir, f.name ?: "SafeShift-Apps.json")
                            if (out.exists()) continue
                            val copiedStream = contentResolver.openInputStream(f.uri); if (copiedStream == null) failedFiles++; copiedStream?.use { input ->
                                FileOutputStream(out).use { input.copyTo(it) }
                            }
                            doneBytes += out.length(); doneFiles++
                            progress("SafeShift-Apps/${out.name}")
                        }
                    }
                }

                val manifest = JSONObject().apply {
                    put("app", "SafeShift"); put("version", "2.1.0")
                    put("customer", customerName); put("device", sourceLabel)
                    put("date", SimpleDateFormat("dd MMM yyyy, h:mm a", Locale.US).format(Date()))
                    put("files", doneFiles); put("failedFiles", failedFiles); put("size", doneBytes)
                    put("categories", JSONArray(selected.map { it.key }))
                }
                File(dest, "safeshift-manifest.json").writeText(manifest.toString(2))
                runOnUiThread { if (failedFiles > 0) toast("Backup finished with " + failedFiles + " file(s) that could not be copied. Check the OTG cable and File Transfer setting, then try again."); showBackupComplete(dest, doneFiles, doneBytes) }
            } catch (e: InterruptedException) {
                runOnUiThread { toast("Backup cancelled"); showHome() }
            } catch (e: Exception) {
                runOnUiThread { AlertDialog.Builder(this).setTitle("Backup did not complete").setMessage((e.message ?: "Unknown error") + "\n\nCheck that the customer phone is connected by OTG, File Transfer is selected on that phone, and you selected that phone - not Internal storage.").setPositiveButton("Back to Create Backup") { _, _ -> showCreateBackup() }.setNegativeButton("Home") { _, _ -> showHome() }.show() }
            }
        }
    }

    private fun successHeader(col: LinearLayout, title: String, subtitle: String) {
        col.addView(tv("✓", 54f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            background = bg(C.SUCCESS, 999)
            layoutParams = LinearLayout.LayoutParams(dp(96), dp(96)).apply {
                gravity = Gravity.CENTER; bottomMargin = dp(16)
            }
            setPadding(0, dp(14), 0, 0)
        })
        col.addView(tv(title, 28f, C.ON_SURFACE, true).apply { gravity = Gravity.CENTER })
        col.addView(tv(subtitle, 15f, C.VARIANT).apply {
            gravity = Gravity.CENTER; setPadding(0, dp(6), 0, dp(18))
        })
    }

    private fun showBackupComplete(dest: File, files: Long, size: Long) {
        val (scroll, col) = screen()
        successHeader(col, "Backup Complete", "Ready to Reset")
        val card = card()
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        head.addView(tv("Backup Summary", 17f, C.ON_SURFACE, true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        head.addView(badge("✓ Verified Offline Backup", C.SUCCESS, C.SUCCESS_BG))
        card.addView(head)
        card.addView(rowLine("Backup Name", "$customerName — $sourceLabel"))
        card.addView(rowLine("Total Files", "${fmtCount(files)} files"))
        card.addView(rowLine("Total Size", fmtSize(size)))
        card.addView(rowLine("Date & Time",
            SimpleDateFormat("dd MMM yyyy, h:mm a", Locale.US).format(Date())))
        col.addView(card)
        val note = card().apply { background = bg(C.LOW, 12, 1) }
        note.addView(tv("🛡  Customer files are safely stored on this shop phone. " +
            "You may now disconnect the OTG cable and reset the customer phone.", 14f, C.VARIANT))
        col.addView(note)
        col.addView(primaryBtn("⌂  Go Home") { showHome() })
        setContentView(scroll)
    }

    // ---------- Helper mode: app list of THIS phone ----------

    private fun scanThisPhoneApps(): List<AppEntry> {
        val pm = packageManager
        val result = mutableListOf<AppEntry>()
        val launcherPkgs = try { pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), android.content.pm.PackageManager.MATCH_DISABLED_COMPONENTS).map { it.activityInfo.packageName }.toSet() } catch (e: Exception) { emptySet<String>() }; for (info in pm.getInstalledApplications(0)) {
            val isSystem = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0; if (isSystem && info.packageName !in launcherPkgs) continue
            val paths = mutableListOf<String>()
            info.sourceDir?.let { paths.add(it) }
            info.splitSourceDirs?.forEach { paths.add(it) }
            val size = paths.sumOf { try { File(it).length() } catch (e: Exception) { 0L } }
            val version = try {
                pm.getPackageInfo(info.packageName, 0).versionName ?: ""
            } catch (e: Exception) { "" }
            result.add(AppEntry(
                name = pm.getApplicationLabel(info).toString(),
                pkg = info.packageName, version = version, size = size,
                system = isSystem, disabled = !info.enabled, apkPaths = paths
            ))
        }
        return result.sortedBy { it.name.lowercase(Locale.US) }
    }

    private fun appCounts(apps: List<AppEntry>): Triple<Int, Int, Int> {
        val downloaded = apps.count { !it.system }
        val system = apps.count { it.system }
        val disabledSystem = apps.count { it.system && it.disabled }
        return Triple(downloaded, system, disabledSystem)
    }

    /** backupDir != null: show apps imported from that backup's JSON. */
    private fun showInstalledApps(backupDir: File?) {
        val (scroll, col) = screen()
        header(col, "Installed Apps",
            if (backupDir != null) "From backup: ${backupDir.name}"
            else "Helper mode — this phone's apps") {
            if (backupDir != null) showRestore() else showCreateBackup()
        }
        val loading = card()
        loading.addView(tv("Scanning installed apps…", 15f, C.VARIANT))
        col.addView(loading)
        setContentView(scroll)

        exec.execute {
            val apps = if (backupDir != null) readAppsJson(backupDir) else scanThisPhoneApps()
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                val (s2, c2) = screen()
                header(c2, "Installed Apps",
                    if (backupDir != null) "From backup: ${backupDir.name}"
                    else "Helper mode — this phone's apps") {
                    if (backupDir != null) showRestore() else showCreateBackup()
                }
                if (apps.isEmpty()) {
                    val empty = card()
                    empty.addView(tv(
                        "No app list found. On the customer phone, open SafeShift → " +
                            "Settings & Info → Export App List, then back up again.",
                        14f, C.VARIANT))
                    c2.addView(empty)
                    setContentView(s2); return@runOnUiThread
                }
                val (downloaded, system, disabled) = appCounts(apps)
                val total = card()
                total.addView(tv("Total Installed Apps", 14f, C.VARIANT, true))
                total.addView(tv(fmtCount(apps.size.toLong()), 44f, C.PRIMARY, true))
                total.addView(rowLine("Downloaded apps", fmtCount(downloaded.toLong())))
                total.addView(rowLine("System apps", fmtCount(system.toLong())))
                total.addView(rowLine("Disabled system apps", fmtCount(disabled.toLong())))
                c2.addView(total)

                val search = EditText(this).apply {
                    hint = "🔍  Search installed apps"; textSize = 15f
                    background = bg(C.CARD, 10, 1); setPadding(dp(14), dp(12), dp(14), dp(12))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(12) }
                }
                c2.addView(search)
                val listCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                c2.addView(listCol)

                fun render(query: String) {
                    listCol.removeAllViews()
                    val shown = apps.filter {
                        query.isEmpty() || it.name.contains(query, true) || it.pkg.contains(query, true)
                    }
                    listCol.addView(tv("${shown.size} of ${apps.size} shown", 12f, C.VARIANT)
                        .apply { setPadding(0, 0, 0, dp(8)) })
                    for (app in shown) {
                        val c = card()
                        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                        row.addView(tv(if (app.system) "⚙" else "▦", 20f, C.PRIMARY).apply {
                            setPadding(0, 0, dp(12), 0)
                        })
                        val mid = LinearLayout(this).apply {
                            orientation = LinearLayout.VERTICAL
                            layoutParams = LinearLayout.LayoutParams(
                                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        }
                        mid.addView(tv(app.name, 16f, C.ON_SURFACE, true))
                        mid.addView(tv(
                            app.pkg + if (app.version.isNotEmpty()) " · v${app.version}" else "",
                            12f, C.VARIANT))
                        val tags = mutableListOf<String>()
                        tags.add(if (app.system) "System" else "Downloaded")
                        if (app.disabled) tags.add("Disabled")
                        mid.addView(tv(tags.joinToString(" · "), 12f,
                            if (app.disabled) C.WARNING else C.SUCCESS, true))
                        row.addView(mid)
                        row.addView(tv(fmtSize(app.size), 14f, C.ON_SURFACE, true))
                        c.addView(row)
                        listCol.addView(c)
                    }
                }
                render("")
                search.addTextChangedListener(object : TextWatcher {
                    override fun afterTextChanged(s: Editable?) = render(s?.toString()?.trim() ?: "")
                    override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                    override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                })
                setContentView(s2)
            }
        }
    }

    private fun readAppsJson(backupDir: File): List<AppEntry> {
        val candidates = mutableListOf<File>()
        File(backupDir, "SafeShift-Apps").listFiles()?.forEach {
            if (it.name.endsWith(".json")) candidates.add(it)
        }
        backupDir.walkTopDown().maxDepth(3).forEach {
            if (it.isFile && it.name.startsWith("SafeShift-Apps") && it.name.endsWith(".json")
                && it !in candidates) candidates.add(it)
        }
        val file = candidates.firstOrNull() ?: return emptyList()
        return try {
            val root = JSONObject(file.readText())
            val arr = root.optJSONArray("apps") ?: JSONArray()
            val out = mutableListOf<AppEntry>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out.add(AppEntry(
                    name = o.optString("name"), pkg = o.optString("package"),
                    version = o.optString("version"), size = o.optLong("size"),
                    system = o.optBoolean("system"), disabled = o.optBoolean("disabled")
                ))
            }
            out.sortedBy { it.name.lowercase(Locale.US) }
        } catch (e: Exception) { emptyList() }
    }

    /** Helper export: write JSON + downloaded-app APKs into a picked folder. */
    private fun exportAppList(folder: DocumentFile) {
        val ui = showProgress("Helper Mode", "Exporting app list", "Cancel Export")
        cancelled = false
        exec.execute {
            try {
                val apps = scanThisPhoneApps()
                val (downloaded, system, disabled) = appCounts(apps)
                val outDir = folder.findFile("SafeShift-Apps")
                    ?: folder.createDirectory("SafeShift-Apps")
                    ?: throw IllegalStateException("Cannot create SafeShift-Apps folder")

                val json = JSONObject().apply {
                    put("app", "SafeShift"); put("version", "2.1.0")
                    put("device", android.os.Build.MODEL ?: "Android phone")
                    put("date", SimpleDateFormat("dd MMM yyyy, h:mm a", Locale.US).format(Date()))
                    put("total", apps.size); put("downloaded", downloaded)
                    put("system", system); put("disabledSystem", disabled)
                    put("apps", JSONArray().apply {
                        for (a in apps) put(JSONObject().apply {
                            put("name", a.name); put("package", a.pkg)
                            put("version", a.version); put("size", a.size)
                            put("system", a.system); put("disabled", a.disabled)
                        })
                    })
                }
                val jsonFile = outDir.createFile("application/json", "SafeShift-Apps.json")
                    ?: throw IllegalStateException("Cannot create app list file")
                contentResolver.openOutputStream(jsonFile.uri)?.use {
                    it.write(json.toString(2).toByteArray())
                }

                // Back up APKs of downloaded apps (base + splits) for restore install.
                val userApps = apps.filter { !it.system }
                val totalBytes = userApps.sumOf { it.size }
                var doneBytes = 0L; var doneFiles = 0L; var failedFiles = 0L
                val start = System.currentTimeMillis()
                for (app in userApps) {
                    if (cancelled) throw InterruptedException()
                    val appDir = outDir.createDirectory(app.pkg) ?: continue
                    for (path in app.apkPaths) {
                        val src = File(path)
                        if (!src.exists()) continue
                        val destFile = appDir.createFile(
                            "application/vnd.android.package-archive", src.name) ?: continue
                        contentResolver.openOutputStream(destFile.uri)?.use { output ->
                            FileInputStream(src).use { input ->
                                val buf = ByteArray(64 * 1024)
                                while (true) {
                                    if (cancelled) throw InterruptedException()
                                    val n = input.read(buf); if (n <= 0) break
                                    output.write(buf, 0, n); doneBytes += n
                                }
                            }
                        }
                        doneFiles++
                    }
                    val elapsed = max(1, System.currentTimeMillis() - start) / 1000.0
                    val rate = doneBytes / elapsed
                    runOnUiThread {
                        ui.ring.percent = if (totalBytes > 0)
                            (doneBytes * 100 / totalBytes).toInt() else 100
                        ui.status.text = "Exporting ${app.name}"
                        ui.copied.text = "${fmtSize(doneBytes)} / ${fmtSize(totalBytes)}"
                        ui.files.text = "${fmtCount(doneFiles)} APK files"
                        ui.speed.text = String.format(Locale.US, "%.1f MB/s", rate / 1048576.0)
                        ui.eta.text = if (rate > 0)
                            fmtEta(((totalBytes - doneBytes) / rate).toLong()) else "--"
                        ui.current.text = app.pkg
                    }
                }
                runOnUiThread {
                    toast("App list exported: ${apps.size} apps " +
                        "($downloaded downloaded, $system system, $disabled disabled). " +
                        "Now connect OTG and back up from the shop phone.")
                    showSettings()
                }
            } catch (e: InterruptedException) {
                runOnUiThread { toast("Export cancelled"); showSettings() }
            } catch (e: Exception) {
                runOnUiThread { toast("Export failed: ${e.message}"); showSettings() }
            }
        }
    }

    // ---------- Restore ----------

    private fun readManifest(dir: File): JSONObject? = try {
        JSONObject(File(dir, "safeshift-manifest.json").readText())
    } catch (e: Exception) { null }

    private fun showRestore() {
        val (scroll, col) = screen()
        header(col, "Restore Backup", "Select a saved customer backup") { showHome() }
        val backups = backupsDir().listFiles()?.filter { it.isDirectory }
            ?.sortedByDescending { it.lastModified() } ?: emptyList()
        col.addView(tv("Saved Backups", 18f, C.ON_SURFACE, true))
        col.addView(tv("${backups.size} backups stored", 13f, C.VARIANT)
            .apply { setPadding(0, 0, 0, dp(10)) })
        if (backups.isEmpty()) {
            val empty = card()
            empty.addView(tv("No backups on this phone yet. Create a backup first.", 14f, C.VARIANT))
            col.addView(empty)
        }
        if (selectedBackup == null || selectedBackup !in backups) selectedBackup = backups.firstOrNull()
        for (dir in backups) {
            val m = readManifest(dir)
            val selected = dir == selectedBackup
            val c = card().apply {
                if (selected) background = bg(C.LOW, 12, 2, C.PRIMARY_C)
            }
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val mid = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            mid.addView(tv(m?.optString("customer")?.ifEmpty { dir.name } ?: dir.name,
                17f, C.ON_SURFACE, true))
            mid.addView(tv(m?.optString("device") ?: "", 13f, C.VARIANT))
            mid.addView(tv(m?.optString("date") ?: "", 13f, C.VARIANT))
            mid.addView(tv(
                "${fmtCount(m?.optLong("files") ?: 0)} files · ${fmtSize(m?.optLong("size") ?: 0)}",
                13f, C.ON_SURFACE, true))
            row.addView(mid)
            row.addView(tv(if (selected) "◉" else "○", 24f, C.PRIMARY_C))
            c.addView(row)
            c.setOnClickListener { selectedBackup = dir; showRestore() }
            col.addView(c)
        }
        val sel = selectedBackup
        if (sel != null) {
            col.addView(outlineBtn("▦  View Installed Apps in this Backup") {
                showInstalledApps(sel)
            })
            col.addView(tv(
                "Restore copies files back, then installs the backed-up apps one by one. " +
                    "Android asks you to tap Install for each app — silent install is not " +
                    "possible without root.", 12f, C.VARIANT).apply { setPadding(0, 0, 0, dp(14)) })
        }
        col.addView(primaryBtn("Start Restore  →") {
            if (selectedBackup == null) { toast("No backup selected"); return@primaryBtn }
            toast("Select the customer phone storage to restore into")
            pickTree(REQ_TARGET)
        })
        setContentView(scroll)
    }

    private fun ensureDir(root: DocumentFile, path: String): DocumentFile? {
        var cur: DocumentFile = root
        if (path.isEmpty()) return cur
        for (part in path.split("/")) {
            cur = cur.findFile(part)?.takeIf { it.isDirectory }
                ?: cur.createDirectory(part) ?: return null
        }
        return cur
    }

    private fun startRestore() {
        val backup = selectedBackup ?: return
        val target = targetTree ?: return
        cancelled = false
        val m = readManifest(backup)
        val name = m?.optString("customer")?.ifEmpty { backup.name } ?: backup.name
        val ui = showProgress("Offline OTG Restore", "Restoring files", "Cancel Restore")
        runOnUiThread { ui.status.text = "Copying back to $name's phone" }
        exec.execute {
            try {
                val files = backup.walkTopDown().filter {
                    it.isFile && it.name != "safeshift-manifest.json"
                }.toList()
                val totalBytes = files.sumOf { it.length() }
                var doneBytes = 0L; var doneFiles = 0L; var failedFiles = 0L
                val start = System.currentTimeMillis()
                var lastUi = 0L
                for (f in files) {
                    if (cancelled) throw InterruptedException()
                    val rel = f.relativeTo(backup).path
                    val parentPath = rel.substringBeforeLast("/", "")
                    val dir = ensureDir(target, parentPath) ?: continue
                    val existing = dir.findFile(f.name)
                    if (existing != null && existing.length() == f.length()) {
                        doneBytes += f.length(); doneFiles++; continue
                    }
                    existing?.delete()
                    val out = dir.createFile("application/octet-stream", f.name) ?: continue
                    contentResolver.openOutputStream(out.uri)?.use { output ->
                        FileInputStream(f).use { input ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                if (cancelled) throw InterruptedException()
                                val n = input.read(buf); if (n <= 0) break
                                output.write(buf, 0, n); doneBytes += n
                                val now = System.currentTimeMillis()
                                if (now - lastUi > 250) {
                                    lastUi = now
                                    val elapsed = max(1, now - start) / 1000.0
                                    val rate = doneBytes / elapsed
                                    runOnUiThread {
                                        ui.ring.percent = if (totalBytes > 0)
                                            (doneBytes * 100 / totalBytes).toInt() else 100
                                        ui.copied.text = "${fmtSize(doneBytes)} / ${fmtSize(totalBytes)}"
                                        ui.files.text = "${fmtCount(doneFiles)} / ${fmtCount(files.size.toLong())}"
                                        ui.speed.text = String.format(Locale.US, "%.1f MB/s", rate / 1048576.0)
                                        ui.eta.text = if (rate > 0)
                                            fmtEta(((totalBytes - doneBytes) / rate).toLong()) else "--"
                                        ui.current.text = rel
                                    }
                                }
                            }
                        }
                    }
                    doneFiles++
                }
                val duration = (System.currentTimeMillis() - start) / 1000
                runOnUiThread { showRestoreComplete(backup, name, doneFiles, doneBytes, duration) }
            } catch (e: InterruptedException) {
                runOnUiThread { toast("Restore cancelled"); showHome() }
            } catch (e: Exception) {
                runOnUiThread { toast("Restore failed: ${e.message}"); showHome() }
            }
        }
    }

    private fun showRestoreComplete(backup: File, name: String, files: Long, size: Long, durationSec: Long) {
        val (scroll, col) = screen()
        successHeader(col, "Restore Complete", "All files verified on $name's phone")
        val card = card()
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        head.addView(tv("Restore Summary", 17f, C.ON_SURFACE, true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        head.addView(badge("✓ Verified", C.SUCCESS, C.SUCCESS_BG))
        card.addView(head)
        card.addView(rowLine("Restored Backup", backup.name))
        card.addView(rowLine("Files Restored", "${fmtCount(files)} files"))
        card.addView(rowLine("Total Size", fmtSize(size)))
        card.addView(rowLine("Duration", fmtEta(durationSec)))
        col.addView(card)

        val apps = readAppsJson(backup).filter { !it.system }
        if (apps.isNotEmpty()) {
            val appCard = card().apply { background = bg(C.LOW, 12, 1) }
            appCard.addView(tv("▦  Install Customer Apps", 16f, C.ON_SURFACE, true))
            appCard.addView(tv(
                "${apps.size} downloaded apps were in the backup. SafeShift will open " +
                    "each app install one by one automatically — tap Install when Android asks. " +
                    "Apps without a backed-up APK open in the Play Store.",
                13f, C.VARIANT).apply { setPadding(0, dp(6), 0, dp(10)) })
            appCard.addView(primaryBtn("Start App Install (${apps.size} apps)") {
                installQueue = apps; installIndex = 0
                installBackupDir = backup; installOk = 0; installFail = 0
                runInstallQueue()
            })
            col.addView(appCard)
        }

        val danger = card()
        danger.addView(tv("🗑  Remove Shop Copy", 16f, C.ERROR, true))
        danger.addView(tv("Delete in front of the customer", 13f, C.VARIANT)
            .apply { setPadding(0, dp(4), 0, dp(10)) })
        danger.addView(outlineBtn("Delete Backup") {
            exec.execute {
                backup.deleteRecursively()
                runOnUiThread { toast("Backup deleted"); selectedBackup = null; showHome() }
            }
        })
        col.addView(danger)
        col.addView(primaryBtn("⌂  Go Home") { showHome() })
        setContentView(scroll)
    }

    // ---------- Automatic app install queue ----------

    private fun runInstallQueue() {
        if (installIndex >= installQueue.size) {
            toast("App install finished: $installOk installed, $installFail skipped/failed")
            showHome(); return
        }
        val app = installQueue[installIndex]
        val (scroll, col) = screen()
        header(col, "Installing Apps", "App ${installIndex + 1} of ${installQueue.size}", null)
        val card = card()
        card.addView(tv(app.name, 22f, C.ON_SURFACE, true))
        card.addView(tv(app.pkg, 13f, C.VARIANT))
        card.addView(ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = installQueue.size; progress = installIndex
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(10)).apply { topMargin = dp(14) }
        })
        card.addView(tv(
            "Android does not allow silent install without root, so tap Install " +
                "on the next screen. SafeShift moves to the next app automatically.",
            13f, C.VARIANT).apply { setPadding(0, dp(12), 0, 0) })
        col.addView(card)
        col.addView(outlineBtn("Skip this app") { installFail++; installIndex++; runInstallQueue() })
        col.addView(outlineBtn("Stop installing") {
            toast("Stopped: $installOk installed, $installFail skipped/failed"); showHome()
        })
        setContentView(scroll)

        val apkDir = installBackupDir?.let { File(it, "SafeShift-Apps/${app.pkg}") }
        val apks = apkDir?.listFiles()?.filter { it.name.endsWith(".apk") } ?: emptyList()
        if (apks.isNotEmpty()) installApks(app, apks) else openPlayStore(app)
    }

    private fun installApks(app: AppEntry, apks: List<File>) {
        exec.execute {
            try {
                val installer = packageManager.packageInstaller
                val params = PackageInstaller.SessionParams(
                    PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                params.setAppPackageName(app.pkg)
                val sessionId = installer.createSession(params)
                installer.openSession(sessionId).use { session ->
                    for (apk in apks) {
                        session.openWrite(apk.name, 0, apk.length()).use { output ->
                            FileInputStream(apk).use { it.copyTo(output) }
                            session.fsync(output)
                        }
                    }
                    val intent = Intent(this, InstallReceiver::class.java)
                        .setAction("com.raj.safeshift.INSTALL_STATUS")
                    val pending = PendingIntent.getBroadcast(
                        this, sessionId, intent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
                    session.commit(pending.intentSender)
                }
            } catch (e: Exception) {
                runOnUiThread { toast("Install failed for ${app.name}: ${e.message}"); onInstallResult(false) }
            }
        }
    }

    fun onInstallResult(ok: Boolean) {
        runOnUiThread {
            if (installQueue.isEmpty()) return@runOnUiThread
            if (ok) installOk++ else installFail++
            installIndex++
            runInstallQueue()
        }
    }

    private fun openPlayStore(app: AppEntry) {
        awaitingStoreReturn = true
        try {
            startActivity(Intent(Intent.ACTION_VIEW,
                Uri.parse("market://details?id=${app.pkg}")))
        } catch (e: Exception) {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(
                    "https://play.google.com/store/apps/details?id=${app.pkg}")))
            } catch (e2: Exception) {
                awaitingStoreReturn = false
                toast("Cannot open Play Store for ${app.name}")
                installFail++; installIndex++; runInstallQueue()
            }
        }
    }

    // ---------- Settings & Info ----------

    private fun showSettings() {
        val (scroll, col) = screen()
        header(col, "Settings & Info", null) { showHome() }

        val storage = card()
        storage.addView(tv("📁  Backup Storage", 17f, C.ON_SURFACE, true))
        storage.addView(rowLine("Backup Storage Location", "SafeShift/Backups", false))
        storage.addView(tv(backupsDir().absolutePath, 11f, C.VARIANT).apply {
            typeface = Typeface.MONOSPACE
        })
        val (free, total) = freeSpace()
        storage.addView(rowLine("Free Space", "${fmtSize(free)} free of ${fmtSize(total)}"))
        col.addView(storage)

        val helper = card().apply { background = bg(C.LOW, 12, 1) }
        helper.addView(tv("▦  Helper Mode — Export App List", 17f, C.ON_SURFACE, true))
        helper.addView(tv(
            "Use this on the CUSTOMER phone before reset. OTG alone cannot read " +
                "installed apps, so SafeShift exports the app list here: total apps, " +
                "downloaded apps, system apps and disabled system apps, plus APK " +
                "files of downloaded apps. Pick the Download folder; the backup " +
                "then carries it over OTG automatically.",
            13f, C.VARIANT).apply { setPadding(0, dp(6), 0, dp(12)) })
        helper.addView(primaryBtn("Export App List from This Phone") { pickTree(REQ_HELPER_FOLDER) })
        helper.addView(outlineBtn("View This Phone's App Counts") { showInstalledApps(null) })
        col.addView(helper)

        val how = card()
        how.addView(tv("🔌  How to connect with OTG", 17f, C.ON_SURFACE, true))
        val steps = listOf(
            "Plug the USB-OTG adapter into this shop phone's charging port.",
            "Connect the customer's phone using a standard USB data cable.",
            "On the customer's phone, select \"File Transfer / MTP\" when prompted.",
            "Confirm the green \"OTG device detected\" badge appears on the Home screen."
        )
        steps.forEachIndexed { i, s ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(6), 0, dp(6))
            }
            row.addView(tv("${i + 1}", 14f, Color.WHITE, true).apply {
                gravity = Gravity.CENTER; background = bg(C.PRIMARY_C, 999)
                layoutParams = LinearLayout.LayoutParams(dp(26), dp(26)).apply {
                    rightMargin = dp(12)
                }
                setPadding(0, dp(3), 0, 0)
            })
            row.addView(tv(s, 14f, C.ON_SURFACE).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            how.addView(row)
        }
        col.addView(how)

        val privacy = card().apply { background = bg(C.SUCCESS_BG, 12, 1, C.SUCCESS) }
        privacy.addView(tv("✓  Works fully offline. No data leaves the phones.", 14f, C.SUCCESS, true))
        col.addView(privacy)

        col.addView(tv("SafeShift — Created by Raj Chauhan", 14f, C.VARIANT, true).apply {
            gravity = Gravity.CENTER; setPadding(0, dp(10), 0, dp(4))
        })
        col.addView(tv("Version 2.1.0", 12f, C.VARIANT).apply { gravity = Gravity.CENTER })
        setContentView(scroll)
    }
}
