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

    @Test fun restoredCountAndLateWritesDoNotReplaceCurrentSentence() {
        batch.initialize(18L to 2)
        val first = submit("기능")
        assertEquals(19L,first)
        batch.edited()
        val second = submit("크기")
        batch.finish(second,"Size")
        assertFalse(batch.canSave)
        batch.stored(second)
        batch.finish(first,"Feature")
        batch.stored(first)
        assertTrue(batch.canSave)
        assertTrue(batch.completed.isEmpty())
        assertEquals(4,batch.count)
        batch.consumed(setOf(18L, first))
        assertEquals(2,batch.count)
        assertEquals("Size",batch.displayed?.translation)
        batch.consumed(setOf(second))
        assertNull(batch.displayed)
        assertEquals(1,batch.count)
    }

    @Test fun storageFailureRetainsAnswerAndAllowsRetry() {
        batch.initialize(0L to 0)
        val id = submit("안녕")
        batch.finish(id,"Hello")
        batch.unsaved(id)
        assertFalse(batch.canSave)
        assertEquals("Hello",batch.displayed?.translation)
        assertEquals(0,batch.count)
        assertTrue(submit("안녕") > id)
        assertFalse(batch.failed)
    }

    @Test fun transcriptKeepsPairsTogetherAndPreventsMixingVisitsOrDays() {
        val first = InputTurn(1,"부스",now,"크기","Size")
        val last = InputTurn(3,"부스",now.plusMinutes(2),"가격","Price")
        assertEquals("1. 09:30  크기\nSize\n\n2. 09:32  가격\nPrice",listOf(first,last).transcript())
        assertThrows(IllegalArgumentException::class.java) { listOf(first,last.copy(visit="다른 곳")).transcript() }
        assertThrows(IllegalArgumentException::class.java) { listOf(first,last.copy(time=now.plusDays(1))).transcript() }
    }

    @Test fun selectedPairsAreOneEntryInSummaryAndTextExport() {
        val turns = listOf(InputTurn(1,"Hall",now,"길이","Length"), InputTurn(4,"Hall",now,"폭","Width"))
        val item = Entry(5,"2025-04-02 09:30","Hall","입력 묶음",turns.transcript(),"")
        assertEquals("입력",item.category)
        assertTrue(report(listOf(item)).contains("입력 묶음 1건"))
        val out = java.io.StringWriter()
        writeTextReport(out,listOf(item))
        assertTrue(out.toString().contains(turns.transcript()))
        assertFalse(out.toString().contains("미확인"))
    }
}
