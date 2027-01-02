package app.fieldtranslate

import org.junit.Assert.*
import org.junit.Test

class RecapPhotoTest {
    private fun card(vararg text: String) = text.mapIndexed { i,s ->
        Entry(i.toLong(),"2026-01-01 10:00","강연","강의","Source $i",s,
            lecture=LectureStamp("demo","2026-01-01",16))
    }

    @Test fun connectChunksAndExtractOnceWithContext() {
        val data = card("감사합니다.","센서는 실내에서","물체를 감지합니다.","전력 소비량은 얼마인가요?",
            "측정한 평균값은 1.","5와트입니다.","센서는 실내에서 물체를 감지합니다.")
        val summary = recap(data)
        assertEquals(listOf("센서는 실내에서 물체를 감지합니다."),summary.points)
        assertEquals(listOf("전력 소비량은 얼마인가요?","측정한 평균값은 1.5와트입니다."),summary.exchange)
        assertTrue(summary.lead in report(data))
        assertFalse("감사합니다" in report(data))
    }

    @Test fun noGuessesAtGapsOrAcrossSessions() {
        assertEquals("아니요.",recap(card("사용할 수 있나요?","아니요.","다른 제품은 가능합니다.")).exchange.last())
        val data = card("어디에서 사용하나요?","숫자·단위 확인 · 앞뒤 원문을 함께 보세요\n99미터입니다.",
            "제품 크기를 줄였습니다.","","끝부분 원문 · 번역 미수신")
        val summary = recap(data)
        assertTrue(summary.exchange.isEmpty())
        assertTrue(summary.flagged)
        assertEquals(listOf("제품 크기를 줄였습니다."),summary.points)
        val next = data.first().copy(id=22,result="판매를 시작했습니다.",lecture=LectureStamp("next","2026-01-01",16))
        assertEquals(2,(data+next).lectureRecaps().size)
        assertFalse(report(data+next).contains("99"))
        assertTrue(report(data+next).contains("판매를 시작했습니다."))
        assertTrue(recap(card("답변이 중간에")).points.isEmpty())
    }

    @Test fun shortParagraphButNotColumnsOrMenu() {
        val a = PrintedLine("The sensor detects objects within",10,20,20,0)
        val b = PrintedLine("5 meters and sends a warning.",10,50,20,1)
        assertTrue(isPassage(listOf(a,b)))
        assertFalse(isPassage(listOf(a,b.copy(x=220))))
        assertFalse(isPassage(listOf(a,b.copy(top=110))))
        assertFalse(isPassage(listOf(a.copy(text="• "+a.text),b)))
        val rows = listOf(a.copy(text="This is a new on-"),b.copy(text="device system for language processing."))
        assertTrue(isPassage(rows))
        assertTrue(passageParagraphs(rows).single().contains("on-device"))
    }

    @Test fun checkNumbersAndNegationBeforePreferringOpus() {
        val source = "It does not work within 5 meters."
        val policy = LectureText(Glossary(emptyList()))
        val valid = "5미터 이내에서는 작동하지 않습니다."
        assertEquals("ML Kit",policy.choose(source,valid,"5미터 이내에서 작동합니다.").engine)
        assertEquals("OPUS",policy.choose(source,"15미터 이내에서는 작동하지 않습니다.",valid).engine)
        assertFalse("25" in policy.choose(source,null,"25미터 이내에서 작동합니다.").body)
    }
}
