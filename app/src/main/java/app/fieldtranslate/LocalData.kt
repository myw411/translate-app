package app.fieldtranslate

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction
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

internal class Journal(context: Context, dbName: String = "field.db") :
    SQLiteOpenHelper(context.applicationContext, dbName, null, 8) {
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
        addEditing(db)
        addInputs(db)
        addLectures(db)
        addDecision(db)
        addDisplay(db)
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
        if (oldVersion < 3) {
            db.execSQL("ALTER TABLE entries ADD COLUMN ir INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE entries ADD COLUMN vica INTEGER NOT NULL DEFAULT 0")
        }
        if (oldVersion == 2) {
            // The old fields meant an IR candidate company and a VICA review track.
            db.execSQL("UPDATE entries SET ir=(coalesce(company,'')<>''), vica=(coalesce(track,'')<>'')")
        }
        createIndex(db)
        if (oldVersion < 4) addEditing(db)
        if (oldVersion < 5) addInputs(db)
        if (oldVersion < 6) addLectures(db)
        if (oldVersion < 7) addDecision(db)
        if (oldVersion < 8) addDisplay(db)
    }

    private fun addDisplay(db: SQLiteDatabase) {
        for (key in listOf("live_line","asr_ms","queue_ms"))
            db.execSQL("ALTER TABLE entries ADD COLUMN $key INTEGER NOT NULL DEFAULT -1")
        db.execSQL("ALTER TABLE entries ADD COLUMN display_ms TEXT NOT NULL DEFAULT ''")
        db.execSQL("CREATE INDEX IF NOT EXISTS live_line_idx ON entries(lecture_id,live_line) WHERE live_line>0")
    }

    fun recordDisplay(lecture: String, event: DisplayEvent) {
        // Relative offsets only. Never change user text, timestamps or deletion state.
        writableDatabase.execSQL("""UPDATE entries SET display_ms=display_ms||?
            WHERE lecture_id=? AND live_line>0 AND live_line=? AND removed=''""",
            arrayOf(event.encoded(),lecture,event.line))
    }

    private fun addDecision(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE entries ADD COLUMN decision TEXT NOT NULL DEFAULT ''")
    }

    private fun addLectures(db: SQLiteDatabase) {
        for (column in listOf("lecture_id","lecture_day","engine"))
            db.execSQL("ALTER TABLE entries ADD COLUMN $column TEXT NOT NULL DEFAULT ''")
        for (column in listOf("profile","delay_ms","join_ms"))
            db.execSQL("ALTER TABLE entries ADD COLUMN $column INTEGER NOT NULL DEFAULT -1")
        db.execSQL("CREATE INDEX lecture_day_idx ON entries(lecture_day)")
    }

    private fun addInputs(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE input_turns (
            id INTEGER PRIMARY KEY, visit TEXT NOT NULL, at_local TEXT NOT NULL,
            original TEXT NOT NULL, translation TEXT NOT NULL
        )""")
    }

    fun inputStats(): Pair<Long,Int> = readableDatabase.rawQuery(
        "SELECT COALESCE(MAX(id),0),COUNT(*) FROM input_turns",null
    ).use { c -> check(c.moveToFirst()); c.getLong(0) to c.getInt(1) }

    fun addInput(turn: InputTurn) {
        writableDatabase.insertOrThrow("input_turns",null,ContentValues().apply {
            put("id",turn.id)
            put("visit",turn.visit)
            put("at_local",turn.time.toString())
            put("original",turn.source)
            put("translation",requireNotNull(turn.translation))
        })
    }

    fun reviseInput(turn: InputTurn) {
        val values = ContentValues().apply {
            put("original",turn.source)
            put("translation",requireNotNull(turn.translation))
        }
        check(writableDatabase.update("input_turns",values,"id=?",arrayOf(turn.id.toString())) == 1)
    }

    fun inputGroups(): List<InputGroup> = readableDatabase.rawQuery(
        """SELECT substr(at_local,1,10),visit,COUNT(*) FROM input_turns
           GROUP BY substr(at_local,1,10),visit ORDER BY MAX(id) DESC""", null
    ).use { c ->
        buildList { while (c.moveToNext()) add(InputGroup(c.getString(0),c.getString(1),c.getInt(2))) }
    }

    fun inputTurns(group: InputGroup): List<InputTurn> = readableDatabase.rawQuery(
        """SELECT id,at_local,original,translation FROM input_turns
           WHERE substr(at_local,1,10)=? AND visit=? ORDER BY id""",arrayOf(group.day,group.visit)
    ).use { c ->
        buildList {
            while (c.moveToNext()) add(InputTurn(c.getLong(0),group.visit,java.time.LocalDateTime.parse(c.getString(1)),
                c.getString(2),c.getString(3)))
        }
    }

    fun discardInputs(ids: Set<Long>) = write { deleteInputs(it,ids) }

    private fun deleteInputs(db: SQLiteDatabase,ids: Set<Long>) {
        for (id in ids) check(db.delete("input_turns","id=?",arrayOf(id.toString())) == 1)
    }

    private fun addEditing(db: SQLiteDatabase) {
        for (col in listOf("subtitle", "created", "modified", "removed")) {
            db.execSQL("ALTER TABLE entries ADD COLUMN $col TEXT NOT NULL DEFAULT ''")
        }
        db.execSQL("UPDATE entries SET created=day||' '||clock")
        // Keep record references unique even after deleting the most recent row.
        db.execSQL("CREATE TABLE journal_sequence (last_id INTEGER NOT NULL)")
        db.execSQL("INSERT INTO journal_sequence SELECT COALESCE(MAX(id),0) FROM entries")
    }

    private fun <T> write(block: (SQLiteDatabase) -> T): T {
        val db = writableDatabase
        return db.transaction { block(this) }
    }

    private fun Tags.values() = ContentValues().also {
        it.put("note", note)
        it.put("company", company)
        it.put("ir", ir)
        it.put("vica", vica)
    }

    fun save(time: Long, session: String, source: String, original: String, translation: String,
             tags: Tags = Tags(), photo: ByteArray? = null, subtitle: String = "",
             inputIds: Set<Long> = emptySet(), lecture: LectureStamp? = null,
             live: LectureLine? = null): Long = write { db ->
        val local = java.time.Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault())
        // The selected drafts and the new record change in the same transaction.
        deleteInputs(db,inputIds)
        db.execSQL("UPDATE journal_sequence SET last_id=last_id+1")
        val id = android.database.DatabaseUtils.longForQuery(db,"SELECT last_id FROM journal_sequence",null)
        db.insertOrThrow("entries", null, tags.values().apply {
            put("id", id)
            put("subtitle", subtitle)
            put("created", local.toLocalDate().toString() + " " + local.toLocalTime().toString().take(5))
            put("time", time)
            put("day", local.toLocalDate().toString())
            put("clock", local.toLocalTime().toString().take(5))
            put("session", session)
            put("source", source)
            put("original", original)
            put("translation", translation)
            put("photo", photo)
            lecture?.let {
                put("lecture_id",it.id)
                put("lecture_day",it.day)
                put("profile",it.profile)
                put("engine",it.engine)
                put("delay_ms",it.delayMs)
                put("join_ms",it.joinMs)
                put("decision",it.decision)
            }
            live?.let {
                put("live_line",it.id)
                put("asr_ms",it.asrMs)
                put("queue_ms",it.queueMs)
            }
        })
    }

    fun update(entry: Entry, replacement: ByteArray? = null) {
        val values = entry.tags.values().apply {
            put("day",entry.time.take(10))
            put("clock",entry.time.takeLast(5))
            put("modified",java.time.LocalDateTime.now().toString().take(16).replace('T',' '))
            put("session",entry.name)
            put("subtitle",entry.subtitle)
            put("original",entry.original)
            put("translation",entry.result)
            if (replacement != null) put("photo",replacement)
            else if (!entry.hasPhoto) putNull("photo")
        }
        check(writableDatabase.update("entries",values,"id=? AND removed=''",arrayOf(entry.id.toString())) == 1)
    }

    // A short undo window avoids buffering a visit's worth of images in memory.
    fun remove(ids: List<Long>, ticket: String) = write { db ->
        require(ticket.isNotBlank() && ids.isNotEmpty())
        val values = ContentValues().apply { put("removed",ticket) }
        for (id in ids) {
            check(db.update("entries",values,"id=? AND removed=''",arrayOf(id.toString())) == 1)
        }
    }

    fun undo(ticket: String) {
        require(ticket.isNotBlank())
        check(writableDatabase.update("entries",ContentValues().apply { put("removed","") },
            "removed=?",arrayOf(ticket)) > 0)
    }

    fun purge(ticket: String) {
        require(ticket.isNotBlank())
        writableDatabase.delete("entries","removed=?",arrayOf(ticket))
    }

    fun purgeInterruptedDeletes() {
        writableDatabase.delete("entries","removed<>''",null)
    }

    fun read(day: LocalDate): List<Entry> {
        val sql = """SELECT id,day||' '||clock,session,source,original,translation,company,note,ir,vica,
            photo IS NOT NULL,subtitle,modified,created,lecture_id,lecture_day,profile,engine,delay_ms,join_ms,decision
            FROM entries WHERE ((day=? AND lecture_day='') OR lecture_day=?) AND removed='' ORDER BY day,clock,id"""
        return readableDatabase.rawQuery(sql, arrayOf(day.toString(),day.toString())).use { c ->
            buildList {
                while (c.moveToNext()) {
                    val tags = Tags(c.getString(6).orEmpty(), c.getString(7).orEmpty(), c.getInt(8) == 1, c.getInt(9) == 1)
                    add(Entry(c.getLong(0), c.getString(1), c.getString(2), c.getString(3),
                        c.getString(4).orEmpty(), c.getString(5).orEmpty(), tags, c.getInt(10) == 1, c.getString(11), c.getString(12), c.getString(13),
                        if (c.getString(14).isEmpty()) null else LectureStamp(c.getString(14),c.getString(15),
                            c.getInt(16),c.getString(17),c.getLong(18),c.getLong(19),c.getString(20))))
                }
            }
        }
    }

    fun photo(id: Long): ByteArray = readableDatabase.rawQuery(
        "SELECT photo FROM entries WHERE id=? AND removed=''", arrayOf(id.toString())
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
