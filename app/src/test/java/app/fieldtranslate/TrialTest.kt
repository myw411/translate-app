package app.fieldtranslate

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class TrialTest {
    private val terms = Glossary(emptyList())

    @Test fun fixedLinesAppearOnceInOrderWithOrWithoutReview() {
        val closed = CountDownLatch(1)
        val visible = LinkedBlockingQueue<LectureLine>()
        val callbacks = LinkedBlockingQueue<(String?) -> Unit>()
        val saved = mutableListOf<LectureLine>()
        val p = LecturePipeline(terms,{ "빠른 결과입니다." },{ _,_,done -> callbacks.put(done) },
            { visible.add(it.last()) },{ saved.add(it) },budgetMs=2000,profile=Profile.STABLE)
        p.accept("We will",false)
        p.accept("We will start.",true)
        val done = requireNotNull(callbacks.poll(2,TimeUnit.SECONDS))
        p.accept("Second sentence.",true)
        assertTrue(visible.isEmpty())
        p.finish { closed.countDown() }
        done("시작하겠습니다.")
        assertTrue(closed.await(3,TimeUnit.SECONDS))
        assertEquals(listOf("OPUS","ML Kit"),saved.map { it.text.engine })
        assertEquals(listOf(1L,2L),visible.map { it.id })
        assertTrue(visible.all { it.complete && it.delayMs >= 0 })
        assertEquals(visible.toList(),saved)
    }

    @Test fun contextRepairsOnlyTranslationInput() {
        val closed = CountDownLatch(1)
        val saved = mutableListOf<LectureLine>()
        val inputs = mutableListOf<String>()
        val p = LecturePipeline(terms,{ "빠른 번역" },{ source,_,done ->
            inputs.add(source)
            done("시간은 25밀리초입니다.")
        },{},{ saved.add(it) },profile=Profile.VOX)
        p.accept("It takes 25.",true)
        p.accept("Milliseconds.",true)
        p.finish { closed.countDown() }
        assertTrue(closed.await(2,TimeUnit.SECONDS))
        assertEquals("It takes 25 milliseconds.",inputs.single())
        assertEquals("It takes 25. Milliseconds.",saved.single().source)
        assertEquals("VoxNexus",saved.single().text.engine)
    }

    @Test fun questionAndIndependentRepliesRemainSeparate() {
        assertFalse(EnglishContext.joins("Can we go?","Yes."))
        assertFalse(EnglishContext.joins("The device.","Thanks."))
        assertFalse(EnglishContext.joins("We have 25.","We need more."))
        assertTrue(EnglishContext.joins("Our device.","Supports multiple languages."))
        assertTrue(EnglishContext.joins("We do not.","Support that."))
        assertFalse(EnglishContext.joins("We do not.","x".repeat(210)))
    }

    @Test fun timeoutDoesNotChangeFinalLine() {
        val closed = CountDownLatch(1)
        val visible = mutableListOf<LectureLine>()
        lateinit var late: (String?) -> Unit
        val p = LecturePipeline(terms,{ "빠른 결과입니다." },{ _,_,done -> late=done },
            { visible.add(it.last()) },{},budgetMs=15,profile=Profile.STABLE)
        p.accept("We finished.",true)
        p.finish { closed.countDown() }
        assertTrue(closed.await(2,TimeUnit.SECONDS))
        late("늦은 결과입니다.")
        assertEquals("ML Kit",visible.single().text.engine)
    }

    @Test fun sameTitleIsNotSessionIdentity() {
        val stamp = LectureStamp("one","2026-02-02",10)
        val a = Entry(1,"2026-02-02 12:01","Demo","강의","One","하나",lecture=stamp)
        val b = a.copy(id=2,original="Two",result="둘")
        val c = a.copy(id=3,lecture=stamp.copy(id="two"))
        val rows = listOf(a,b,c,a.copy(id=4,lecture=null),a.copy(id=5,lecture=null))
        assertEquals(listOf(2,1,1,1),rows.cards().map { it.size })
        assertEquals("12:01  One\n하나\n\n12:01  Two\n둘",rows.cards().first().excerptRecord().original)
        assertThrows(IllegalArgumentException::class.java) { listOf(a,c).excerptRecord() }
    }
}
