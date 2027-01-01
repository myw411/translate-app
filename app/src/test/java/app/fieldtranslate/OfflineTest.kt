package app.fieldtranslate

import org.junit.Assert.*
import org.junit.Test

class OfflineTest {
    @Test fun compareWordsOrSyllables() {
        assertEquals(25,speechError("A smart cane works","A smart cane",false))
        assertEquals(0,speechError("장애물 감지","장애물감지.",true))
        assertEquals(100,speechError("장애물 감지","",true))
    }
    private val terms = Glossary(listOf("LiDAR\t라이다","obstacle detection\t장애물 감지",
        "obstacle avoidance\t장애물 회피","detection\t탐지","IMU\t관성 측정 장치"))

    @Test fun quietSpeechRisesWithoutBoostingSilenceOrClippingPeaks() {
        val level = SpeechLevel()
        val quiet = ShortArray(1600) { if (it % 2 == 0) 48 else -48 }
        level.process(quiet,quiet.size)
        assertTrue(quiet.last() < -240)
        val loud = shortArrayOf(Short.MIN_VALUE,Short.MAX_VALUE,7)
        level.process(loud,2)
        assertArrayEquals(shortArrayOf(Short.MIN_VALUE,Short.MAX_VALUE,7),loud)
        val silent = ShortArray(1600)
        level.process(silent,1600)
        assertArrayEquals(ShortArray(1600),silent)
    }
    @Test fun stationaryLowNoiseDoesNotKeepGrowing() {
        val level = SpeechLevel()
        repeat(150) {
            val noise = ShortArray(1600) { 19 }
            level.process(noise,noise.size)
            if (it > 140) assertTrue(noise.max() <= 20)
        }
    }
    @Test fun termsAreBoundedAndDoNotInventAvoidance() {
        assertEquals("라이다",terms.exact("LIDAR",false))
        assertTrue(terms.matches("simulation",false).isEmpty())
        assertEquals("obstacle detection → 장애물 감지",terms.hint("Obstacle detection","미확인",false))
        assertEquals("",terms.hint("Obstacle detection","장애물 감지가 됩니다.",false))
        assertEquals("장애물 감지 → obstacle detection",terms.hint("장애물감지를 지원합니까?","",true))
        assertNull(terms.exact("No obstacle avoidance",false))
    }
    @Test fun tokenizerFindsBestPathAndPreservesEos() {
        val codec = Unigram(listOf("▁" to -1.0,"a" to -1.0,"b" to -1.0,"▁ab" to -5.0,
            "▁가" to -1.0),99,100)
        assertArrayEquals(longArrayOf(0,1,2,4,100),codec.encode("ab  가"))
        assertArrayEquals(longArrayOf(0,99,100),codec.encode("🦊🦊"))
    }
}
