package com.example.mushaf

import android.app.AlertDialog
import android.content.Context
import android.graphics.*
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.MotionEvent
import android.view.View
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.documentfile.provider.DocumentFile
import org.json.JSONArray
import java.io.File
import kotlin.math.hypot

val IMG_EXT = setOf("jpg", "jpeg", "png", "webp")

// 2.jpg < 10.jpg gibi doğal sıralama
val natural = Comparator<String> { a, b ->
    val re = Regex("\\d+|\\D+")
    val ra = re.findAll(a.lowercase()).map { it.value }.toList()
    val rb = re.findAll(b.lowercase()).map { it.value }.toList()
    var i = 0
    while (i < ra.size && i < rb.size) {
        val x = ra[i]; val y = rb[i]
        val c = if (x[0].isDigit() && y[0].isDigit()) x.toBigInteger().compareTo(y.toBigInteger()) else x.compareTo(y)
        if (c != 0) return@Comparator c
        i++
    }
    ra.size - rb.size
}

class MainActivity : ComponentActivity() {
    private val booksDir by lazy { File(getExternalFilesDir(null), "books").apply { mkdirs() } }
    private var inReader = false
    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { it?.let(::importFolder) }

    override fun onCreate(b: Bundle?) { super.onCreate(b); showLibrary() }

    @Deprecated("Deprecated")
    override fun onBackPressed() { if (inReader) showLibrary() else super.onBackPressed() }

    private fun showLibrary() {
        inReader = false
        val names = booksDir.listFiles { f -> f.isDirectory }?.map { it.name }?.sortedWith(natural) ?: emptyList()
        val list = ListView(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_list_item_1, names)
            setOnItemClickListener { _, _, i, _ -> openBook(names[i]) }
        }
        val add = Button(this).apply { text = "Kitap ekle (fotoğraf klasörü seç)"; setOnClickListener { picker.launch(null) } }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(add); addView(list)
        })
    }

    private fun importFolder(uri: Uri) {
        val dir = DocumentFile.fromTreeUri(this, uri) ?: return
        val dest = File(booksDir, dir.name ?: "kitap").apply { mkdirs() }
        Toast.makeText(this, "Kopyalanıyor...", Toast.LENGTH_SHORT).show()
        Thread {
            dir.listFiles().forEach { f ->
                val n = f.name ?: return@forEach
                if (f.isFile && n.substringAfterLast('.', "").lowercase() in IMG_EXT) {
                    contentResolver.openInputStream(f.uri)?.use { i -> File(dest, n).outputStream().use { o -> i.copyTo(o) } }
                }
            }
            runOnUiThread { showLibrary() }
        }.start()
    }

    private fun openBook(name: String) {
        inReader = true
        val files = File(booksDir, name).listFiles { f -> f.extension.lowercase() in IMG_EXT }
            ?.sortedWith { a, b -> natural.compare(a.name, b.name) } ?: emptyList()
        val notes = File(getExternalFilesDir(null), "notes/$name").apply { mkdirs() }
        val prefs = getSharedPreferences("p", Context.MODE_PRIVATE)
        val pv = PageView(this, notes).apply { this.files = files }
        val info = Button(this)
        pv.onPage = { prefs.edit().putInt("last_$name", it).apply(); info.text = "${it + 1}/${files.size}" }
        fun btn(t: String, a: (Button) -> Unit) = Button(this).apply { text = t; setOnClickListener { a(this) } }
        info.setOnClickListener {
            val et = EditText(this).apply { inputType = InputType.TYPE_CLASS_NUMBER }
            AlertDialog.Builder(this).setTitle("Sayfaya git").setView(et)
                .setPositiveButton("Git") { _, _ -> et.text.toString().toIntOrNull()?.let { pv.goTo(it - 1) } }.show()
        }
        val bar = LinearLayout(this).apply {
            addView(btn("Kitaplar") { showLibrary() })
            addView(btn("◀ Sonraki") { pv.goTo(pv.index + 1) })
            addView(info)
            addView(btn("Önceki ▶") { pv.goTo(pv.index - 1) })
            addView(btn("Kalem") { b -> pv.eraser = !pv.eraser; b.text = if (pv.eraser) "Silgi" else "Kalem" })
            addView(btn("Geri al") { pv.undo() })
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(pv, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(bar)
        })
        pv.post { pv.goTo(prefs.getInt("last_$name", 0)) }
    }
}

class PageView(ctx: Context, private val notesDir: File) : View(ctx) {
    var files: List<File> = emptyList()
    var index = 0
    var eraser = false
    var onPage: ((Int) -> Unit)? = null
    private var bmp: Bitmap? = null
    private val dest = RectF()
    private val strokes = mutableListOf<MutableList<PointF>>() // 0..1 normalize koordinat
    private var cur: MutableList<PointF>? = null
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK; style = Paint.Style.STROKE; strokeWidth = 3f
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private var downX = 0f; private var downY = 0f; private var downT = 0L

    private fun noteFile() = File(notesDir, files[index].name + ".json")

    private fun saveNotes() {
        if (files.isEmpty() || index !in files.indices) return
        val arr = JSONArray()
        strokes.forEach { s -> arr.put(JSONArray().also { a -> s.forEach { p -> a.put(JSONArray().put(p.x.toDouble()).put(p.y.toDouble())) } }) }
        noteFile().writeText(arr.toString())
    }

    private fun loadNotes() {
        strokes.clear()
        val f = noteFile()
        if (!f.exists()) return
        val arr = JSONArray(f.readText())
        for (i in 0 until arr.length()) {
            val s = arr.getJSONArray(i)
            strokes.add(MutableList(s.length()) { j -> PointF(s.getJSONArray(j).getDouble(0).toFloat(), s.getJSONArray(j).getDouble(1).toFloat()) })
        }
    }

    fun goTo(i: Int) {
        if (files.isEmpty()) return
        saveNotes()
        index = i.coerceIn(0, files.size - 1)
        load()
        onPage?.invoke(index)
    }

    private fun load() {
        if (width == 0 || files.isEmpty()) return
        val f = files[index]
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        var s = 1
        while (o.outWidth / (s * 2) >= width * 1.5 && o.outHeight / (s * 2) >= height * 1.5) s *= 2
        bmp = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = s })
        bmp?.let {
            // ekrana tam sığdır (fit-center), kaydırma yok
            val sc = minOf(width.toFloat() / it.width, height.toFloat() / it.height)
            val w = it.width * sc; val h = it.height * sc
            dest.set((width - w) / 2, (height - h) / 2, (width + w) / 2, (height + h) / 2)
        }
        loadNotes()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { load() }

    fun undo() { if (strokes.isNotEmpty()) { strokes.removeAt(strokes.size - 1); saveNotes(); invalidate() } }

    override fun onDraw(c: Canvas) {
        c.drawColor(Color.WHITE)
        bmp?.let { c.drawBitmap(it, null, dest, null) }
        for (s in strokes + listOfNotNull(cur)) {
            val p = Path()
            s.forEachIndexed { i, pt ->
                val x = dest.left + pt.x * dest.width(); val y = dest.top + pt.y * dest.height()
                if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
            }
            c.drawPath(p, pen)
        }
    }

    private fun norm(x: Float, y: Float) = PointF((x - dest.left) / dest.width(), (y - dest.top) / dest.height())

    private fun erase(x: Float, y: Float) {
        val r = 30f
        val before = strokes.size
        strokes.removeAll { s -> s.any { hypot(dest.left + it.x * dest.width() - x, dest.top + it.y * dest.height() - y) < r } }
        if (strokes.size != before) { saveNotes(); invalidate() }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val t = e.getToolType(0)
        val stylus = t == MotionEvent.TOOL_TYPE_STYLUS || t == MotionEvent.TOOL_TYPE_ERASER
        if (stylus) {
            if (eraser || t == MotionEvent.TOOL_TYPE_ERASER) {
                if (e.actionMasked == MotionEvent.ACTION_DOWN || e.actionMasked == MotionEvent.ACTION_MOVE) erase(e.x, e.y)
                return true
            }
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> cur = mutableListOf(norm(e.x, e.y))
                MotionEvent.ACTION_MOVE -> {
                    for (h in 0 until e.historySize) cur?.add(norm(e.getHistoricalX(h), e.getHistoricalY(h)))
                    cur?.add(norm(e.x, e.y)); invalidate()
                }
                MotionEvent.ACTION_UP -> { cur?.let { strokes.add(it) }; cur = null; saveNotes(); invalidate() }
            }
            return true
        }
        // Parmak: kenara dokunarak sayfa çevir (Arapça kitap: sol kenar = sonraki sayfa)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y; downT = e.eventTime }
            MotionEvent.ACTION_UP -> if (hypot(e.x - downX, e.y - downY) < 25 && e.eventTime - downT < 400) {
                if (e.x < width * 0.3f) goTo(index + 1) else if (e.x > width * 0.7f) goTo(index - 1)
            }
        }
        return true
    }
}
