package app.fieldtranslate

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.util.zip.ZipInputStream

internal fun translator(koreanInput: Boolean) = Translation.getClient(
    TranslatorOptions.Builder()
        .setSourceLanguage(if (koreanInput) TranslateLanguage.KOREAN else TranslateLanguage.ENGLISH)
        .setTargetLanguage(if (koreanInput) TranslateLanguage.ENGLISH else TranslateLanguage.KOREAN)
        .build()
)

internal fun prepareSpeechModel(context: Context, korean: Boolean): File {
    val name = "vosk-model-small-" + if (korean) "ko-0.22" else "en-us-0.15"
    val root = File(context.filesDir, "models")
    val model = File(root, name)
    val complete = File(model, "ready")
    if (complete.exists()) return model
    ZipInputStream(context.assets.open("$name.zip").buffered()).use { zip ->
        while (true) {
            val entry = zip.nextEntry ?: break
            val target = File(root, entry.name).canonicalFile
            require(target == model.canonicalFile || target.path.startsWith(model.canonicalPath + File.separator))
            if (entry.isDirectory) target.mkdirs() else {
                target.parentFile?.mkdirs()
                target.outputStream().buffered().use { zip.copyTo(it) }
            }
        }
    }
    require(File(model, "am/final.mdl").isFile)
    complete.writeText("1")
    return model
}

internal class Journal(context: Context) : SQLiteOpenHelper(context.applicationContext, "field.db", null, 3) {
    init {
        setWriteAheadLoggingEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE entries (
            id INTEGER PRIMARY KEY, time INTEGER, session TEXT, source TEXT,
            original TEXT, translation TEXT, day TEXT, clock TEXT, note TEXT, company TEXT,
            photo BLOB, ir INTEGER NOT NULL DEFAULT 0, vica INTEGER NOT NULL DEFAULT 0
        )""")
        createIndex(db)
    }

    private fun createIndex(db: SQLiteDatabase) {
        db.execSQL("CREATE INDEX IF NOT EXISTS entries_day_time ON entries(day,time,id)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            for (column in listOf("day", "clock", "note", "company")) {
                db.execSQL("ALTER TABLE entries ADD COLUMN $column TEXT DEFAULT ''")
            }
            db.execSQL("ALTER TABLE entries ADD COLUMN photo BLOB")
            db.execSQL("UPDATE entries SET day=date(time/1000,'unixepoch','localtime'), clock=strftime('%H:%M',time/1000,'unixepoch','localtime')")
        }
        db.execSQL("ALTER TABLE entries ADD COLUMN ir INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE entries ADD COLUMN vica INTEGER NOT NULL DEFAULT 0")
        if (oldVersion == 2) {
            // The old fields meant an IR candidate company and a VICA review track.
            db.execSQL("UPDATE entries SET ir=(coalesce(company,'')<>''), vica=(coalesce(track,'')<>'')")
        }
        createIndex(db)
    }

    private fun Tags.values() = ContentValues().also {
        it.put("note", note)
        it.put("company", company)
        it.put("ir", ir)
        it.put("vica", vica)
    }

    fun save(time: Long, session: String, source: String, original: String, translation: String,
             tags: Tags = Tags(), photo: ByteArray? = null) {
        val local = java.time.Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault())
        writableDatabase.insertOrThrow("entries", null, tags.values().apply {
            put("time", time)
            put("day", local.toLocalDate().toString())
            put("clock", local.toLocalTime().toString().take(5))
            put("session", session)
            put("source", source)
            put("original", original)
            put("translation", translation)
            put("photo", photo)
        })
    }

    fun tag(id: Long, tags: Tags) {
        check(writableDatabase.update("entries", tags.values(), "id=?", arrayOf(id.toString())) == 1)
    }

    fun read(day: LocalDate): List<Entry> {
        val sql = """SELECT id,day||' '||clock,session,source,original,translation,company,note,ir,vica,
            photo IS NOT NULL FROM entries WHERE day=? ORDER BY time,id"""
        return readableDatabase.rawQuery(sql, arrayOf(day.toString())).use { c ->
            buildList {
                while (c.moveToNext()) {
                    val tags = Tags(c.getString(6).orEmpty(), c.getString(7).orEmpty(), c.getInt(8) == 1, c.getInt(9) == 1)
                    add(Entry(c.getLong(0), c.getString(1), c.getString(2), c.getString(3),
                        c.getString(4).orEmpty(), c.getString(5).orEmpty(), tags, c.getInt(10) == 1))
                }
            }
        }
    }

    fun photo(id: Long): ByteArray = readableDatabase.rawQuery(
        "SELECT photo FROM entries WHERE id=?", arrayOf(id.toString())
    ).use { c ->
        check(c.moveToFirst() && !c.isNull(0))
        c.getBlob(0)
    }

    // Existing drafts are accessible only via a separate, explicit backup.
    fun hasPreviousDrafts(): Boolean {
        val db = readableDatabase
        val exists = db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='pitches'",null)
            .use { it.moveToFirst() }
        return exists && db.rawQuery("SELECT 1 FROM pitches LIMIT 1",null).use { it.moveToFirst() }
    }

    fun writePreviousDrafts(writer: java.io.Writer) {
        readableDatabase.rawQuery("SELECT company,fields FROM pitches ORDER BY company",null).use { c ->
            while (c.moveToNext()) {
                writer.appendLine(c.getString(0))
                val values = org.json.JSONArray(c.getString(1))
                for (i in 0 until values.length()) writer.appendLine("${i+1}. ${values.optString(i)}")
                writer.appendLine()
            }
        }
    }
}
