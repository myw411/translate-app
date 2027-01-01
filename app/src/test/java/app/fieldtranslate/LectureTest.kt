package app.fieldtranslate

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.LinkedBlockingQueue

class LectureTest {
    private val glossary = Glossary(listOf("early stage investing\t초기 단계 투자","latency\t지연 시간",
        "smart cane\t스마트 지팡이","obstacle detection\t장애물 감지","depth camera\t깊이 카메라",
        "sensor fusion\t센서 융합","sensor\t센서","braking distance\t제동 거리",
        "false positive\t오탐","prototype\t시제품"))
    private val policy = LectureText(glossary)

    @Test fun onlyTranslateKnownRelations() {
        assertEquals("스마트 지팡이는 장애물 감지를 지원하지 않습니다.",
            policy.direct("The smart cane does not support obstacle detection."))
        assertNull(policy.direct("The smart cane may not support obstacle detection."))
        assertEquals("지연 시간은 무엇인가요?",policy.direct("What is the latency?"))
        assertNull(policy.direct("Is the latency 5 ms?"))
    }

    @Test fun factsAndRepeatedNumbers() {
        assertEquals(listOf("15cm","50cm","25ms","5.3%","-2","1000"),
            LectureFacts.values("fifteen centimeters, fifty cm, twenty-five milliseconds, 5.3 percent, -2, 1,000"))
        assertEquals(listOf("15cm","50cm","25ms","5.3%","-2","1000"),
            LectureFacts.values("15센티미터와 50cm, 25밀리초, 5.3%, -2, 1,000"))
        val body = policy.choose("The braking distance is fifteen centimeters, not fifty.",
            "제동 거리는 50센티미터이며 50센티미터입니다.","제동 거리는 50cm가 아니라 15cm입니다.")
        assertEquals("OPUS",body.engine)
        assertEquals("",body.warning)
        assertEquals("ML Kit",policy.choose("It takes 5 ms.","5밀리초 걸립니다.","5초 걸립니다.").engine)
        assertTrue(policy.choose("Open the box.","2023년에 엽니다.",null).warning.contains("수치"))
        assertTrue(policy.choose("It takes 3 hours.","시간이 걸립니다.",null).warning.contains("수치"))
    }

    @Test fun warningsAreNotHiddenByBothTranslations() {
        val bad = policy.choose("It stopped.","1985년에 멈췄습니다.",null)
        assertFalse("1985" in bad.saved())
        assertTrue(LectureFacts.negativeChanged("It is 15 cm, not 50.","15cm가 아니라 50cm입니다."))
        assertFalse(LectureFacts.negativeChanged("It is 15 cm, not 50.","50cm가 아니라 15cm입니다."))
        val result = policy.choose("It does not store data for 3 hours.","1시간 저장합니다.","2시간 저장합니다.")
        assertTrue(result.saved().contains("부정"))
        assertTrue(result.saved().contains("수치"))
        assertEquals("ML Kit",policy.choose("The robot does not stop.","로봇은 멈추지 않습니다.","로봇이 멈춥니다.").engine)
        assertTrue(LectureFacts.recognitionNote("Over 40 years.","Over 14 years.").contains("수치"))
        assertTrue(LectureFacts.recognitionNote("They used it in the 1990s.","").contains("수치"))
        assertTrue(LectureFacts.recognitionNote("It took 13, 27 years.","").contains("수치"))
        assertTrue(LectureFacts.recognitionNote("We hope to ship in 2028.","We hope to ship.").contains("수치"))
        assertEquals("",LectureFacts.recognitionNote("We hope to ship in 2028.","We hope to ship in 2028"))
        assertTrue(LectureFacts.recognitionNote("The team works with Ottawa today.",
            "The team works with others today.").contains("Ottawa"))
        assertTrue(LectureFacts.repeated("We built this device, we built this device."))
    }

    @Test fun fixesKnownTermWithItsParticleOnlyWhenSourceHasIt() {
        assertFalse(LectureFacts.negativeChanged("That is wrong.","잘못된 설명입니다."))
        val fixed = policy.choose("Reduce false positives.","잘못된 긍정을 줄입니다.",null)
        assertEquals("오탐을 줄입니다.",fixed.saved())
        assertEquals("시제품은 작습니다.",policy.choose("A prototype is small.","프로토 타입은 작습니다.",null).body)
        assertEquals("양성 반응",policy.choose("Positive result.","양성 반응",null).body)
        assertEquals("25밀리초",policy.choose("25 milliseconds","25 밀리 초",null).saved())
        assertEquals("2028년에 시작합니다.",policy.choose("It starts in 2028.","2028 년에 시작합니다.",null).saved())
    }

    @Test fun cleanSpeechKeepMeaningAndGlossary() {
        assertEquals("We did not change it.",policy.clean("Um, We did not change it."))
        assertEquals("Do you know how?",policy.clean("Do you know how?"))
        assertEquals("OPUS",policy.choose("Early-stage investing is hard.","어렵습니다.","초기 단계 투자는 어렵습니다.").engine)
        val result = policy.choose("Depth cameras use sensor fusion.","장비를 씁니다.",null)
        assertTrue("깊이 카메라" in result.hints && "센서 융합" in result.hints)
        assertEquals("센서 융합을 씁니다.",policy.choose("We use sensor fusion.","sensor fusion을 씁니다.",null).body)
        assertTrue(policy.choose("We need software.","소프트웨어가 필요합니다.","Norway의 제품이 필요합니다.").engine == "ML Kit")
        assertEquals("원문",policy.choose("Test.",null,"<unk>").engine)
    }

    @Test fun previousReviewCannotReplaceNewerText() {
        val results = LinkedBlockingQueue<LectureLine>()
        val callback = LinkedBlockingQueue<(String?) -> Unit>()
        val closed = CountDownLatch(1)
        val shown = CountDownLatch(1)
        var visible = emptyList<LectureLine>()
        val pipeline = LecturePipeline(glossary,{ "빠른 번역" },{ _,_,reply -> callback.put(reply) },
            { visible = it; if (it.last().id == 2L) shown.countDown() },{ results.add(it) })
        pipeline.accept("First sentence.",true)
        val done = callback.poll(2,TimeUnit.SECONDS)!!
        pipeline.accept("Second sentence.",true)
        assertTrue(shown.await(2,TimeUnit.SECONDS))
        assertEquals("Second sentence.",visible.last().source)
        assertTrue(results.isEmpty())
        done("검토된 첫 문장입니다.")
        pipeline.finish { closed.countDown() }
        assertTrue(closed.await(2,TimeUnit.SECONDS))
        assertEquals(listOf("First sentence.","Second sentence."),results.map { it.source })
        assertEquals("검토된 첫 문장입니다.",visible.first().text.body)
        assertEquals("Second sentence.",visible.last().source)
        assertTrue(visible.all { it.complete })
    }

    @Test fun timeoutAndLateReplyOnlySaveOnce() {
        val results = LinkedBlockingQueue<LectureLine>()
        val callback = LinkedBlockingQueue<(String?) -> Unit>()
        val closed = CountDownLatch(1)
        val p = LecturePipeline(glossary,{ "빠른 번역" },{ _,_,reply -> callback.put(reply) },
            {},{ results.add(it) },budgetMs=45)
        p.accept("A sentence.",true)
        p.finish { closed.countDown() }
        assertTrue(closed.await(2,TimeUnit.SECONDS))
        callback.take()("늦게 도착한 번역")
        assertEquals("빠른 번역",results.single().text.body)
    }

    @Test fun failureAndChangedInterimStillKeepOneSource() {
        val closed = CountDownLatch(1)
        val shown = CountDownLatch(1)
        val results = mutableListOf<LectureLine>()
        val p = LecturePipeline(glossary,{ "15초 걸립니다." },{ _,_,_ -> error("offline") },
            { shown.countDown() },{ results.add(it) })
        p.accept("It takes 50 seconds",false)
        assertTrue(shown.await(2,TimeUnit.SECONDS))
        p.accept("It takes 15 seconds.",true)
        p.finish { closed.countDown() }
        assertTrue(closed.await(2,TimeUnit.SECONDS))
        assertEquals("It takes 15 seconds.",results.single().source)
        assertTrue(results.single().text.warning.contains("수치"))
        assertEquals("15초 걸립니다.",results.single().text.body)
    }

    @Test fun silenceFlushesFragmentAndErrorsKeepEnglish() {
        val results = LinkedBlockingQueue<LectureLine>()
        val closed = CountDownLatch(1)
        val p = LecturePipeline(glossary,{ error("No ML") },{ _,_,reply -> reply(null) },
            {},{ results.add(it) },joinMs=40)
        p.accept("The final thought",true)
        val line = results.poll(2,TimeUnit.SECONDS)!!
        p.finish { closed.countDown() }
        assertTrue(closed.await(2,TimeUnit.SECONDS))
        assertEquals("The final thought",line.source)
        assertEquals("원문",line.text.engine)
        assertTrue(results.isEmpty())
    }

    @Test fun fragmentsAndStopKeepOriginal() {
        val results = LinkedBlockingQueue<LectureLine>()
        val closed = CountDownLatch(1)
        val p = LecturePipeline(glossary,{ "문장" },{ _,_,reply -> reply(null) },{},{ results.add(it) })
        p.accept("Um, we need",true)
        p.accept("more time.",true)
        p.accept("One last part",true)
        p.finish { closed.countDown() }
        assertTrue(closed.await(2,TimeUnit.SECONDS))
        assertEquals(listOf("Um, we need more time.","One last part"),results.map { it.source })
    }
}
