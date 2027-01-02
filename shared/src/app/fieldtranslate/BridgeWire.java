package app.fieldtranslate;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Only used over the paired ADB tunnel. No provider credentials on this link. */
public final class BridgeWire {
    public static final int PORT=39451, LIVE_LIMIT=270, FIXTURE_LIMIT=30;
    public static final int READY=1, EN=2, KO=3, END=4, FAIL=5, PREVIEW=6;
    private static final SecureRandom random=new SecureRandom();
    public static byte[] nonce() {
        byte[] bytes=new byte[32];
        random.nextBytes(bytes);
        return bytes;
    }
    public static byte[] read(DataInputStream in) throws IOException {
        byte[] bytes=new byte[32];
        in.readFully(bytes);
        return bytes;
    }
    public static byte[] proof(String ticket, String purpose, byte[] client, byte[] server) throws IOException {
        try {
            Mac mac=Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(ticket.getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
            mac.update(purpose.getBytes(StandardCharsets.US_ASCII));
            mac.update(client);
            return mac.doFinal(server);
        } catch (java.security.GeneralSecurityException e) { throw new IOException("Authentication unavailable"); }
    }
    public static void connect(DataInputStream in, DataOutputStream out, String route, String ticket) throws IOException {
        byte[] client=nonce();
        out.writeUTF(route);
        out.write(client);
        out.flush();
        byte[] server=read(in);
        out.write(proof(ticket,"phone:"+route,client,server));
        out.flush();
        if (!MessageDigest.isEqual(read(in),proof(ticket,"pc:"+route,client,server)))
            throw new IOException("Invalid relay");
    }
    public static void verify(DataInputStream in, DataOutputStream out, String route, String ticket) throws IOException {
        byte[] client=read(in), server=nonce();
        out.write(server);
        out.flush();
        if (!MessageDigest.isEqual(read(in),proof(ticket,"phone:"+route,client,server)))
            throw new IOException("Invalid ticket");
        out.write(proof(ticket,"pc:"+route,client,server));
        out.flush();
    }
    private BridgeWire() {}
}
