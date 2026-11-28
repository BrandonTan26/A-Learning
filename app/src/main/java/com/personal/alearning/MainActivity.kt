package com.personal.alearning

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.OpenableColumns
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.Xml
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.webkit.*
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.xmlpull.v1.XmlPullParser
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import kotlin.math.max

// ==================== MODELS ====================
data class QaEntry(
    val id: Long = 0,
    val sourceFile: String,
    val question: String,
    val answer: String,
    val normQuestion: String = TextMatcher.normalize(question)
)

data class NikAccount(val id: Long = 0, val nik: String, val password: String)

data class QuizHistoryEntry(
    val id: Long = 0,
    val timestamp: Long = System.currentTimeMillis(),
    val question: String,
    val selectedAnswer: String,
    val sourceType: String,
    val confidence: Int
)

data class ExtractedQuizQuestion(
    val domId: String,
    val numberText: String,
    val questionText: String,
    val options: List<ExtractedQuizOption>
)

data class ExtractedQuizOption(val inputId: String, val labelText: String, val isChecked: Boolean)

data class AppReleaseInfo(
    val buildNumber: Int,
    val versionTitle: String,
    val apkDownloadUrl: String
)

// ==================== PREFERENCES ====================
class PrefsManager(context: Context) {
    private val prefs = context.getSharedPreferences("alearning_personal_prefs", Context.MODE_PRIVATE)

    var isDarkGradient: Boolean
        get() = prefs.getBoolean("dark_gradient", true)
        set(v) = prefs.edit().putBoolean("dark_gradient", v).apply()

    var autoPilotEnabled: Boolean
        get() = prefs.getBoolean("auto_pilot", true)
        set(v) = prefs.edit().putBoolean("auto_pilot", v).apply()

    var aiCorrectionEnabled: Boolean
        get() = prefs.getBoolean("ai_correction", true)
        set(v) = prefs.edit().putBoolean("ai_correction", v).apply()

    var finishAlarmEnabled: Boolean
        get() = prefs.getBoolean("finish_alarm", true)
        set(v) = prefs.edit().putBoolean("finish_alarm", v).apply()

    var bgmEnabled: Boolean
        get() = prefs.getBoolean("bgm_enabled", true)
        set(v) = prefs.edit().putBoolean("bgm_enabled", v).apply()

    var geminiApiKey: String
        get() {
            val saved = prefs.getString("gemini_api_key", "") ?: ""
            return if (saved.isNotBlank()) saved else BuildConfig.DEFAULT_GEMINI_KEY
        }
        set(v) = prefs.edit().putString("gemini_api_key", v.trim()).apply()

    var geminiVerified: Boolean
        get() = prefs.getBoolean("gemini_verified", BuildConfig.DEFAULT_GEMINI_KEY.isNotBlank())
        set(v) = prefs.edit().putBoolean("gemini_verified", v).apply()

    var geminiActiveModel: String
        get() = prefs.getString("gemini_model", "") ?: ""
        set(v) = prefs.edit().putString("gemini_model", v).apply()

    var lastUrl: String
        get() = prefs.getString("last_url", "https://alfalearning.sat.co.id/") ?: "https://alfalearning.sat.co.id/"
        set(v) = prefs.edit().putString("last_url", v).apply()

    var importedBuiltInFiles: Set<String>
        get() = prefs.getStringSet("imported_builtin_files", emptySet())?.toSet() ?: emptySet()
        set(v) = prefs.edit().putStringSet("imported_builtin_files", v).apply()

    var syncedGithubFiles: Set<String>
        get() = prefs.getStringSet("synced_github_files", emptySet())?.toSet() ?: emptySet()
        set(v) = prefs.edit().putStringSet("synced_github_files", v).apply()
}

// ==================== BGM MANAGER ====================
class BgmManager(private val context: Context) {
    private var mediaPlayer: MediaPlayer? = null

    fun startIfEnabled(enabled: Boolean) {
        if (!enabled) {
            stop()
            return
        }
        if (mediaPlayer?.isPlaying == true) return
        try {
            val afd = context.assets.openFd("bgm.mp3")
            mediaPlayer?.release()
            mediaPlayer = MediaPlayer().apply {
                setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
                afd.close()
                isLooping = true
                setVolume(0.45f, 0.45f)
                prepare()
                start()
            }
        } catch (_: Exception) {}
    }

    fun pause() {
        try {
            if (mediaPlayer?.isPlaying == true) mediaPlayer?.pause()
        } catch (_: Exception) {}
    }

    fun stop() {
        try {
            mediaPlayer?.stop()
            mediaPlayer?.release()
        } catch (_: Exception) {}
        mediaPlayer = null
    }
}

// ==================== SMART TEXT MATCHER ====================
object TextMatcher {
    private val nonAlphaNum = Regex("[^a-z0-9\\s]")
    private val multiSpace = Regex("\\s+")
    private val optionPrefix = Regex("^(?:[a-e]|\\d{1,2})\\s*[.)\\-:]\\s*", setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE))

    val stopWords = setOf(
        "yang", "dan", "di", "ke", "dari", "untuk", "dengan", "pada", "dalam", "adalah",
        "itu", "ini", "tidak", "akan", "atau", "sebagai", "berikut", "dibawah", "diatas",
        "merupakan", "sebuah", "dapat", "harus", "oleh", "karena", "jika", "maka", "agar",
        "yaitu", "seperti", "antara", "tersebut", "secara", "semua", "setiap", "suatu",
        "telah", "bisa", "saat", "bila", "namun", "tetapi", "ketika", "tentang", "apa",
        "apakah", "manakah", "bagaimana", "berapakah", "siapakah", "dimanakah", "mana",
        "termasuk", "kecuali", "bawah", "atas", "soal", "pertanyaan"
    )

    fun normalize(text: String): String =
        text.lowercase().replace('\n', ' ').replace('\r', ' ').replace(nonAlphaNum, " ").replace(multiSpace, " ").trim()

    fun stripOptionPrefix(text: String): String =
        text.trim().replace(optionPrefix, "").trim()

    fun tokenize(normText: String, removeStopWords: Boolean = false): Set<String> {
        if (normText.isBlank()) return emptySet()
        return normText.split(" ").filter { tok ->
            val okLen = tok.length >= 2 || tok.all { it.isDigit() }
            okLen && (!removeStopWords || tok !in stopWords)
        }.toSet()
    }

    private fun bigrams(s: String): Set<String> {
        if (s.length < 2) return setOf(s)
        val out = HashSet<String>(s.length)
        for (i in 0 until s.length - 1) out.add(s.substring(i, i + 2))
        return out
    }

    fun similarity(a: String, b: String, ignoreStopWords: Boolean = false): Double {
        val na = normalize(a)
        val nb = normalize(b)
        if (na.isEmpty() || nb.isEmpty()) return 0.0
        if (na == nb) return 1.0

        if (na.contains(nb) || nb.contains(na)) {
            val minLen = minOf(na.length, nb.length).toDouble()
            val maxLen = max(na.length, nb.length).toDouble()
            val ratio = minLen / maxLen
            if (minLen >= 3.0 && ratio >= 0.35) return (0.86 + (ratio * 0.13)).coerceAtMost(0.99)
            if (minLen >= 4.0) return (0.74 + (ratio * 0.18)).coerceAtMost(0.92)
        }

        val setA = tokenize(na, ignoreStopWords)
        val setB = tokenize(nb, ignoreStopWords)
        val wordScore = if (setA.isNotEmpty() && setB.isNotEmpty()) {
            val inter = setA.intersect(setB).size.toDouble()
            val union = setA.union(setB).size.toDouble()
            (inter / union) * 0.45 + (inter / minOf(setA.size, setB.size).toDouble()) * 0.55
        } else 0.0

        val bgA = bigrams(na)
        val bgB = bigrams(nb)
        val bgInter = bgA.intersect(bgB).size.toDouble()
        val dice = (2.0 * bgInter) / (bgA.size + bgB.size).toDouble()

        return (wordScore * 0.70) + (dice * 0.30)
    }

    data class MatchResult(
        val option: ExtractedQuizOption,
        val confidence: Int,
        val questionScore: Int,
        val answerScore: Int,
        val matchedEntry: QaEntry
    )

    fun findBestOptionMatch(question: ExtractedQuizQuestion, candidates: List<QaEntry>): MatchResult? {
        var best: MatchResult? = null
        var bestScore = 0.0

        val qNorm = normalize(question.questionText)
        val cleanOpts = question.options.map { it to stripOptionPrefix(it.labelText) }

        for (c in candidates) {
            val qScore = similarity(qNorm, c.normQuestion, ignoreStopWords = true)
            if (qScore < 0.35) continue

            val cleanAns = stripOptionPrefix(c.answer)
            if (cleanAns.isEmpty()) continue

            var bestOptForEntry: ExtractedQuizOption? = null
            var bestOptScore = 0.0
            for ((opt, cleanOpt) in cleanOpts) {
                val aScore = similarity(cleanOpt, cleanAns, ignoreStopWords = false)
                if (aScore > bestOptScore) {
                    bestOptScore = aScore
                    bestOptForEntry = opt
                }
            }

            if (bestOptForEntry == null) continue

            val minAnsThresh = when {
                qScore >= 0.80 -> 0.25
                qScore >= 0.65 -> 0.32
                else -> 0.45
            }
            if (bestOptScore < minAnsThresh) continue

            val combined = (qScore * 0.58) + (bestOptScore * 0.42)
            if (combined > bestScore) {
                bestScore = combined
                best = MatchResult(
                    option = bestOptForEntry,
                    confidence = (combined * 100).toInt().coerceIn(0, 100),
                    questionScore = (qScore * 100).toInt().coerceIn(0, 100),
                    answerScore = (bestOptScore * 100).toInt().coerceIn(0, 100),
                    matchedEntry = c
                )
            }
        }
        return if (best != null && (bestScore >= 0.48 || (best.questionScore >= 72 && best.answerScore >= 25))) best else null
    }
}

// ==================== SQLITE + FTS4 DB ====================
class DatabaseHelper(context: Context) : SQLiteOpenHelper(context, "alearning_unlimited_v1.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS qa_entries (id INTEGER PRIMARY KEY AUTOINCREMENT, source_file TEXT NOT NULL, question TEXT NOT NULL, answer TEXT NOT NULL, norm_question TEXT NOT NULL)")
        db.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS qa_fts USING fts4(content='qa_entries', norm_question, answer)")
        db.execSQL("CREATE TRIGGER IF NOT EXISTS qa_ai AFTER INSERT ON qa_entries BEGIN INSERT INTO qa_fts(docid, norm_question, answer) VALUES (new.id, new.norm_question, new.answer); END;")
        db.execSQL("CREATE TRIGGER IF NOT EXISTS qa_ad AFTER DELETE ON qa_entries BEGIN DELETE FROM qa_fts WHERE docid = old.id; END;")
        db.execSQL("CREATE TABLE IF NOT EXISTS nik_accounts (id INTEGER PRIMARY KEY AUTOINCREMENT, nik TEXT NOT NULL UNIQUE, password TEXT NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS quiz_history (id INTEGER PRIMARY KEY AUTOINCREMENT, timestamp INTEGER NOT NULL, question TEXT NOT NULL, selected_answer TEXT NOT NULL, source_type TEXT NOT NULL, confidence INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_qa_source ON qa_entries(source_file)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

    fun getQaCount(): Int = readableDatabase.rawQuery("SELECT COUNT(*) FROM qa_entries", null).use {
        if (it.moveToFirst()) it.getInt(0) else 0
    }

    fun getSourceFileCount(): Int = readableDatabase.rawQuery("SELECT COUNT(DISTINCT source_file) FROM qa_entries", null).use {
        if (it.moveToFirst()) it.getInt(0) else 0
    }

    fun getHistoryCount(): Int = readableDatabase.rawQuery("SELECT COUNT(*) FROM quiz_history", null).use {
        if (it.moveToFirst()) it.getInt(0) else 0
    }

    fun insertQaBatch(entries: List<QaEntry>): Int {
        if (entries.isEmpty()) return 0
        val db = writableDatabase
        var inserted = 0
        db.beginTransaction()
        try {
            val stmt = db.compileStatement("INSERT INTO qa_entries (source_file, question, answer, norm_question) VALUES (?, ?, ?, ?)")
            for (item in entries) {
                if (item.question.isBlank() || item.answer.isBlank()) continue
                stmt.clearBindings()
                stmt.bindString(1, item.sourceFile)
                stmt.bindString(2, item.question.trim())
                stmt.bindString(3, item.answer.trim())
                stmt.bindString(4, TextMatcher.normalize(item.question))
                stmt.executeInsert()
                inserted++
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return inserted
    }

    fun deleteQaById(id: Long) { writableDatabase.delete("qa_entries", "id = ?", arrayOf(id.toString())) }

    fun clearAllQa() {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("qa_entries", null, null)
            db.execSQL("DELETE FROM qa_fts")
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun searchQa(query: String, limit: Int = 100): List<QaEntry> {
        val list = mutableListOf<QaEntry>()
        val clean = TextMatcher.normalize(query)
        val cursor = if (clean.isBlank()) {
            readableDatabase.rawQuery("SELECT id, source_file, question, answer, norm_question FROM qa_entries ORDER BY id DESC LIMIT ?", arrayOf(limit.toString()))
        } else {
            val tokens = clean.split(" ").filter { it.length >= 2 }.take(6)
            if (tokens.isEmpty()) {
                readableDatabase.rawQuery("SELECT id, source_file, question, answer, norm_question FROM qa_entries WHERE norm_question LIKE ? OR answer LIKE ? LIMIT ?", arrayOf("%$clean%", "%$clean%", limit.toString()))
            } else {
                val fts = tokens.joinToString(" OR ") { "$it*" }
                readableDatabase.rawQuery("SELECT e.id, e.source_file, e.question, e.answer, e.norm_question FROM qa_entries e JOIN qa_fts f ON e.id = f.docid WHERE qa_fts MATCH ? LIMIT ?", arrayOf(fts, limit.toString()))
            }
        }
        cursor.use { c ->
            while (c.moveToNext()) list.add(QaEntry(c.getLong(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4)))
        }
        return list
    }

    fun findTopCandidatesForQuestion(questionText: String): List<QaEntry> {
        val norm = TextMatcher.normalize(questionText)
        val contentTokens = norm.split(" ")
            .filter { it.length >= 3 && it !in TextMatcher.stopWords }
            .distinct()
            .sortedByDescending { it.length }
        val fallbackTokens = norm.split(" ").filter { it.length >= 3 }.distinct().sortedByDescending { it.length }
        val tokens = if (contentTokens.size >= 2) contentTokens else fallbackTokens
        if (tokens.isEmpty()) return emptyList()

        val seenIds = HashSet<Long>()
        val results = mutableListOf<QaEntry>()

        fun runFts(query: String, limit: Int) {
            try {
                readableDatabase.rawQuery(
                    "SELECT e.id, e.source_file, e.question, e.answer, e.norm_question FROM qa_entries e JOIN qa_fts f ON e.id = f.docid WHERE qa_fts MATCH ? LIMIT ?",
                    arrayOf(query, limit.toString())
                ).use { c ->
                    while (c.moveToNext()) {
                        val id = c.getLong(0)
                        if (seenIds.add(id)) results.add(QaEntry(id, c.getString(1), c.getString(2), c.getString(3), c.getString(4)))
                    }
                }
            } catch (_: Exception) {}
        }

        if (tokens.size >= 3) runFts(tokens.take(3).joinToString(" AND ") { "$it*" }, 80)
        if (results.size < 20 && tokens.size >= 2) runFts("${tokens[0]}* AND ${tokens[1]}*", 80)
        if (results.size < 20 && tokens.size >= 3) runFts("${tokens[0]}* AND ${tokens[2]}*", 80)
        if (results.size < 20 && tokens.size >= 3) runFts("${tokens[1]}* AND ${tokens[2]}*", 80)
        if (results.size < 20 && tokens.size >= 4) runFts("${tokens[2]}* AND ${tokens[3]}*", 80)
        if (results.size < 60) runFts(tokens.take(6).joinToString(" OR ") { "$it*" }, 150)
        return results
    }

    fun upsertNik(nik: String, password: String) {
        val cv = ContentValues().apply { put("nik", nik.trim()); put("password", password) }
        writableDatabase.insertWithOnConflict("nik_accounts", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun deleteNik(id: Long) { writableDatabase.delete("nik_accounts", "id = ?", arrayOf(id.toString())) }

    fun getAllNiks(): List<NikAccount> {
        val list = mutableListOf<NikAccount>()
        readableDatabase.rawQuery("SELECT id, nik, password FROM nik_accounts ORDER BY id ASC", null).use { c ->
            while (c.moveToNext()) list.add(NikAccount(c.getLong(0), c.getString(1), c.getString(2)))
        }
        return list
    }

    fun addHistory(entry: QuizHistoryEntry) {
        val cv = ContentValues().apply {
            put("timestamp", entry.timestamp)
            put("question", entry.question)
            put("selected_answer", entry.selectedAnswer)
            put("source_type", entry.sourceType)
            put("confidence", entry.confidence)
        }
        writableDatabase.insert("quiz_history", null, cv)
    }

    fun getRecentHistory(limit: Int = 100): List<QuizHistoryEntry> {
        val list = mutableListOf<QuizHistoryEntry>()
        readableDatabase.rawQuery("SELECT id, timestamp, question, selected_answer, source_type, confidence FROM quiz_history ORDER BY id DESC LIMIT ?", arrayOf(limit.toString())).use { c ->
            while (c.moveToNext()) list.add(QuizHistoryEntry(c.getLong(0), c.getLong(1), c.getString(2), c.getString(3), c.getString(4), c.getInt(5)))
        }
        return list
    }

    fun clearHistory() { writableDatabase.delete("quiz_history", null, null) }
}

// ==================== STREAMING FILE PARSER ====================
object StreamingFileParser {

    fun getFileName(context: Context, uri: Uri): String {
        var name = "materi_upload"
        context.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) name = c.getString(idx) ?: name
        }
        return name
    }

    fun parseAndStore(context: Context, uri: Uri, db: DatabaseHelper, onProgress: (String) -> Unit): Int {
        val fileName = getFileName(context, uri)
        return parseFromProvider(context, fileName, { context.contentResolver.openInputStream(uri) }, db, onProgress)
    }

    fun parseFromAsset(context: Context, assetPath: String, displayName: String, db: DatabaseHelper, onProgress: (String) -> Unit): Int {
        return parseFromProvider(context, displayName, { context.assets.open(assetPath) }, db, onProgress)
    }

    fun parseFromFile(context: Context, file: File, displayName: String, db: DatabaseHelper, onProgress: (String) -> Unit): Int {
        return parseFromProvider(context, displayName, { FileInputStream(file) }, db, onProgress)
    }

    private fun parseFromProvider(
        context: Context,
        fileName: String,
        openStream: () -> InputStream?,
        db: DatabaseHelper,
        onProgress: (String) -> Unit
    ): Int {
        val lower = fileName.lowercase()
        onProgress("Membaca $fileName...")
        return when {
            lower.endsWith(".xlsx") -> parseXlsx(openStream, fileName, db, onProgress)
            lower.endsWith(".csv") -> parseCsv(openStream, fileName, db, onProgress)
            lower.endsWith(".json") -> parseJson(openStream, fileName, db, onProgress)
            lower.endsWith(".pdf") -> parsePdf(context, openStream, fileName, db, onProgress)
            else -> parseText(openStream, fileName, db, onProgress)
        }
    }

    private fun colRefToIndex(ref: String?): Int {
        if (ref.isNullOrBlank()) return -1
        var col = 0
        for (ch in ref) {
            if (ch in 'A'..'Z') col = col * 26 + (ch - 'A' + 1)
            else if (ch in 'a'..'z') col = col * 26 + (ch - 'a' + 1)
            else break
        }
        return col - 1
    }

    private class ColumnMapping {
        var qIdx = -1
        var aIdx = -1
        val optIdx = mutableMapOf<String, Int>()

        fun detectHeader(row: Map<Int, String>): Boolean {
            var foundQ = -1
            var foundA = -1
            var foundStrictKey = -1
            val foundOpts = mutableMapOf<String, Int>()

            for ((idx, raw) in row) {
                val t = raw.lowercase().trim().replace(Regex("\\s+"), " ")
                if (t.isEmpty()) continue
                when {
                    t in listOf("a", "a.", "opsi a", "pilihan a", "option a", "jawaban a") -> foundOpts["a"] = idx
                    t in listOf("b", "b.", "opsi b", "pilihan b", "option b", "jawaban b") -> foundOpts["b"] = idx
                    t in listOf("c", "c.", "opsi c", "pilihan c", "option c", "jawaban c") -> foundOpts["c"] = idx
                    t in listOf("d", "d.", "opsi d", "pilihan d", "option d", "jawaban d") -> foundOpts["d"] = idx
                    t in listOf("e", "e.", "opsi e", "pilihan e", "option e", "jawaban e") -> foundOpts["e"] = idx
                    t.contains("kunci") || t == "jawaban benar" || t == "correct answer" -> foundStrictKey = idx
                    t == "jawaban" || t == "answer" || t == "jwb" || t.contains("jawaban") -> if (foundA == -1) foundA = idx
                    t == "soal" || t == "pertanyaan" || t == "question" || t.contains("pertanyaan") || t.contains("soal") -> if (foundQ == -1) foundQ = idx
                }
            }
            val finalA = if (foundStrictKey != -1) foundStrictKey else foundA
            if (foundQ != -1 && finalA != -1) {
                qIdx = foundQ; aIdx = finalA; optIdx.clear(); optIdx.putAll(foundOpts)
                return true
            }
            return false
        }

        fun extractQa(row: Map<Int, String>): Pair<String, String>? {
            if (qIdx != -1 && aIdx != -1) {
                val q = row[qIdx]?.trim() ?: ""
                var a = row[aIdx]?.trim() ?: ""
                val letter = a.lowercase().removeSuffix(".").trim()
                if (letter.length == 1 && letter in optIdx) {
                    val resolved = row[optIdx[letter]]?.trim()
                    if (!resolved.isNullOrBlank()) a = resolved
                }
                if (q.length >= 6 && a.isNotBlank() && q != a) return Pair(q, a)
                return null
            }
            val ordered = row.toSortedMap().values.map { it.trim() }.filter { it.isNotEmpty() }
            if (ordered.size < 2) return null
            if (ordered[0].lowercase() in listOf("no", "nomor", "id", "soal", "pertanyaan") &&
                ordered[1].lowercase() in listOf("soal", "pertanyaan", "jawaban", "kunci")) return null
            val start = if (ordered[0].matches(Regex("^\\d+\\.?$")) && ordered.size >= 3) 1 else 0
            val q = ordered[start]
            var a = if (ordered.size >= start + 5) ordered.last() else if (ordered.size > start + 1) ordered[start + 1] else ordered.last()
            val letter = a.lowercase().removeSuffix(".").trim()
            if (letter.length == 1 && letter[0] in 'a'..'e' && ordered.size >= start + 4) {
                val optPos = start + 1 + (letter[0] - 'a')
                if (optPos < ordered.size - 1) a = ordered[optPos]
            }
            return if (q.length >= 6 && a.isNotBlank() && q != a) Pair(q, a) else null
        }
    }

    private fun parseXlsx(openStream: () -> InputStream?, fileName: String, db: DatabaseHelper, onProgress: (String) -> Unit): Int {
        val shared = ArrayList<String>()
        openStream()?.use { s ->
            ZipInputStream(s).use { zis ->
                var e = zis.nextEntry
                while (e != null) {
                    if (e.name == "xl/sharedStrings.xml") { readSharedStrings(zis, shared); break }
                    e = zis.nextEntry
                }
            }
        }
        var total = 0
        val batch = ArrayList<QaEntry>(500)
        openStream()?.use { s ->
            ZipInputStream(s).use { zis ->
                var e = zis.nextEntry
                while (e != null) {
                    if (e.name.startsWith("xl/worksheets/sheet") && e.name.endsWith(".xml")) {
                        val mapping = ColumnMapping()
                        val parser = Xml.newPullParser()
                        parser.setInput(zis, "UTF-8")
                        var ev = parser.eventType
                        var rowMap = mutableMapOf<Int, String>()
                        var fallbackCol = 0
                        var curColIdx = 0
                        var cellType: String? = null
                        var inV = false
                        var inT = false
                        val buf = StringBuilder()

                        while (ev != XmlPullParser.END_DOCUMENT) {
                            when (ev) {
                                XmlPullParser.START_TAG -> when (parser.name) {
                                    "row" -> { rowMap = mutableMapOf(); fallbackCol = 0 }
                                    "c" -> {
                                        cellType = parser.getAttributeValue(null, "t")
                                        val refIdx = colRefToIndex(parser.getAttributeValue(null, "r"))
                                        curColIdx = if (refIdx >= 0) refIdx else fallbackCol
                                        fallbackCol = curColIdx + 1
                                        buf.clear()
                                    }
                                    "v" -> inV = true
                                    "t" -> inT = true
                                }
                                XmlPullParser.TEXT -> if (inV || inT) buf.append(parser.text)
                                XmlPullParser.END_TAG -> when (parser.name) {
                                    "v" -> inV = false
                                    "t" -> inT = false
                                    "c" -> {
                                        val raw = buf.toString().trim()
                                        val v = if (cellType == "s") {
                                            val idx = raw.toIntOrNull()
                                            if (idx != null && idx in shared.indices) shared[idx] else raw
                                        } else raw
                                        if (v.isNotEmpty()) rowMap[curColIdx] = v
                                    }
                                    "row" -> {
                                        if (rowMap.isNotEmpty() && !mapping.detectHeader(rowMap)) {
                                            mapping.extractQa(rowMap)?.let { pair ->
                                                batch.add(QaEntry(sourceFile = fileName, question = pair.first, answer = pair.second))
                                                if (batch.size >= 500) {
                                                    total += db.insertQaBatch(batch); batch.clear()
                                                    onProgress("Tersimpan $total soal dari $fileName...")
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            ev = parser.next()
                        }
                    }
                    e = zis.nextEntry
                }
            }
        }
        if (batch.isNotEmpty()) total += db.insertQaBatch(batch)
        return total
    }

    private fun readSharedStrings(input: InputStream, out: MutableList<String>) {
        val parser = Xml.newPullParser()
        parser.setInput(input, "UTF-8")
        var ev = parser.eventType
        val sb = StringBuilder()
        var inSi = false
        var inT = false
        while (ev != XmlPullParser.END_DOCUMENT) {
            when (ev) {
                XmlPullParser.START_TAG -> {
                    if (parser.name == "si") { inSi = true; sb.clear() }
                    else if (inSi && parser.name == "t") inT = true
                }
                XmlPullParser.TEXT -> if (inT) sb.append(parser.text)
                XmlPullParser.END_TAG -> {
                    if (parser.name == "t") inT = false
                    else if (parser.name == "si") { out.add(sb.toString().trim()); inSi = false }
                }
            }
            ev = parser.next()
        }
    }

    private fun parseCsv(openStream: () -> InputStream?, fileName: String, db: DatabaseHelper, onProgress: (String) -> Unit): Int {
        var total = 0
        val batch = ArrayList<QaEntry>(500)
        val mapping = ColumnMapping()
        openStream()?.use { s ->
            BufferedReader(InputStreamReader(s, Charsets.UTF_8)).use { r ->
                var line: String?
                while (r.readLine().also { line = it } != null) {
                    val raw = line ?: continue
                    val delim = if (raw.count { it == ';' } > raw.count { it == ',' }) ';' else ','
                    val cols = raw.split(delim).map { it.trim().removeSurrounding("\"") }
                    val rowMap = cols.mapIndexed { idx, v -> idx to v }.toMap()
                    if (!mapping.detectHeader(rowMap)) {
                        mapping.extractQa(rowMap)?.let { pair ->
                            batch.add(QaEntry(sourceFile = fileName, question = pair.first, answer = pair.second))
                            if (batch.size >= 500) { total += db.insertQaBatch(batch); batch.clear(); onProgress("Tersimpan $total soal...") }
                        }
                    }
                }
            }
        }
        if (batch.isNotEmpty()) total += db.insertQaBatch(batch)
        return total
    }

    private fun parseJson(openStream: () -> InputStream?, fileName: String, db: DatabaseHelper, onProgress: (String) -> Unit): Int {
        val text = openStream()?.bufferedReader()?.use { it.readText() } ?: return 0
        val arr = JSONArray(text)
        val batch = ArrayList<QaEntry>(500)
        var total = 0
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val q = o.optString("question", o.optString("soal", "")).trim()
            val a = o.optString("answer", o.optString("jawaban", "")).trim()
            if (q.isNotBlank() && a.isNotBlank()) {
                batch.add(QaEntry(sourceFile = fileName, question = q, answer = a))
                if (batch.size >= 500) { total += db.insertQaBatch(batch); batch.clear(); onProgress("Tersimpan $total soal...") }
            }
        }
        if (batch.isNotEmpty()) total += db.insertQaBatch(batch)
        return total
    }

    private fun parsePdf(context: Context, openStream: () -> InputStream?, fileName: String, db: DatabaseHelper, onProgress: (String) -> Unit): Int {
        PDFBoxResourceLoader.init(context.applicationContext)
        var total = 0
        openStream()?.use { s ->
            PDDocument.load(s).use { doc ->
                val stripper = PDFTextStripper()
                val pages = doc.numberOfPages
                val batch = ArrayList<QaEntry>(500)
                for (p in 1..pages) {
                    stripper.startPage = p; stripper.endPage = p
                    extractTextBlock(stripper.getText(doc), fileName, batch)
                    if (batch.size >= 200 || p % 10 == 0) {
                        total += db.insertQaBatch(batch); batch.clear()
                        onProgress("PDF hal $p/$pages • $total soal tersimpan...")
                    }
                }
                if (batch.isNotEmpty()) total += db.insertQaBatch(batch)
            }
        }
        return total
    }

    private fun parseText(openStream: () -> InputStream?, fileName: String, db: DatabaseHelper, onProgress: (String) -> Unit): Int {
        val sb = StringBuilder()
        var total = 0
        val batch = ArrayList<QaEntry>(500)
        openStream()?.use { s ->
            BufferedReader(InputStreamReader(s, Charsets.UTF_8)).use { r ->
                var line: String?
                var count = 0
                while (r.readLine().also { line = it } != null) {
                    sb.append(line).append('\n'); count++
                    if (count >= 200) {
                        extractTextBlock(sb.toString(), fileName, batch); sb.clear(); count = 0
                        if (batch.size >= 500) { total += db.insertQaBatch(batch); batch.clear(); onProgress("Tersimpan $total soal...") }
                    }
                }
                if (sb.isNotEmpty()) extractTextBlock(sb.toString(), fileName, batch)
            }
        }
        if (batch.isNotEmpty()) total += db.insertQaBatch(batch)
        return total
    }

    private fun extractTextBlock(text: String, fileName: String, out: MutableList<QaEntry>) {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        var curQ = StringBuilder()
        for (line in lines) {
            val m = Regex("^(?:jawaban|kunci|answer|jwb)\\s*[:=\\-]\\s*(.+)$", RegexOption.IGNORE_CASE).find(line)
            if (m != null && curQ.isNotEmpty()) {
                val q = curQ.toString().replace(Regex("^\\d+[.)]\\s*"), "").trim()
                val a = m.groupValues[1].trim()
                if (q.length >= 6 && a.isNotBlank()) out.add(QaEntry(sourceFile = fileName, question = q, answer = a))
                curQ = StringBuilder()
            } else if (line.contains(" | ")) {
                val p = line.split(" | ", limit = 2)
                if (p.size == 2 && p[0].length >= 6 && p[1].isNotBlank()) out.add(QaEntry(sourceFile = fileName, question = p[0].trim(), answer = p[1].trim()))
            } else {
                if (curQ.length > 500) curQ = StringBuilder()
                if (curQ.isNotEmpty()) curQ.append(" ")
                curQ.append(line)
            }
        }
    }
}

// ==================== GEMINI AI HELPER ====================
object GeminiHelper {
    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private val defaultModels = listOf(
        "gemini-3.5-flash-lite",
        "gemini-3.8-flash",
        "gemini-2.5-flash-lite",
        "gemini-2.5-flash"
    )
    private var cachedWorkingModel: String? = null

    data class TestResult(val ok: Boolean, val model: String, val message: String)

    private fun discoverModels(apiKey: String): List<String> {
        val found = mutableListOf<String>()
        try {
            val req = Request.Builder()
                .url("https://generativelanguage.googleapis.com/v1beta/models")
                .addHeader("x-goog-api-key", apiKey)
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return emptyList()
                val arr = JSONObject(resp.body?.string() ?: "{}").optJSONArray("models") ?: return emptyList()
                for (i in 0 until arr.length()) {
                    val m = arr.optJSONObject(i) ?: continue
                    val methods = m.optJSONArray("supportedGenerationMethods")?.toString() ?: ""
                    if (!methods.contains("generateContent")) continue
                    val rawName = m.optString("name", "").removePrefix("models/")
                    if (rawName.contains("flash", ignoreCase = true) && !rawName.contains("audio") && !rawName.contains("image") && !rawName.contains("tts")) {
                        found.add(rawName)
                    }
                }
            }
        } catch (_: Exception) {}
        return found
    }

    fun testKey(apiKey: String): TestResult {
        val cleanKey = apiKey.trim().removeSurrounding("\"").removeSurrounding("'")
        if (cleanKey.isBlank()) return TestResult(false, "", "API Key kosong! Masukkan API Key dari Google AI Studio.")

        val candidates = (defaultModels + discoverModels(cleanKey)).distinct()
        var lastError = "Tidak ada respons dari server Google."

        for (model in candidates) {
            val payload = JSONObject().put("contents", JSONArray().put(JSONObject().put("parts", JSONArray().put(JSONObject().put("text", "Jawab OK")))))
            val req = Request.Builder()
                .url("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
                .addHeader("x-goog-api-key", cleanKey)
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()
            try {
                client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        cachedWorkingModel = model
                        return TestResult(true, model, "AKTIF! Terhubung ke $model")
                    }
                    val errBody = resp.body?.string() ?: ""
                    val errMsg = try { JSONObject(errBody).optJSONObject("error")?.optString("message", "") ?: "" } catch (_: Exception) { "" }
                    lastError = "HTTP ${resp.code} ($model): ${errMsg.take(120)}"
                    if (resp.code == 400 || resp.code == 401 || resp.code == 403) {
                        return TestResult(false, "", "API Key ditolak • $lastError")
                    }
                }
            } catch (e: Exception) {
                return TestResult(false, "", "Gagal koneksi internet: ${e.message}")
            }
        }
        return TestResult(false, "", "Gagal semua model • $lastError")
    }

    fun researchAnswer(
        apiKey: String,
        question: ExtractedQuizQuestion,
        preferredModel: String = ""
    ): ExtractedQuizOption? {
        val cleanKey = apiKey.trim().removeSurrounding("\"").removeSurrounding("'")
        if (cleanKey.isBlank() || question.options.isEmpty()) return null
        if (cachedWorkingModel.isNullOrBlank() && preferredModel.isNotBlank()) {
            cachedWorkingModel = preferredModel
        }

        val opts = question.options.mapIndexed { i, o -> "${i + 1}. ${o.labelText}" }.joinToString("\n")
        val prompt = """
            Kamu adalah trainer senior & ahli ujian Functional Test Alfamart (PT Sumber Alfaria Trijaya Tbk), SOP operasional toko, transaksi POS/void/retur, manajemen aset, FEFO/FIFO, dan SMK3/K3.
            Perhatikan kata kunci penting seperti "kecuali", "yang benar", "yang salah", atau angka/batas waktu SOP.
            Bandingkan seluruh pilihan ganda dengan teliti sebelum menentukan SATU jawaban paling akurat.
            Di baris paling akhir, wajib tulis persis: JAWABAN: <angka>

            Pertanyaan:
            ${question.questionText}

            Pilihan Ganda:
            $opts
        """.trimIndent()

        val payload = JSONObject().apply {
            put("contents", JSONArray().put(JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
            put("generationConfig", JSONObject().put("temperature", 0.0).put("maxOutputTokens", 128))
        }

        val tryOrder = buildList {
            cachedWorkingModel?.let { add(it) }
            addAll(defaultModels)
        }.distinct().take(2)

        for (model in tryOrder) {
            val req = Request.Builder()
                .url("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
                .addHeader("x-goog-api-key", cleanKey)
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()
            try {
                client.newCall(req).execute().use { resp ->
                    if (resp.code == 429) {
                        Thread.sleep(1200)
                        return@use
                    }
                    if (!resp.isSuccessful) return@use
                    cachedWorkingModel = model
                    val body = resp.body?.string() ?: return@use
                    val txt = JSONObject(body).optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")
                        ?.optJSONArray("parts")?.optJSONObject(0)?.optString("text", "") ?: ""
                    val explicit = Regex("JAWABAN\\s*:\\s*(\\d+)", RegexOption.IGNORE_CASE).find(txt)?.groupValues?.get(1)?.toIntOrNull()
                    val num = explicit ?: Regex("\\d+").findAll(txt).lastOrNull()?.value?.toIntOrNull() ?: return@use
                    val idx = num - 1
                    if (idx in question.options.indices) return question.options[idx]
                }
            } catch (_: Exception) {}
        }
        return null
    }
}

// ==================== MOODLE JS ====================
object MoodleJs {
    const val BASE = """
        (function() {
            if (!document.getElementById('al-unlock-style')) {
                var st = document.createElement('style');
                st.id = 'al-unlock-style';
                st.innerHTML = '* { -webkit-user-select: text !important; user-select: text !important; }';
                document.head.appendChild(st);
            }
            if (!window.__alUnlocked) {
                window.__alUnlocked = true;
                ['copy','cut','paste','contextmenu','selectstart'].forEach(function(ev) {
                    window.addEventListener(ev, function(e) { e.stopPropagation(); }, true);
                });
            }
            window.open = function(url) { if (url) window.location.href = url; return window; };
            document.querySelectorAll('a[target="_blank"]').forEach(function(a) { a.removeAttribute('target'); });
            var loginBtn = document.querySelector('#loginbtn, button[type="submit"].btn-primary, button[type="submit"]');
            if (window.location.href.indexOf('login') !== -1 && loginBtn && !document.getElementById('al-auto-nik-btn')) {
                var btn = document.createElement('button');
                btn.id = 'al-auto-nik-btn';
                btn.type = 'button';
                btn.innerText = 'Pilih NIK & Login Otomatis';
                btn.style.cssText = 'width:100%;margin-top:10px;padding:12px;border-radius:10px;border:2px solid #2563EB;background:#FFFFFF;color:#2563EB;font-weight:700;font-size:14px;cursor:pointer;';
                btn.onclick = function() { if (window.AndroidBridge) window.AndroidBridge.openNikPicker(); };
                loginBtn.parentNode.insertBefore(btn, loginBtn.nextSibling);
            }
        })();
    """

    const val EXTRACT_Q = """
        (function() {
            var questions = [];
            var queNodes = document.querySelectorAll('.que');
            queNodes.forEach(function(qNode, idx) {
                var qTextEl = qNode.querySelector('.qtext');
                if (!qTextEl) return;
                var qText = (qTextEl.innerText || qTextEl.textContent || '').trim();
                var qNoEl = qNode.querySelector('.qno');
                var numText = qNoEl ? (qNoEl.innerText || '').trim() : String(idx + 1);
                var opts = [];
                var seenIds = {};
                var inputs = qNode.querySelectorAll('.answer input[type="radio"]:not(:disabled), .answer input[type="checkbox"]:not(:disabled)');
                inputs.forEach(function(inputEl, optIdx) {
                    if (!inputEl.id) inputEl.id = 'al_opt_' + idx + '_' + optIdx;
                    if (seenIds[inputEl.id]) return;
                    seenIds[inputEl.id] = true;
                    var row = inputEl.closest('.r0, .r1, .d-flex, tr, li, p') || inputEl.parentElement;
                    var forLabel = document.querySelector('label[for="' + inputEl.id + '"]');
                    var labelEl = forLabel ||
                                  (row && (row.querySelector('[data-region="answer-label"] .flex-fill') ||
                                  row.querySelector('[data-region="answer-label"]') ||
                                  row.querySelector('label'))) || row;
                    var lblText = labelEl ? (labelEl.innerText || labelEl.textContent || '').trim() : '';
                    lblText = lblText.replace(/\s*(✓|🤖|MATERI|BANK MODUL|DITEMUKAN BANK MODUL|JAWABAN AI|AI KOREKSI)[^\n]*$/i, '').trim();
                    opts.push({ inputId: inputEl.id, labelText: lblText, isChecked: !!inputEl.checked });
                });
                if (qText && opts.length > 0) {
                    questions.push({ domId: qNode.id || ('q_' + idx), numberText: numText, questionText: qText, options: opts });
                }
            });
            return JSON.stringify(questions);
        })();
    """

    fun clickOpt(inputId: String, badgeText: String, isAiOnly: Boolean): String {
        val id = inputId.replace("'", "\\'")
        val b = badgeText.replace("'", "\\'")
        val borderColor = if (isAiOnly) "#EAB308" else "#16A34A"
        val bgColor = if (isAiOnly) "#FEF9C3" else "#DCFCE7"
        val badgeBg = if (isAiOnly) "#FACC15" else "#16A34A"
        val badgeTextColor = if (isAiOnly) "#1E293B" else "#FFFFFF"
        return """
            (function() {
                var inp = document.getElementById('$id');
                if (!inp) return false;
                try { inp.scrollIntoView({ behavior: 'auto', block: 'center' }); } catch(e) {}
                if (!inp.checked) inp.click();
                inp.checked = true;
                inp.dispatchEvent(new Event('input', { bubbles: true }));
                inp.dispatchEvent(new Event('change', { bubbles: true }));
                var row = inp.closest('.r0, .r1, .d-flex, tr, li, p') || inp.parentElement;
                if (row) {
                    var lbl = document.querySelector('label[for="$id"]') || row.querySelector('[data-region="answer-label"], label');
                    if (lbl && !inp.checked) lbl.click();
                    row.style.display = 'flex';
                    row.style.alignItems = 'center';
                    row.style.justifyContent = 'space-between';
                    row.style.gap = '8px';
                    row.style.border = '2px solid $borderColor';
                    row.style.borderRadius = '10px';
                    row.style.padding = '6px 8px';
                    row.style.marginBottom = '6px';
                    row.style.backgroundColor = '$bgColor';
                    var old = row.querySelector('.al-right-badge');
                    if (old) old.remove();
                    var badge = document.createElement('span');
                    badge.className = 'al-right-badge';
                    badge.innerText = '$b';
                    badge.style.cssText = 'margin-left:auto;flex-shrink:0;padding:3px 8px;border-radius:8px;background:$badgeBg;color:$badgeTextColor;font-size:10px;font-weight:800;white-space:nowrap;box-shadow:0 1px 3px rgba(0,0,0,0.18);';
                    row.appendChild(badge);
                }
                return true;
            })();
        """
    }

    const val CLICK_NEXT_SAFE = """
        (function() {
            var np = document.querySelector('input[name="nextpage"]');
            if (np && String(np.value).trim() === '-1') return 'LAST_PAGE';
            var nextBtn = document.getElementById('mod_quiz-next-nav') ||
                          document.querySelector('input[name="next"], button[name="next"], .mod_quiz-next-nav, .submitbtns input[type="submit"]:last-of-type, .submitbtns button[type="submit"]:last-of-type');
            if (!nextBtn) return 'LAST_PAGE';
            var txt = (nextBtn.value || nextBtn.innerText || '').toLowerCase().trim();
            if (txt.indexOf('finish') !== -1 || txt.indexOf('selesai') !== -1 || txt.indexOf('akhir') !== -1) {
                return 'LAST_PAGE';
            }
            try { nextBtn.scrollIntoView({ behavior: 'auto', block: 'center' }); } catch(e) {}
            nextBtn.click();
            return 'NEXT_CLICKED';
        })();
    """

    fun autoLogin(nik: String, pw: String): String {
        val n = nik.replace("'", "\\'")
        val p = pw.replace("'", "\\'")
        return """
            (function() {
                var u = document.querySelector('#username, input[name="username"]');
                var pwEl = document.querySelector('#password, input[name="password"]');
                var btn = document.querySelector('#loginbtn, button[type="submit"]');
                if (u) { u.value = '$n'; u.dispatchEvent(new Event('input', {bubbles:true})); }
                if (pwEl && '$p'.length > 0) { pwEl.value = '$p'; pwEl.dispatchEvent(new Event('input', {bubbles:true})); }
                if (btn && '$p'.length > 0) { setTimeout(function(){ btn.click(); }, 350); }
            })();
        """
    }
}

// ==================== MAIN ACTIVITY ====================
class MainActivity : AppCompatActivity() {

    companion object {
        private const val GITHUB_KISI_API = "https://api.github.com/repos/BrandonTan26/A-Learning/contents/app/src/main/assets/kisi_kisi"
        private const val GITHUB_RELEASE_API = "https://api.github.com/repos/BrandonTan26/A-Learning/releases/latest"
    }

    private lateinit var prefs: PrefsManager
    private lateinit var db: DatabaseHelper
    private lateinit var bgm: BgmManager

    private lateinit var topBar: LinearLayout
    private lateinit var bottomPanel: LinearLayout
    private lateinit var etUrl: EditText
    private lateinit var btnTheme: TextView
    private lateinit var btnBgmQuick: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var webView: WebView
    private lateinit var tvStatusBadge: TextView
    private lateinit var tvAiPill: TextView
    private lateinit var tvStatusInfo: TextView
    private lateinit var tvAutoLabel: TextView
    private lateinit var switchAutoQuick: SwitchCompat
    private lateinit var btnMateri: TextView
    private lateinit var btnRiwayat: TextView
    private lateinit var btnAction: TextView
    private lateinit var tvFooterVersion: TextView

    private var scanJob: Job? = null
    private var nextPageTriggerJob: Job? = null
    private var isScanning = false
    private var isCycleRunning = false
    private var waitingForNextPage = false
    private var currentPageUrl = "https://alfalearning.sat.co.id/"

    private var activeMateriAdapter: QaListAdapter? = null
    private var activeMateriStats: TextView? = null
    private var activeUploadStatus: TextView? = null
    private var latestFoundRelease: AppReleaseInfo? = null

    private val filePicker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) handleFilesUpload(uris)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun gradBg(start: String, end: String, radiusDp: Int = 0, strokeColor: String? = null): GradientDrawable {
        return GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(Color.parseColor(start), Color.parseColor(end))).apply {
            if (radiusDp > 0) cornerRadius = dp(radiusDp).toFloat()
            if (strokeColor != null) setStroke(dp(1), Color.parseColor(strokeColor))
        }
    }

    private fun getAppVersionName(): String {
        return try {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(packageName, 0).versionName ?: "BT-V.2.0 ULTIMATE"
        } catch (_: Exception) {
            "BT-V.2.0 ULTIMATE"
        }
    }

    private fun getAppVersionCode(): Int {
        return try {
            @Suppress("DEPRECATION")
            val pi = packageManager.getPackageInfo(packageName, 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) pi.longVersionCode.toInt() else pi.versionCode
        } catch (_: Exception) {
            1
        }
    }

    private fun installPrebuiltDbIfNeeded() {
        val dbFile = getDatabasePath("alearning_unlimited_v1.db")
        if (dbFile.exists() && dbFile.length() > 16384L) return
        try {
            dbFile.parentFile?.mkdirs()
            assets.open("prebuilt_alearning.db").use { input ->
                FileOutputStream(dbFile).use { output -> input.copyTo(output) }
            }
            val manifestText = assets.open("prebuilt_manifest.json").bufferedReader().use { it.readText() }
            val arr = JSONArray(manifestText)
            val builtInSet = mutableSetOf<String>()
            for (i in 0 until arr.length()) {
                val name = arr.optString(i, "").trim()
                if (name.isNotEmpty()) builtInSet.add(name)
            }
            if (builtInSet.isNotEmpty()) {
                prefs.importedBuiltInFiles = prefs.importedBuiltInFiles + builtInSet
            }
        } catch (_: Exception) {}
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = PrefsManager(this)
        installPrebuiltDbIfNeeded()
        db = DatabaseHelper(this)
        bgm = BgmManager(this)

        buildMainUi()
        applyTheme()
        setupWebView()
        refreshCounters()

        lifecycleScope.launch(Dispatchers.IO) {
            loadBuiltInKisiKisiSync()
            syncKisiKisiFromGithubInternal(manualTrigger = false)
            checkAppUpdateOnStartup()
        }

        etUrl.setText(prefs.lastUrl)
        webView.loadUrl(prefs.lastUrl)
    }

    override fun onResume() {
        super.onResume()
        bgm.startIfEnabled(prefs.bgmEnabled)
    }

    override fun onPause() {
        super.onPause()
        bgm.pause()
    }

    override fun onDestroy() {
        bgm.stop()
        super.onDestroy()
    }

    // ==================== AUTO UPDATE CHECKER & POPUP ====================
    private suspend fun checkAppUpdateOnStartup() {
        val rel = fetchLatestRelease() ?: return
        if (rel.buildNumber <= getAppVersionCode()) return
        withContext(Dispatchers.Main) {
            if (isFinishing || isDestroyed) return@withContext
            val box = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(20), dp(16), dp(20), dp(10))
            }
            val tvInfo = TextView(this@MainActivity).apply {
                text = "Versi baru ${rel.versionTitle} tersedia!\n(${getAppVersionName()} → ${rel.versionTitle})"
                textSize = 13f
            }
            box.addView(tvInfo)

            val needPerm = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()
            val dlg = AlertDialog.Builder(this@MainActivity)
                .setTitle("🚀 Pembaruan Tersedia")
                .setView(box)
                .setNegativeButton("Nanti", null)
                .setPositiveButton(if (needPerm) "Buka Izin Instalasi" else "Update & Install", null)
                .create()
            dlg.show()
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { btn ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
                    try {
                        startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
                    } catch (_: Exception) {}
                } else {
                    btn.isEnabled = false
                    downloadAndInstallApk(rel) { st -> tvInfo.text = st }
                }
            }
        }
    }

    private fun fetchLatestRelease(): AppReleaseInfo? {
        return try {
            val client = OkHttpClient.Builder()
                .connectTimeout(12, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .build()
            val req = Request.Builder()
                .url(GITHUB_RELEASE_API)
                .addHeader("Accept", "application/vnd.github.v3+json")
                .addHeader("User-Agent", "ALearningPersonal")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val obj = JSONObject(resp.body?.string() ?: "{}")
                val tag = obj.optString("tag_name", "")
                val title = obj.optString("name", tag)
                val buildNum = Regex("\\d+$").find(tag)?.value?.toIntOrNull() ?: 0
                val assets = obj.optJSONArray("assets") ?: JSONArray()
                var apkUrl = ""
                for (i in 0 until assets.length()) {
                    val a = assets.optJSONObject(i) ?: continue
                    val name = a.optString("name", "")
                    if (name.endsWith(".apk", ignoreCase = true)) {
                        apkUrl = a.optString("browser_download_url", "")
                        break
                    }
                }
                if (apkUrl.isNotBlank() && buildNum > 0) AppReleaseInfo(buildNum, title, apkUrl) else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun downloadAndInstallApk(release: AppReleaseInfo, onStatus: (String) -> Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
            runOnUiThread {
                Toast.makeText(this, "Aktifkan izin 'Install aplikasi tidak dikenal' dulu, lalu klik Update lagi.", Toast.LENGTH_LONG).show()
                try {
                    startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
                } catch (_: Exception) {}
            }
            return
        }

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                withContext(Dispatchers.Main) { onStatus("⏳ Mengunduh ${release.versionTitle}...") }
                val client = OkHttpClient.Builder()
                    .connectTimeout(20, TimeUnit.SECONDS)
                    .readTimeout(60, TimeUnit.SECONDS)
                    .followRedirects(true)
                    .build()
                val req = Request.Builder().url(release.apkDownloadUrl).addHeader("User-Agent", "ALearningPersonal").get().build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        withContext(Dispatchers.Main) { onStatus("❌ Gagal download update (HTTP ${resp.code}).") }
                        return@launch
                    }
                    val body = resp.body ?: return@launch
                    val totalBytes = body.contentLength()
                    val apkFile = File(cacheDir, "ALearning-Update.apk")
                    if (apkFile.exists()) apkFile.delete()

                    body.byteStream().use { input ->
                        FileOutputStream(apkFile).use { output ->
                            val buf = ByteArray(8192)
                            var read: Int
                            var downloaded = 0L
                            var lastPct = -1
                            while (input.read(buf).also { read = it } != -1) {
                                output.write(buf, 0, read)
                                downloaded += read
                                if (totalBytes > 0) {
                                    val pct = ((downloaded * 100) / totalBytes).toInt()
                                    if (pct != lastPct && pct % 5 == 0) {
                                        lastPct = pct
                                        withContext(Dispatchers.Main) { onStatus("⬇️ Mengunduh update... $pct%") }
                                    }
                                }
                            }
                        }
                    }

                    withContext(Dispatchers.Main) {
                        onStatus("✅ Selesai diunduh! Membuka installer...")
                        val apkUri = FileProvider.getUriForFile(this@MainActivity, "$packageName.provider", apkFile)
                        val intent = Intent(Intent.ACTION_VIEW).apply {
                            setDataAndType(apkUri, "application/vnd.android.package-archive")
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        startActivity(intent)
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { onStatus("❌ Gagal update: ${e.message}") }
            }
        }
    }

    private suspend fun loadBuiltInKisiKisiSync() {
        try {
            val files = assets.list("kisi_kisi")?.toList() ?: emptyList()
            if (files.isEmpty()) return

            val alreadyImported = prefs.importedBuiltInFiles.toMutableSet()
            val newFiles = files.filter { name ->
                val lower = name.lowercase()
                name !in alreadyImported && (
                    lower.endsWith(".xlsx") || lower.endsWith(".csv") ||
                    lower.endsWith(".json") || lower.endsWith(".pdf") || lower.endsWith(".txt")
                )
            }
            if (newFiles.isEmpty()) return

            var totalAdded = 0
            for (name in newFiles) {
                withContext(Dispatchers.Main) {
                    setStatus("LOAD DB", "#DBEAFE", "#1D4ED8", "Memuat kisi-kisi bawaan: $name...")
                }
                try {
                    totalAdded += StreamingFileParser.parseFromAsset(this, "kisi_kisi/$name", "[Bawaan] $name", db) {}
                    alreadyImported.add(name)
                } catch (_: Exception) {}
            }
            prefs.importedBuiltInFiles = alreadyImported
            withContext(Dispatchers.Main) {
                refreshCounters()
                if (totalAdded > 0) {
                    Toast.makeText(this@MainActivity, "✅ +$totalAdded soal kisi-kisi bawaan dimuat!", Toast.LENGTH_SHORT).show()
                }
            }
        } catch (_: Exception) {}
    }

    private fun checkGithubUpdates(manualTrigger: Boolean) {
        lifecycleScope.launch(Dispatchers.IO) {
            syncKisiKisiFromGithubInternal(manualTrigger)
        }
    }

    private suspend fun syncKisiKisiFromGithubInternal(manualTrigger: Boolean) {
        if (manualTrigger) {
            withContext(Dispatchers.Main) {
                activeUploadStatus?.visibility = View.VISIBLE
                activeUploadStatus?.text = "🔄 Mengecek kisi-kisi terbaru di GitHub..."
                setStatus("CEK UPDATE", "#DBEAFE", "#1D4ED8", "Mengecek update kisi-kisi di GitHub...")
            }
        }
        try {
            val client = OkHttpClient.Builder()
                .connectTimeout(12, TimeUnit.SECONDS)
                .readTimeout(25, TimeUnit.SECONDS)
                .build()
            val req = Request.Builder()
                .url(GITHUB_KISI_API)
                .addHeader("Accept", "application/vnd.github.v3+json")
                .addHeader("User-Agent", "ALearningPersonal")
                .get()
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    if (manualTrigger) {
                        withContext(Dispatchers.Main) {
                            activeUploadStatus?.text = "Gagal cek GitHub (HTTP ${resp.code}). Pastikan repo Public."
                            refreshCounters()
                        }
                    }
                    return
                }

                val arr = JSONArray(resp.body?.string() ?: "[]")
                val synced = prefs.syncedGithubFiles.toMutableSet()
                val builtIn = prefs.importedBuiltInFiles
                var totalAdded = 0
                var newFileCount = 0

                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    if (obj.optString("type") != "file") continue
                    val name = obj.optString("name", "")
                    val sha = obj.optString("sha", "")
                    val dlUrl = obj.optString("download_url", "")
                    val lower = name.lowercase()
                    if (dlUrl.isBlank() || !(lower.endsWith(".xlsx") || lower.endsWith(".csv") || lower.endsWith(".json") || lower.endsWith(".pdf") || lower.endsWith(".txt"))) {
                        continue
                    }

                    val key = "$name|$sha"
                    if (key in synced) continue

                    if (name in builtIn && synced.none { it.startsWith("$name|") }) {
                        synced.add(key)
                        continue
                    }

                    newFileCount++
                    withContext(Dispatchers.Main) {
                        activeUploadStatus?.visibility = View.VISIBLE
                        activeUploadStatus?.text = "⬇️ Mengunduh kisi-kisi baru: $name..."
                        setStatus("UPDATE DB", "#DBEAFE", "#1D4ED8", "Update kisi-kisi: $name...")
                    }

                    val tmpFile = File(cacheDir, "gh_sync_${System.currentTimeMillis()}_$name")
                    try {
                        val dlReq = Request.Builder().url(dlUrl).addHeader("User-Agent", "ALearningPersonal").get().build()
                        client.newCall(dlReq).execute().use { dlResp ->
                            if (dlResp.isSuccessful) {
                                dlResp.body?.byteStream()?.use { input ->
                                    FileOutputStream(tmpFile).use { output -> input.copyTo(output) }
                                }
                                totalAdded += StreamingFileParser.parseFromFile(this, tmpFile, "[GitHub] $name", db) { msg ->
                                    runOnUiThread { activeUploadStatus?.text = msg }
                                }
                                synced.add(key)
                            }
                        }
                    } finally {
                        if (tmpFile.exists()) tmpFile.delete()
                    }
                }

                prefs.syncedGithubFiles = synced
                withContext(Dispatchers.Main) {
                    refreshCounters()
                    if (activeMateriAdapter != null) reloadMateri("")
                    if (newFileCount > 0) {
                        val msg = "✅ Update selesai! +$totalAdded soal baru dari $newFileCount file GitHub."
                        activeUploadStatus?.text = msg
                        Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
                    } else if (manualTrigger) {
                        val msg = "✅ Database sudah paling baru (belum ada kisi-kisi baru di GitHub)."
                        activeUploadStatus?.text = msg
                        Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        } catch (e: Exception) {
            if (manualTrigger) {
                withContext(Dispatchers.Main) {
                    activeUploadStatus?.text = "Gagal cek update: ${e.message}"
                    refreshCounters()
                }
            }
        }
    }

    private fun buildMainUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }

        topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(10), dp(8), dp(10))
        }
        etUrl = EditText(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(38), 1f)
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_GO
            inputType = InputType.TYPE_TEXT_VARIATION_URI
            textSize = 12f
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#94A3B8"))
            hint = "https://alfalearning.sat.co.id/"
            setPadding(dp(10), 0, dp(10), 0)
            background = gradBg("#26FFFFFF", "#26FFFFFF", 12, "#4DFFFFFF")
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_GO) { navigateUrl(); true } else false
            }
        }
        fun topIconBtn(label: String, onClick: () -> Unit): TextView = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(36)).apply { marginStart = dp(4) }
            gravity = Gravity.CENTER; text = label; textSize = 15f; setTextColor(Color.WHITE)
            background = gradBg("#26FFFFFF", "#26FFFFFF", 10)
            setOnClickListener { onClick() }
        }
        val btnReload = topIconBtn("↻") { webView.reload() }
        btnBgmQuick = topIconBtn(if (prefs.bgmEnabled) "🎵" else "🔇") {
            prefs.bgmEnabled = !prefs.bgmEnabled
            btnBgmQuick.text = if (prefs.bgmEnabled) "🎵" else "🔇"
            bgm.startIfEnabled(prefs.bgmEnabled)
        }
        btnTheme = topIconBtn("🌙") { prefs.isDarkGradient = !prefs.isDarkGradient; applyTheme() }
        val btnSettings = topIconBtn("⚙") { showSettingsDialog() }
        val btnGo = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)).apply { marginStart = dp(4) }
            gravity = Gravity.CENTER; text = "Buka"; textSize = 12f; setTypeface(null, Typeface.BOLD); setTextColor(Color.WHITE)
            setPadding(dp(11), 0, dp(11), 0)
            background = gradBg("#2563EB", "#4F46E5", 10)
            setOnClickListener { navigateUrl() }
        }
        topBar.addView(etUrl); topBar.addView(btnReload); topBar.addView(btnBgmQuick); topBar.addView(btnTheme); topBar.addView(btnSettings); topBar.addView(btnGo)
        root.addView(topBar)

        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3))
            max = 100; visibility = View.GONE
        }
        root.addView(progressBar)

        webView = WebView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        root.addView(webView)

        bottomPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            elevation = dp(10).toFloat()
        }
        val statusRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, 0, 0, dp(8))
        }
        tvStatusBadge = TextView(this).apply {
            text = "SIAP"; textSize = 10f; setTypeface(null, Typeface.BOLD); setPadding(dp(7), dp(3), dp(7), dp(3))
        }
        tvAiPill = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(6) }
            text = "AI: OFF"; textSize = 10f; setTypeface(null, Typeface.BOLD); setPadding(dp(7), dp(3), dp(7), dp(3))
            setOnClickListener { showSettingsDialog() }
        }
        tvStatusInfo = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8); marginEnd = dp(4) }
            textSize = 11f; setTypeface(null, Typeface.BOLD); setSingleLine(true); ellipsize = TextUtils.TruncateAt.END
        }
        tvAutoLabel = TextView(this).apply {
            text = "AUTO"
            textSize = 10f
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(2), 0, dp(4), 0)
        }
        switchAutoQuick = SwitchCompat(this).apply {
            isChecked = prefs.autoPilotEnabled
            setOnCheckedChangeListener { _, checked ->
                prefs.autoPilotEnabled = checked
                refreshCounters()
                if (checked && !isScanning && currentPageUrl.contains("/mod/quiz/attempt.php", ignoreCase = true)) {
                    startScanning()
                }
            }
        }
        statusRow.addView(tvStatusBadge); statusRow.addView(tvAiPill); statusRow.addView(tvStatusInfo); statusRow.addView(tvAutoLabel); statusRow.addView(switchAutoQuick)
        bottomPanel.addView(statusRow)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(42))
        }
        btnMateri = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            gravity = Gravity.CENTER; textSize = 13f; setTypeface(null, Typeface.BOLD); text = "Materi (0)"
            setOnClickListener { showMateriDialog() }
        }
        btnRiwayat = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { marginStart = dp(8); marginEnd = dp(8) }
            gravity = Gravity.CENTER; textSize = 13f; setTypeface(null, Typeface.BOLD); text = "Riwayat (0)"
            setOnClickListener { showHistoryDialog() }
        }
        btnAction = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.15f)
            gravity = Gravity.CENTER; textSize = 13f; setTypeface(null, Typeface.BOLD); text = "SCAN"
            setTextColor(Color.WHITE)
            background = gradBg("#2563EB", "#4F46E5", 12)
            setOnClickListener {
                when {
                    isScanning -> stopScanning("Dihentikan pengguna", playAlarm = false)
                    currentPageUrl.contains("/login/", ignoreCase = true) -> showNikPickerDialog()
                    else -> startScanning()
                }
            }
        }
        btnRow.addView(btnMateri); btnRow.addView(btnRiwayat); btnRow.addView(btnAction)
        bottomPanel.addView(btnRow)

        tvFooterVersion = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) }
            gravity = Gravity.CENTER
            text = "⚡ ${getAppVersionName()} • Tap untuk Cek Update"
            textSize = 10f
            setTypeface(null, Typeface.BOLD)
            setOnClickListener { showSettingsDialog() }
        }
        bottomPanel.addView(tvFooterVersion)

        root.addView(bottomPanel)
        setContentView(root)
    }

    private fun applyTheme() {
        val dark = prefs.isDarkGradient
        window.statusBarColor = Color.parseColor(if (dark) "#020617" else "#1E3A8A")
        topBar.background = if (dark) gradBg("#020617", "#1E1B4B") else gradBg("#1E3A8A", "#4F46E5")
        bottomPanel.background = if (dark) gradBg("#0F172A", "#1E1B4B", 0, "#334155") else gradBg("#FFFFFF", "#EEF2FF", 0, "#CBD5E1")
        btnTheme.text = if (dark) "🌙" else "☀️"

        val txtColor = Color.parseColor(if (dark) "#F8FAFC" else "#0F172A")
        btnMateri.background = if (dark) gradBg("#1E293B", "#1E293B", 12, "#475569") else gradBg("#FFFFFF", "#FFFFFF", 12, "#CBD5E1")
        btnMateri.setTextColor(txtColor)
        btnRiwayat.background = if (dark) gradBg("#1E293B", "#1E293B", 12, "#475569") else gradBg("#FFFFFF", "#FFFFFF", 12, "#CBD5E1")
        btnRiwayat.setTextColor(txtColor)
        tvStatusInfo.setTextColor(txtColor)
        tvAutoLabel.setTextColor(txtColor)
        tvFooterVersion.setTextColor(Color.parseColor(if (dark) "#94A3B8" else "#64748B"))
    }

    private fun updateAiPill() {
        val hasKey = prefs.geminiApiKey.isNotBlank() && prefs.aiCorrectionEnabled
        when {
            hasKey && prefs.geminiVerified -> {
                tvAiPill.text = "AI: AKTIF"
                tvAiPill.background = gradBg("#16A34A", "#15803D", 8)
                tvAiPill.setTextColor(Color.WHITE)
            }
            hasKey -> {
                tvAiPill.text = "AI: SIAP"
                tvAiPill.background = gradBg("#2563EB", "#1D4ED8", 8)
                tvAiPill.setTextColor(Color.WHITE)
            }
            else -> {
                tvAiPill.text = "AI: OFF"
                tvAiPill.background = gradBg("#64748B", "#475569", 8)
                tvAiPill.setTextColor(Color.WHITE)
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        webView.settings.apply {
            javaScriptEnabled = true; domStorageEnabled = true; databaseEnabled = true
            useWideViewPort = true; loadWithOverviewMode = true
            setSupportMultipleWindows(false); javaScriptCanOpenWindowsAutomatically = false
            userAgentString = userAgentString.replace("; wv", "")
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)
        webView.addJavascriptInterface(object {
            @JavascriptInterface fun openNikPicker() { runOnUiThread { showNikPickerDialog() } }
        }, "AndroidBridge")

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                progressBar.visibility = if (newProgress < 100) View.VISIBLE else View.GONE
                progressBar.progress = newProgress
            }
        }
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                request?.url?.toString()?.let { view?.loadUrl(it) }
                return true
            }
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                currentPageUrl = url ?: currentPageUrl
                etUrl.setText(currentPageUrl)
                prefs.lastUrl = currentPageUrl
                webView.evaluateJavascript(MoodleJs.BASE, null)
                updateContextForUrl(currentPageUrl)

                if (isScanning && prefs.autoPilotEnabled) {
                    when {
                        currentPageUrl.contains("/mod/quiz/summary.php", ignoreCase = true) -> {
                            waitingForNextPage = false
                            stopScanning("Sudah sampai halaman akhir (Summary)! Silakan cek ulang dan klik Finish sendiri.", playAlarm = true)
                        }
                        currentPageUrl.contains("/mod/quiz/review.php", ignoreCase = true) ||
                        currentPageUrl.contains("/mod/quiz/view.php", ignoreCase = true) -> {
                            waitingForNextPage = false
                            stopScanning("Kuis selesai!", playAlarm = true)
                        }
                        currentPageUrl.contains("/mod/quiz/attempt.php", ignoreCase = true) -> {
                            if (waitingForNextPage || !isCycleRunning) {
                                waitingForNextPage = false
                                nextPageTriggerJob?.cancel()
                                nextPageTriggerJob = lifecycleScope.launch {
                                    delay(450)
                                    if (isScanning && !isCycleRunning) {
                                        runQuizScanCycle()
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun triggerFinishAlarm(message: String) {
        if (prefs.finishAlarmEnabled) {
            try {
                val notifUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                    ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                RingtoneManager.getRingtone(applicationContext, notifUri)?.play()
            } catch (_: Exception) {
                try { ToneGenerator(AudioManager.STREAM_NOTIFICATION, 100).startTone(ToneGenerator.TONE_PROP_BEEP2, 600) } catch (_: Exception) {}
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                    vm.defaultVibrator.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 350, 150, 350), -1))
                } else {
                    @Suppress("DEPRECATION")
                    val v = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) v.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 350, 150, 350), -1))
                    else @Suppress("DEPRECATION") v.vibrate(longArrayOf(0, 350, 150, 350), -1)
                }
            } catch (_: Exception) {}
        }

        AlertDialog.Builder(this)
            .setTitle("🔔 Kuis Selesai Diisi Auto")
            .setMessage(message)
            .setPositiveButton("Oke, Cek & Finish Manual", null)
            .show()
    }

    private fun navigateUrl() {
        var u = etUrl.text.toString().trim()
        if (u.isEmpty()) u = "https://alfalearning.sat.co.id/"
        if (!u.startsWith("http://") && !u.startsWith("https://")) u = "https://$u"
        webView.loadUrl(u)
    }

    private fun setStatus(badge: String, bgHex: String, txtHex: String, info: String) {
        tvStatusBadge.text = badge
        tvStatusBadge.background = gradBg(bgHex, bgHex, 8)
        tvStatusBadge.setTextColor(Color.parseColor(txtHex))
        tvStatusInfo.text = info
    }

    private fun updateContextForUrl(url: String) {
        if (isScanning) return
        if (url.contains("/login/", ignoreCase = true)) {
            setStatus("LOGIN", "#DBEAFE", "#1D4ED8", "Tekan PILIH NIK untuk login otomatis...")
            btnAction.text = "PILIH NIK"
            btnAction.background = gradBg("#2563EB", "#4F46E5", 12)
        } else {
            refreshCounters()
            btnAction.text = "SCAN"
            btnAction.background = gradBg("#2563EB", "#4F46E5", 12)
        }
    }

    private fun refreshCounters() {
        updateAiPill()
        lifecycleScope.launch(Dispatchers.IO) {
            val qa = db.getQaCount()
            val hist = db.getHistoryCount()
            withContext(Dispatchers.Main) {
                btnMateri.text = "Materi ($qa)"
                btnRiwayat.text = "Riwayat ($hist)"
                if (!isScanning && !currentPageUrl.contains("/login/", ignoreCase = true)) {
                    val mode = if (prefs.autoPilotEnabled) "Auto ON" else "Manual"
                    setStatus("SIAP", "#DCFCE7", "#15803D", "$qa materi • $mode")
                }
            }
        }
    }

    private fun startScanning() {
        isScanning = true
        isCycleRunning = false
        waitingForNextPage = false
        btnAction.text = "STOP"
        btnAction.background = gradBg("#DC2626", "#B91C1C", 12)
        runQuizScanCycle()
    }

    private fun stopScanning(reason: String, playAlarm: Boolean) {
        isScanning = false
        isCycleRunning = false
        waitingForNextPage = false
        scanJob?.cancel()
        nextPageTriggerJob?.cancel()
        btnAction.text = if (currentPageUrl.contains("/login/", ignoreCase = true)) "PILIH NIK" else "SCAN"
        btnAction.background = gradBg("#2563EB", "#4F46E5", 12)
        refreshCounters()
        if (playAlarm) triggerFinishAlarm(reason)
        else Toast.makeText(this, reason, Toast.LENGTH_SHORT).show()
    }

    // ==================== TURBO FTS4 (ANTI-LAG, PRIORITAS BANK MODUL -> AI CADANGAN) ====================
    private fun runQuizScanCycle() {
        if (!isScanning || isCycleRunning) return
        isCycleRunning = true
        scanJob?.cancel()
        setStatus("MEMBACA...", "#FEF3C7", "#B45309", "Membaca semua soal di halaman...")

        webView.evaluateJavascript(MoodleJs.EXTRACT_Q) { raw ->
            if (!isScanning) {
                isCycleRunning = false
                return@evaluateJavascript
            }
            val questions = parseQuestions(raw)
            if (questions.isEmpty()) {
                isCycleRunning = false
                if (currentPageUrl.contains("/mod/quiz/summary.php", ignoreCase = true)) {
                    stopScanning("Sudah sampai halaman akhir (Summary)! Silakan klik Finish manual.", playAlarm = true)
                } else {
                    stopScanning("Tidak ditemukan soal kuis di halaman ini. Pastikan halaman kuis sudah terbuka penuh.", playAlarm = false)
                }
                return@evaluateJavascript
            }

            scanJob = lifecycleScope.launch(Dispatchers.IO) {
                try {
                    var answered = 0
                    val useAi = prefs.aiCorrectionEnabled && prefs.geminiApiKey.isNotBlank()
                    val dbCount = db.getQaCount()
                    if (dbCount == 0 && !useAi) {
                        withContext(Dispatchers.Main) {
                            isCycleRunning = false
                            stopScanning("Materi masih 0 & AI belum aktif! Klik Materi -> Cek Update GitHub atau masukkan API Key di ⚙.", playAlarm = false)
                        }
                        return@launch
                    }

                    for (q in questions) {
                        if (!isActive || !isScanning) break

                        withContext(Dispatchers.Main) {
                            setStatus("BANK MODUL #${q.numberText}", "#DCFCE7", "#15803D", "Cari modul No.${q.numberText}... ($answered/${questions.size})")
                        }
                        val ftsCandidates = db.findTopCandidatesForQuestion(q.questionText)
                        val materiMatch = TextMatcher.findBestOptionMatch(q, ftsCandidates)

                        var finalOption: ExtractedQuizOption? = null
                        var finalBadge = ""
                        var isAiBadge = false
                        var histType = "BANK MODUL"
                        var histConf = 0

                        if (materiMatch != null) {
                            finalOption = materiMatch.option
                            finalBadge = "✓ ${materiMatch.confidence}% • BANK MODUL"
                            isAiBadge = false
                            histType = "BANK MODUL"
                            histConf = materiMatch.confidence
                        } else if (useAi) {
                            withContext(Dispatchers.Main) {
                                setStatus("AI #${q.numberText}", "#FEF9C3", "#854D0E", "AI menjawab No.${q.numberText}...")
                            }
                            val aiOpt = GeminiHelper.researchAnswer(prefs.geminiApiKey, q, prefs.geminiActiveModel)
                            if (aiOpt != null) {
                                finalOption = aiOpt
                                finalBadge = "🤖 JAWABAN AI"
                                isAiBadge = true
                                histType = "JAWABAN AI"
                                histConf = 85
                            }
                        }

                        if (finalOption != null) {
                            answered++
                            db.addHistory(QuizHistoryEntry(question = q.questionText, selectedAnswer = finalOption.labelText, sourceType = histType, confidence = histConf))
                            withContext(Dispatchers.Main) {
                                webView.evaluateJavascript(MoodleJs.clickOpt(finalOption.inputId, finalBadge, isAiBadge), null)
                            }
                        }
                        delay(40)
                    }

                    withContext(Dispatchers.Main) {
                        isCycleRunning = false
                        refreshCounters()
                        if (!isScanning) return@withContext
                        if (prefs.autoPilotEnabled) {
                            setStatus("NEXT ($answered/${questions.size})", "#DCFCE7", "#15803D", "Pindah halaman berikutnya...")
                            delay(300)
                            if (!isScanning) return@withContext
                            waitingForNextPage = true
                            webView.evaluateJavascript(MoodleJs.CLICK_NEXT_SAFE) { res ->
                                val cleanRes = res?.replace("\"", "")?.trim() ?: ""
                                if (cleanRes == "LAST_PAGE") {
                                    waitingForNextPage = false
                                    stopScanning(
                                        "Semua soal hingga halaman terakhir sudah selesai diisi otomatis ($answered/${questions.size} di halaman ini).\n\nAuto Pilot berhenti otomatis sebelum Finish agar kamu bisa cek ulang dan klik Finish sendiri.",
                                        playAlarm = true
                                    )
                                }
                            }
                        } else {
                            stopScanning("Halaman selesai dipindai ($answered/${questions.size} terjawab).", playAlarm = false)
                        }
                    }
                } catch (_: CancellationException) {
                    isCycleRunning = false
                } catch (e: Exception) {
                    withContext(Dispatchers.Main) {
                        isCycleRunning = false
                        stopScanning("Error saat scan: ${e.message}", playAlarm = false)
                    }
                }
            }
        }
    }

    private fun parseQuestions(raw: String?): List<ExtractedQuizQuestion> {
        if (raw.isNullOrBlank() || raw == "null") return emptyList()
        return try {
            val json = if (raw.startsWith("\"") && raw.endsWith("\"")) JSONTokener(raw).nextValue().toString() else raw
            val arr = JSONArray(json)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val oa = o.getJSONArray("options")
                val opts = (0 until oa.length()).map { j ->
                    val x = oa.getJSONObject(j)
                    ExtractedQuizOption(x.getString("inputId"), x.getString("labelText"), x.optBoolean("isChecked", false))
                }
                ExtractedQuizQuestion(o.getString("domId"), o.getString("numberText"), o.getString("questionText"), opts)
            }
        } catch (_: Exception) { emptyList() }
    }

    // ==================== DIALOGS ====================
    private fun showSettingsDialog() {
        val scroll = ScrollView(this)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(16), dp(16), dp(16)) }
        scroll.addView(box)

        box.addView(TextView(this).apply { text = "Pengaturan • ${getAppVersionName()}"; textSize = 17f; setTypeface(null, Typeface.BOLD) })

        val updateCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = gradBg("#F0FDF4", "#DCFCE7", 12, "#86EFAC")
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10); bottomMargin = dp(8) }
        }
        val tvUpdateStatus = TextView(this).apply {
            textSize = 12f; setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#166534"))
            text = "📦 Versi terpasang: ${getAppVersionName()}\nKlik 'Cek Update' untuk mengecek versi baru di GitHub."
        }
        val updateBtnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
        }
        val btnDoUpdate = Button(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(40), 1f).apply { marginStart = dp(6) }
            text = "⬇️ Update Aplikasi"
            textSize = 12f
            isEnabled = false
            setTextColor(Color.parseColor("#CBD5E1"))
            background = gradBg("#94A3B8", "#64748B", 10)
            setOnClickListener {
                val rel = latestFoundRelease ?: return@setOnClickListener
                isEnabled = false
                downloadAndInstallApk(rel) { status -> tvUpdateStatus.text = status }
            }
        }
        val btnCheckApp = Button(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(40), 1f)
            text = "🔍 Cek Update"
            textSize = 12f
            setTextColor(Color.WHITE)
            background = gradBg("#16A34A", "#15803D", 10)
            setOnClickListener {
                text = "⏳ Mengecek..."
                tvUpdateStatus.text = "⏳ Mengecek rilis terbaru di GitHub..."
                btnDoUpdate.isEnabled = false
                btnDoUpdate.setTextColor(Color.parseColor("#CBD5E1"))
                btnDoUpdate.background = gradBg("#94A3B8", "#64748B", 10)

                lifecycleScope.launch(Dispatchers.IO) {
                    val rel = fetchLatestRelease()
                    val currentCode = getAppVersionCode()
                    withContext(Dispatchers.Main) {
                        text = "🔍 Cek Update"
                        if (rel == null) {
                            latestFoundRelease = null
                            tvUpdateStatus.text = "ℹ️ Belum ada rilis update di GitHub atau koneksi terputus."
                        } else if (rel.buildNumber > currentCode) {
                            latestFoundRelease = rel
                            tvUpdateStatus.text = "🎉 UPDATE TERSEDIA: ${rel.versionTitle}!\nKlik tombol 'Update Aplikasi' di samping."
                            btnDoUpdate.isEnabled = true
                            btnDoUpdate.setTextColor(Color.WHITE)
                            btnDoUpdate.background = gradBg("#2563EB", "#4F46E5", 10)
                        } else {
                            latestFoundRelease = null
                            tvUpdateStatus.text = "✅ Aplikasi kamu sudah versi paling baru (${getAppVersionName()})."
                            btnDoUpdate.isEnabled = false
                            btnDoUpdate.setTextColor(Color.parseColor("#CBD5E1"))
                            btnDoUpdate.background = gradBg("#94A3B8", "#64748B", 10)
                        }
                    }
                }
            }
        }
        updateBtnRow.addView(btnCheckApp); updateBtnRow.addView(btnDoUpdate)
        updateCard.addView(tvUpdateStatus); updateCard.addView(updateBtnRow)
        box.addView(updateCard)

        val aiCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = gradBg("#EFF6FF", "#E0E7FF", 12, "#93C5FD")
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) }
        }
        val tvAiStatus = TextView(this).apply {
            textSize = 12f; setTypeface(null, Typeface.BOLD)
            text = if (prefs.geminiVerified && prefs.geminiApiKey.isNotBlank()) "✅ STATUS GEMINI: AKTIF (${prefs.geminiActiveModel.ifBlank { "Tertanam" }})"
            else if (prefs.geminiApiKey.isNotBlank()) "⏳ STATUS GEMINI: API Key tersimpan (klik Tes untuk cek)"
            else "❌ STATUS GEMINI: BELUM AKTIF (masukkan API Key)"
            setTextColor(Color.parseColor(if (prefs.geminiVerified) "#15803D" else "#1E3A8A"))
        }
        val swAi = SwitchCompat(this).apply { text = "AI Cadangan (Hanya jika tidak ada di Kisi-Kisi)"; isChecked = prefs.aiCorrectionEnabled }
        val etKey = EditText(this).apply {
            hint = if (BuildConfig.DEFAULT_GEMINI_KEY.isNotBlank()) "Kosongkan untuk pakai AI bawaan" else "Tempel Gemini API Key"
            setText(if (prefs.geminiApiKey == BuildConfig.DEFAULT_GEMINI_KEY) "" else prefs.geminiApiKey)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val btnTestAi = Button(this).apply {
            text = "⚡ TES GEMINI AI SEKARANG"
            setTextColor(Color.WHITE)
            background = gradBg("#2563EB", "#4F46E5", 10)
            setOnClickListener {
                val typed = etKey.text.toString().trim()
                val keyToTest = typed.ifBlank { BuildConfig.DEFAULT_GEMINI_KEY }
                if (typed.isNotBlank()) prefs.geminiApiKey = typed
                text = "⏳ Mengecek koneksi Gemini..."
                tvAiStatus.text = "⏳ Menghubungi server Google Gemini..."
                lifecycleScope.launch(Dispatchers.IO) {
                    val res = GeminiHelper.testKey(keyToTest)
                    prefs.geminiVerified = res.ok
                    prefs.geminiActiveModel = res.model
                    withContext(Dispatchers.Main) {
                        text = "⚡ TES GEMINI AI SEKARANG"
                        tvAiStatus.text = if (res.ok) "✅ STATUS GEMINI: ${res.message}" else "❌ STATUS GEMINI: ${res.message}"
                        tvAiStatus.setTextColor(Color.parseColor(if (res.ok) "#15803D" else "#DC2626"))
                        updateAiPill()
                        Toast.makeText(this@MainActivity, res.message, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
        aiCard.addView(tvAiStatus); aiCard.addView(swAi); aiCard.addView(etKey); aiCard.addView(btnTestAi)
        box.addView(aiCard)

        val swDark = SwitchCompat(this).apply { text = "Mode Dark Gradasi"; isChecked = prefs.isDarkGradient; setOnCheckedChangeListener { _, c -> prefs.isDarkGradient = c; applyTheme() } }
        val swAuto = SwitchCompat(this).apply { text = "Auto Pilot (Next otomatis, STOP sebelum Finish)"; isChecked = prefs.autoPilotEnabled }
        val swAlarm = SwitchCompat(this).apply { text = "Notif Alarm & Getar Saat Selesai"; isChecked = prefs.finishAlarmEnabled }
        val swBgm = SwitchCompat(this).apply {
            text = "Musik Latar (BGM)"
            isChecked = prefs.bgmEnabled
            setOnCheckedChangeListener { _, c ->
                prefs.bgmEnabled = c
                btnBgmQuick.text = if (c) "🎵" else "🔇"
                bgm.startIfEnabled(c)
            }
        }
        box.addView(swDark); box.addView(swAuto); box.addView(swAlarm); box.addView(swBgm)

        box.addView(TextView(this).apply { text = "\nMANAJEMEN NIK (UNLIMITED)"; textSize = 12f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#2563EB")) })
        val etNik = EditText(this).apply { hint = "Masukkan NIK" }
        val etPw = EditText(this).apply { hint = "Password (opsional)"; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
        val nikBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        fun renderNiks() {
            nikBox.removeAllViews()
            db.getAllNiks().forEach { acc ->
                val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                r.addView(TextView(this).apply { layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f); text = "${acc.nik} (${if (acc.password.isBlank()) "tanpa PW" else "••••"})" })
                r.addView(Button(this).apply { text = "Hapus"; setOnClickListener { db.deleteNik(acc.id); renderNiks() } })
                nikBox.addView(r)
            }
        }
        renderNiks()

        val btnAddNik = Button(this).apply {
            text = "+ Tambah NIK"
            setOnClickListener {
                val n = etNik.text.toString().trim()
                if (n.isNotEmpty()) { db.upsertNik(n, etPw.text.toString()); etNik.text.clear(); etPw.text.clear(); renderNiks() }
            }
        }
        box.addView(etNik); box.addView(etPw); box.addView(btnAddNik); box.addView(nikBox)

        AlertDialog.Builder(this)
            .setView(scroll)
            .setPositiveButton("Simpan") { _, _ ->
                prefs.aiCorrectionEnabled = swAi.isChecked
                prefs.autoPilotEnabled = swAuto.isChecked
                prefs.finishAlarmEnabled = swAlarm.isChecked
                prefs.bgmEnabled = swBgm.isChecked
                val newKey = etKey.text.toString().trim()
                if (newKey.isNotBlank()) {
                    if (newKey != prefs.geminiApiKey) prefs.geminiVerified = false
                    prefs.geminiApiKey = newKey
                }
                switchAutoQuick.isChecked = prefs.autoPilotEnabled
                refreshCounters()
                Toast.makeText(this, "Pengaturan disimpan!", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Tutup", null)
            .show()
    }

    private fun showMateriDialog() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(14), dp(14), dp(14)) }
        val tvStats = TextView(this).apply { textSize = 12f; setPadding(0, 0, 0, dp(8)) }
        val tvProg = TextView(this).apply { textSize = 12f; setTextColor(Color.parseColor("#2563EB")); visibility = View.GONE }
        activeMateriStats = tvStats; activeUploadStatus = tvProg

        val btnCheckUpdate = Button(this).apply {
            text = "🔄 Cek Update Kisi-Kisi dari GitHub"
            setTextColor(Color.WHITE)
            background = gradBg("#16A34A", "#15803D", 10)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(42)).apply { bottomMargin = dp(8) }
            setOnClickListener { checkGithubUpdates(manualTrigger = true) }
        }

        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val btnUp = Button(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            text = "+ Upload dari HP"
            setOnClickListener { filePicker.launch(arrayOf("*/*")) }
        }
        val btnMan = Button(this).apply {
            text = "+ Manual"
            setOnClickListener { showManualAddQaDialog { reloadMateri("") } }
        }
        btnRow.addView(btnUp); btnRow.addView(btnMan)

        val etSearch = EditText(this).apply { hint = "Cari soal / jawaban..."; setSingleLine(true) }
        val rv = RecyclerView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(290))
            layoutManager = LinearLayoutManager(this@MainActivity)
        }
        val adapter = QaListAdapter(emptyList()) { entry -> db.deleteQaById(entry.id); reloadMateri(etSearch.text.toString()) }
        activeMateriAdapter = adapter
        rv.adapter = adapter
        reloadMateri("")

        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { reloadMateri(s?.toString() ?: "") }
            override fun afterTextChanged(s: Editable?) {}
        })

        box.addView(TextView(this).apply { text = "Database Materi (Auto-Sync GitHub)"; textSize = 17f; setTypeface(null, Typeface.BOLD) })
        box.addView(tvStats); box.addView(btnCheckUpdate); box.addView(btnRow); box.addView(tvProg); box.addView(etSearch); box.addView(rv)

        AlertDialog.Builder(this)
            .setView(box)
            .setNeutralButton("Hapus Semua") { _, _ ->
                db.clearAllQa()
                prefs.importedBuiltInFiles = emptySet()
                prefs.syncedGithubFiles = emptySet()
                refreshCounters()
            }
            .setPositiveButton("Tutup", null)
            .setOnDismissListener { activeMateriAdapter = null; activeMateriStats = null; activeUploadStatus = null }
            .show()
    }

    private fun reloadMateri(q: String) {
        lifecycleScope.launch(Dispatchers.IO) {
            val items = db.searchQa(q, 100)
            val total = db.getQaCount()
            val files = db.getSourceFileCount()
            withContext(Dispatchers.Main) {
                activeMateriAdapter?.update(items)
                activeMateriStats?.text = "$files file • $total soal tersimpan di SQLite FTS4"
                refreshCounters()
            }
        }
    }

    private fun handleFilesUpload(uris: List<Uri>) {
        activeUploadStatus?.visibility = View.VISIBLE
        activeUploadStatus?.text = "Memulai streaming upload ${uris.size} file..."
        lifecycleScope.launch(Dispatchers.IO) {
            var total = 0
            for (uri in uris) {
                try {
                    total += StreamingFileParser.parseAndStore(this@MainActivity, uri, db) { msg ->
                        runOnUiThread { activeUploadStatus?.text = msg }
                    }
                } catch (e: Exception) {
                    runOnUiThread { Toast.makeText(this@MainActivity, "Gagal baca file: ${e.message}", Toast.LENGTH_LONG).show() }
                }
            }
            withContext(Dispatchers.Main) {
                activeUploadStatus?.text = "Selesai! +$total soal ditambahkan."
                reloadMateri("")
            }
        }
    }

    private fun showManualAddQaDialog(onDone: () -> Unit) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(10), dp(16), dp(10)) }
        val etQ = EditText(this).apply { hint = "Tulis pertanyaan..." }
        val etA = EditText(this).apply { hint = "Tulis jawaban benar..." }
        box.addView(etQ); box.addView(etA)
        AlertDialog.Builder(this).setTitle("Tambah Soal Manual").setView(box)
            .setPositiveButton("Simpan") { _, _ ->
                val q = etQ.text.toString().trim(); val a = etA.text.toString().trim()
                if (q.isNotEmpty() && a.isNotEmpty()) { db.insertQaBatch(listOf(QaEntry(sourceFile = "Manual", question = q, answer = a))); onDone() }
            }.setNegativeButton("Batal", null).show()
    }

    private fun showHistoryDialog() {
        lifecycleScope.launch(Dispatchers.IO) {
            val h = db.getRecentHistory(80)
            withContext(Dispatchers.Main) {
                if (h.isEmpty()) { Toast.makeText(this@MainActivity, "Belum ada riwayat jawaban.", Toast.LENGTH_SHORT).show(); return@withContext }
                val arr = h.map { "[${it.sourceType} ${it.confidence}%]\n${it.question.take(90)}\n→ ${it.selectedAnswer}" }.toTypedArray()
                AlertDialog.Builder(this@MainActivity).setTitle("Riwayat (${h.size})").setItems(arr, null)
                    .setNeutralButton("Bersihkan") { _, _ -> db.clearHistory(); refreshCounters() }
                    .setPositiveButton("Tutup", null).show()
            }
        }
    }

    private fun showNikPickerDialog() {
        val niks = db.getAllNiks()
        if (niks.isEmpty()) { Toast.makeText(this, "Tambahkan NIK dulu di Pengaturan (⚙).", Toast.LENGTH_LONG).show(); showSettingsDialog(); return }
        val labels = niks.map { "${it.nik} ${if (it.password.isBlank()) "(Isi NIK saja)" else "(Auto Login)"}" }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Pilih NIK & Login Otomatis").setItems(labels) { _, i ->
            webView.evaluateJavascript(MoodleJs.autoLogin(niks[i].nik, niks[i].password), null)
        }.setNegativeButton("Batal", null).show()
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (webView.canGoBack()) webView.goBack() else super.onBackPressed()
    }

    inner class QaListAdapter(private var items: List<QaEntry>, private val onDel: (QaEntry) -> Unit) : RecyclerView.Adapter<QaListAdapter.VH>() {
        inner class VH(val card: LinearLayout, val tvQ: TextView, val tvA: TextView, val tvFile: TextView, val btnDel: TextView) : RecyclerView.ViewHolder(card)
        fun update(n: List<QaEntry>) { items = n; notifyDataSetChanged() }
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val card = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), dp(10), dp(10), dp(10))
                background = gradBg("#FFFFFF", "#F1F5F9", 10, "#E2E8F0")
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) }
            }
            val top = LinearLayout(parent.context).apply { orientation = LinearLayout.HORIZONTAL }
            val tvFile = TextView(parent.context).apply { layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f); textSize = 11f; setTextColor(Color.parseColor("#64748B")) }
            val btnDel = TextView(parent.context).apply { text = "🗑"; textSize = 14f; setPadding(dp(6), 0, dp(6), 0) }
            top.addView(tvFile); top.addView(btnDel)
            val tvQ = TextView(parent.context).apply { textSize = 13f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#0F172A")) }
            val tvA = TextView(parent.context).apply { textSize = 13f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#16A34A")) }
            card.addView(top); card.addView(tvQ); card.addView(tvA)
            return VH(card, tvQ, tvA, tvFile, btnDel)
        }
        override fun onBindViewHolder(h: VH, pos: Int) {
            val item = items[pos]
            h.tvFile.text = item.sourceFile
            h.tvQ.text = item.question
            h.tvA.text = "✓ ${item.answer}"
            h.btnDel.setOnClickListener { onDel(item) }
        }
        override fun getItemCount(): Int = items.size
    }
}
