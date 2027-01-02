package app.fieldtranslate

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import android.os.Debug
import android.os.SystemClock
import com.google.android.gms.tasks.Tasks
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Debug only. Reads fixed PC-supplied fixtures. Does not open the microphone or the journal. */
class ModelProbe : Instrumentation() {
    private var group = ""
    private var fixture = ""
    private var approvedSamples = ""
    private fun now() = SystemClock.elapsedRealtime()
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        group = arguments?.getString("group").orEmpty()
        fixture = arguments?.getString("fixture").orEmpty()
        approvedSamples = arguments?.getString("samples").orEmpty()
        start()
    }
    private fun row(vararg fields: Any) {
        val line = fields.joinToString("\t") { it.toString().replace('\n',' ').replace('\t',' ') }
        sendStatus(0,Bundle().apply { putString("sample",line) })
    }
    override fun onStart() {
        val dir = offlineDir(targetContext)
        val samples = File(dir,"samples")
        try {
            if (group == "recapPhoto") {
                recapPhoto()
                finish(Activity.RESULT_OK,Bundle().apply { putString("summary","OK") })
                return
            }
            if (group == "cloud" || group == "cloudMock") {
                check(fixture.matches(Regex("[0-9a-f]{64}")))
                val probe=LiveProbe(targetContext,samples) { fields -> row(*fields) }
                if (group == "cloudMock") probe.mock(fixture)
                else probe.run(true,fixture,approvedSamples)
                finish(Activity.RESULT_OK,Bundle().apply { putString("summary","OK") })
                return
            }
            if (group == "live" || group == "liveOnly") {
                LiveProbe(targetContext,samples) { fields -> row(*fields) }.run(group == "liveOnly")
                finish(Activity.RESULT_OK,Bundle().apply { putString("summary","OK") })
                return
            }
            if (group == "lecture" || group == "trials" || group == "vox" || group == "adaptive") {
                if (group == "trials") trialRecords()
                compareLecture()
                finish(Activity.RESULT_OK,Bundle().apply { putString("summary","OK") })
                return
            }
            for (ko in listOf(false,true)) {
                val lang = if (ko) "ko" else "en"
                if (group.isNotEmpty() && !group.contains(lang)) continue
                val text = File(samples,"$lang.txt").readLines()
                val terms = loadGlossary(targetContext)
                if ("mix" in group) {
                    val list = File(samples,"$lang-mix.txt").readLines()
                    translator(ko).use { client ->
                        for (profile in listOf(Profile.ORIGINAL, Profile.LIGHT, Profile.FIELD)) {
                            for ((i,s) in list.withIndex()) {
                                val t = now()
                                val answer = Tasks.await(Translations.translate(targetContext,client,ko,s,profile))
                                row("mix",lang,profile.name,i,now()-t,answer)
                            }
                        }
                    }
                    Translations.clear()
                }
                if (group.isEmpty() || "mt" in group) {
                    for (opus in listOf(false,true)) {
                        val label = if (opus) "opus" else "mlkit"
                        if (group.contains("onlyOpus") && !opus) continue
                        val begin = now()
                        val ml = if (opus) null else translator(ko)
                        val model = if (opus) Opus(File(dir,lang),ko) else null
                        try {
                            row("load",lang,label,now()-begin)
                            repeat(2) { round ->
                                for ((index,source) in text.withIndex()) {
                                    val t = now()
                                    val translation = model?.translate(source) ?: Tasks.await(ml!!.translate(source))
                                    val elapsed = now()-t
                                    row("mt",lang,label,round,index,elapsed,Debug.getPss(),translation,
                                        terms.hint(source,translation,ko))
                                }
                            }
                        } finally { model?.close(); ml?.close() }
                    }
                }
                if (group.isEmpty() || "asr" in group) {
                    val cases = listOf(Profile.ORIGINAL,Profile.LOUD,Profile.SPEECH,Profile.FIELD)
                    for (profile in cases) {
                        if ("gain" in group && !profile.boost) continue
                        if ("new" in group && !profile.modern) continue
                        val transcript = mutableListOf<String>()
                        var partial = -1
                        var fed = 0
                        val begin = now()
                        speechEngine(targetContext,ko,profile.modern,if (profile.terms) terms else null) { s, final ->
                            if (partial < 0) partial = fed
                            if (final) transcript += s
                        }.use { engine ->
                            row("load",lang,profile.name,now()-begin)
                            for (volume in listOf(1.0,0.01)) {
                                for (i in 0..text.size) {
                                    val data = if (i == text.size) ShortArray(32000)
                                        else File(samples,"$lang$i.pcm").readBytes().let { raw ->
                                            val buf = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                                            ShortArray(buf.remaining()) { (buf.get()*volume).toInt().toShort() }
                                        }
                                    val level = if (profile.boost) SpeechLevel() else null
                                    partial = -1
                                    fed = 0
                                    transcript.clear()
                                    val block = ShortArray(1600)
                                    val t = now()
                                    var worst = 0L
                                    // Trail with 2 s of quiet to exercise real endpointing in one continuous stream.
                                    for (pos in 0 until data.size+32000 step block.size) {
                                        block.fill(0)
                                        if (pos<data.size) data.copyInto(block,0,pos,minOf(pos+block.size,data.size))
                                        val before = now()
                                        fed += 100
                                        level?.process(block,block.size)
                                        engine.accept(block,block.size)
                                        worst = maxOf(worst,now()-before)
                                    }
                                    val elapsed = now()-t
                                    row("asr",lang,profile.name,volume,i,elapsed,fed,partial,worst,Debug.getPss(),
                                        transcript.joinToString(" ").ifBlank { "-" })
                                }
                            }
                            engine.finish()
                        }
                    }
                }
            }
            finish(Activity.RESULT_OK,Bundle().apply { putString("summary","OK") })
        } catch (e: Throwable) {
            finish(Activity.RESULT_CANCELED,Bundle().apply { putString("failure",e.stackTraceToString().take(1600)) })
        }
    }

    // Upgrade an isolated schema fixture. Never open field.db, including on failure.
    private fun recapPhoto() {
        val stamp = LectureStamp("demo","2026-01-01",16)
        val card = listOf("이 제품은 실내에서","장애물을 감지합니다.","배터리는 얼마나 가나요?",
            "한 번 충전하면 8시간 작동합니다.").mapIndexed { index,text ->
            Entry(index.toLong(),stamp.day+" 10:00","예시","강의","",text,lecture=stamp)
        }
        val summary = card.lectureRecaps().getValue(stamp.id)
        check(summary.lead == "이 제품은 실내에서 장애물을 감지합니다.")
        check(summary.exchange.last().contains("8시간") && summary.lead in report(card))
        row("recap",summary.points.size,summary.exchange.size)
        val bitmap = androidx.core.graphics.createBitmap(1260,260)
        val lines = listOf("The sensor detects objects within","5 meters and sends a warning.")
        val canvas = android.graphics.Canvas(bitmap)
        canvas.drawColor(android.graphics.Color.WHITE)
        val ink = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { textSize = 55f }
        lines.forEachIndexed { i,s -> canvas.drawText(s,38f,95f+78*i,ink) }
        val image = com.google.mlkit.vision.common.InputImage.fromBitmap(bitmap,0)
        val reader = com.google.mlkit.vision.text.TextRecognition.getClient(
            com.google.mlkit.vision.text.latin.TextRecognizerOptions.DEFAULT_OPTIONS)
        val read = try { Tasks.await(reader.process(image)) } finally { reader.close(); bitmap.recycle() }
        val printed = read.textBlocks.flatMapIndexed { i,b -> b.lines.map { l ->
            val box = requireNotNull(l.boundingBox)
            PrintedLine(l.text,box.left,box.top,box.height(),i)
        } }
        val source = passageParagraphs(printed).single()
        row("fixture",isPassage(printed),source)
        check(isPassage(printed) && source == lines.joinToString(" "))
        translator(false).use { ml ->
            val t = now()
            val answer = Tasks.await(Translations.photo(targetContext,ml,source,
                ProtectedPhrase(source,emptyList()),t+15000L,{ row("draft",now()-t,it) }) { false })
            row("photo",answer.engine,now()-t,answer.saved())
            check(answer.body.any { it in '가'..'힣' } && LectureFacts.values(answer.body) == listOf("5m"))
            val opus = java.util.concurrent.CompletableFuture<String?>()
            val started = now()
            Translations.review(targetContext,source,{ false },{ opus.complete(it) })
            val raw = opus.get(10,java.util.concurrent.TimeUnit.SECONDS)
            row("opus",now()-started,raw.orEmpty())
            check(!raw.isNullOrBlank())
            val warm = now()
            val repeat = Tasks.await(Translations.photo(targetContext,ml,source,
                ProtectedPhrase(source,emptyList()),warm+15000L) { false })
            row("warm",repeat.engine,now()-warm,repeat.saved())
            check(LectureFacts.values(repeat.body) == listOf("5m"))
            val fallback = Tasks.await(Translations.photo(targetContext,ml,source,
                ProtectedPhrase(source,emptyList()),0L) { false })
            row("fallback",fallback.engine,fallback.saved())
            check(fallback.engine == "ML Kit")
        }
    }

    private fun trialRecords() {
        val name = "probe-" + java.util.UUID.randomUUID() + ".db"
        val ctx = targetContext
        val now = System.currentTimeMillis()
        val date = java.time.LocalDate.now()
        val day = date.toString()
        check(!ctx.getDatabasePath(name).exists())
        try {
            ctx.openOrCreateDatabase(name,0,null).use { db ->
                db.execSQL("""CREATE TABLE entries(id INTEGER PRIMARY KEY,time INTEGER,session TEXT,source TEXT,
                    original TEXT,translation TEXT,day TEXT,clock TEXT,note TEXT,company TEXT,photo BLOB,
                    ir INTEGER DEFAULT 0,vica INTEGER DEFAULT 0,subtitle TEXT DEFAULT '',created TEXT DEFAULT '',
                    modified TEXT DEFAULT '',removed TEXT DEFAULT '')""")
                db.execSQL("INSERT INTO entries(id,session,source,day,clock,original) VALUES(1,'test','강의',?,'00:00','legacy')",arrayOf(day))
                db.execSQL("CREATE TABLE journal_sequence(last_id INTEGER NOT NULL)")
                db.execSQL("INSERT INTO journal_sequence VALUES(1)")
                db.version = 5
            }
            Journal(ctx,name).use { j ->
                check(j.read(date).single().original == "legacy")
                val stamp = LectureStamp("first",day,9,"OPUS",244,0)
                j.save(now,"test","강의","One","하나",lecture=stamp)
                j.save(now+86400000,"test","강의","Two","둘",lecture=stamp)
                j.save(now,"test","강의","Three","셋",lecture=stamp.copy(id="second"))
                val memo = j.save(now,"test","메모","","")
                val entries = j.read(date)
                check(entries.size == 5 && entries.cards().size == 4 && j.read(date.plusDays(1)).isEmpty())
                val selected = entries.cards().single { it.size == 2 }
                check(selected.first().lecture == stamp && selected.excerptRecord().original.contains("둘"))
                val note = entries.single { it.id == memo }
                j.update(note.copy(tags=Tags(note="changed")))
                check(j.read(date).single { it.id == memo }.tags.note == "changed")
                j.update(note)
                j.remove(selected.map { it.id },"undo")
                check(j.read(date).size == 3)
                j.undo("undo")
                check(j.read(date).size == 5)
            }
        } finally {
            check(ctx.deleteDatabase(name))
        }
        row("db","upgrade-group-edit-undo-clean","OK")
    }

    // Fixed, invented inputs only. No microphone, recognition, journal or profile preference access.
    private fun compareLecture() {
        val examples = listOf(
            "The screen is easy to read.",
            "The braking distance is fifteen centimeters, not fifty.",
            "The sensor sends a warning in 25 milliseconds.",
            "We use sensor fusion to reduce false positives.",
            "The device detects obstacles but does not avoid them.",
            "Our depth camera provides haptic feedback.",
            "At first, we focused on early stage investing.",
            "The battery lasts for eight hours, even when the device is offline.",
            "Um, we designed the prototype for indoor navigation, but it also works outdoors.",
            "Why does the software need to send data to the cloud if it can process everything on the device?",
            "When a sensor fails, the robot slows down so that the operator has enough time to take control.",
            "Instead of asking users to change their habits, we changed the design to fit their daily routine.",
            "The system does not store voice recordings or send them to a server.",
            "We reduced power consumption by 20 percent without changing the sampling rate.",
            "If you have a question about the prototype, please talk to our engineers after the presentation.",
            "The company expects to begin series production in 2028.",
            "The depth cameras detect nearby objects, while the ultrasonic sensors measure the distance.",
            "An emergency stop does not require a network connection."
        ) + if (group == "adaptive") listOf(
            "We tested the robot for 14 years. In the mid-2000s, the company opened a second laboratory to test sensors.",
            "The sensor sends a warning in 25 milliseconds, and the battery lasts for eight hours when the screen is off.",
            "If the network goes down during the demonstration, the device keeps processing data locally and sends the results after the connection returns.",
            "The next model will not require a network connection because the software can process speech and translate short messages on the device.",
            "The depth camera still works in a dark room. The motor stops when it detects an obstacle within 15 centimeters.",
            "Before the demonstration, the engineers measured the braking distance with a heavy load and compared the results with the previous design.",
            "The battery lasts for eight hours. The warning appears in 20 milliseconds. The sensor does not send the measurements to the cloud.",
            "The company started building small robots in 2014 and now provides indoor navigation software to more than a dozen international partners."
        ) else emptyList()
        val terms = loadGlossary(targetContext,true)
        translator(false).use { ml ->
            val profiles = when (group) {
                "adaptive" -> listOf(Profile.CONTEXT, Profile.ADAPTIVE)
                "trials" -> listOf(Profile.LECTURE,Profile.STABLE,Profile.CONTEXT,Profile.VOX)
                "vox" -> listOf(Profile.VOX)
                else -> listOf(Profile.LIGHT,Profile.FIELD,Profile.LECTURE)
            }
            for (profile in profiles) {
                check(profile.available(targetContext))
                Translations.clear()
                if (!profile.lecture) {
                    for ((i,source) in examples.withIndex()) {
                        val start = now()
                        val answer = Tasks.await(Translations.translate(targetContext,ml,false,source,profile))
                        val elapsed = now()-start
                        row("lecture",profile.name,i,elapsed,elapsed,"base",answer)
                    }
                    continue
                }
                Translations.warmLecture(targetContext,profile)
                if (group != "lecture") {
                    // Keep model loading out of the timing run, including tokenization and
                    // the first inference. Otherwise a burst can finish before loading does.
                    val start = now()
                    val ready = java.util.concurrent.CountDownLatch(1)
                    var ok = false
                    val prompt = "We are ready."
                    Translations.review(targetContext,prompt,{ false },{
                        ok = !it.isNullOrBlank()
                        ready.countDown()
                    },profile)
                    Tasks.await(ml.translate(prompt),10,java.util.concurrent.TimeUnit.SECONDS)
                    check(ready.await(30,java.util.concurrent.TimeUnit.SECONDS) && ok) { "Warmup failed: " + profile.name }
                    row("warm",profile.name,now()-start)
                }
                val closed = java.util.concurrent.CountDownLatch(1)
                val wait = java.util.concurrent.Semaphore(0)
                val starts = LongArray(examples.size)
                val first = LongArray(examples.size) { -1L }
                val preview = Array(examples.size) { "" }
                val pipeline = LecturePipeline(terms,
                    fast = { Tasks.await(ml.translate(it),2200,java.util.concurrent.TimeUnit.MILLISECONDS) },
                    review = { input, deadline, done -> Translations.review(targetContext,input,deadline,done,profile) },
                    display = { lines ->
                        val i = lines.last().id.toInt()-1
                        if (first[i] < 0) {
                            first[i] = now()-starts[i]
                            preview[i] = lines.last().text.saved()
                        }
                    },
                    save = { line ->
                        val i = line.id.toInt()-1
                        row("lecture",profile.name,i,first[i],now()-starts[i],line.text.engine,line.text.saved(),preview[i],line.decision)
                        wait.release()
                    },budgetMs=profile.reviewMs,profile=profile)
                try {
                    for ((i,source) in examples.withIndex()) {
                        starts[i] = now()
                        pipeline.accept(source,true)
                        check(wait.tryAcquire(20,java.util.concurrent.TimeUnit.SECONDS))
                    }
                } finally {
                    pipeline.finish { closed.countDown() }
                    check(closed.await(20,java.util.concurrent.TimeUnit.SECONDS))
                }
            }
        }
        Translations.clear()
    }
}
