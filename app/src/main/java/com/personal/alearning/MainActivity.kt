package com.personal.alearning

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.OpenableColumns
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

    var geminiApiKey: String
        get() = prefs.getString("gemini_api_key", "") ?: ""
        set(v) = prefs.edit().putString("gemini_api_key", v.trim()).apply()

    var cloudSyncUrl: String
        get() = prefs.getString("cloud_sync_url", "") ?: ""
        set(v) = prefs.edit().putString("cloud_sync_url", v.trim()).apply()

    var lastUrl: String
        get() = prefs.getString("last_url", "https://alfalearning.sat.co.id/") ?: "https://alfalearning.sat.co.id/"
        set(v) = prefs.edit().putString("last_url", v).apply()
}

// ==================== TEXT MATCHER (MULTI-LAYER AKURAT) ====================
object TextMatcher {
    private val nonAlphaNum = Regex("[^a-z0-9\\s]")
    private val multiSpace = Regex("\\s+")
    private val optionPrefix = Regex("^(?:[a-e]|\\d{1,2})\\s*[.)\\-:]\\s*", setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE))

    fun normalize(text: String): String =
        text.lowercase().replace('\n', ' ').replace('\r', ' ').replace(nonAlphaNum, " ").replace(multiSpace, " ").trim()

    fun stripOptionPrefix(text: String): String =
        text.trim().replace(optionPrefix, "").trim()

    fun similarity(a: String, b: String): Double {
        val na = normalize(a)
        val nb = normalize(b)
        if (na.isEmpty() || nb.isEmpty()) return 0.0
        if (na == nb) return 1.0
        if (na.contains(nb) || nb.contains(na)) {
            val minLen = minOf(na.length, nb.length).toDouble()
            val maxLen = max(na.length, nb.length).toDouble()
            val ratio = minLen / maxLen
            if (minLen >= 6.0 && ratio >= 0.45) return 0.85 + (ratio * 0.14)
        }
        val setA = na.split(" ").filter { it.length >= 2 }.toSet()
        val setB = nb.split(" ").filter { it.length >= 2 }.toSet()
        if (setA.isEmpty() || setB.isEmpty()) return 0.0
        val inter = setA.intersect(setB).size.toDouble()
        val union = setA.union(setB).size.toDouble()
        val jaccard = inter / union
        val overlap = inter / minOf(setA.size, setB.size).toDouble()
        return (jaccard * 0.55) + (overlap * 0.45)
    }

    data class MatchResult(val option: ExtractedQuizOption, val confidence: Int, val matchedEntry: QaEntry)

    fun findBestOptionMatch(question: ExtractedQuizQuestion, candidates: List<QaEntry>): MatchResult? {
        var best: MatchResult? = null
        var bestScore = 0.0

        for (c in candidates) {
            val qScore = similarity(question.questionText, c.question)
            if (qScore < 0.42) continue

            val cleanAns = stripOptionPrefix(c.answer)
            if (cleanAns.isEmpty()) continue

            for (opt in question.options) {
                val cleanOpt = stripOptionPrefix(opt.labelText)
                val aScore = similarity(cleanOpt, cleanAns)
                val minAnsThresh = if (qScore >= 0.78) 0.40 else 0.52
                if (aScore < minAnsThresh) continue

                val combined = (qScore * 0.50) + (aScore * 0.50)
                if (combined > bestScore) {
                    bestScore = combined
                    best = MatchResult(opt, (combined * 100).toInt().coerceIn(0, 100), c)
                }
            }
        }
        return if (bestScore >= 0.56) best else null
    }
}

// ==================== UNLIMITED SQLITE + FTS4 DB ====================
class DatabaseHelper(context: Context) : SQLiteOpenHelper(context, "alearning_unlimited_v1.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE qa_entries (id INTEGER PRIMARY KEY AUTOINCREMENT, source_file TEXT NOT NULL, question TEXT NOT NULL, answer TEXT NOT NULL, norm_question TEXT NOT NULL)")
        db.execSQL("CREATE VIRTUAL TABLE qa_fts USING fts4(content='qa_entries', norm_question, answer)")
        db.execSQL("CREATE TRIGGER qa_ai AFTER INSERT ON qa_entries BEGIN INSERT INTO qa_fts(docid, norm_question, answer) VALUES (new.id, new.norm_question, new.answer); END;")
        db.execSQL("CREATE TRIGGER qa_ad AFTER DELETE ON qa_entries BEGIN DELETE FROM qa_fts WHERE docid = old.id; END;")
        db.execSQL("CREATE TABLE nik_accounts (id INTEGER PRIMARY KEY AUTOINCREMENT, nik TEXT NOT NULL UNIQUE, password TEXT NOT NULL)")
        db.execSQL("CREATE TABLE quiz_history (id INTEGER PRIMARY KEY AUTOINCREMENT, timestamp INTEGER NOT NULL, question TEXT NOT NULL, selected_answer TEXT NOT NULL, source_type TEXT NOT NULL, confidence INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX idx_qa_source ON qa_entries(source_file)")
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
        val tokens = norm.split(" ").filter { it.length >= 3 }.distinct().sortedByDescending { it.length }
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
                        if (seenIds.add(id)) {
                            results.add(QaEntry(id, c.getString(1), c.getString(2), c.getString(3), c.getString(4)))
                        }
                    }
                }
            } catch (_: Exception) {}
        }

        if (tokens.size >= 3) runFts(tokens.take(3).joinToString(" AND ") { "$it*" }, 60)
        if (results.size < 20 && tokens.size >= 2) runFts(tokens.take(2).joinToString(" AND ") { "$it*" }, 100)
        if (results.size < 80) runFts(tokens.take(8).joinToString(" OR ") { "$it*" }, 250)
        if (results.isEmpty()) {
            readableDatabase.rawQuery(
                "SELECT id, source_file, question, answer, norm_question FROM qa_entries WHERE norm_question LIKE ? LIMIT 150",
                arrayOf("%${tokens.first()}%")
            ).use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    if (seenIds.add(id)) results.add(QaEntry(id, c.getString(1), c.getString(2), c.getString(3), c.getString(4)))
                }
            }
        }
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

// ==================== STREAMING FILE PARSER (SMART EXCEL + PDF + CSV + JSON + TXT) ====================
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
        val lower = fileName.lowercase()
        onProgress("Membaca $fileName...")
        return when {
            lower.endsWith(".xlsx") -> parseXlsx(context, uri, fileName, db, onProgress)
            lower.endsWith(".csv") -> parseCsv(context, uri, fileName, db, onProgress)
            lower.endsWith(".json") -> parseJson(context, uri, fileName, db, onProgress)
            lower.endsWith(".pdf") -> parsePdf(context, uri, fileName, db, onProgress)
            else -> parseText(context, uri, fileName, db, onProgress)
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
            val foundOpts = mutableMapOf<String, Int>()
            for ((idx, raw) in row) {
                val t = raw.lowercase().trim()
                if (t.isEmpty()) continue
                when {
                    t == "soal" || t == "pertanyaan" || t == "question" || t.contains("pertanyaan") || t.contains("soal") -> if (foundQ == -1) foundQ = idx
                    t == "jawaban" || t == "kunci" || t == "answer" || t.contains("jawaban") || t.contains("kunci") -> if (foundA == -1) foundA = idx
                    t in listOf("a", "opsi a", "pilihan a", "option a") -> foundOpts["a"] = idx
                    t in listOf("b", "opsi b", "pilihan b", "option b") -> foundOpts["b"] = idx
                    t in listOf("c", "opsi c", "pilihan c", "option c") -> foundOpts["c"] = idx
                    t in listOf("d", "opsi d", "pilihan d", "option d") -> foundOpts["d"] = idx
                    t in listOf("e", "opsi e", "pilihan e", "option e") -> foundOpts["e"] = idx
                }
            }
            if (foundQ != -1 && foundA != -1) {
                qIdx = foundQ
                aIdx = foundA
                optIdx.clear()
                optIdx.putAll(foundOpts)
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
            val firstLower = ordered[0].lowercase()
            if (firstLower in listOf("no", "nomor", "id", "soal", "pertanyaan") && ordered.size >= 2 && ordered[1].lowercase() in listOf("soal", "pertanyaan", "jawaban", "kunci")) {
                return null
            }
            val start = if (ordered[0].matches(Regex("^\\d+\\.?$")) && ordered.size >= 3) 1 else 0
            val q = ordered[start]
            val a = if (ordered.size > start + 1) ordered[start + 1] else ordered.last()
            return if (q.length >= 6 && a.isNotBlank() && q != a) Pair(q, a) else null
        }
    }

    private fun parseXlsx(context: Context, uri: Uri, fileName: String, db: DatabaseHelper, onProgress: (String) -> Unit): Int {
        val shared = ArrayList<String>()
        context.contentResolver.openInputStream(uri)?.use { s ->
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
        context.contentResolver.openInputStream(uri)?.use { s ->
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
                                        if (rowMap.isNotEmpty()) {
                                            if (!mapping.detectHeader(rowMap)) {
                                                mapping.extractQa(rowMap)?.let { pair ->
                                                    batch.add(QaEntry(sourceFile = fileName, question = pair.first, answer = pair.second))
                                                    if (batch.size >= 500) {
                                                        total += db.insertQaBatch(batch)
                                                        batch.clear()
                                                        onProgress("Tersimpan $total soal dari $fileName...")
                                                    }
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

    private fun parseCsv(context: Context, uri: Uri, fileName: String, db: DatabaseHelper, onProgress: (String) -> Unit): Int {
        var total = 0
        val batch = ArrayList<QaEntry>(500)
        val mapping = ColumnMapping()
        context.contentResolver.openInputStream(uri)?.use { s ->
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

    private fun parseJson(context: Context, uri: Uri, fileName: String, db: DatabaseHelper, onProgress: (String) -> Unit): Int {
        val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: return 0
        return parseJsonText(text, fileName, db, onProgress)
    }

    fun parseJsonText(text: String, fileName: String, db: DatabaseHelper, onProgress: (String) -> Unit): Int {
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

    private fun parsePdf(context: Context, uri: Uri, fileName: String, db: DatabaseHelper, onProgress: (String) -> Unit): Int {
        PDFBoxResourceLoader.init(context.applicationContext)
        var total = 0
        context.contentResolver.openInputStream(uri)?.use { s ->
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

    private fun parseText(context: Context, uri: Uri, fileName: String, db: DatabaseHelper, onProgress: (String) -> Unit): Int {
        val sb = StringBuilder()
        var total = 0
        val batch = ArrayList<QaEntry>(500)
        context.contentResolver.openInputStream(uri)?.use { s ->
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

// ==================== GEMINI AI HELPER (AUTO-FALLBACK MODELS + TEST) ====================
object GeminiHelper {
    private val client = OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(25, TimeUnit.SECONDS).build()
    private val models = listOf("gemini-2.5-flash", "gemini-2.0-flash", "gemini-1.5-flash")

    fun testKey(apiKey: String): String {
        if (apiKey.isBlank()) return "API Key masih kosong!"
        for (model in models) {
            val payload = JSONObject().put("contents", JSONArray().put(JSONObject().put("parts", JSONArray().put(JSONObject().put("text", "Jawab OK")))))
            val req = Request.Builder()
                .url("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey")
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()
            try {
                client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) return "BERHASIL! Terhubung ke $model"
                    if (resp.code == 400 || resp.code == 403) return "API Key ditolak (HTTP ${resp.code}). Cek ulang API Key di Google AI Studio."
                }
            } catch (e: Exception) {
                return "Gagal koneksi: ${e.message}"
            }
        }
        return "Semua model Gemini gagal diakses. Cek kuota/API Key."
    }

    fun pickBestOption(apiKey: String, question: ExtractedQuizQuestion, hintFromDb: String? = null): ExtractedQuizOption? {
        if (apiKey.isBlank() || question.options.isEmpty()) return null
        val opts = question.options.mapIndexed { i, o -> "${i + 1}. ${o.labelText}" }.joinToString("\n")
        val hintLine = if (!hintFromDb.isNullOrBlank()) "\nReferensi kisi-kisi (verifikasi kebenarannya): $hintFromDb" else ""
        val prompt = "Kamu asisten ahli ujian operasional ritel Alfamart/Moodle. Pilih SATU nomor jawaban paling benar dari pilihan berikut.$hintLine\nBalas HANYA angka nomor pilihan saja (contoh: 1 atau 2 atau 3 atau 4).\n\nPertanyaan:\n${question.questionText}\n\nPilihan:\n$opts"

        val payload = JSONObject().apply {
            put("contents", JSONArray().put(JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
            put("generationConfig", JSONObject().put("temperature", 0.1).put("maxOutputTokens", 16))
        }

        for (model in models) {
            val req = Request.Builder()
                .url("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey")
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()
            try {
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val body = resp.body?.string() ?: return@use
                    val txt = JSONObject(body).optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")
                        ?.optJSONArray("parts")?.optJSONObject(0)?.optString("text", "") ?: ""
                    val idx = (Regex("\\d+").find(txt)?.value?.toIntOrNull() ?: return@use) - 1
                    if (idx in question.options.indices) return question.options[idx]
                }
            } catch (_: Exception) {}
        }
        return null
    }
}

// ==================== MOODLE JS (EXACT SELECTORS FROM A_LEARNING APK) ====================
object MoodleJs {
    const val BASE = """
        (function() {
            if (!document.getElementById('al-unlock-style')) {
                var st = document.createElement('style');
                st.id = 'al-unlock-style';
                st.innerHTML = '* { -webkit-user-select: text !important; user-select: text !important; }';
                document.head.appendChild(st);
            }
            ['copy','cut','paste','contextmenu','selectstart','mousedown'].forEach(function(ev) {
                window.addEventListener(ev, function(e) { e.stopPropagation(); }, true);
            });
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
                var optRows = qNode.querySelectorAll('.answer > div.r0, .answer > div.r1, .answer > div');
                if (optRows.length === 0) optRows = qNode.querySelectorAll('.answer label');
                optRows.forEach(function(row, optIdx) {
                    var inputEl = row.querySelector('input[type="radio"]:not(:disabled), input[type="checkbox"]:not(:disabled)');
                    if (!inputEl) return;
                    if (!inputEl.id) inputEl.id = 'al_opt_' + idx + '_' + optIdx;
                    var labelEl = row.querySelector('[data-region="answer-label"] .flex-fill') ||
                                  row.querySelector('[data-region="answer-label"]') ||
                                  row.querySelector('label') ||
                                  row;
                    var lblText = (labelEl.innerText || labelEl.textContent || '').trim();
                    opts.push({ inputId: inputEl.id, labelText: lblText, isChecked: !!inputEl.checked });
                });
                if (qText && opts.length > 0) {
                    questions.push({ domId: qNode.id || ('q_' + idx), numberText: numText, questionText: qText, options: opts });
                }
            });
            return JSON.stringify(questions);
        })();
    """

    fun clickOpt(inputId: String, badge: String, isAi: Boolean): String {
        val id = inputId.replace("'", "\\'")
        val b = badge.replace("'", "\\'")
        val color = if (isAi) "#D97706" else "#16A34A"
        return """
            (function() {
                var inp = document.getElementById('$id');
                if (!inp) return false;
                try { inp.scrollIntoView({ behavior: 'smooth', block: 'center' }); } catch(e) {}
                inp.checked = true;
                inp.click();
                inp.dispatchEvent(new Event('input', { bubbles: true }));
                inp.dispatchEvent(new Event('change', { bubbles: true }));
                var row = inp.closest('.r0, .r1, div') || inp.parentElement;
                if (row) {
                    var lbl = row.querySelector('[data-region="answer-label"], label');
                    if (lbl && !inp.checked) lbl.click();
                    row.style.border = '2px solid $color';
                    row.style.borderRadius = '8px';
                    row.style.padding = '4px';
                    row.style.backgroundColor = '${if (isAi) "#FEF3C7" else "#DCFCE7"}';
                    var old = row.querySelector('.al-badge'); if (old) old.remove();
                    var s = document.createElement('span');
                    s.className = 'al-badge'; s.innerText = ' $b';
                    s.style.cssText = 'margin-left:6px;padding:2px 6px;border-radius:6px;background:$color;color:#fff;font-size:10px;font-weight:700;';
                    row.appendChild(s);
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
                          document.querySelector('input[name="next"], button[name="next"], .mod_quiz-next-nav');
            if (!nextBtn) return 'LAST_PAGE';
            var txt = (nextBtn.value || nextBtn.innerText || '').toLowerCase();
            if (txt.indexOf('finish') !== -1 || txt.indexOf('selesai') !== -1 || txt.indexOf('akhir') !== -1) {
                return 'LAST_PAGE';
            }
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

    private lateinit var prefs: PrefsManager
    private lateinit var db: DatabaseHelper

    private lateinit var topBar: LinearLayout
    private lateinit var bottomPanel: LinearLayout
    private lateinit var etUrl: EditText
    private lateinit var btnTheme: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var webView: WebView
    private lateinit var tvStatusBadge: TextView
    private lateinit var tvStatusInfo: TextView
    private lateinit var switchAutoQuick: SwitchCompat
    private lateinit var btnMateri: TextView
    private lateinit var btnRiwayat: TextView
    private lateinit var btnAction: TextView

    private var scanJob: Job? = null
    private var isScanning = false
    private var currentPageUrl = "https://alfalearning.sat.co.id/"

    private var activeMateriAdapter: QaListAdapter? = null
    private var activeMateriStats: TextView? = null
    private var activeUploadStatus: TextView? = null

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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = PrefsManager(this)
        db = DatabaseHelper(this)
        buildMainUi()
        applyTheme()
        setupWebView()
        refreshCounters()
        etUrl.setText(prefs.lastUrl)
        webView.loadUrl(prefs.lastUrl)
    }

    private fun buildMainUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }

        // TOP BAR
        topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        etUrl = EditText(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(40), 1f)
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_GO
            inputType = InputType.TYPE_TEXT_VARIATION_URI
            textSize = 13f
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#94A3B8"))
            hint = "https://alfalearning.sat.co.id/"
            setPadding(dp(12), 0, dp(12), 0)
            background = gradBg("#26FFFFFF", "#26FFFFFF", 12, "#4DFFFFFF")
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_GO) { navigateUrl(); true } else false
            }
        }
        fun topIconBtn(label: String, onClick: () -> Unit): TextView = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(38)).apply { marginStart = dp(6) }
            gravity = Gravity.CENTER; text = label; textSize = 16f; setTextColor(Color.WHITE)
            background = gradBg("#26FFFFFF", "#26FFFFFF", 12)
            setOnClickListener { onClick() }
        }
        val btnReload = topIconBtn("↻") { webView.reload() }
        btnTheme = topIconBtn("🌙") { prefs.isDarkGradient = !prefs.isDarkGradient; applyTheme() }
        val btnSettings = topIconBtn("⚙") { showSettingsDialog() }
        val btnGo = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)).apply { marginStart = dp(6) }
            gravity = Gravity.CENTER; text = "Buka"; textSize = 13f; setTypeface(null, Typeface.BOLD); setTextColor(Color.WHITE)
            setPadding(dp(14), 0, dp(14), 0)
            background = gradBg("#2563EB", "#4F46E5", 12)
            setOnClickListener { navigateUrl() }
        }
        topBar.addView(etUrl); topBar.addView(btnReload); topBar.addView(btnTheme); topBar.addView(btnSettings); topBar.addView(btnGo)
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
            setPadding(dp(12), dp(8), dp(12), dp(12))
            elevation = dp(10).toFloat()
        }
        val statusRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, 0, 0, dp(8))
        }
        tvStatusBadge = TextView(this).apply {
            text = "SIAP"; textSize = 11f; setTypeface(null, Typeface.BOLD); setPadding(dp(8), dp(3), dp(8), dp(3))
        }
        tvStatusInfo = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8); marginEnd = dp(8) }
            textSize = 12f; setTypeface(null, Typeface.BOLD); setSingleLine(true); ellipsize = TextUtils.TruncateAt.END
        }
        switchAutoQuick = SwitchCompat(this).apply {
            isChecked = prefs.autoPilotEnabled
            setOnCheckedChangeListener { _, checked -> prefs.autoPilotEnabled = checked; refreshCounters() }
        }
        statusRow.addView(tvStatusBadge); statusRow.addView(tvStatusInfo); statusRow.addView(switchAutoQuick)
        bottomPanel.addView(statusRow)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44))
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
                    currentPageUrl.contains("/login/") -> showNikPickerDialog()
                    else -> startScanning()
                }
            }
        }
        btnRow.addView(btnMateri); btnRow.addView(btnRiwayat); btnRow.addView(btnAction)
        bottomPanel.addView(btnRow)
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
                        currentPageUrl.contains("/mod/quiz/attempt.php") -> runQuizScanCycle()
                        currentPageUrl.contains("/mod/quiz/summary.php") -> {
                            stopScanning("Sudah sampai halaman akhir! Silakan cek & klik Finish sendiri.", playAlarm = true)
                        }
                        currentPageUrl.contains("/mod/quiz/review.php") || currentPageUrl.contains("/mod/quiz/view.php") -> {
                            stopScanning("Kuis selesai!", playAlarm = true)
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
                val r = RingtoneManager.getRingtone(applicationContext, notifUri)
                r?.play()
            } catch (_: Exception) {
                try {
                    ToneGenerator(AudioManager.STREAM_NOTIFICATION, 100).startTone(ToneGenerator.TONE_PROP_BEEP2, 600)
                } catch (_: Exception) {}
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                    vm.defaultVibrator.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 300, 150, 300), -1))
                } else {
                    @Suppress("DEPRECATION")
                    val v = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        v.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 300, 150, 300), -1))
                    } else {
                        @Suppress("DEPRECATION")
                        v.vibrate(longArrayOf(0, 300, 150, 300), -1)
                    }
                }
            } catch (_: Exception) {}
        }

        AlertDialog.Builder(this)
            .setTitle("🔔 Auto Pilot Selesai")
            .setMessage(message)
            .setPositiveButton("Oke, Cek Manual", null)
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
        if (url.contains("/login/")) {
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
        lifecycleScope.launch(Dispatchers.IO) {
            val qa = db.getQaCount()
            val hist = db.getHistoryCount()
            withContext(Dispatchers.Main) {
                btnMateri.text = "Materi ($qa)"
                btnRiwayat.text = "Riwayat ($hist)"
                if (!isScanning && !currentPageUrl.contains("/login/")) {
                    val mode = if (prefs.autoPilotEnabled) "Auto" else "Manual"
                    setStatus("SIAP", "#DCFCE7", "#15803D", "Personal Unlimited • $qa materi • $mode")
                }
            }
        }
    }

    private fun startScanning() {
        isScanning = true
        btnAction.text = "STOP"
        btnAction.background = gradBg("#DC2626", "#B91C1C", 12)
        runQuizScanCycle()
    }

    private fun stopScanning(reason: String, playAlarm: Boolean) {
        isScanning = false
        scanJob?.cancel()
        btnAction.text = if (currentPageUrl.contains("/login/")) "PILIH NIK" else "SCAN"
        btnAction.background = gradBg("#2563EB", "#4F46E5", 12)
        refreshCounters()
        if (playAlarm) triggerFinishAlarm(reason)
        else Toast.makeText(this, reason, Toast.LENGTH_SHORT).show()
    }

    private fun runQuizScanCycle() {
        scanJob?.cancel()
        setStatus("MEMBACA...", "#FEF3C7", "#B45309", "Membaca soal & pilihan di halaman...")
        webView.evaluateJavascript(MoodleJs.EXTRACT_Q) { raw ->
            if (!isScanning) return@evaluateJavascript
            val questions = parseQuestions(raw)
            if (questions.isEmpty()) {
                if (currentPageUrl.contains("/mod/quiz/summary.php")) {
                    stopScanning("Sudah sampai halaman akhir (Summary)! Silakan klik Finish manual.", playAlarm = true)
                } else {
                    stopScanning("Tidak ditemukan soal kuis di halaman ini.", playAlarm = false)
                }
                return@evaluateJavascript
            }
            scanJob = lifecycleScope.launch(Dispatchers.IO) {
                var answered = 0
                for (q in questions) {
                    if (!isActive || !isScanning) break
                    withContext(Dispatchers.Main) {
                        setStatus("VERIFIKASI No.${q.numberText}", "#FEF3C7", "#B45309", "Mencari materi... ($answered/${questions.size})")
                    }

                    val candidates = db.findTopCandidatesForQuestion(q.questionText)
                    val match = TextMatcher.findBestOptionMatch(q, candidates)

                    if (match != null && match.confidence >= 70) {
                        answered++
                        db.addHistory(QuizHistoryEntry(question = q.questionText, selectedAnswer = match.option.labelText, sourceType = "MATERI", confidence = match.confidence))
                        withContext(Dispatchers.Main) {
                            webView.evaluateJavascript(MoodleJs.clickOpt(match.option.inputId, "MATERI ${match.confidence}%", false), null)
                        }
                    } else if (prefs.aiCorrectionEnabled && prefs.geminiApiKey.isNotBlank()) {
                        withContext(Dispatchers.Main) {
                            setStatus("AI No.${q.numberText}", "#FEF3C7", "#B45309", "Gemini memverifikasi soal No.${q.numberText}...")
                        }
                        val hint = match?.matchedEntry?.answer
                        val aiOpt = GeminiHelper.pickBestOption(prefs.geminiApiKey, q, hint)
                        if (aiOpt != null) {
                            answered++
                            db.addHistory(QuizHistoryEntry(question = q.questionText, selectedAnswer = aiOpt.labelText, sourceType = "AI", confidence = 90))
                            withContext(Dispatchers.Main) {
                                webView.evaluateJavascript(MoodleJs.clickOpt(aiOpt.inputId, "AI", true), null)
                            }
                        } else if (match != null) {
                            answered++
                            db.addHistory(QuizHistoryEntry(question = q.questionText, selectedAnswer = match.option.labelText, sourceType = "MATERI", confidence = match.confidence))
                            withContext(Dispatchers.Main) {
                                webView.evaluateJavascript(MoodleJs.clickOpt(match.option.inputId, "MATERI ${match.confidence}%", false), null)
                            }
                        }
                    } else if (match != null) {
                        answered++
                        db.addHistory(QuizHistoryEntry(question = q.questionText, selectedAnswer = match.option.labelText, sourceType = "MATERI", confidence = match.confidence))
                        withContext(Dispatchers.Main) {
                            webView.evaluateJavascript(MoodleJs.clickOpt(match.option.inputId, "MATERI ${match.confidence}%", false), null)
                        }
                    }
                    delay(300)
                }

                withContext(Dispatchers.Main) {
                    refreshCounters()
                    if (!isScanning) return@withContext
                    if (prefs.autoPilotEnabled) {
                        setStatus("SELESAI ($answered/${questions.size})", "#DCFCE7", "#15803D", "Mengecek halaman berikutnya...")
                        delay(700)
                        if (!isScanning) return@withContext
                        webView.evaluateJavascript(MoodleJs.CLICK_NEXT_SAFE) { res ->
                            val cleanRes = res?.replace("\"", "")?.trim() ?: ""
                            if (cleanRes == "LAST_PAGE") {
                                stopScanning(
                                    "Semua soal hingga halaman terakhir sudah selesai dijawab ($answered/${questions.size} di halaman ini).\n\nAuto Pilot berhenti otomatis agar kamu bisa cek ulang dan klik Finish sendiri.",
                                    playAlarm = true
                                )
                            }
                        }
                    } else {
                        stopScanning("Halaman selesai dipindai ($answered/${questions.size} terjawab).", playAlarm = false)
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

        box.addView(TextView(this).apply { text = "Pengaturan • Personal Unlimited"; textSize = 18f; setTypeface(null, Typeface.BOLD) })
        box.addView(TextView(this).apply { text = "Auto Pilot berhenti otomatis sebelum Finish + Alarm Selesai."; textSize = 12f; setPadding(0, dp(2), 0, dp(12)) })

        val swDark = SwitchCompat(this).apply { text = "Mode Dark Gradasi"; isChecked = prefs.isDarkGradient; setOnCheckedChangeListener { _, c -> prefs.isDarkGradient = c; applyTheme() } }
        val swAuto = SwitchCompat(this).apply { text = "Auto Pilot (Next otomatis, STOP di akhir)"; isChecked = prefs.autoPilotEnabled }
        val swAlarm = SwitchCompat(this).apply { text = "Alarm & Getar Saat Selesai"; isChecked = prefs.finishAlarmEnabled }
        val swAi = SwitchCompat(this).apply { text = "AI Koreksi & Bantu Jawab (Gemini)"; isChecked = prefs.aiCorrectionEnabled }
        val etKey = EditText(this).apply { hint = "Tempel Gemini API Key (dari aistudio.google.com)"; setText(prefs.geminiApiKey); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }

        val btnTestAi = Button(this).apply {
            text = "Tes Koneksi Gemini AI"
            setOnClickListener {
                val key = etKey.text.toString().trim()
                text = "Mengetes..."
                lifecycleScope.launch(Dispatchers.IO) {
                    val result = GeminiHelper.testKey(key)
                    withContext(Dispatchers.Main) {
                        text = "Tes Koneksi Gemini AI"
                        Toast.makeText(this@MainActivity, result, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }

        val etCloud = EditText(this).apply { hint = "URL Sync Neon/Vercel JSON (opsional)"; setText(prefs.cloudSyncUrl) }
        val btnSyncCloud = Button(this).apply {
            text = "Sync Database dari Cloud / Neon URL"
            setOnClickListener {
                val url = etCloud.text.toString().trim()
                if (url.isBlank()) { Toast.makeText(this@MainActivity, "Isi URL API JSON dulu.", Toast.LENGTH_SHORT).show(); return@setOnClickListener }
                text = "Menyinkronkan..."
                lifecycleScope.launch(Dispatchers.IO) {
                    try {
                        val client = OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).build()
                        val req = Request.Builder().url(url).get().build()
                        client.newCall(req).execute().use { resp ->
                            val body = resp.body?.string() ?: ""
                            if (resp.isSuccessful && body.startsWith("[")) {
                                val added = StreamingFileParser.parseJsonText(body, "CloudSync", db) {}
                                withContext(Dispatchers.Main) {
                                    text = "Sync Database dari Cloud / Neon URL"
                                    refreshCounters()
                                    Toast.makeText(this@MainActivity, "Berhasil sync +$added soal!", Toast.LENGTH_LONG).show()
                                }
                            } else {
                                withContext(Dispatchers.Main) {
                                    text = "Sync Database dari Cloud / Neon URL"
                                    Toast.makeText(this@MainActivity, "Gagal sync (HTTP ${resp.code}). Pastikan response berupa JSON Array.", Toast.LENGTH_LONG).show()
                                }
                            }
                        }
                    } catch (e: Exception) {
                        withContext(Dispatchers.Main) {
                            text = "Sync Database dari Cloud / Neon URL"
                            Toast.makeText(this@MainActivity, "Error sync: ${e.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
        }

        box.addView(swDark); box.addView(swAuto); box.addView(swAlarm); box.addView(swAi); box.addView(etKey); box.addView(btnTestAi)
        box.addView(TextView(this).apply { text = "\nCLOUD / NEON SYNC (OPSIONAL)"; textSize = 12f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#2563EB")) })
        box.addView(etCloud); box.addView(btnSyncCloud)

        box.addView(TextView(this).apply { text = "\nMANAJEMEN NIK (UNLIMITED)"; textSize = 12f; setTypeface(null, Typeface.BOLD); setTextColor(Color.parseColor("#2563EB")) })
        val etNik = EditText(this).apply { hint = "NIK (misal 17084306)" }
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
                prefs.geminiApiKey = etKey.text.toString()
                prefs.cloudSyncUrl = etCloud.text.toString()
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

        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val btnUp = Button(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            text = "+ Upload File (XLSX/CSV/PDF/TXT)"
            setOnClickListener { filePicker.launch(arrayOf("*/*")) }
        }
        val btnMan = Button(this).apply {
            text = "+ Manual"
            setOnClickListener { showManualAddQaDialog { reloadMateri("") } }
        }
        btnRow.addView(btnUp); btnRow.addView(btnMan)

        val etSearch = EditText(this).apply { hint = "Cari soal / jawaban..."; setSingleLine(true) }
        val rv = RecyclerView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(320))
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

        box.addView(TextView(this).apply { text = "Database Materi (Unlimited)"; textSize = 17f; setTypeface(null, Typeface.BOLD) })
        box.addView(tvStats); box.addView(btnRow); box.addView(tvProg); box.addView(etSearch); box.addView(rv)

        AlertDialog.Builder(this)
            .setView(box)
            .setNeutralButton("Hapus Semua") { _, _ -> db.clearAllQa(); refreshCounters() }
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
