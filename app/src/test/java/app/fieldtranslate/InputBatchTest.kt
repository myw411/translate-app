package app.fieldtranslate

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime

class InputBatchTest {
    private val now = LocalDateTime.of(2025,4,2,9,30)
    private val batch = InputBatch()
    private fun submit(s: String) = requireNotNull(batch.request("부스",s,now)).id

    @Test fun outOfOrderCompletionsRetainBothPairsInSubmissionOrder() {
        val first = submit("가격은요?")
        batch.edited()
        val second = submit("크기는요?")
        batch.finish(second,"Size?")
        assertEquals(1,batch.pending)
        batch.finish(first,"Price?")
        assertEquals(listOf("Price?","Size?"),batch.completed.map { it.translation })
        assertEquals("Size?",batch.current?.translation)
        batch.edited()
        assertNull(batch.current)
        assertEquals(2,batch.completed.size)
    }

    @Test fun ignoresDoubleTapAndAllowsRetryAndAnIntentionalRepeat() {
        val first = submit("가능한가요?")
        assertNull(batch.request("부스","가능한가요?",now))
        batch.finish(first,null)
        assertTrue(batch.completed.isEmpty())
        batch.finish(submit("가능한가요?"),"Is it possible?")
        assertNull(batch.request("부스","가능한가요?",now))
        batch.edited()
        batch.finish(submit("가능한가요?"),"Is it possible?")
        assertEquals(2,batch.completed.size)
    }

    @Test fun discardsOnlySavedIdsAndDoesNotResurrectClearedRequests() {
        val first = submit("첫째")
        batch.finish(first,"First")
        val second = submit("둘째")
        val selected = batch.completed.map { it.id }.toSet()
        batch.finish(second,"Second")
        batch.discard(selected)
        assertEquals(second,batch.completed.single().id)
        val third = submit("셋째")
        batch.clear()
        val fourth = submit("넷째")
        batch.finish(third,"Third")
        assertEquals(fourth,batch.current?.id)
        assertTrue(batch.completed.isEmpty())
        assertEquals(1,batch.pending)
    }
}
