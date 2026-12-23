package com.example.photosearch

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.util.LruCache
import android.util.Size
import android.view.View
import android.view.ViewGroup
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
    private lateinit var progress: ProgressBar
    private lateinit var progressText: TextView
    private val handler = Handler(Looper.getMainLooper())
    private val poll = object : Runnable {
        override fun run() {
            val s = IndexService.state
            progressText.text = s.message
            progressText.visibility = if (s.message.isEmpty()) View.GONE else View.VISIBLE
            progress.visibility = if (s.running) View.VISIBLE else View.GONE
            progress.isIndeterminate = s.total == 0
            progress.max = s.total
            progress.progress = s.done
            handler.postDelayed(this, 500)
        }
    }
    private val adapter = Grid()

    private val searcher = Executors.newSingleThreadExecutor()
    private val thumbs = Executors.newFixedThreadPool(3)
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
        clip = Shared.clip(this)
        index = Shared.index(this)
        buildUi()
        if (!hasAccess()) requestPermissions(permissions() + notificationPermission(), 1)
        else if (notificationPermission().any { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED })
            requestPermissions(notificationPermission(), 2)
    }

    private fun notificationPermission() =
        if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.POST_NOTIFICATIONS)
        else emptyArray()

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    private fun buildUi() {
        val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
            Configuration.UI_MODE_NIGHT_YES
        val background = Color.parseColor(if (dark) "#121318" else "#F7F7FB")
        val surface = Color.parseColor(if (dark) "#23252E" else "#FFFFFF")
        val ink = Color.parseColor(if (dark) "#F1F1F5" else "#1B1C22")
        val accent = Color.parseColor("#5B5BD6")

        val title = TextView(this).apply {
            text = "دوّر في صورك"
            textSize = 26f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(ink)
            setPadding(dp(4), dp(12), dp(4), dp(12))
        }
        box = EditText(this).apply {
            hint = "اكتب مثلاً: بنطلون أسود"
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setSingleLine()
            setTextColor(ink)
            setHintTextColor(Color.GRAY)
            this.background = rounded(surface, 28)
            setPadding(dp(20), dp(14), dp(20), dp(14))
            setOnEditorActionListener { _, _, _ -> search(); true }
        }
        val button = Button(this).apply {
            text = "دوّر"
            setTextColor(Color.WHITE)
            this.background = rounded(accent, 28)
            stateListAnimator = null
            setOnClickListener { search() }
        }
        val chips = LinearLayout(this)
        for (word in listOf("سماء زرقاء", "بنطلون أسود", "أكل", "بحر", "عربية", "قطة")) {
            val chip = TextView(this).apply {
                text = word
                setTextColor(ink)
                this.background = rounded(surface, 20)
                setPadding(dp(16), dp(8), dp(16), dp(8))
                setOnClickListener { box.setText(word); search() }
            }
            chips.addView(chip, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) })
        }
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            progressTintList = ColorStateList.valueOf(accent)
        }
        progressText = TextView(this).apply { textSize = 12f; setTextColor(Color.GRAY) }
        status = TextView(this).apply {
            text = "اكتب اللي بتدوّر عليه"
            setTextColor(ink)
            setPadding(dp(4), dp(8), dp(4), dp(8))
        }
        more = Button(this).apply {
            text = "اعرض أكتر"
            visibility = View.GONE
            setOnClickListener { show(shown + 60) }
        }
        val grid = GridView(this).apply {
            numColumns = 3
            horizontalSpacing = dp(6)
            verticalSpacing = dp(6)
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
            setBackgroundColor(background)
            setPadding(dp(12), 0, dp(12), 0)
            addView(title)
            addView(LinearLayout(context).apply {
                addView(box, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
                addView(button, LinearLayout.LayoutParams(dp(80), -1))
            })
            addView(HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                setPadding(0, dp(10), 0, dp(6))
                addView(chips)
            })
            addView(progress, LinearLayout.LayoutParams(-1, -2))
            addView(progressText)
            addView(status)
            addView(grid, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(more)
        })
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
        handler.post(poll)
    }

    override fun onPause() {
        handler.removeCallbacks(poll)
        super.onPause()
    }

    override fun onRequestPermissionsResult(code: Int, p: Array<String>, r: IntArray) {
        if (hasAccess()) startIndexing()
        else status.text = "محتاج إذن الصور. فعّله من إعدادات التطبيق."
    }

    private fun startIndexing() {
        startForegroundService(Intent(this, IndexService::class.java))
    }

    private fun search() {
        val query = box.text.toString().trim()
        if (query.isEmpty()) return
        status.text = "بدوّر..."
        searcher.execute {
            try {
                val english = if (query.any { it in '\u0600'..'\u06FF' }) {
                    ArabicQuery.toEnglish(query) ?: run {
                    Tasks.await(translator.downloadModelIfNeeded())
                    Tasks.await(translator.translate(query))
                    }
                } else query
                val hits = index.search(clip.embedText(english))
                runOnUiThread {
                    all = hits
                    // Keep photos whose score is close to the best one
                    val cut = (hits.firstOrNull()?.score ?: 0f) - 0.025f
                    show(hits.count { it.score >= cut }.coerceAtMost(60))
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
                background = rounded(Color.argb(40, 128, 128, 128), 14)
                clipToOutline = true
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
        searcher.shutdownNow()
        thumbs.shutdownNow()
        translator.close()
        super.onDestroy()
    }
}
