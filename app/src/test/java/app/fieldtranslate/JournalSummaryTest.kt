package app.fieldtranslate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class JournalSummaryTest {
    @Test fun keepsBothConversationTurnsInKoreanAndInOrder() {
        val records = listOf(
            Excerpt("부스", "Industrial camera", "산업용 카메라"),
            Excerpt("한→영", "출시일은 언제인가요?", "When is the release?"),
            Excerpt("영→한", "In March.", "3월입니다.")
        )
        assertEquals("부스 · 산업용 카메라\n한→영 · 출시일은 언제인가요?\n영→한 · 3월입니다.", summarize(records))
    }

    @Test fun keepsSingleRecordAndHandlesEmptyDay() {
        assertTrue(summarize(emptyList()).isEmpty())
        assertEquals("영→한 · 환영합니다", summarize(listOf(Excerpt("영→한", "Welcome", "환영합니다"))))
    }
}
