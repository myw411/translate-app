package app.fieldtranslate

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class AdaptiveReviewTest {
    private val terms = Glossary(emptyList())
    private fun drain(p: LecturePipeline) {
        val closed = CountDownLatch(1)
        p.finish { closed.countDown() }
        assertTrue(closed.await(3,TimeUnit.SECONDS))
    }

    @Test fun existingProfilesAndBudgetsRemainStable() {
        assertEquals("LECTURE",Profile.entries[7].name)
        assertEquals(400L,Profile.entries[9].reviewMs)
        assertEquals(3600L,Profile.entries[10].reviewMs)
        assertEquals(Profile.ADAPTIVE,Profile.entries[11])
        assertEquals(450L,LectureParts.budget("Thank you."))
        assertEquals(1230L,LectureParts.budget("word ".repeat(20)))
        assertEquals(1800L,LectureParts.budget("word ".repeat(100)))
        assertTrue(Profile.ADAPTIVE.contextJoin)
    }

    @Test fun keepNumericContrastsAndDecimalsTogether() {
        for (s in listOf("It is 15 cm, not 50 cm.", "It costs 2,500 dollars.",
                "It takes 1.5 seconds.", "They arrived in the U.S. yesterday.")) {
            assertEquals(listOf(s),LectureParts.split(s))
        }
        assertEquals(2,LectureParts.split("It lasts 4 hours, and the charger needs 20 watts.").size)
        assertEquals(1,LectureParts.split("It takes 5 seconds and 2 attempts.").size)
    }

    @Test fun keepOtherSentencesAndPickIndependentCandidates() {
        val saved = mutableListOf<LectureLine>()
        val visible = mutableListOf<LectureLine>()
        val text = "We worked for 14 years. It takes 3 hours. It costs 8 dollars."
        val p = LecturePipeline(terms,
            { when { it.startsWith("We") -> "40년 동안 일했습니다."
                "hours" in it -> "3시간 걸립니다."
                else -> "12달러입니다." } },
            { s,_,done -> done(when { s.startsWith("We") -> "14년간 일했습니다."
                "hours" in s -> "30시간 걸립니다."
                else -> "88달러입니다." }) },
            { visible.add(it.last()) },{ saved.add(it) },profile=Profile.ADAPTIVE)
        p.accept(text,true)
        drain(p)
        assertEquals(saved,visible)
        val line = saved.single()
        assertEquals(text,line.source)
        assertTrue("14년" in line.text.body && "3시간" in line.text.body)
        assertTrue("[수치 확인]" in line.text.body && "8 dollars" in line.text.body)
        assertFalse("88달러" in line.text.body || "12달러" in line.text.body)
        assertEquals("REVIEWED,CHECK,REVIEWED",line.decision)
        assertEquals("OPUS + ML Kit",line.text.engine)
    }

    @Test fun keepReviewedPartWhenAnotherMissesDeadline() {
        val saved = mutableListOf<LectureLine>()
        val late = LinkedBlockingQueue<(String?) -> Unit>()
        val p = LecturePipeline(terms,{ "빠른 번역입니다." },
            { s,_,done -> if (s.startsWith("First")) done("첫 문장입니다.") else late.put(done) },
            {},{saved.add(it)},budgetMs=180,profile=Profile.ADAPTIVE)
        p.accept("First sentence. Second sentence.",true)
        drain(p)
        requireNotNull(late.poll())("늦은 번역입니다.")
        assertEquals("REVIEWED,TIMEOUT",saved.single().decision)
        assertEquals("첫 문장입니다.\n빠른 번역입니다.",saved.single().text.body)
    }

    @Test fun boundedBacklogAndReverseCallbacksKeepDisplayOrder() {
        val saved = mutableListOf<LectureLine>()
        val callbacks = LinkedBlockingQueue<(String?) -> Unit>()
        val visible = mutableListOf<Long>()
        val p = LecturePipeline(terms,{ "빠른 번역" },{ _,_,done -> callbacks.add(done) },
            { visible.add(it.last().id) },{ saved.add(it) },profile=Profile.ADAPTIVE)
        for (s in listOf("First.","Second.","Third.")) p.accept(s,true)
        val first = requireNotNull(callbacks.poll(1,TimeUnit.SECONDS))
        val second = requireNotNull(callbacks.poll(1,TimeUnit.SECONDS))
        second("두 번째")
        first("첫 번째")
        drain(p)
        assertEquals(listOf(1L,2L,3L),visible)
        assertEquals(listOf("REVIEWED","REVIEWED","BUSY"),saved.map { it.decision })
        assertTrue(callbacks.isEmpty())
    }

    @Test fun partialSpeechCannotExtendTheJoinDeadline() {
        assertFalse(EnglishContext.holdBriefly("You know,"))
        assertFalse(EnglishContext.holdBriefly("Will it work?"))
        val saved = LinkedBlockingQueue<LectureLine>()
        val p = LecturePipeline(terms,{ "안내" },{ _,_,done -> done("안내") },
            {},{saved.add(it)},profile=Profile.ADAPTIVE)
        p.accept("The system does not.",true)
        Thread.sleep(520)
        p.accept("Store audio",false)
        val line=saved.poll(780,TimeUnit.MILLISECONDS)
        drain(p)
        assertNotNull(line)
        assertTrue(line!!.joinDelayMs in 900L..1250L)
        assertEquals("The system does not.",line.source)
    }

    @Test fun failureDoesNotEraseOriginalAndStopDoesNotWaitForJoin() {
        val saved = mutableListOf<LectureLine>()
        val p = LecturePipeline(terms,{ error("unavailable") },{ _,_,_ -> error("failed") },
            {},{saved.add(it)},profile=Profile.ADAPTIVE)
        p.accept("We still need to",true)
        drain(p)
        assertEquals("We still need to",saved.single().source)
        assertEquals("NO_RESULT",saved.single().decision)
        assertTrue(saved.single().joinDelayMs < 900)
    }
}
