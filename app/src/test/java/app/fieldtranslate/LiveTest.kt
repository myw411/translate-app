package app.fieldtranslate

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class LiveTest {
    private fun line(id: Long, ready: Long = 1000L) = LectureLine(id,1,"Example",
        CaptionChoice("자막","OPUS","",""),"확정",true,readyAt=ready)

    @Test fun liveIsSeparateAndReusesAdaptiveChecks() {
        assertEquals(Profile.LIVE,Profile.entries[12])
        assertTrue(Profile.LIVE.stable && Profile.LIVE.adaptive)
        assertEquals(1800L,Profile.LIVE.reviewMs)
        assertEquals(Profile.ADAPTIVE,Profile.entries[11])
        assertEquals(Profile.CONTEXT,Profile.entries[9])
    }

    @Test fun captureCopiesAndDrainsExactlyOnce() {
        val received = mutableListOf<Int>()
        val release = CountDownLatch(1)
        val input = SpeechInput(object : FieldSpeech {
            override fun accept(samples: ShortArray, count: Int) {
                check(release.await(2,TimeUnit.SECONDS))
                received.add(samples.single().toInt())
            }
            override fun finish() { received.add(-1) }
            override fun close() = Unit
        },true,false)
        val block = ShortArray(8)
        for (i in 1..10) {
            block[0] = i.toShort()
            input.accept(block,1)
        }
        release.countDown()
        input.close()
        input.close()
        assertEquals((1..10).toList()+(-1),received)
    }

    @Test(timeout=3000) fun deadWorkerDoesNotBlockProducer() {
        val input = SpeechInput(object : FieldSpeech {
            override fun accept(samples: ShortArray, count: Int) = error("failure")
            override fun finish() = Unit
            override fun close() = Unit
        },true,false)
        assertThrows(IllegalStateException::class.java) {
            input.use { repeat(80) { input.accept(ShortArray(1600),1600) } }
        }
    }

    @Test fun noiseSettlesWithoutMutingQuietOnset() {
        val level = SpeechLevel(true)
        fun frame(amplitude: Int) = ShortArray(1600) { amplitude.toShort() }.also {
            level.process(it,it.size)
        }.last().toInt()
        val first = frame(40)
        repeat(6) { frame(40) }
        val quiet = frame(40)
        assertTrue(quiet in 40 until first)
        assertTrue(frame(120) > 120)
        assertEquals(32000,frame(32000))
    }

    @Test fun noRewriteNoLostSentencesAndNoSpeculativeTranslation() {
        fun pipeline(profile: Profile): List<LectureLine> {
            val saved = mutableListOf<LectureLine>()
            val closed = CountDownLatch(1)
            val p = LecturePipeline(Glossary(emptyList()),{"문장입니다."},
                { _,_,done -> done("문장입니다.") },{ assertTrue(it.last().complete) },
                { saved.add(it) },profile=profile)
            p.accept("Early hypothesis",false)
            p.accept("The rate is 3.5 percent. This is not the final rate.",true)
            p.finish { closed.countDown() }
            assertTrue(closed.await(3,TimeUnit.SECONDS))
            return saved
        }
        val lines = pipeline(Profile.LIVE)
        assertEquals(listOf("The rate is 3.5 percent.","This is not the final rate."),lines.map { it.source })
        assertEquals(1,pipeline(Profile.ADAPTIVE).size)
    }

    @Test fun freezeKeepsHistoryAndResumeJumpsToLatest() {
        val p = LivePacer()
        p.add(line(1),listOf("먼저","다음"))
        p.advance(1000) {}
        p.pause()
        p.add(line(2),listOf("끝"))
        assertFalse(p.advance(9500) {})
        assertEquals("먼저",p.current!!.body)
        p.resume()
        assertTrue(p.advance(9500) {})
        assertEquals("끝",p.current!!.body)
        assertEquals(listOf("먼저","다음"),p.history.map { it.body })
        assertEquals(1,p.skipped)
    }

    @Test fun burstCannotAccumulateUnboundedWaiting() {
        val p = LivePacer()
        for (id in 1L..10L) p.add(line(id),listOf("문장"))
        assertTrue(p.advance(1000) {})
        assertFalse(p.advance(1100) {})
        assertTrue(p.advance(3000) {})
        assertTrue(p.advance(3700) {})
        val missed = mutableListOf<Long>()
        assertTrue(p.advance(5000) { missed.add(it.line.id) })
        assertEquals(10L,p.current!!.line.id)
        assertEquals((4L..9L).toList(),missed)
        assertEquals((1L..9L).toList(),p.history.map { it.line.id })
    }

    @Test fun onlyDrawnForegroundPagesGetDwellTimes() {
        val events = mutableListOf<DisplayEvent>()
        val feed = LiveFeed { events.add(it) }
        val a = Page(line(1),1,2,"처음")
        val b = Page(line(1),2,2,"이후")
        feed.drawn(a,1200)
        feed.drawn(a,1300)
        feed.skipped(b)
        feed.hide(2700)
        feed.hide(3400)
        feed.finish()
        assertEquals(2,events.size)
        assertTrue(events.contains(DisplayEvent(1,1,2,200,1500)))
        assertTrue(events.contains(DisplayEvent(1,2,2,-1,-1)))
        for (id in 1L..160L) feed.append(line(id))
        assertEquals(120,feed.after(0).size)
        assertEquals(160L,feed.last)
    }
}
