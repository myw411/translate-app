package app.fieldtranslate;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class ProviderTest {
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
