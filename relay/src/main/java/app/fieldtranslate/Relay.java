package app.fieldtranslate;

import javax.swing.*;
import java.awt.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static app.fieldtranslate.BridgeWire.*;

/** Single-user comparison only. The paid path is gated by the local operator. */
public final class Relay {
    private final boolean simulation;
    private final String fixture=HexFormat.of().formatHex(nonce());
    private final Set<String> used=new HashSet<>();
    private final CountDownLatch armed=new CountDownLatch(1);
    private final AtomicBoolean busy=new AtomicBoolean();
    private final SecureRandom random=new SecureRandom();
    private volatile String pin="";
    private volatile boolean allowLive;
    private final Set<String> blocked=ConcurrentHashMap.newKeySet();
    private char[] soniox,openai;
    private JLabel status,code;
    private int errors;

    Relay(boolean simulation) { this.simulation=simulation; }

    private void notice(String text) {
        System.out.println(text);
        if (!simulation) SwingUtilities.invokeLater(()->status.setText(text));
    }

    private void rotate() {
        pin=String.format(java.util.Locale.ROOT,"%010d", Math.floorMod(random.nextLong(),10000000000L));
        final String value=pin;
        SwingUtilities.invokeLater(()->code.setText("휴대폰 시험 코드   "+value));
    }

    private void window() {
        JFrame frame=new JFrame("현장 통역 · API 비교 (PC 전용)");
        frame.setDefaultCloseOperation(WindowConstants.EXIT_ON_CLOSE);
        JPanel panel=new JPanel(new GridLayout(0,1,0,5));
        panel.setBorder(BorderFactory.createEmptyBorder(16,20,16,20));
        frame.add(panel);
        JPasswordField sx=new JPasswordField(38), oa=new JPasswordField(38);
        panel.add(new JLabel("14번   Soniox 미국 프로젝트 키"));
        panel.add(sx);
        panel.add(new JLabel("15번   OpenAI 프로젝트 키"));
        panel.add(oa);
        panel.add(new JLabel("두 업체에 합성음만 전송합니다. 과금됩니다. 마이크는 별도 승인입니다."));
        JButton start=new JButton("키를 메모리에 넣고 합성음 비교 시작");
        panel.add(start);
        status=new JLabel("키를 채팅이나 휴대폰에 입력하지 마세요.");
        panel.add(status);
        code=new JLabel("합성음 비교를 마친 후 휴대폰 시험 코드를 표시합니다.");
        panel.add(code);
        JButton stop=new JButton("연결 종료 및 프로그램 닫기");
        stop.addActionListener(e->System.exit(0));
        panel.add(stop);
        start.addActionListener(e->{
            char[] a=sx.getPassword(), b=oa.getPassword();
            if (!usable(a) || !usable(b) || !new String(b).startsWith("sk-") || Arrays.equals(a,b)
                || new String(a).startsWith("sk-proj-")) {
                Arrays.fill(a,'\0'); Arrays.fill(b,'\0');
                status.setText("키 종류, 길이와 공백을 확인해 주세요.");
                return;
            }
            soniox=a; openai=b;
            sx.setText(""); oa.setText("");
            sx.setEnabled(false); oa.setEnabled(false); start.setEnabled(false);
            armed.countDown();
        });
        frame.pack();
        frame.setLocationRelativeTo(null);
        frame.setVisible(true);
        System.out.println("LOCAL_WINDOW_READY");
    }

    private static boolean usable(char[] key) {
        if (key.length<16 || key.length>1024) return false;
        for (char ch:key) if (ch<'!' || ch>'~') return false;
        return true;
    }

    private void runProbe() {
        try {
            String adb=System.getenv("FIELD_ADB"), target=System.getenv("ANDROID_SERIAL");
            String hashes=System.getenv("FIELD_SAMPLE_HASHES");
            if (adb==null || target==null || hashes==null || !hashes.matches("[a-f0-9]{384}"))
                throw new IOException();
            var command=new ProcessBuilder(adb,"-s",target,"shell","am","instrument","-w","-r",
                "-e","group",simulation?"cloudMock":"cloud","-e","fixture",fixture,
                "-e","samples",hashes,"app.fieldtranslate/.ModelProbe");
            command.redirectError(ProcessBuilder.Redirect.DISCARD);
            Process reader=command.start();
            boolean ok=false;
            try (var stream=reader.inputReader(StandardCharsets.UTF_8)) {
                String line;
                while ((line=stream.readLine())!=null) {
                    if (line.startsWith("INSTRUMENTATION_STATUS: sample=")) {
                        String payload=line.substring(line.indexOf("sample="));
                        if (payload.startsWith("sample=blocked") && blocked.isEmpty()) blocked.add("NO_RESPONSE");
                        if (payload.matches("sample=(pcm|audio|live|delivery|blocked|cloud)\\t.*"))
                            System.out.println(payload);
                    }
                    if (line.equals("INSTRUMENTATION_RESULT: summary=OK")) ok=true;
                }
            }
            if (reader.waitFor()!=0 || !ok) throw new IOException();
            if (!blocked.isEmpty()) {
                notice("합성음 비교 미완료 · "+String.join(", ",blocked));
                SwingUtilities.invokeLater(()->code.setText("실패한 시험이 있어 마이크 전송을 잠갔습니다."));
            } else notice("합성음 절차 종료 · 결과 확인 후 직접 듣기를 시작하세요.");
            System.out.println("PROBE_FINISHED");
            if (simulation) System.exit(0);
            else if (blocked.isEmpty()) {
                rotate();
                allowLive=true;
            }
        } catch (Exception ignored) {
            notice("합성음 비교 중단 · 기기 연결과 시험 음성을 확인하세요.");
            System.exit(3);
        }
    }

    private void handle(Socket socket) {
        try (socket) {
            socket.setSoTimeout(5000);
            socket.setTcpNoDelay(true);
            var in=new DataInputStream(new BufferedInputStream(socket.getInputStream()));
            var out=new DataOutputStream(socket.getOutputStream());
            String route=in.readUTF();
            if (!route.matches("(14|15)/(normal|quiet|continuous|mock|live)")) return;
            boolean live=route.endsWith("/live"), sx=route.startsWith("14/");
            if (simulation!=route.endsWith("/mock") || live && (!allowLive || pin.isEmpty())) return;
            if (used.contains(route)) return;
            try { verify(in,out,route,live?pin:fixture); }
            catch (IOException invalid) {
                if (++errors>=5) System.exit(5);
                return;
            }
            used.add(route);
            if (live) { pin=""; SwingUtilities.invokeLater(()->code.setText("연결 중 · 이전 코드는 만료되었습니다.")); }
            Provider.Sink sink=(kind,text)->{
                synchronized(out) { out.writeByte(kind); out.writeUTF(text); out.flush(); }
            };
            String name=sx ? "14번" : "15번";
            if (!simulation) notice(name+" · "+(live?"직접 승인한 강의":"합성음")+" 연결 중");
            Provider provider=new Provider(sx,sink);
            try (provider) {
                if (!simulation) provider.open(sx?soniox:openai);
                sink.emit(READY,"");
                if (!simulation) notice(name+" · "+(live?"사용자가 시작한 강의 전송 중":"합성음 전송 중"));
                int limit=live ? LIVE_LIMIT : FIXTURE_LIMIT;
                long start=System.nanoTime();
                int bytes=0;
                while (true) {
                    int size=in.readInt();
                    if (size==0) break;
                    if (size<0 || size>3200 || size%4!=0 || (bytes+=size)>limit*32000
                        || System.nanoTime()-start>TimeUnit.SECONDS.toNanos(limit+10)) throw new IOException();
                    byte[] pcm=new byte[size];
                    in.readFully(pcm);
                    if (simulation) {
                        if (bytes==3200) {
                            sink.emit(EN,"A simple ");
                            sink.emit(EN,"test.");
                            sink.emit(KO,"시험 ");
                        }
                    } else provider.audio(pcm);
                }
                if (simulation) sink.emit(KO,"문장입니다.");
                else provider.finish();
                sink.emit(END,"");
            } catch (Exception error) {
                String reason=provider.diagnosis(error);
                if (!live) blocked.add(name+" "+reason);
                notice(name+" · "+reason+" · 결제, 권한과 연결 상태를 확인하세요.");
                sink.emit(FAIL,reason);
            } finally {
                if (live) {
                    if (used.contains("14/live") && used.contains("15/live")) {
                        allowLive=false;
                        notice("두 온라인 시험이 종료됐습니다. 창을 닫아 주세요.");
                        SwingUtilities.invokeLater(()->code.setText("시험 코드 만료"));
                    } else rotate();
                }
            }
        } catch (IOException ignored) { /* No key, audio, server payload or stack trace in logs. */ }
        finally { busy.set(false); }
    }

    private void start() throws Exception {
        try (ServerSocket server=new ServerSocket()) {
            server.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"),PORT),2);
            Runtime.getRuntime().addShutdownHook(new Thread(()->{
                if (soniox!=null) Arrays.fill(soniox,'\0');
                if (openai!=null) Arrays.fill(openai,'\0');
            }));
            if (simulation) armed.countDown();
            else SwingUtilities.invokeLater(this::window);
            if (!armed.await(30,TimeUnit.MINUTES)) System.exit(4);
            var timer=Executors.newSingleThreadScheduledExecutor();
            timer.schedule(()->System.exit(4),40,TimeUnit.MINUTES);
            new Thread(this::runProbe,"fixture").start();
            while (true) {
                Socket socket=server.accept();
                if (busy.compareAndSet(false,true)) new Thread(()->handle(socket),"stream").start();
                else socket.close();
            }
        }
    }

    public static void main(String[] args) {
        if (args.length!=1 || (!args[0].equals("--mock") && !args[0].equals("--paid"))) System.exit(2);
        try { new Relay(args[0].equals("--mock")).start(); }
        catch (Exception ignored) { System.err.println("LOCAL_BRIDGE_UNAVAILABLE"); System.exit(2); }
    }
}
