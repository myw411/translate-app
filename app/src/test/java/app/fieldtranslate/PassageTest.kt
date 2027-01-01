package app.fieldtranslate

import org.junit.Assert.*
import org.junit.Test

class PassageTest {
    private fun lines(vararg parts: String) =
        parts.mapIndexed { index,part -> PrintedLine(part,10,index*29,20,index) }

    @Test fun proseCrossesOcrBlocksButNotSentences() {
        val rows = lines(
            "While small robots can work by themselves in an empty room,",
            "most of them still need extra help to open a heavy door.",
            "During a recent test in Canada, two machines worked together",
            "to reach the handle and move through it.")
        assertTrue(isPassage(rows))
        val source = passageParagraphs(rows).single()
        val units = translationUnits(source,true)
        assertEquals(2,units.size)
        assertTrue(units.first().contains("room, most"))
        assertTrue(units.last().contains("together to"))
        assertEquals(source,units.joinToString(" "))
    }

    @Test fun aLongParagraphUsesSentenceBoundariesBeforeLengthLimits() {
        val first = "The device detects motion in a shared space ".repeat(6).trimEnd()+"."
        val last = "A support team is available at all times."
        val rows = lines(first,"A support team is","available at all times.")
        assertTrue(first.length+last.length > 290)
        assertEquals(listOf(first,last),translationUnits(passageParagraphs(rows).single(),true))
    }

    @Test fun abbreviationsNumbersAndHyphensRemainReadable() {
        val source = passageParagraphs(lines("Dr. Lee ordered 1.5 meters of soft\u00ad",
            "ware labels, e.g. high-","contrast tape. Is it here?")).single()
        assertEquals(listOf("Dr. Lee ordered 1.5 meters of software labels, e.g. high-contrast tape.",
            "Is it here?"),sentences(source))
    }

    @Test fun independentLabelsAndColumnsStaySeparate() {
        val menu = lines(*Array(10) { "• Order this meal with a side salad." })
        assertFalse(isPassage(menu))
        assertEquals(menu.size,passageParagraphs(menu).size)
        assertEquals(3,passageParagraphs(lines("First area","Second area") +
            PrintedLine("Third",300,60,20,5)).size)
        assertEquals(2,passageParagraphs(lines("left hand side of the screen") +
            PrintedLine("text beyond the margin",10,140,20,1)).size)
    }

    @Test fun aSingleVeryLongSentenceUsesClausesAndLosesNoContent() {
        val text = "an example ".repeat(18).trimEnd()+", "+"a second example ".repeat(15).trimEnd()+"."
        val parts = translationUnits(text,true)
        assertTrue(parts.first().endsWith(","))
        assertTrue(parts.all { it.length <= 300 })
        assertEquals(text,parts.joinToString(" "))
    }

    private fun reading(text: String,confidence: Float = .65f,angle: Float = 0f) =
        LineRead(PrintedLine(text,0,0,20,1),text.split(' ').map { WordRead(it,confidence) },angle)

    @Test fun alternateReadingOnlyResolvesCloseMatchesWithStrongerEvidence() {
        val first = reading("Please open thc door for room 14 by model AX5")
        val second = reading("Please open the door for room 19 by model AX6",.9f)
        val review = reviewPassage(listOf(first),listOf(second))
        assertEquals("Please open the door for room 14 by model AX5",review.lines.single().text)
        assertEquals(setOf("the","14","AX5"),review.verify)
        assertEquals(first.line,reviewPassage(listOf(first),listOf(second,second)).lines.single())
        assertEquals(second.line,reviewPassage(listOf(second),listOf(first)).lines.single())
        assertEquals(first.line,reviewPassage(listOf(first),emptyList()).lines.single())
    }

    @Test fun angleIgnoresShortLabelsAndOutliers() {
        val rows = listOf(.5f,1f,1.5f,40f).map { reading("This is a sentence.",angle=it) }
        assertEquals(1f,pageAngle(rows+reading("UP",angle=7.5f)),.01f)
        assertEquals(0f,pageAngle(rows.take(2)),.01f)
    }
}
