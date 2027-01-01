package app.fieldtranslate

import org.junit.Assert.*
import org.junit.Test
import java.io.StringWriter

class FieldWorkflowTest {
    private fun line(word: String, y: Int, group: Int = 1, x: Int = 0) =
        PrintedLine(word,x,y,20,group)

    @Test fun listEntriesRemainIndependentOfTimestampsAndOtherPanels() {
        val lines = listOf(line("Overview",0,0),line("Yesterday",30),
            line("Range on a",55),line("single charge",80),line("2 days ago",105),
            line("Service period",130),line("Help",150,2),line("+",170,2))
        assertEquals(listOf("Overview","Yesterday","Range on a single charge",
            "2 days ago","Service period","Help"),paragraphs(lines))
    }

    @Test fun preservesNumbersAndSplitsColumnsAndBullets() {
        val lines = listOf(line("8",0),line("meters",21),line("Timing",42,x=190),
            line("• Get ready",65),line("• Go",88))
        assertEquals(listOf("8 meters","Timing","• Get ready","• Go"),paragraphs(lines))
    }

    @Test fun keepsManualLineBreaksAndDoesNotTruncateLongText() {
        val word = "a".repeat(299) + "😃" + "s".repeat(315)
        val parts = translationUnits(" First \n\n$word\nLast ")
        assertEquals("First",parts.first())
        assertEquals("Last",parts.last())
        assertEquals(word,parts.drop(1).dropLast(1).joinToString(""))
        assertTrue(parts.all { it.length <= 300 && !it.last().isHighSurrogate() })
    }

    @Test fun editsKeepNumberAndReplaceOldSummaryAndExport() {
        val initial = Entry(2,"2026-04-05 14:02","Hall","문답","Test","예전 답")
        val changed = initial.copy(time="2026-04-06 09:01",result="수정한 답",subtitle="부스 질문",modified="2026-04-06 09:20")
        assertEquals(initial.id,changed.id)
        assertTrue(report(listOf(changed)).contains("수정한 답"))
        val out = StringWriter()
        writeTextReport(out,listOf(changed))
        assertTrue(out.toString().contains("부스 질문"))
        assertTrue(out.toString().contains(initial.time))
        assertFalse(out.toString().contains("예전 답"))
        assertThrows(IllegalStateException::class.java) {
            ExportRequest(ExportKind.TEXT,"2026-04-05",longArrayOf(2)).selectFrom(listOf(changed))
        }
    }
}
