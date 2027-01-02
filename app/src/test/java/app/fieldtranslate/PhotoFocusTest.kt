package app.fieldtranslate

import org.junit.Assert.*
import org.junit.Test

class PhotoFocusTest {
    private val title = "Why Use AI?"
    private val first = "The Al models compare images on a small computer"
    private val last = "and issue an alert when a part is damaged."
    private val article = "$first $last"
    private fun page(vararg lines: String) = lines.mapIndexed { index,s -> PrintedLine(s,18,index*28,19,index) }

    @Test fun excludeKeyboardAndKeepWrappedParagraphAndTitle() {
        val lines = page("https://example.org/","F3",title,"F4",first,last,"F5","Help v")
        val plan = photoPlan(lines,true)
        assertEquals("$title\n$article",plan.main)
        assertTrue("F4" in plan.extra)
        assertTrue("AI models" in plan.prepared)
        assertTrue("Al models" in plan.stored)
        val view = photoReading(plan.stored,"AI를 쓰는 이유는 무엇인가요?\n\n기기에서 이미지를 대조합니다.\ncomputer → 컴퓨터")
        assertEquals("AI를 쓰는 이유는 무엇인가요?",view.title)
        assertEquals("기기에서 이미지를 대조합니다.",view.body)
        assertEquals(listOf("computer → 컴퓨터"),view.terms)
        assertEquals(plan.extra,view.extra)
        assertFalse("F4" in view.preview)
    }

    @Test fun oldClutteredTranslationCanStillBeReadInFull() {
        val original = listOf("F7",title,"F8",article,"F9","Systems v").joinToString("\n")
        val translation = "F7에서\nAI를 왜 쓸까요?\nF8은\n이 Al 모델은 작은 기기에서 이미지를 비교해 손상된 부품을 감지합니다.\nF9에\n시스템"
        val view = photoReading(original,translation)
        assertTrue(view.preview.startsWith("AI를 왜 쓸까요?"))
        assertTrue("AI 모델" in view.body)
        assertFalse("F8" in view.body)
        assertEquals(translation,view.full)
        assertEquals(view.preview,Entry(1,"10:10","전시","사진",original,translation).excerpt)
        val warning = photoReading(original,translation+"\n수치·단위 확인")
        assertTrue("수치·단위 확인" in warning.preview)
    }

    @Test fun boothNumbersAndSpecsAreNotBrowserNoise() {
        for (fixture in listOf(page("F1","F2","F3","F4","Booth F7","3.5 V","15 mm"),
                page("Building A","F1","Floor 2","AI hardware",article))) {
            val plan = photoPlan(fixture,true)
            assertEquals("",plan.extra)
            fixture.forEach { assertTrue(it.text in plan.main) }
        }
        val mixed = photoPlan(page("F1","F2","F3",title,article,"Booth F8","24 V"),true)
        assertTrue("Booth F8" in mixed.main && "24 V" in mixed.main)
    }

    @Test fun avoidConvertingNamesMetalsAndProductCodes() {
        val plain = "Al is a metal. Al Smith uses model A1. Al 6061."
        assertEquals(plain,correctPhotoTerms(plain,"Artificial intelligence"))
        assertEquals("Al models",correctPhotoTerms("Al models","Al models"))
        assertEquals("AI models for IoT devices",correctPhotoTerms("Al models for loT devices","AI and Internet of Things"))
        assertEquals("AI and Al models",PhotoPlan("AI and Al models",automatic=false).prepared)
    }

    @Test fun keepBigHeadingAndHideIsolatedSymbolsOnlyWhenThereIsProse() {
        val heading = "How Can We Inspect Equipment?"
        val rows = page(heading,"x ] |",first,last)
        val plan = photoPlan(rows,true)
        assertEquals("$heading\n$article",plan.main)
        assertEquals("x ] |",plan.extra)
        assertEquals("",photoPlan(page("X [ ]","F1","F2"),false).extra)
    }

    @Test fun explicitFullTranslationDoesNotHideShortLinesAgain() {
        val original = listOf(title,article,"F3","F4","F5","F6").joinToString("\n")
        val translation = "이유가 뭔가요?\n\n현장에서 시험할 장비는 정확한 조립 검사를 지원합니다.\n\nF3\n\nF4\n\nF5\n\nF6"
        assertTrue("F6" in photoReading(original,translation).preview)
    }
}
