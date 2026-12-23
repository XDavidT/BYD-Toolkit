package com.davidt.bydtoolkit;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Uploads a clip to a private Cloudflare R2 bucket through its S3 API (AWS Signature V4) and
 * returns a presigned download link that expires after the chosen time (at most 7 days).
 */
public final class R2Client {

    public interface Progress { void onProgress(long sent, long total); }

    private final String host;      // e.g. <account>.r2.cloudflarestorage.com
    private final String bucket;
    private final String keyId, secret;
    private final String region;

    public R2Client(String accountId, String bucket, String keyId, String secret) {
        this(accountId.trim() + ".r2.cloudflarestorage.com", bucket, keyId, secret, "auto");
    }

    R2Client(String host, String bucket, String keyId, String secret, String region) {
        this.host = host;
        this.bucket = bucket.trim();
        this.keyId = keyId.trim();
        this.secret = secret.trim();
        this.region = region;
    }

    /** PUT the file as objectKey. Throws with the server's message on failure. */
    public void upload(File f, String objectKey, Progress progress) throws Exception {
        upload(f, objectKey, "video/mp4", progress);
    }

    public void upload(File f, String objectKey, String contentType, Progress progress) throws Exception {
        Date now = new Date();
        String amzDate = fmt("yyyyMMdd'T'HHmmss'Z'", now);
        String day = amzDate.substring(0, 8);
        String path = objectPath(objectKey);
        String payloadHash = "UNSIGNED-PAYLOAD";
        String signedHeaders = "content-type;host;x-amz-content-sha256;x-amz-date";
        String canonicalHeaders = "content-type:" + contentType + "\n" + "host:" + host + "\n"
                + "x-amz-content-sha256:" + payloadHash + "\n" + "x-amz-date:" + amzDate + "\n";
        String canonicalRequest = "PUT\n" + path + "\n\n" + canonicalHeaders + "\n" + signedHeaders + "\n" + payloadHash;
        String scope = day + "/" + region + "/s3/aws4_request";
        String signature = sign(day, "AWS4-HMAC-SHA256\n" + amzDate + "\n" + scope + "\n" + hex(sha256(canonicalRequest.getBytes("UTF-8"))));
        String auth = "AWS4-HMAC-SHA256 Credential=" + keyId + "/" + scope
                + ", SignedHeaders=" + signedHeaders + ", Signature=" + signature;

        HttpURLConnection c = (HttpURLConnection) new URL("https://" + host + path).openConnection();
        c.setRequestMethod("PUT");
        c.setDoOutput(true);
        c.setConnectTimeout(20_000);
        c.setReadTimeout(120_000);
        long total = f.length();
        c.setFixedLengthStreamingMode(total);
        c.setRequestProperty("Content-Type", contentType);
        c.setRequestProperty("x-amz-content-sha256", payloadHash);
        c.setRequestProperty("x-amz-date", amzDate);
        c.setRequestProperty("Authorization", auth);
        InputStream in = new FileInputStream(f);
        try {
            OutputStream out = c.getOutputStream();
            byte[] buf = new byte[1 << 16];
            long sent = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                sent += n;
                if (progress != null) progress.onProgress(sent, total);
            }
            out.close();
        } finally {
            in.close();
        }
        int code = c.getResponseCode();
        if (code / 100 != 2) {
            String body = "";
            try {
                InputStream es = c.getErrorStream();
                if (es != null) {
                    byte[] b = new byte[2048];
                    int len = es.read(b);
                    if (len > 0) body = new String(b, 0, len, "UTF-8");
                }
            } catch (Exception ignored) {}
            throw new Exception("HTTP " + code + " " + shortError(body));
        }
    }

    /** Presigned GET link for objectKey, valid for the given seconds (max 604800). */
    public String presignGet(String objectKey, int seconds) throws Exception {
        return presignGet(objectKey, seconds, new Date());
    }

    String presignGet(String objectKey, int seconds, Date now) throws Exception {
        seconds = Math.max(60, Math.min(604800, seconds));
        String amzDate = fmt("yyyyMMdd'T'HHmmss'Z'", now);
        String day = amzDate.substring(0, 8);
        String path = objectPath(objectKey);
        String scope = day + "/" + region + "/s3/aws4_request";
        String query = "X-Amz-Algorithm=AWS4-HMAC-SHA256"
                + "&X-Amz-Credential=" + uriEncode(keyId + "/" + scope, true)
                + "&X-Amz-Date=" + amzDate
                + "&X-Amz-Expires=" + seconds
                + "&X-Amz-SignedHeaders=host";
        String canonicalRequest = "GET\n" + path + "\n" + query + "\n" + "host:" + host + "\n\nhost\nUNSIGNED-PAYLOAD";
        String signature = sign(day, "AWS4-HMAC-SHA256\n" + amzDate + "\n" + scope + "\n" + hex(sha256(canonicalRequest.getBytes("UTF-8"))));
        return "https://" + host + path + "?" + query + "&X-Amz-Signature=" + signature;
    }

    private String objectPath(String objectKey) throws Exception {
        String k = uriEncode(objectKey, false);
        return bucket.isEmpty() ? "/" + k : "/" + uriEncode(bucket, false) + "/" + k;
    }

    private String sign(String day, String stringToSign) throws Exception {
        byte[] k = hmac(("AWS4" + secret).getBytes("UTF-8"), day);
        k = hmac(k, region);
        k = hmac(k, "s3");
        k = hmac(k, "aws4_request");
        return hex(hmac(k, stringToSign));
    }

    private static byte[] hmac(byte[] key, String data) throws Exception {
        Mac m = Mac.getInstance("HmacSHA256");
        m.init(new SecretKeySpec(key, "HmacSHA256"));
        return m.doFinal(data.getBytes("UTF-8"));
    }

    private static byte[] sha256(byte[] b) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(b);
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02x", x & 0xff));
        return sb.toString();
    }

    private static String fmt(String pattern, Date d) {
        SimpleDateFormat f = new SimpleDateFormat(pattern, Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.format(d);
    }

    /** RFC 3986 encoding as SigV4 wants it; '/' kept in paths unless encodeSlash. */
    static String uriEncode(String s, boolean encodeSlash) throws Exception {
        StringBuilder sb = new StringBuilder();
        for (byte b : s.getBytes("UTF-8")) {
            char ch = (char) (b & 0xff);
            if ((ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9')
                    || ch == '_' || ch == '-' || ch == '~' || ch == '.') {
                sb.append(ch);
            } else if (ch == '/' && !encodeSlash) {
                sb.append(ch);
            } else {
                sb.append(String.format("%%%02X", b & 0xff));
            }
        }
        return sb.toString();
    }

    private static String shortError(String xml) {
        int a = xml.indexOf("<Code>"), b = xml.indexOf("</Code>");
        if (a >= 0 && b > a) return xml.substring(a + 6, b);
        return xml.length() > 120 ? xml.substring(0, 120) : xml;
    }
}
