package app.fieldtranslate;

import com.google.gson.*;
import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import static app.fieldtranslate.BridgeWire.*;

final class Provider implements WebSocket.Listener, AutoCloseable {
    interface Sink { void emit(int kind,String value) throws IOException; }
    private final boolean soniox;
    private final LectureTopic topic;
    private String preview="";
    private final Sink sink;
    private final StringBuilder message=new StringBuilder();
    private final CompletableFuture<Void> finished=new CompletableFuture<>();
    private final CompletableFuture<Void> configured=new CompletableFuture<>();
    private WebSocket ws;
    private volatile boolean ending;
    private volatile String diagnostic;
    private short previous;
    private boolean started;

    Provider(boolean soniox, Sink sink) { this(soniox,null,sink); }

    Provider(boolean soniox, LectureTopic topic, Sink sink) {
        if (!soniox && topic!=null) throw new IllegalArgumentException();
        this.soniox=soniox;
        this.topic=topic;
        this.sink=sink;
    }

    String config() {
        if (soniox) {
            String base="""
            {"model":"stt-rt-v6","audio_format":"pcm_s16le","sample_rate":16000,"num_channels":1,
             "language_hints":["en"],"translation":{"type":"one_way","target_language":"ko"}}
            """;
            if (topic==null) return base;
            JsonObject request=JsonParser.parseString(base).getAsJsonObject();
            JsonObject context=new JsonObject(), domain=new JsonObject();
            JsonArray general=new JsonArray(), terms=new JsonArray(), translations=new JsonArray();
            domain.addProperty("key","domain");
            domain.addProperty("value",topic.domain);
            general.add(domain);
            for (int i=0;i<topic.count();i++) {
                terms.add(topic.source(i));
                JsonObject term=new JsonObject();
                term.addProperty("source",topic.source(i));
                term.addProperty("target",topic.target(i));
                translations.add(term);
            }
            context.add("general",general);
            context.add("terms",terms);
            context.add("translation_terms",translations);
            request.add("context",context);
            return request.toString();
        }
        return """
            {"type":"session.update","session":{"audio":{"input":{"transcription":{"model":"gpt-realtime-whisper"}},
             "output":{"language":"ko"}}}}
            """;
    }

    void open(char[] key) throws Exception {
        URI url=URI.create(soniox ? "wss://stt-rt.soniox.com/transcribe-websocket"
            : "wss://api.openai.com/v1/realtime/translations?model=gpt-realtime-translate");
        var http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NEVER).build();
        var builder=http.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(10))
            .header("Authorization","Bearer "+new String(key));
        if (!soniox) builder.header("OpenAI-Safety-Identifier",UUID.randomUUID().toString());
        ws=builder.buildAsync(url,this).get(12,TimeUnit.SECONDS);
        ws.sendText(config(),true).get(3,TimeUnit.SECONDS);
        if (!soniox) configured.get(8,TimeUnit.SECONDS);
    }

    // Convert continuous mono 16 kHz PCM16LE blocks to 24 kHz without resetting at chunk edges.
    byte[] pcm24(byte[] block) {
        if (block.length%4!=0) throw new IllegalArgumentException();
        ByteBuffer src=ByteBuffer.wrap(block).order(ByteOrder.LITTLE_ENDIAN);
        ByteBuffer dst=ByteBuffer.allocate(block.length*3/2).order(ByteOrder.LITTLE_ENDIAN);
        while (src.hasRemaining()) {
            short a=src.getShort(), b=src.getShort();
            if (!started) { previous=a; started=true; }
            dst.putShort(previous);
            dst.putShort((short)((previous+2*a)/3));
            dst.putShort((short)((2*a+b)/3));
            previous=b;
        }
        return dst.array();
    }

    void audio(byte[] pcm) throws Exception {
        if (finished.isDone() || ending) throw new IOException();
        if (soniox) ws.sendBinary(ByteBuffer.wrap(pcm),true).get(3,TimeUnit.SECONDS);
        else {
            String encoded=Base64.getEncoder().encodeToString(pcm24(pcm));
            ws.sendText("{\"type\":\"session.input_audio_buffer.append\",\"audio\":\""+encoded+"\"}",true)
                .get(3,TimeUnit.SECONDS);
        }
    }

    void finish() throws Exception {
        ending=true;
        ws.sendText(soniox ? "" : "{\"type\":\"session.close\"}",true).get(3,TimeUnit.SECONDS);
        finished.get(14,TimeUnit.SECONDS);
    }

    // Return only locally defined categories. Upstream payloads can include credentials,
    // transcript text, account IDs or request IDs and must never be logged.
    static String category(String raw) {
        String s=raw.toLowerCase(Locale.ROOT);
        for (String code:List.of("credit_balance_exhausted","insufficient_funds","payment_required",
            "organization_spend_limit_exceeded","api_key_spend_limit_exceeded","organization_usage_limit_exceeded",
            "project_spend_limit_exceeded","permission_denied","model_not_found","invalid_api_key",
            "insufficient_quota","rate_limit_exceeded","unsupported_model","invalid_model","unauthorized",
            "unsupported_parameter","invalid_value","server_error"))
            if (s.contains(code)) return code.toUpperCase(Locale.ROOT);
        if (s.contains("credit") || s.contains("balance") || s.contains("funds") ||
            s.contains("billing") || s.contains("payment")) return "BALANCE";
        if (s.contains("limit") || s.contains("quota") || s.contains("concurren")) return "USAGE_LIMIT";
        if (s.contains("region")) return "REGION";
        if (s.contains("permission") || s.contains("access") || s.contains("scope")) return "PERMISSION";
        if (s.contains("api key") || s.contains("api_key") || s.contains("authentication")) return "AUTH";
        if (s.contains("transcription")) return "TRANSCRIPTION_CONFIG";
        if (s.contains("language")) return "LANGUAGE";
        if (s.contains("model")) return "MODEL";
        if (s.contains("format") || s.contains("sample rate")) return "FORMAT";
        if (s.contains("unknown_parameter") || s.contains("invalid_request")) return "REQUEST";
        if (s.contains("timeout")) return "TIMEOUT";
        return "PROVIDER";
    }

    String diagnosis(Throwable error) {
        if (diagnostic!=null) return diagnostic;
        for (Throwable cause=error;cause!=null;cause=cause.getCause()) {
            if (cause instanceof WebSocketHandshakeException h) return "HTTP "+h.getResponse().statusCode();
            if (cause instanceof java.net.SocketTimeoutException || cause instanceof TimeoutException) return "TIMEOUT";
            if (cause instanceof javax.net.ssl.SSLException) return "TLS";
            if (cause instanceof java.net.UnknownHostException) return "DNS";
            if (cause instanceof java.net.ConnectException) return "CONNECT";
        }
        return "STREAM";
    }

    void event(String json) throws IOException {
        JsonObject e=JsonParser.parseString(json).getAsJsonObject();
        if (soniox) {
            if (e.has("error_code") || e.has("error")) {
                String number=e.has("error_code") ? e.get("error_code").toString() : "";
                diagnostic=(number.matches("[0-9]{3}") ? number+" " : "")+category(json);
                throw new IOException();
            }
            if (e.has("tokens")) {
                StringBuilder en=new StringBuilder(), ko=new StringBuilder(), draft=new StringBuilder();
                for (JsonElement entry:e.getAsJsonArray("tokens")) {
                    JsonObject token=entry.getAsJsonObject();
                    if (!token.has("is_final")) continue;
                    String text=token.get("text").getAsString();
                    if (text.equals("<end>") || text.equals("<fin>")) continue;
                    boolean translated=token.has("translation_status")
                        && "translation".equals(token.get("translation_status").getAsString());
                    if (!token.get("is_final").getAsBoolean()) {
                        if (topic!=null && translated) draft.append(text);
                        continue;
                    }
                    (translated?ko:en).append(text);
                }
                if (en.length()>0) sink.emit(EN,en.toString());
                if (ko.length()>0) sink.emit(KO,ko.toString());
                if (topic!=null && (!preview.contentEquals(draft) || ko.length()>0)) {
                    preview=draft.toString();
                    sink.emit(PREVIEW,preview);
                }
            }
            if (e.has("finished") && e.get("finished").getAsBoolean()) finished.complete(null);
        } else {
            String type=e.has("type") ? e.get("type").getAsString() : "";
            switch (type) {
                case "session.updated" -> configured.complete(null);
                case "session.input_transcript.delta" -> sink.emit(EN,e.get("delta").getAsString());
                case "session.output_transcript.delta" -> sink.emit(KO,e.get("delta").getAsString());
                case "session.closed" -> finished.complete(null);
                case "error","session.error" -> {
                    diagnostic=category(json);
                    throw new IOException();
                }
                default -> { /* Translated audio is not played or retained. */ }
            }
        }
    }

    @Override public CompletionStage<?> onText(WebSocket socket, CharSequence data, boolean last) {
        try {
            if (message.length()+data.length()>2_000_000) throw new IOException();
            message.append(data);
            if (last) {
                event(message.toString());
                message.setLength(0);
            }
            socket.request(1);
        } catch (Exception ignored) {
            if (diagnostic==null) diagnostic="EVENT";
            fail();
            socket.abort();
        }
        return null;
    }
    private void fail() {
        configured.completeExceptionally(new IOException());
        finished.completeExceptionally(new IOException());
    }
    @Override public void onError(WebSocket socket,Throwable error) { fail(); }
    @Override public CompletionStage<?> onClose(WebSocket socket,int status,String reason) {
        if (diagnostic==null && !finished.isDone()) diagnostic="SOCKET "+status+" "+category(reason);
        fail();
        return null;
    }
    @Override public void close() {
        if (ws!=null) {
            if (finished.isDone() && !finished.isCompletedExceptionally()) {
                try { ws.sendClose(WebSocket.NORMAL_CLOSURE,"").get(1,TimeUnit.SECONDS); }
                catch (Exception ignored) { ws.abort(); }
            } else ws.abort();
        }
    }
}
