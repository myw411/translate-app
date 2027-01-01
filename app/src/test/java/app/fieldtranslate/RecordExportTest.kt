package app.fieldtranslate

import org.junit.Assert.*
import org.junit.Test
import java.io.StringWriter

class RecordExportTest {
    private val photo = Entry(21, "2027-01-06 09:32", "B12", "사진", "Up to 8 h\n2 PM",
        "최대 8시간\n오후 2시", Tags("기업 A", "부스 실물 확인", ir = true, vica = true), true)
    private val answer = Entry(22, "2027-01-06 09:36", "B12", "문답", "구매 가능한가요?", "")

    @Test fun textIncludesOnlySelectedRecordsAndMatchesPhotoName() {
        val excluded = photo.copy(id = 99, original = "제외한 사람의 정보")
        val selection = ExportRequest(ExportKind.TEXT, "2027-01-06", longArrayOf(22,21))
        val output = StringWriter()
        writeTextReport(output,selection.selectFrom(listOf(photo,excluded,answer)))
        val text = output.toString()
        assertTrue(text.contains("Up to 8 h\n2 PM"))
        assertTrue(text.contains("최대 8시간"))
        assertTrue(text.contains("IR 후보 · VICA 아이디어"))
        assertTrue(text.contains("부스 실물 확인"))
        assertTrue(text.contains("답변 요지  미확인"))
        assertTrue(text.contains("기업 A"))
        assertTrue(text.contains(ExportRequest(ExportKind.PHOTO,selection.day,longArrayOf(21)).filename))
        assertFalse(text.contains("제외한 사람"))
        assertTrue(text.indexOf("#21") < text.indexOf("#22"))
    }

    @Test fun missingOrWrongDateCannotFallBackToAllRecords() {
        val request = ExportRequest(ExportKind.TEXT, "2027-01-06", longArrayOf(21,22))
        assertThrows(IllegalStateException::class.java) { request.selectFrom(listOf(photo)) }
        assertThrows(IllegalStateException::class.java) {
            request.selectFrom(listOf(photo,answer.copy(time = "2027-01-07 00:00")))
        }
        assertThrows(IllegalArgumentException::class.java) { writeTextReport(StringWriter(),emptyList()) }
    }

    @Test fun preservesStandaloneNotesAndIndependentFlags() {
        val memo = Entry(25, photo.time, "회의", "메모", "", "", Tags(note="담당자에게 재확인",vica=true))
        val summary = report(listOf(memo,photo))
        assertTrue(summary.contains("담당자에게 재확인"))
        assertTrue(summary.contains("최대 8시간"))
        assertEquals("VICA 아이디어",memo.tags.labels)
        assertEquals("IR 후보",Tags(ir=true).labels)
        assertEquals("",Tags(company="기업 B").labels)
    }

    @Test fun longLectureStaysCompactWithoutTruncatingExport() {
        val rows = (1L..2500L).map { Entry(it, photo.time, "기조연설", "강의", "Sentence $it", "발표 문장 $it") }
        assertTrue(report(rows).length < 250)
        val output = StringWriter()
        writeTextReport(output, rows)
        assertTrue(output.toString().contains("Sentence 2500"))
        assertEquals(rows.size,output.toString().lines().count { it.startsWith("[2027-01-06-#") })
    }
}
