package app.fieldtranslate

import org.junit.Assert.*
import org.junit.Test

class LectureAnswerTest {
    private val question = "다음 단계는 무엇인가요?"
    private val reply = "다음 달부터 센서 시험을 시작합니다."
    private val more = "구체적으로 온도에 따른 오차를 측정합니다."
    private fun result(vararg parts: String) = recap(parts.mapIndexed { i,s ->
        Entry(i.toLong(),"10:00","예시","강의","",s,lecture=LectureStamp("demo","2026-01-01",16))
    })

    @Test fun skipVaguePrefaceAndKeepTheReason() {
        val summary = result(question,"아주 좋은 질문입니다.","그러니까, 말씀드릴 수 있는 방법이 참 많죠.",reply,more)
        assertEquals(listOf(question,"$reply $more"),summary.exchange)
        assertTrue(summary.points.isEmpty())
    }

    @Test fun stopAtMissingTranslationWarningOrNextQuestion() {
        for (boundary in listOf("","수치·단위 확인\n응답입니다.","중간에 끊긴 부분")) {
            assertTrue(result(question,"좋은 질문입니다.",boundary,"").exchange.isEmpty())
        }
        val other = "언제 시험하나요?"
        assertEquals(listOf(other,reply),result(question,"좋은 질문입니다.",other,reply).exchange)
        assertTrue(result(question,"질문에 감사합니다.").exchange.isEmpty())
    }

    @Test fun shortAnswersAreKeptAndDoNotAbsorbAnUnrelatedSentence() {
        assertEquals(listOf(question,"아니요."),result(question,"아니요.",reply).exchange)
        assertEquals(listOf(question,"7월입니다."),result(question,"7월입니다.",more.replace("구체적으로 ","")).exchange)
        assertTrue(result(question,"방향이 많습니다.").exchange.isEmpty())
    }
}
