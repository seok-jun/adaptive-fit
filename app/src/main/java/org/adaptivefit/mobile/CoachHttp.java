package org.adaptivefit.mobile;

import android.os.Looper;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.URLConnection;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import javax.net.ssl.HttpsURLConnection;

/** One HTTPS exchange per call: fixed hosts, no redirects, no body replay, bounded reads. */
final class CoachHttp {
    interface Connector {
        HttpURLConnection open(URL url) throws IOException;
    }

    /** Decides, right before the first byte, whether this thread's exchange may still be sent. */
    interface Gate {
        boolean admit(HttpURLConnection connection);

        // The photo feature also checks cancellation and active-object identity during the exchange.
        default boolean live() { return true; }
    }

    record Reply(int status, String body) {}

    static final String OPENAI = "api.openai.com", ANTHROPIC = "api.anthropic.com";
    private static final List<String> HOSTS = Arrays.asList(OPENAI, ANTHROPIC);
    private static final int ERROR_BYTES = 16 * 1024;
    static final int CONNECT_MS = 15_000, READ_MS = 75_000;
    // Tests inject a recording connection. Production opens TLS connections to the fixed hosts only.
    static final Connector HTTPS = CoachHttp::https;
    static volatile Connector connector = HTTPS;
    private static final Map<Thread, HttpURLConnection> open = new ConcurrentHashMap<>();
    // Set by CoachLink.send for a coaching call. Model lists carry only the key and are not gated.
    static final ThreadLocal<Gate> gate = new ThreadLocal<>();

    private CoachHttp() {}

    static HttpURLConnection https(URL url) throws IOException {
        if (!"https".equals(url.getProtocol()) || url.getPort() != -1 || !HOSTS.contains(url.getHost())
                || url.getUserInfo() != null) {
            throw new IOException("Blocked destination");
        }
        URLConnection connection = url.openConnection();
        if (!(connection instanceof HttpsURLConnection https)) throw new IOException("TLS required");
        return https;
    }

    static Reply exchange(String url, String method, Map<String, String> headers, byte[] body, int maxBytes)
            throws DailyCoach.Failure {
        if (Looper.myLooper() == Looper.getMainLooper()) throw new IllegalStateException("Network on main thread");
        Thread self = Thread.currentThread();
        HttpURLConnection connection = null;
        try {
            connection = connector.open(new URL(url));
            open.put(self, connection);
            if (self.isInterrupted()) throw new DailyCoach.Failure(DailyCoach.Failure.Kind.CHANGED);
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setAllowUserInteraction(false);
            connection.setConnectTimeout(CONNECT_MS);
            connection.setReadTimeout(READ_MS);
            connection.setRequestMethod(method);
            for (Map.Entry<String, String> header : headers.entrySet()) {
                connection.setRequestProperty(header.getKey(), header.getValue());
            }
            // The transport handoff: nothing has been written yet and everything after this writes.
            Gate admission = gate.get();
            if (admission != null && !admission.admit(connection)) {
                throw new DailyCoach.Failure(DailyCoach.Failure.Kind.CHANGED);
            }
            if (body != null) {
                connection.setDoOutput(true);
                // A fixed-length streamed body cannot be replayed by the transport after a failure.
                connection.setFixedLengthStreamingMode(body.length);
                checkLive(admission);
                try (OutputStream out = connection.getOutputStream()) {
                    checkLive(admission);
                    out.write(body);
                }
            }
            checkLive(admission);
            int status = connection.getResponseCode();
            checkLive(admission);
            boolean success = status >= 200 && status < 300;
            InputStream stream = success ? connection.getInputStream() : connection.getErrorStream();
            String text = stream == null ? "" : read(stream, success ? maxBytes : ERROR_BYTES, success, admission);
            return new Reply(status, text);
        } catch (SocketTimeoutException timeout) {
            throw new DailyCoach.Failure(DailyCoach.Failure.Kind.TIMEOUT);
        } catch (InterruptedIOException interrupted) {
            throw new DailyCoach.Failure(DailyCoach.Failure.Kind.CHANGED);
        } catch (IOException | IllegalArgumentException offline) {
            // No exception detail is kept: it can contain hosts, headers or partial bodies.
            throw new DailyCoach.Failure(self.isInterrupted()
                    ? DailyCoach.Failure.Kind.CHANGED : DailyCoach.Failure.Kind.OFFLINE);
        } finally {
            if (connection != null) {
                open.remove(self, connection);
                connection.disconnect();
            }
        }
    }

    /** Closes an exchange owned by a cancelled worker. Bytes already sent cannot be recalled. */
    static void abort(Thread worker) {
        if (worker == null) return;
        HttpURLConnection connection = open.remove(worker);
        if (connection != null) connection.disconnect();
    }

    private static void checkLive(Gate admission) throws DailyCoach.Failure {
        if (admission != null && !admission.live()) {
            throw new DailyCoach.Failure(DailyCoach.Failure.Kind.CHANGED);
        }
    }

    private static String read(InputStream stream, int limit, boolean strict, Gate admission)
            throws IOException, DailyCoach.Failure {
        try (InputStream in = stream) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int n;
            checkLive(admission);
            while ((n = in.read(buffer)) != -1) {
                checkLive(admission);
                if (out.size() + n > limit) {
                    if (strict) throw new DailyCoach.Failure(DailyCoach.Failure.Kind.INVALID);
                    out.write(buffer, 0, limit - out.size());
                    break;
                }
                out.write(buffer, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }
}
