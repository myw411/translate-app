package app.fieldtranslate

import org.junit.Assert.*
import org.junit.Test

class OnlineTest {
    @Test fun oldProfilesRemainOffline() {
        assertEquals(Profile.LIVE,Profile.entries[12])
        assertTrue(Profile.entries.take(13).none { it.online })
        assertEquals(listOf(Profile.SONIOX,Profile.OPENAI,Profile.SONIOX_TOPIC),Profile.entries.filter { it.online })
        assertEquals(16,Profile.SONIOX_TOPIC.ordinal+1)
        assertEquals("Soniox",Profile.SONIOX_TOPIC.provider)
    }

    @Test fun approvalIsOneUseAndProviderBound() {
        val grant=OnlineConsent(Profile.SONIOX,"0".repeat(10))
        assertFalse(grant.valid(Profile.OPENAI,false,false))
        assertFalse(grant.valid(Profile.SONIOX,true,false))
        assertFalse(grant.valid(Profile.SONIOX,false,true))
        assertFalse(grant.valid(Profile.SONIOX,false,false,grant.created+91000))
        OnlineGate.allow(grant)
        assertNotNull(OnlineGate.take(Profile.SONIOX,false,false))
        assertNull(OnlineGate.take(Profile.SONIOX,false,false))
    }

    @Test fun fragmentsNeverRewriteASettledCaption() {
        val result=mutableListOf<LectureLine>()
        val stream=OnlineLines(Profile.OPENAI) { result.add(it) }
        stream.delta(true,"Range",0)
        stream.delta(false,"범위는 3.",50)
        assertTrue(result.isEmpty())
        stream.delta(false,"5미터입니다.",100)
        stream.delta(false,"다음 문장",200)
        stream.flush(2500,false)
        stream.delta(true,"trailing source",2600)
        stream.flush(2800,true)
        assertEquals(listOf("범위는 3.5미터입니다.","다음 문장",""),result.map { it.text.body })
        assertEquals("trailing source",result.last().source)
        assertTrue(result.all { it.complete && it.delayMs == -1L })
    }

    @Test fun topicGateIsBoundToLectureAndChoice() {
        val code="0".repeat(10)
        val p=Profile.SONIOX_TOPIC
        assertFalse(OnlineConsent(p,code).valid(p,false,false))
        assertFalse(OnlineConsent(Profile.SONIOX,code,topic=LectureTopic.GENERAL).valid(Profile.SONIOX,false,false))
        val grant=OnlineConsent(p,code,topic=LectureTopic.BUSINESS)
        assertTrue(grant.valid(p,false,false))
        assertFalse(grant.valid(p,true,false))
        assertFalse(grant.valid(p,false,true))
        assertFalse(grant.valid(Profile.SONIOX,false,false))
        OnlineGate.allow(grant)
        assertEquals(LectureTopic.BUSINESS,OnlineGate.take(p,false,false)?.topic)
        assertNull(OnlineGate.take(p,false,false))
    }

    @Test fun shortChunksSettleEarlierWithoutSplittingDecimals() {
        val saved=mutableListOf<LectureLine>()
        val stream=OnlineLines(Profile.SONIOX_TOPIC,LectureTopic.ROBOTICS) { saved.add(it) }
        stream.delta(true,"Range 3.5 meters.",1)
        stream.delta(false,"범위는 3.",100)
        stream.flush(900,false)
        assertTrue(saved.isEmpty())
        stream.delta(false,"5미터입니다.",1000)
        stream.delta(false,"이어서 다음 부분",1200)
        stream.flush(1880,false)
        assertEquals(2,saved.size)
        assertEquals("범위는 3.5미터입니다.",saved[0].text.body)
        assertTrue(saved[0].text.warning.isBlank())
        assertTrue(saved.all { it.decision=="TOPIC_ROBOTICS" })
        stream.delta(true,"Range 5 cm.",2100)
        stream.delta(false,"범위는 50cm.",2130)
        stream.flush(2380,true)
        assertEquals("범위는 50cm.",saved.last().text.body)
        assertTrue(saved.last().text.warning.contains("숫자"))
    }

    @Test fun splitOnlyForDisplayAndKeepTokens() {
        val message="센서의 유효 범위는 3.5미터입니다. 장애물이 있으면 햅틱 피드백으로 알려 줍니다."
        val parts=captionClauses(message)
        assertEquals("센서의 유효 범위는 3.5미터입니다.",parts.first())
        assertEquals(message,parts.joinToString(" "))
        val line=LectureLine(1,1,"",CaptionChoice(message,"Soniox"),"Soniox",true,
            decision="TOPIC_ROBOTICS",readyAt=100)
        val pacer=LivePacer()
        pacer.add(line,parts)
        assertTrue(pacer.advance(110) {})
        pacer.pause()
        assertFalse(pacer.advance(5500) {})
        pacer.resume()
        assertTrue(pacer.advance(5550) {})
        assertEquals(parts, pacer.history.map { it.body } + pacer.current!!.body)
    }
}
