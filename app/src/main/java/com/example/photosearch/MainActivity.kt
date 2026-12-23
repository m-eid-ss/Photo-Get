package com.example.photosearch

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.util.LruCache
import android.util.Size
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.*
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private lateinit var index: PhotoIndex
    private lateinit var clip: Clip
    private lateinit var box: EditText
    private lateinit var status: TextView
    private lateinit var more: Button
    private val adapter = Grid()

    // Separate threads so searching works while indexing is running
    private val indexer = Executors.newSingleThreadExecutor()
    private val searcher = Executors.newSingleThreadExecutor()
    private val thumbs = Executors.newFixedThreadPool(3)
    private var indexing = false
    private var all: List<Hit> = emptyList()
    private var shown = 0

    private val translator = Translation.getClient(
        TranslatorOptions.Builder()
            .setSourceLanguage(TranslateLanguage.ARABIC)
            .setTargetLanguage(TranslateLanguage.ENGLISH)
            .build()
    )

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        clip = Clip(applicationContext)
        index = PhotoIndex(applicationContext, clip)

        box = EditText(this).apply {
            hint = "اكتب مثلاً: بنطلون أسود"
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setSingleLine()
            setOnEditorActionListener { _, _, _ -> search(); true }
        }
        val button = Button(this).apply { text = "دوّر"; setOnClickListener { search() } }
        status = TextView(this).apply { setPadding(16, 8, 16, 8) }
        more = Button(this).apply {
            text = "اعرض أكتر"
            visibility = View.GONE
            setOnClickListener { show(shown + 60) }
        }
        val grid = GridView(this).apply {
            numColumns = 3
            horizontalSpacing = 4
            verticalSpacing = 4
            adapter = this@MainActivity.adapter
            setOnItemClickListener { _, _, i, _ ->
                startActivity(Intent(Intent.ACTION_VIEW)
                    .setDataAndType(all[i].uri, "image/*")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            }
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            addView(LinearLayout(context).apply {
                addView(box, LinearLayout.LayoutParams(0, -2, 1f))
                addView(button)
            })
            addView(status)
            addView(grid, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(more)
        })

        if (!hasAccess()) requestPermissions(permissions(), 1)
    }

    private fun permissions() = when {
        Build.VERSION.SDK_INT >= 34 -> arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES)
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    private fun hasAccess() = permissions().any {
        checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
    }

    override fun onResume() {
        super.onResume()
        if (hasAccess()) startIndexing()
    }

    override fun onRequestPermissionsResult(code: Int, p: Array<String>, r: IntArray) {
        if (hasAccess()) startIndexing()
        else status.text = "محتاج إذن الصور. فعّله من إعدادات التطبيق."
    }

    private fun startIndexing() {
        if (indexing) return
        indexing = true
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        status.text = "بجهّز الفهرسة..."
        indexer.execute {
            val message = try {
                val failed = index.sync { done, total ->
                    runOnUiThread { status.text = "بفهرس الصور: $done من $total" }
                }
                if (failed == 0) "جاهز. اكتب ودوّر" else "جاهز. معرفتش أقرا $failed صورة"
            } catch (e: Exception) {
                "حصلت مشكلة: ${e.message}"
            }
            runOnUiThread {
                status.text = message
                indexing = false
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }

    private fun search() {
        val query = box.text.toString().trim()
        if (query.isEmpty()) return
        status.text = "بدوّر..."
        searcher.execute {
            try {
                val english = if (query.any { it in '\u0600'..'\u06FF' }) {
                    Tasks.await(translator.downloadModelIfNeeded())
                    Tasks.await(translator.translate(query))
                } else query
                val hits = index.search(clip.embedText("a photo of $english"))
                runOnUiThread {
                    all = hits
                    // Keep photos whose score is close to the best one
                    val cut = (hits.firstOrNull()?.score ?: 0f) - 0.04f
                    show(hits.count { it.score >= cut }.coerceAtMost(120))
                    status.text = if (hits.isEmpty()) "لسه مفيش صور متفهرسة"
                        else "بدوّر على: $english"
                }
            } catch (e: Exception) {
                runOnUiThread { status.text = "حصلت مشكلة (أول بحث عربي محتاج نت): ${e.message}" }
            }
        }
    }

    private fun show(count: Int) {
        shown = count.coerceAtMost(all.size)
        more.visibility = if (shown < all.size) View.VISIBLE else View.GONE
        adapter.notifyDataSetChanged()
    }

    private inner class Grid : BaseAdapter() {
        private val cache = object : LruCache<String, Bitmap>(32 * 1024 * 1024) {
            override fun sizeOf(key: String, value: Bitmap) = value.byteCount
        }

        override fun getCount() = shown
        override fun getItem(i: Int) = all[i]
        override fun getItemId(i: Int) = i.toLong()

        override fun getView(i: Int, old: View?, parent: ViewGroup): View {
            val view = old as? ImageView ?: ImageView(parent.context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                layoutParams = AbsListView.LayoutParams(-1, parent.width / 3)
            }
            val uri = all[i].uri
            view.tag = uri
            view.setImageBitmap(cache.get(uri.toString()))
            if (cache.get(uri.toString()) == null) thumbs.execute {
                val bitmap = try {
                    contentResolver.loadThumbnail(uri, Size(360, 360), null)
                } catch (e: Exception) { return@execute }
                cache.put(uri.toString(), bitmap)
                view.post { if (view.tag == uri) view.setImageBitmap(bitmap) }
            }
            return view
        }
    }

    override fun onDestroy() {
        indexer.shutdownNow()
        searcher.shutdownNow()
        thumbs.shutdownNow()
        translator.close()
        super.onDestroy()
    }
}
