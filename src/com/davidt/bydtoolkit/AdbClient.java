package com.davidt.bydtoolkit;

import android.content.Context;
import android.util.Base64;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;

import javax.crypto.Cipher;

/**
 * Minimal client for the head unit's own ADB daemon (127.0.0.1:5555), used only to
 * start the recorder daemon as the shell user. The first connection makes the car show
 * an "Allow USB debugging?" prompt for this app's key.
 */
public final class AdbClient {

    private static final int A_CNXN = 0x4e584e43;
    private static final int A_AUTH = 0x48545541;
    private static final int A_OPEN = 0x4e45504f;
    private static final int A_OKAY = 0x59414b4f;
    private static final int A_CLSE = 0x45534c43;
    private static final int A_WRTE = 0x45545257;
    private static final int VERSION = 0x01000000;
    private static final int MAX_DATA = 256 * 1024;
    private static final int AUTH_TOKEN = 1, AUTH_SIGNATURE = 2, AUTH_RSAPUBLICKEY = 3;

    private static final byte[] SHA1_DIGEST_INFO = {
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14};

    private final Context ctx;

    public AdbClient(Context ctx) {
        this.ctx = ctx.getApplicationContext();
    }

    /** Runs one shell command and returns its output. Waits up to authWaitMs for the user to allow debugging. */
    public String shell(String host, int port, String command, int authWaitMs) throws Exception {
        return shell(host, port, command, authWaitMs, 15_000);
    }

    /** Same, with a longer wait for output, for commands that take time (an app install). */
    public String shell(String host, int port, String command, int authWaitMs, int readTimeoutMs) throws Exception {
        KeyPair kp = loadOrCreateKey();
        Socket s = new Socket();
        s.connect(new InetSocketAddress(host, port), 3000);
        s.setSoTimeout(10_000);
        try {
            DataInputStream in = new DataInputStream(s.getInputStream());
            OutputStream out = s.getOutputStream();
            send(out, A_CNXN, VERSION, MAX_DATA, "host::\0".getBytes("UTF-8"));

            boolean sentSig = false, sentKey = false;
            while (true) {
                Msg m = read(in);
                if (m.cmd == A_CNXN) break;
                if (m.cmd != A_AUTH || m.arg0 != AUTH_TOKEN) throw new IOException("unexpected ADB message " + Integer.toHexString(m.cmd));
                if (!sentSig) {
                    send(out, A_AUTH, AUTH_SIGNATURE, 0, sign(kp.getPrivate(), m.data));
                    sentSig = true;
                } else if (!sentKey) {
                    byte[] pub = (encodePublicKey((RSAPublicKey) kp.getPublic()) + " bydtoolkit@car\0").getBytes("UTF-8");
                    send(out, A_AUTH, AUTH_RSAPUBLICKEY, 0, pub);
                    sentKey = true;
                    s.setSoTimeout(authWaitMs); // user has to tap "Allow" on the screen
                } else {
                    throw new IOException("ADB authorization refused");
                }
            }
            s.setSoTimeout(readTimeoutMs);

            int localId = 1;
            send(out, A_OPEN, localId, 0, ("shell:" + command + "\0").getBytes("UTF-8"));
            ByteArrayOutputStream result = new ByteArrayOutputStream();
            int remoteId = 0;
            while (true) {
                Msg m;
                try {
                    m = read(in);
                } catch (IOException eof) {
                    break;
                }
                if (m.cmd == A_OKAY) {
                    remoteId = m.arg0;
                } else if (m.cmd == A_WRTE) {
                    result.write(m.data);
                    send(out, A_OKAY, localId, m.arg0, new byte[0]);
                } else if (m.cmd == A_CLSE) {
                    send(out, A_CLSE, localId, remoteId, new byte[0]);
                    break;
                }
            }
            return result.toString("UTF-8");
        } finally {
            try { s.close(); } catch (Exception ignored) {}
        }
    }

    private static final class Msg {
        int cmd, arg0, arg1;
        byte[] data;
    }

    private static void send(OutputStream out, int cmd, int arg0, int arg1, byte[] data) throws IOException {
        ByteBuffer b = ByteBuffer.allocate(24 + data.length).order(ByteOrder.LITTLE_ENDIAN);
        int sum = 0;
        for (byte d : data) sum += d & 0xff;
        b.putInt(cmd).putInt(arg0).putInt(arg1).putInt(data.length).putInt(sum).putInt(~cmd);
        b.put(data);
        out.write(b.array());
        out.flush();
    }

    private static Msg read(DataInputStream in) throws IOException {
        byte[] h = new byte[24];
        in.readFully(h);
        ByteBuffer b = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN);
        Msg m = new Msg();
        m.cmd = b.getInt();
        m.arg0 = b.getInt();
        m.arg1 = b.getInt();
        int len = b.getInt();
        if (len < 0 || len > MAX_DATA * 4) throw new IOException("bad ADB length " + len);
        m.data = new byte[len];
        in.readFully(m.data);
        return m;
    }

    private static byte[] sign(PrivateKey key, byte[] token) throws Exception {
        Cipher c = Cipher.getInstance("RSA/ECB/PKCS1Padding");
        c.init(Cipher.ENCRYPT_MODE, key);
        c.update(SHA1_DIGEST_INFO);
        return c.doFinal(token);
    }

    /** Android's adb public key format (mincrypt RSAPublicKey struct, base64). */
    static String encodePublicKey(RSAPublicKey pub) {
        final int words = 64; // 2048-bit
        BigInteger n = pub.getModulus();
        BigInteger r32 = BigInteger.ONE.shiftLeft(32);
        BigInteger n0inv = n.mod(r32).modInverse(r32).negate().mod(r32);
        BigInteger rr = BigInteger.ONE.shiftLeft(2048).pow(2).mod(n);
        ByteBuffer b = ByteBuffer.allocate(4 + 4 + words * 4 * 2 + 4).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(words);
        b.putInt(n0inv.intValue());
        putWords(b, n, words);
        putWords(b, rr, words);
        b.putInt(pub.getPublicExponent().intValue());
        return Base64.encodeToString(b.array(), Base64.NO_WRAP);
    }

    private static void putWords(ByteBuffer b, BigInteger v, int words) {
        BigInteger mask = BigInteger.ONE.shiftLeft(32).subtract(BigInteger.ONE);
        for (int i = 0; i < words; i++) {
            b.putInt(v.shiftRight(32 * i).and(mask).intValue());
        }
    }

    private KeyPair loadOrCreateKey() throws Exception {
        File priv = new File(ctx.getFilesDir(), "adbkey.pk8");
        File pub = new File(ctx.getFilesDir(), "adbkey.x509");
        KeyFactory kf = KeyFactory.getInstance("RSA");
        if (priv.isFile() && pub.isFile()) {
            try {
                return new KeyPair(kf.generatePublic(new X509EncodedKeySpec(readAll(pub))),
                        kf.generatePrivate(new PKCS8EncodedKeySpec(readAll(priv))));
            } catch (Exception ignored) {}
        }
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        KeyPair kp = g.generateKeyPair();
        writeAll(priv, kp.getPrivate().getEncoded());
        writeAll(pub, kp.getPublic().getEncoded());
        return kp;
    }

    private static byte[] readAll(File f) throws IOException {
        FileInputStream in = new FileInputStream(f);
        try {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
            return o.toByteArray();
        } finally {
            in.close();
        }
    }

    private static void writeAll(File f, byte[] data) throws IOException {
        FileOutputStream o = new FileOutputStream(f);
        try { o.write(data); } finally { o.close(); }
    }
}
