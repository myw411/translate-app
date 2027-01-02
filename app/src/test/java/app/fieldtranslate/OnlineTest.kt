package app.fieldtranslate

import org.junit.Assert.*
import org.junit.Test

class OnlineTest {
    @Test fun oldProfilesRemainOffline() {
        assertEquals(Profile.LIVE,Profile.entries[12])
        assertTrue(Profile.entries.take(13).none { it.online })
        assertEquals(listOf(Profile.SONIOX,Profile.OPENAI),Profile.entries.filter { it.online })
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
}
