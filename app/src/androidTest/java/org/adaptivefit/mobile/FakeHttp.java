package org.adaptivefit.mobile;

import android.os.Looper;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.ProtocolException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** An injected connection that records what production code configured and sent. No sockets. */
final class FakeHttp implements CoachHttp.Connector {
    /** May throw fixture JSON or check failures; only an IOException models the network. */
    interface Script {
        Answer answer(Exchange exchange) throws Exception;
    }

    /**
     * Blocks production code in setRequestMethod: after the exchange is opened, before anything is written.
     * It ignores interrupts like a transport step that does not notice them, so only the send check stops the body.
     */
    record Hold(CountDownLatch entered, CountDownLatch release, CountDownLatch interruptObserved) {
        Hold(CountDownLatch entered, CountDownLatch release) {
            this(entered, release, null);
        }

        void await() {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
            entered.countDown();
            boolean interrupted = false;
            try {
                long remaining;
                while ((remaining = deadline - System.nanoTime()) > 0) {
                    try {
                        if (release.await(remaining, TimeUnit.NANOSECONDS)) return;
                        break;
                    } catch (InterruptedException ignored) {
                        interrupted = true;
                        if (interruptObserved != null) interruptObserved.countDown();
                    }
                }
                throw new AssertionError("fixture release timed out");
            } finally {
                if (interrupted) Thread.currentThread().interrupt();
            }
        }
    }

    record Answer(int status, String body, IOException failure) {
        static Answer ok(String body) { return new Answer(200, body, null); }
        static Answer status(int status, String body) { return new Answer(status, body, null); }
        static Answer fail(IOException failure) { return new Answer(0, null, failure); }
    }

    /** One opened connection. Header values are kept for assertions and only printed redacted. */
    static final class Exchange extends HttpURLConnection {
        final Map<String, String> headers = new LinkedHashMap<>();
        final ByteArrayOutputStream sent = new ByteArrayOutputStream();
        final boolean onMain = Looper.myLooper() == Looper.getMainLooper();
        final Thread thread = Thread.currentThread();
        private final Script script;
        private final Hold hold;
        private Answer answer;
        int connectTimeoutSet, readTimeoutSet;
        volatile boolean disconnected;

        Exchange(URL url, Script script, Hold hold) {
            super(url);
            this.script = script;
            this.hold = hold;
        }

        @Override public void setRequestMethod(String method) throws ProtocolException {
            if (hold != null) hold.await();
            super.setRequestMethod(method);
        }

        @Override public void setRequestProperty(String key, String value) {
            super.setRequestProperty(key, value);
            headers.put(key, value);
        }
        @Override public void addRequestProperty(String key, String value) {
            throw new AssertionError("production code must not append headers");
        }
        @Override public void setConnectTimeout(int timeout) { connectTimeoutSet = timeout; super.setConnectTimeout(timeout); }
        @Override public void setReadTimeout(int timeout) { readTimeoutSet = timeout; super.setReadTimeout(timeout); }
        @Override public void connect() {}
        @Override public void disconnect() { disconnected = true; }
        @Override public boolean usingProxy() { return false; }

        long fixedLength() {
            return fixedContentLengthLong != -1 ? fixedContentLengthLong : fixedContentLength;
        }

        String body() {
            return new String(sent.toByteArray(), StandardCharsets.UTF_8);
        }

        @Override public OutputStream getOutputStream() {
            if (!getDoOutput()) throw new AssertionError("body without doOutput");
            return sent;
        }

        private Answer answer() throws IOException {
            if (answer == null) {
                try {
                    answer = script.answer(this);
                } catch (IOException network) {
                    throw network;
                } catch (Exception fixture) {
                    // A broken fixture is a test failure, never a provider error the code under test may absorb.
                    throw new AssertionError("fixture script failed", fixture);
                }
            }
            if (answer.failure() != null) throw answer.failure();
            return answer;
        }

        @Override public int getResponseCode() throws IOException {
            return answer().status();
        }

        @Override public InputStream getInputStream() throws IOException {
            Answer reply = answer();
            if (reply.status() < 200 || reply.status() >= 300) throw new IOException("error status");
            return new ByteArrayInputStream(reply.body().getBytes(StandardCharsets.UTF_8));
        }

        @Override public InputStream getErrorStream() {
            return answer == null || answer.body() == null ? null
                    : new ByteArrayInputStream(answer.body().getBytes(StandardCharsets.UTF_8));
        }

        /** Header map with secrets replaced, safe to include in a failure message. */
        String redacted() {
            Map<String, String> safe = new LinkedHashMap<>(headers);
            safe.replaceAll((name, value) -> name.equalsIgnoreCase("authorization")
                    || name.equalsIgnoreCase("x-api-key") ? "<redacted:" + value.length() + ">" : value);
            return getRequestMethod() + " " + url + " " + safe;
        }
    }

    final List<Exchange> opened = Collections.synchronizedList(new ArrayList<>());
    private volatile Script script;
    private volatile Hold hold;

    FakeHttp(Script script) {
        this.script = script;
    }

    void script(Script next) {
        script = next;
    }

    /** Exchanges opened from now on wait in the hold; null stops holding. */
    void hold(Hold next) {
        hold = next;
    }

    @Override public HttpURLConnection open(URL url) {
        Exchange exchange = new Exchange(url, script, hold);
        opened.add(exchange);
        return exchange;
    }

    Exchange last() {
        synchronized (opened) {
            if (opened.isEmpty()) throw new AssertionError("no connection opened");
            return opened.get(opened.size() - 1);
        }
    }

    /** Holds a reply until released, to model a slow provider. */
    static Script held(CountDownLatch entered, CountDownLatch release, Script then) {
        return exchange -> {
            entered.countDown();
            try {
                if (!release.await(20, TimeUnit.SECONDS)) throw new IOException("fixture release timed out");
            } catch (InterruptedException interrupted) {
                throw new java.io.InterruptedIOException("cancelled");
            }
            return then.answer(exchange);
        };
    }
}
