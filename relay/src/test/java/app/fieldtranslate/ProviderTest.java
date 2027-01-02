package app.fieldtranslate;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import com.google.gson.JsonParser;
import org.junit.Test;
import static org.junit.Assert.*;

public class ProviderTest {
    @Test public void restrictedTrialOnlyAcceptsTwoExplicitLiveRoutes() {
        assertTrue(Relay.Mode.SONIOX.accepts("14/live"));
        assertTrue(Relay.Mode.SONIOX.accepts("16/live/BUSINESS"));
        for (String route:List.of("15/live","14/normal","14/mock","16/live","16/mock/BUSINESS",
                "14/live/GENERAL","16/live/USER_INPUT","16/live/GENERAL/extra","16/live/")) {
            assertFalse(route,Relay.Mode.SONIOX.accepts(route));
        }
        assertEquals(Relay.Mode.SONIOX.slot("16/live/GENERAL"),Relay.Mode.SONIOX.slot("16/live/SOFTWARE"));
        assertFalse(Relay.Mode.PAID.accepts("16/live/GENERAL"));
        assertTrue(Relay.Mode.PAID.accepts("15/live"));
        assertTrue(Relay.Mode.MOCK.accepts("16/mock/GENERAL"));
        assertFalse(Relay.Mode.MOCK.accepts("16/live/GENERAL"));
    }

    @Test public void contextsAreFixedVocabularyOnly() {
        var base=JsonParser.parseString(new Provider(true,(k,s)->{}).config());
        assertFalse(base.getAsJsonObject().has("context"));
        for (LectureTopic topic:LectureTopic.values()) {
            var p=new Provider(true,topic,(k,s)->{});
            var request=JsonParser.parseString(p.config()).getAsJsonObject();
            var context=request.remove("context").getAsJsonObject();
            assertEquals(base,request);
            assertEquals(Set.of("general","terms","translation_terms"),context.keySet());
            assertEquals(topic.count(),context.getAsJsonArray("translation_terms").size());
            assertEquals(topic.domain,context.getAsJsonArray("general").get(0).getAsJsonObject().get("value").getAsString());
            for (int i=0;i<topic.count();i++) {
                assertEquals(topic.source(i),context.getAsJsonArray("terms").get(i).getAsString());
                var pair=context.getAsJsonArray("translation_terms").get(i).getAsJsonObject();
                assertEquals(topic.source(i),pair.get("source").getAsString());
                assertEquals(topic.target(i),pair.get("target").getAsString());
            }
            assertThrows(IllegalArgumentException.class,()->new Provider(false,topic,(k,s)->{}));
        }
    }

    @Test public void provisionalTranslationIsIsolatedAndCleared() throws Exception {
        var emitted=new ArrayList<String>();
        try (Provider p=new Provider(true,LectureTopic.GENERAL,(k,s)->emitted.add(k+s))) {
            p.event("""
                {"tokens":[{"text":"unstable","is_final":false,"translation_status":"original"},
                           {"text":"초안","is_final":false,"translation_status":"translation"}]}
                """);
            p.event("""
                {"tokens":[{"text":"final","is_final":true,"translation_status":"original"},
                           {"text":"확정","is_final":true,"translation_status":"translation"}]}
                """);
            assertEquals(List.of("6초안","2final","3확정","6"),emitted);
        }
    }

    @Test public void errorLogHasCategoriesOnly() {
        assertEquals("CREDIT_BALANCE_EXHAUSTED",Provider.category("credit_balance_exhausted sensitive"));
        assertEquals("PERMISSION",Provider.category("Missing permission for sensitive"));
        assertEquals("PROVIDER",Provider.category("sensitive"));
        var p=new Provider(true,(k,s)->{});
        assertThrows(IOException.class,()->p.event("{\"error_code\":402,\"error_message\":\"no funds for sensitive\"}"));
        assertEquals("402 BALANCE",p.diagnosis(new IOException()));
    }
    @Test public void sonioxPublishesFinalOnly() throws Exception {
        var received=new ArrayList<String>();
        try (Provider p=new Provider(true,(k,s)->received.add(k+s))) {
            assertTrue(p.config().contains("one_way"));
            assertFalse(p.config().contains("api_key"));
            p.event("""
              {"tokens":[{"text":"unstable","is_final":false},{"text":"six","is_final":true,"translation_status":"original"},
                {"text":"<end>","is_final":true},{"text":"여섯","is_final":true,"translation_status":"translation"}]}
            """);
            assertEquals(List.of("2six","3여섯"),received);
            assertThrows(IOException.class,()->p.event("{\"error_code\":401}"));
        }
    }
    @Test public void translationEventsDoNotPlayAudio() throws Exception {
        var received=new ArrayList<String>();
        try (Provider p=new Provider(false,(k,s)->received.add(k+s))) {
            assertTrue(p.config().contains("gpt-realtime-whisper"));
            p.event("{\"type\":\"session.output_audio.delta\",\"delta\":\"ignored\"}");
            p.event("{\"type\":\"session.input_transcript.delta\",\"delta\":\"hi\"}");
            p.event("{\"type\":\"session.output_transcript.delta\",\"delta\":\"안녕\"}");
            assertEquals(List.of("2hi","3안녕"),received);
            assertThrows(IOException.class,()->p.event("{\"type\":\"error\"}"));
        }
    }
    @Test public void rateConversionStaysContinuous() {
        var a=new Provider(false,(k,s)->{});
        var b=new Provider(false,(k,s)->{});
        byte[] src=new byte[6400];
        new Random(11).nextBytes(src);
        byte[] one=a.pcm24(src);
        assertEquals(9600,one.length);
        assertArrayEquals(Arrays.copyOfRange(one,0,4800),b.pcm24(Arrays.copyOfRange(src,0,3200)));
        assertArrayEquals(Arrays.copyOfRange(one,4800,9600),b.pcm24(Arrays.copyOfRange(src,3200,6400)));
    }
    private void exchange(boolean correct) throws Exception {
        var token=UUID.randomUUID().toString();
        try (ServerSocket server=new ServerSocket(0,1,InetAddress.getLoopbackAddress())) {
            FutureTask<Boolean> task=new FutureTask<>(()->{
                try (Socket pc=server.accept()) {
                    DataInputStream input=new DataInputStream(pc.getInputStream());
                    String route=input.readUTF();
                    BridgeWire.verify(input,new DataOutputStream(pc.getOutputStream()),route,token);
                    return true;
                } catch (IOException e) { return false; }
            });
            new Thread(task).start();
            try (Socket phone=new Socket(InetAddress.getLoopbackAddress(),server.getLocalPort())) {
                var in=new DataInputStream(phone.getInputStream());
                var out=new DataOutputStream(phone.getOutputStream());
                if (correct) BridgeWire.connect(in,out,"14/mock",token);
                else assertThrows(IOException.class,()->BridgeWire.connect(in,out,"14/mock",token+"x"));
            }
            assertEquals(correct,task.get(2,TimeUnit.SECONDS));
        }
    }
    @Test(timeout=5000) public void validTicketOnly() throws Exception { exchange(true); exchange(false); }
}
