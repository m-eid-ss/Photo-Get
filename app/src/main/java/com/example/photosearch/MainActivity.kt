package com.example.photosearch

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.*
import android.provider.MediaStore
import android.speech.RecognizerIntent
import android.util.LruCache
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.*
import com.example.photosearch.R
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.nl.translate.*
import java.util.concurrent.Executors

private val BG = Color.parseColor("#0F111A")
private val CARD = Color.parseColor("#1A1E2C")
private val LINE = Color.parseColor("#2C3246")
private val BLUE = Color.parseColor("#3B82F6")
private val INK = Color.parseColor("#F3F5FA")
private val MUTED = Color.parseColor("#98A0B3")
private const val VOICE = 10
private const val IMAGE = 11

class MainActivity : Activity() {
    private lateinit var index: PhotoIndex
    private lateinit var clip: Clip
    private val prefs by lazy { getSharedPreferences("ui", MODE_PRIVATE) }
    private var arabic = false
    private var tab = 0
    private var results = false
    private var query = ""
    private var note = ""
    private var all: List<Hit> = emptyList()
    private var shown = 0
    private var indexText: TextView? = null
    private var indexBar: ProgressBar? = null
    private val covers = HashMap<String, Bitmap>()
    private val adapter = Grid()
    private val searcher = Executors.newSingleThreadExecutor()
    private val thumbs = Executors.newFixedThreadPool(3)
    private val handler = Handler(Looper.getMainLooper())
    private val translator = Translation.getClient(TranslatorOptions.Builder()
        .setSourceLanguage(TranslateLanguage.ARABIC)
        .setTargetLanguage(TranslateLanguage.ENGLISH).build())
    private val poll = object : Runnable {
        override fun run() {
            val s = IndexService.state
            indexText?.text = when {
                s.running && s.total > 0 -> tr("Indexing photos: %,d of %,d", "فهرسة الصور: %,d من %,d").format(s.done, s.total)
                s.running -> tr("Preparing index…", "بجهّز الفهرسة…")
                s.message.isNotEmpty() -> s.message
                else -> tr("Your photos are up to date", "كل صورك متفهرسة")
            }
            indexBar?.isIndeterminate = s.running && s.total == 0
            indexBar?.max = if (s.running) s.total else 1
            indexBar?.progress = if (s.running) s.done else 1
            handler.postDelayed(this, 500)
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        clip = Shared.clip(this)
        index = Shared.index(this)
        arabic = prefs.getBoolean("arabic", false)
        window.statusBarColor = BG
        window.navigationBarColor = BG
        render()
        val wanted = permissions() +
            if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.POST_NOTIFICATIONS) else emptyArray()
        if (wanted.any { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }) requestPermissions(wanted, 1)
    }

    private fun tr(en: String, ar: String) = if (arabic) ar else en
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun shape(color: Int, radius: Int, stroke: Int = LINE) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat(); setStroke(dp(1), stroke)
    }
    private fun label(t: String, size: Float, color: Int = INK, bold: Boolean = false) = TextView(this).apply {
        text = t; textSize = size; setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }
    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun row() = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
    private fun params(w: Int = -1, h: Int = -2, weight: Float = 0f, top: Int = 0, end: Int = 0) =
        LinearLayout.LayoutParams(w, h, weight).apply { topMargin = dp(top); marginEnd = dp(end) }
    private fun View.pad(h: Int, v: Int) = setPadding(dp(h), dp(v), dp(h), dp(v))

    private fun render() {
        indexText = null; indexBar = null
        val root = column().apply {
            setBackgroundColor(BG)
            fitsSystemWindows = true
            layoutDirection = if (arabic) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        }
        root.addView(header())
        val body = column().apply { pad(16, 0) }
        when {
            tab == 3 -> settings(body)
            tab == 0 && !results -> {
                searchCard(body)
                home(body)
            }
            else -> {
                if (tab == 0) searchCard(body)
                else body.addView(label(if (tab == 1) tr("Library", "المكتبة") else tr("Favorites", "المفضلة"), 22f, bold = true))
                grid(body)
            }
        }
        val scrolls = tab == 3 || (tab == 0 && !results)
        root.addView(if (scrolls) ScrollView(this).apply { addView(body) } else body, params(h = 0, weight = 1f))
        root.addView(navigation())
        root.addView(poweredBy("POWERED BY", 10f).apply { gravity = Gravity.CENTER; pad(0, 6) })
        setContentView(root)
    }

    private fun picture(id: Int, radius: Int) = ImageView(this).apply {
        setImageResource(id)
        background = shape(BG, radius)
        clipToOutline = true
    }

    private fun poweredBy(prefix: String, size: Float) = row().apply {
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        addView(label(prefix, size, MUTED))
        addView(picture(R.drawable.avenio, 4), params(dp(16), dp(16)).apply { marginStart = dp(6); marginEnd = dp(4) })
        addView(label("Avenio", size, MUTED, true))
    }

    // The brand stays on the left and the language switch on the right in both languages
    private fun header() = row().apply {
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        pad(16, 12)
        addView(picture(R.drawable.logo, 14), params(dp(48), dp(48), end = 12))
        addView(column().apply {
            addView(label("Photo Get", 20f, bold = true))
            addView(poweredBy("powered by", 12f))
        }, params(0, weight = 1f))
        addView(label(if (arabic) "EN | [AR]" else "[EN] | AR", 13f, bold = true).apply {
            background = shape(CARD, 20); pad(14, 8)
            setOnClickListener { arabic = !arabic; prefs.edit().putBoolean("arabic", arabic).apply(); render() }
        })
    }

    private fun searchCard(body: LinearLayout) {
        body.addView(label(tr("Search your photos", "دوّر في صورك"), 24f, bold = true), params(top = 8))
        val card = column().apply { background = shape(CARD, 24); pad(12, 12) }
        val box = EditText(this).apply {
            hint = tr("e.g. a cat sleeping", "مثلاً: قطة نايمة")
            setText(query); setSingleLine(); textSize = 15f
            setTextColor(INK); setHintTextColor(MUTED); background = null
            imeOptions = EditorInfo.IME_ACTION_SEARCH
        }
        box.setOnEditorActionListener { _, _, _ -> search(box.text.toString()); true }
        card.addView(row().apply {
            addView(box, params(0, weight = 1f, end = 8))
            addView(label("🔍", 20f).apply {
                gravity = Gravity.CENTER; background = shape(BLUE, 28, BLUE)
                contentDescription = tr("Search", "بحث")
                setOnClickListener { search(box.text.toString()) }
            }, params(dp(52), dp(52)))
        })
        card.addView(row().apply {
            for ((name, action) in listOf<Pair<String, () -> Unit>>(
                tr("🎙 Voice", "🎙 صوت") to { voice() },
                tr("🖼 Image", "🖼 صورة") to { pickImage() },
                tr("🙂 Face Search", "🙂 بالوجوه") to {
                    Toast.makeText(this@MainActivity, tr("Face search is coming soon", "البحث بالوجوه قريباً"), Toast.LENGTH_SHORT).show()
                })) {
                addView(label(name, 12f).apply {
                    gravity = Gravity.CENTER; background = shape(BG, 12); pad(4, 9)
                    setOnClickListener { action() }
                }, params(0, weight = 1f, end = 6))
            }
        }, params(top = 8))
        body.addView(card, params(top = 10))
    }

    private fun home(body: LinearLayout) {
        body.addView(column().apply {
            background = shape(CARD, 18); pad(16, 14)
            indexText = label("", 14f, bold = true)
            indexBar = ProgressBar(this@MainActivity, null, android.R.attr.progressBarStyleHorizontal).apply {
                progressTintList = android.content.res.ColorStateList.valueOf(BLUE)
            }
            addView(indexText)
            addView(indexBar, params(top = 6))
        }, params(top = 14))

        body.addView(label(tr("Smart categories", "تصنيفات ذكية"), 17f, bold = true), params(top = 18))
        val strip = row()
        for ((en, ar, q) in listOf(
            Triple("Black Clothing", "ملابس سودا", "black clothes"),
            Triple("Cats & Pets", "قطط وحيوانات", "a cat or a pet"),
            Triple("Cars & Vehicles", "عربيات", "a car"),
            Triple("Beaches & Sea", "بحر وشواطئ", "a beach and the sea"),
            Triple("Food & Meals", "أكل", "a plate of food"),
            Triple("Document & Text", "مستندات ونصوص", "a document with text"))) {
            val image = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = shape(BG, 12); clipToOutline = true
            }
            cover(q, image)
            strip.addView(column().apply {
                background = shape(CARD, 16); pad(8, 8)
                addView(image, params(dp(80), dp(80)))
                addView(label(tr(en, ar), 12f).apply { gravity = Gravity.CENTER; setLines(2) }, params(dp(80), top = 6))
                setOnClickListener { search(tr(en, ar), q) }
            }, params(-2, end = 8))
        }
        body.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(strip) }, params(top = 8))

        body.addView(label(tr("Smart groups", "مجموعات ذكية"), 17f, bold = true), params(top = 18))
        listOf(
            Triple("👥 People & Faces", "👥 أشخاص ووجوه", "people and faces"),
            Triple("📍 Places & Travel", "📍 أماكن وسفر", "a travel destination"),
            Triple("👕 Objects & Clothes", "👕 أشياء وملابس", "clothes and objects"),
            Triple("🧾 Receipts & Documents", "🧾 إيصالات ومستندات", "a receipt or a document")
        ).chunked(2).forEach { pair ->
            body.addView(row().apply {
                for ((en, ar, q) in pair) addView(label(tr(en, ar), 13f, bold = true).apply {
                    gravity = Gravity.CENTER_VERTICAL; background = shape(CARD, 18); pad(12, 8)
                    setOnClickListener { search(tr(en.drop(3), ar.drop(3)), q) }
                }, params(0, dp(72), 1f, end = 8))
            }, params(top = 8))
        }
        body.addView(label(tr("Try asking: \"photos of me in black pants near the beach\"",
            "جرّب تسأل: «صوري ببنطلون أسود جنب البحر»"), 13f, MUTED).apply {
            background = shape(CARD, 16); pad(14, 12)
            setOnClickListener {
                search(tr("photos of me in black pants near the beach", "صوري ببنطلون أسود جنب البحر"),
                    "a person in black pants near the beach")
            }
        }, params(top = 14))
        body.addView(View(this), params(h = dp(12)))
    }

    private fun cover(q: String, view: ImageView) {
        covers[q]?.let { view.setImageBitmap(it); return }
        searcher.execute {
            try {
                val hit = index.search(clip.embedText(q)).firstOrNull() ?: return@execute
                val bitmap = contentResolver.loadThumbnail(hit.uri, Size(240, 240), null)
                runOnUiThread { covers[q] = bitmap; view.setImageBitmap(bitmap) }
            } catch (_: Exception) { }
        }
    }

    private fun grid(body: LinearLayout) {
        if (tab == 0) body.addView(label(note, 13f, MUTED), params(top = 8))
        else if (all.isEmpty()) body.addView(label(
            if (tab == 2) tr("Long-press a photo to add it here", "اضغط مطوّلاً على صورة عشان تضيفها هنا")
            else tr("No photos yet", "مفيش صور لسه"), 14f, MUTED), params(top = 12))
        body.addView(GridView(this).apply {
            numColumns = 3; horizontalSpacing = dp(6); verticalSpacing = dp(6)
            adapter = this@MainActivity.adapter
            setOnItemClickListener { _, _, i, _ ->
                startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(all[i].uri, "image/*")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            }
            setOnItemLongClickListener { _, _, i, _ -> toggleFavorite(all[i].uri); true }
        }, params(h = 0, weight = 1f, top = 8))
        if (shown < all.size) body.addView(label(tr("Show more", "اعرض أكتر"), 13f, BLUE, true).apply {
            gravity = Gravity.CENTER; pad(0, 10)
            setOnClickListener { shown = (shown + 60).coerceAtMost(all.size); render() }
        })
    }

    private fun favorites() = prefs.getStringSet("favorites", emptySet())!!.toSet()

    private fun toggleFavorite(uri: Uri) {
        val set = favorites().toMutableSet()
        val added = set.add(uri.toString())
        if (!added) set.remove(uri.toString())
        prefs.edit().putStringSet("favorites", set).apply()
        Toast.makeText(this, if (added) tr("Added to favorites", "اتضافت للمفضلة")
            else tr("Removed from favorites", "اتشالت من المفضلة"), Toast.LENGTH_SHORT).show()
        if (tab == 2) open(2)
    }

    private fun settings(body: LinearLayout) {
        body.addView(label(tr("Settings", "الإعدادات"), 22f, bold = true))
        body.addView(label(tr("Update photo index", "حدّث فهرس الصور"), 15f).apply {
            background = shape(CARD, 16); pad(16, 16)
            setOnClickListener { if (hasAccess()) startIndexing(); open(0) }
        }, params(top = 12))
        body.addView(label(tr("No account or sign-in. Your photos are indexed on this phone.",
            "من غير حساب أو تسجيل دخول. صورك بتتفهرس على موبايلك."), 14f, MUTED), params(top = 12))
    }

    private fun navigation() = row().apply {
        background = shape(CARD, 32); pad(6, 6)
        listOf("🔍" to tr("Search", "بحث"), "📁" to tr("Library", "المكتبة"),
            "♡" to tr("Favorites", "المفضلة"), "⚙" to tr("Settings", "الإعدادات")).forEachIndexed { i, (icon, name) ->
            addView(label("$icon\n$name", 12f, if (i == tab) BLUE else MUTED).apply {
                gravity = Gravity.CENTER; pad(0, 6)
                if (i == tab) background = shape(BG, 24)
                setOnClickListener { open(i) }
            }, params(0, weight = 1f))
        }
        layoutParams = params().apply { setMargins(dp(16), dp(6), dp(16), 0) }
    }

    private fun open(target: Int) {
        tab = target; results = false; query = ""
        all = when (target) {
            1 -> library()
            2 -> favorites().map { Hit(Uri.parse(it), 0f) }
            else -> emptyList()
        }
        shown = all.size.coerceAtMost(60)
        render()
    }

    private fun library(): List<Hit> {
        val list = ArrayList<Hit>()
        if (hasAccess()) contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Images.Media._ID), null, null,
            "${MediaStore.Images.Media.DATE_ADDED} DESC")?.use {
            while (it.moveToNext()) list.add(Hit(Uri.withAppendedPath(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI, it.getLong(0).toString()), 0f))
        }
        return list
    }

    private fun search(text: String, english: String? = null) {
        if (text.isBlank()) return
        query = text.trim()
        val q = query
        runSearch {
            val e = english ?: if (q.any { it in '\u0600'..'\u06FF' }) ArabicQuery.toEnglish(q) ?: run {
                Tasks.await(translator.downloadModelIfNeeded())
                Tasks.await(translator.translate(q))
            } else q
            val hits = index.search(clip.embedText(e))
            // Keep photos whose score is close to the best one
            val cut = (hits.firstOrNull()?.score ?: 0f) - 0.025f
            hits to hits.count { it.score >= cut }.coerceAtMost(60)
        }
    }

    private fun runSearch(work: () -> Pair<List<Hit>, Int>) {
        tab = 0; results = true; all = emptyList(); shown = 0
        note = tr("Searching…", "بدوّر…")
        render()
        searcher.execute {
            try {
                val (hits, count) = work()
                runOnUiThread {
                    all = hits; shown = count
                    note = if (hits.isEmpty()) tr("No indexed photos yet", "لسه مفيش صور متفهرسة")
                        else tr("Best matches", "أقرب النتايج")
                    if (tab == 0 && results) render()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    note = tr("Search failed. The first Arabic search needs internet.", "البحث فشل. أول بحث عربي محتاج نت.")
                    if (tab == 0 && results) render()
                }
            }
        }
    }

    private fun voice() {
        try {
            startActivityForResult(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, if (arabic) "ar-EG" else "en-US"), VOICE)
        } catch (e: Exception) {
            Toast.makeText(this, tr("Voice input isn't available", "البحث الصوتي مش متاح"), Toast.LENGTH_SHORT).show()
        }
    }

    private fun pickImage() =
        startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).setType("image/*"), IMAGE)

    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        if (result != RESULT_OK || data == null) return
        if (code == VOICE) data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { search(it) }
        val uri = data.data ?: return
        if (code == IMAGE) {
            query = ""
            runSearch {
                val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, uri)) { d, info, _ ->
                    d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    d.setTargetSampleSize(maxOf(1, minOf(info.size.width, info.size.height) / 448))
                }
                val hits = index.search(clip.embedImage(bitmap, false))
                hits to hits.size.coerceAtMost(30)
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (tab != 0 || results) open(0) else super.onBackPressed()
    }

    private fun permissions() = when {
        Build.VERSION.SDK_INT >= 34 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES)
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    private fun hasAccess() = permissions().any { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
    private fun startIndexing() { startForegroundService(Intent(this, IndexService::class.java)) }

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
        else Toast.makeText(this, tr("Allow photo access in app settings", "فعّل إذن الصور من إعدادات التطبيق"), Toast.LENGTH_LONG).show()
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
                background = shape(CARD, 14)
                clipToOutline = true
            }
            val uri = all[i].uri
            view.tag = uri
            view.setImageBitmap(cache.get(uri.toString()))
            if (cache.get(uri.toString()) == null) thumbs.execute {
                val bitmap = try { contentResolver.loadThumbnail(uri, Size(360, 360), null) }
                    catch (e: Exception) { return@execute }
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
