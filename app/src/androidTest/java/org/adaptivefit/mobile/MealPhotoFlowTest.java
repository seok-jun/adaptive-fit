package org.adaptivefit.mobile;

import android.app.Activity;
import android.app.AlertDialog;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.EditText;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.InputStream;
import java.io.File;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.crypto.spec.SecretKeySpec;

public final class MealPhotoFlowTest extends Instrumentation {
    private static final String OPEN = "gpt-6.2-sol", ALT = "gpt-6.1-sol", CLAUDE = "claude-fable-5-2";
    private static final String SYNTHETIC = "synthetic-meal-photo-fixture-only";
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 14);
    private static final LocalDate HISTORY_DAY = TODAY.minusDays(15);
    private static final String ROWS = """
            {"rows":[{"name":"현미밥","kind":"food","grams":75,"unsureName":false,"unsureAmount":false,"highImpact":false},
            {"name":"조리유","kind":"oil","grams":8,"unsureName":false,"unsureAmount":true,"highImpact":true}]}
            """;

    private static final String HISTORY_ROWS = """
            {"rows":[
              {"name":"두부부침","kind":"food","grams":75,"unsureName":false,"unsureAmount":false,"highImpact":false},
              {"name":"현미밥","kind":"food","grams":80,"unsureName":false,"unsureAmount":false,"highImpact":false},
              {"name":"고추장","kind":"sauce","grams":8,"unsureName":false,"unsureAmount":false,"highImpact":false},
              {"name":"두부 부침","kind":"food","grams":12,"unsureName":false,"unsureAmount":false,"highImpact":false}
            ]}
            """;

    private Context app;
    private String phase, stage;
    private FakeHttp http;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        phase = args == null ? "" : args.getString("phase", "");
        start();
    }

    @Override public void onStart() {
        app = getTargetContext();
        Bundle output = new Bundle();
        int code = Activity.RESULT_CANCELED;
        CoachHttp.Connector original = CoachHttp.connector;
        try {
            http = new FakeHttp(this::reply);
            CoachHttp.connector = http;
            if ("afterRestart".equals(phase)) {
                stage = "durable device ledger after force-stop";
                try (MealPhotoQuota quota = MealPhotoQuota.open(app, digest(90))) {
                    check(quota.check(TODAY.plusDays(1)) == MealPhotoQuota.Status.DUPLICATE, "global restart duplicate");
                }
                check(http.opened.isEmpty(), "restart sends zero requests");
            } else if ("history".equals(phase)) {
                stage = "V2/V3 local history, immutable target and revisions";
                MealStoreFixture.verifyPhotoHistory(app);
                privateHistoryTransfer();
                stage = "selecting synthetic meal history without additional requests";
                historyReview();
                stage = "existing edit and copy request use the intended history target";
                historyRequestContext();
                stage = "standalone review refresh after history revision changes";
                historyStaleRevision();
                stage = "history read failure and manual exit";
                historyFallback();
            } else if ("historyAfterRestart".equals(phase)) {
                stage = "durable synthetic meal history after force-stop";
                historyAfterRestart();
            } else if ("cameraDenied".equals(phase)) {
                stage = "camera permission denied and manual exit";
                cameraDenied();
            } else {
                stage = "local document permission and pixels";
                images();
                stage = "queued, held and racing local document cancellation";
                cancelDocumentReads();
                stage = "durable HMAC quota";
                quota();
                stage = "fake provider wire and settings races";
                requests();
                stage = "same-image preview classification and denial";
                previews();
                stage = "meal editor save boundary";
                draft();
                stage = "prepare durable device ledger phase";
                try (MealPhotoQuota quota = MealPhotoQuota.open(app, digest(90))) {
                    check(quota.claim(TODAY) == MealPhotoQuota.Status.AVAILABLE, "restart fixture seeded");
                }
            }
            code = Activity.RESULT_OK;
            output.putString("stream", "PASS meal photo " + phase);
        } catch (Throwable failed) {
            output.putString("stream", "FAIL " + stage + "\n" + android.util.Log.getStackTraceString(failed));
        } finally {
            CoachHttp.connector = original;
        }
        finish(code, output);
    }

    private void images() throws Exception {
        Intent picker = MealPhotoGate.photoPicker();
        check(Intent.ACTION_OPEN_DOCUMENT.equals(picker.getAction()) && picker.hasCategory(Intent.CATEGORY_OPENABLE)
                && picker.getBooleanExtra(Intent.EXTRA_LOCAL_ONLY, false) && picker.getFlags() == 0, "local picker only");
        byte[] jpeg = generatedJpeg();
        String media = "com.android.providers.media.documents";
        String pkg = "com.google.android.providers.media.module";
        var local = new MealPhotoGate.DocumentOrigin(media, pkg, true, true, "image:7");
        AtomicInteger opened = new AtomicInteger(), inspected = new AtomicInteger();
        MealPhotoGate.Inspect inspect = signal -> {
            inspected.incrementAndGet();
            return new MealPhotoGate.Metadata("image/jpeg", false, jpeg.length);
        };
        MealPhotoGate.Stream stream = signal -> {
            opened.incrementAndGet();
            return new ByteArrayInputStream(jpeg);
        };
        for (MealPhotoGate.DocumentOrigin remote : List.of(
                new MealPhotoGate.DocumentOrigin("com.google.android.apps.photos.content", pkg, true, true, "image:7"),
                new MealPhotoGate.DocumentOrigin(media, "com.android.remote", true, true, "image:7"),
                new MealPhotoGate.DocumentOrigin(media, pkg, false, true, "image:7"),
                new MealPhotoGate.DocumentOrigin(media, pkg, true, false, "image:7"),
                new MealPhotoGate.DocumentOrigin(media, pkg, true, true, "cloud:7"))) {
            ioFailure(() -> MealPhotoGate.readLocal(remote, new MealPhotoGate.Read(), inspect, stream));
        }
        ioFailure(() -> MealPhotoGate.readLocal(local, new MealPhotoGate.Read(), signal -> new MealPhotoGate.Metadata("image/jpeg", true, jpeg.length), stream));
        ioFailure(() -> MealPhotoGate.readLocal(local, new MealPhotoGate.Read(),
                signal -> new MealPhotoGate.Metadata("image/jpeg", false, MealPhotoImage.MAX_SOURCE + 1L), stream));
        check(opened.get() == 0 && inspected.get() == 0 && http.opened.isEmpty(), "untrusted sources do not open");
        try (MealPhotoImage image = MealPhotoGate.readLocal(local, new MealPhotoGate.Read(), inspect, stream)) {
            check(opened.get() == 1 && inspected.get() == 1, "registered local document opens once");
            // A second URI/ID and an added GPS EXIF IFD on the exact same source JPEG.
            var samePixels = new MealPhotoGate.DocumentOrigin(media, pkg, true, true, "image:8");
            try (MealPhotoImage withExif = MealPhotoGate.readLocal(samePixels, new MealPhotoGate.Read(), inspect,
                    signal -> new ByteArrayInputStream(gps(jpeg)))) {
                check(Arrays.equals(image.fingerprint, withExif.fingerprint), "same pixels share the same identity");
                check(Arrays.equals(image.jpeg, withExif.jpeg) && !hasExif(withExif.jpeg), "only fresh JPEG is sent");
            }
            for (var window : MealPhotoClassifier.windows(image.bitmap.getWidth(), image.bitmap.getHeight())) {
                float[] tensor = MealPhotoClassifier.tensor(image.bitmap, window);
                check(tensor.length == 224 * 224 * 3, "full image and overlapping window tensor");
            }
            check(MealPhotoClassifier.classify(app.getAssets(), image.bitmap, () -> true) != null,
                    "bundled ONNX model and derived vectors run on device");
        }
        check(http.opened.isEmpty(), "no external request for gallery, classifier, or unconfirmed photo");
    }

    private void cancelDocumentReads() throws Exception {
        var source = new MealPhotoGate.DocumentOrigin("com.android.providers.media.documents",
                "com.google.android.providers.media.module", true, true, "image:9");
        var metadata = new MealPhotoGate.Metadata("image/jpeg", false, -1);
        MealPhotoGate.Stream neverOpen = signal -> { throw new AssertionError("opened cancelled document"); };
        int sends = http.opened.size();

        var queued = new MealPhotoGate.Read();
        CountDownLatch schedule = new CountDownLatch(1);
        FutureTask<MealPhotoImage> queuedWorker = work(() -> {
            await(schedule);
            return MealPhotoGate.readLocal(source, queued,
                    signal -> { throw new AssertionError("queried cancelled queued document"); }, neverOpen);
        });
        queued.cancel();
        schedule.countDown();
        denied(queuedWorker);

        var querying = new MealPhotoGate.Read();
        CountDownLatch queried = new CountDownLatch(1), queryCancelled = new CountDownLatch(1);
        FutureTask<MealPhotoImage> queryWorker = work(() -> MealPhotoGate.readLocal(source, querying, signal -> {
            signal.setOnCancelListener(queryCancelled::countDown);
            queried.countDown();
            await(queryCancelled);
            check(signal.isCanceled(), "query receives the selection cancellation");
            return metadata;
        }, neverOpen));
        await(queried);
        querying.cancel();
        denied(queryWorker);

        var opening = new MealPhotoGate.Read();
        CountDownLatch enteredOpen = new CountDownLatch(1), releaseOpen = new CountDownLatch(1);
        AtomicInteger unopenedClose = new AtomicInteger();
        FutureTask<MealPhotoImage> openingWorker = work(() -> MealPhotoGate.readLocal(source, opening,
                signal -> metadata, signal -> {
                    enteredOpen.countDown();
                    await(releaseOpen);
                    check(signal.isCanceled(), "descriptor open receives the same selection cancellation");
                    return new InputStream() {
                        @Override public int read() {
                            throw new AssertionError("read descriptor returned after cancellation");
                        }
                        @Override public void close() { unopenedClose.incrementAndGet(); }
                    };
                }));
        try {
            await(enteredOpen);
            opening.cancel();
        } finally {
            releaseOpen.countDown();
        }
        denied(openingWorker);
        check(unopenedClose.get() == 1, "descriptor acquired after cancellation closes before read");

        var streaming = new MealPhotoGate.Read();
        ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
        CountDownLatch blocked = new CountDownLatch(1);
        AtomicInteger streamCloses = new AtomicInteger();
        // The write end stays open after the partial payload, so only closing the read end frees the worker.
        try (var writer = new ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])) {
            writer.write(new byte[]{1, 2, 3});
            FutureTask<MealPhotoImage> readingWorker = work(() -> MealPhotoGate.readLocal(source, streaming,
                    signal -> metadata, signal -> new FilterInputStream(new ParcelFileDescriptor.AutoCloseInputStream(pipe[0])) {
                        private boolean started;
                        @Override public int read(byte[] bytes, int offset, int length) throws IOException {
                            if (started) blocked.countDown();
                            started = true;
                            return super.read(bytes, offset, length);
                        }
                        @Override public void close() throws IOException {
                            streamCloses.incrementAndGet();
                            super.close();
                        }
                    }));
            await(blocked);
            streaming.cancel();
            denied(readingWorker);
            check(streamCloses.get() == 1, "held Android pipe read aborted and exact stream closed once");
        } finally {
            streaming.cancel();
        }

        // A new selection uses an independent signal and stream.
        try (MealPhotoImage next = MealPhotoGate.readLocal(source, new MealPhotoGate.Read(),
                signal -> metadata, signal -> new ByteArrayInputStream(generatedJpeg()))) {
            check(next.jpeg.length > 0 && http.opened.size() == sends,
                    "replacement local read succeeds without an external request");
        }
    }

    private static byte[] generatedJpeg() { return generatedJpeg(0); }

    private static byte[] generatedJpeg(int variant) {
        Bitmap bitmap = Bitmap.createBitmap(480, 140, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        canvas.drawColor(Color.WHITE);
        Paint paint = new Paint();
        paint.setColor(variant == 0 ? Color.RED : Color.rgb(50 * variant, 23, 81));
        canvas.drawRect(0, 0, 75, 120, paint);
        paint.setColor(Color.GREEN);
        canvas.drawCircle(240, 70, 56, paint);
        paint.setColor(Color.BLUE);
        canvas.drawRect(450, 25, 480, 140, paint);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        bitmap.compress(Bitmap.CompressFormat.JPEG, 94, out);
        bitmap.recycle();
        return out.toByteArray();
    }

    private static byte[] gps(byte[] jpeg) {
        byte[] exif = new byte[]{
                (byte)0xff, (byte)0xe1, 0, 40, 'E', 'x', 'i', 'f', 0, 0,
                'I', 'I', 42, 0, 8, 0, 0, 0, 1, 0,
                0x25, (byte)0x88, 4, 0, 1, 0, 0, 0, 26, 0, 0, 0, 0, 0, 0, 0,
                0, 0, 0, 0, 0, 0};
        return ByteBuffer.allocate(jpeg.length + exif.length).put(jpeg, 0, 2).put(exif)
                .put(jpeg, 2, jpeg.length - 2).array();
    }

    private static boolean hasExif(byte[] jpeg) {
        for (int i = 0; i + 9 < jpeg.length; i++) {
            if ((jpeg[i] & 255) == 255 && (jpeg[i + 1] & 255) == 225 && jpeg[i + 4] == 'E'
                    && jpeg[i + 5] == 'x' && jpeg[i + 6] == 'i' && jpeg[i + 7] == 'f') return true;
        }
        return false;
    }

    private static byte[] digest(int value) {
        return ByteBuffer.allocate(32).putInt(value).array();
    }

    private void quota() throws Exception {
        File path = new File(app.getNoBackupFilesDir(), "meal-photo-fixture-" + UUID.randomUUID());
        MealPhotoQuota.Keys key = exists -> new SecretKeySpec(new byte[32], "HmacSHA256");
        try {
            try (MealPhotoQuota one = MealPhotoQuota.open(path, digest(0), key);
                 MealPhotoQuota two = MealPhotoQuota.open(path, digest(0), key)) {
                CountDownLatch start = new CountDownLatch(1);
                FutureTask<MealPhotoQuota.Status> a = work(() -> { await(start); return one.claim(TODAY); });
                FutureTask<MealPhotoQuota.Status> b = work(() -> { await(start); return two.claim(TODAY); });
                start.countDown();
                var left = get(a);
                var right = get(b);
                check(left != right && (left == MealPhotoQuota.Status.AVAILABLE || right == MealPhotoQuota.Status.AVAILABLE)
                        && (left == MealPhotoQuota.Status.DUPLICATE || right == MealPhotoQuota.Status.DUPLICATE),
                        "one concurrent charge");
            }
            for (int n = 1; n < 10; n++) {
                try (MealPhotoQuota ledger = MealPhotoQuota.open(path, digest(n), key)) {
                    check(ledger.claim(TODAY) == MealPhotoQuota.Status.AVAILABLE, "within daily ten");
                }
            }
            try (MealPhotoQuota ledger = MealPhotoQuota.open(path, digest(10), key)) {
                check(ledger.check(TODAY) == MealPhotoQuota.Status.LIMIT
                        && ledger.claim(TODAY) == MealPhotoQuota.Status.LIMIT, "eleventh prevented");
                check(ledger.claim(TODAY.plusDays(1)) == MealPhotoQuota.Status.AVAILABLE, "new day");
            }
            try (MealPhotoQuota ledger = MealPhotoQuota.open(path, digest(0), key)) {
                check(ledger.claim(TODAY.plusDays(1)) == MealPhotoQuota.Status.DUPLICATE, "global uniqueness after reopen");
            }
            ioFailure(() -> MealPhotoQuota.open(path, digest(55), exists -> {
                check(exists, "ledger and missing key never reset");
                throw new java.security.GeneralSecurityException();
            }));
        } finally {
            android.database.sqlite.SQLiteDatabase.deleteDatabase(path);
        }
    }

    private void requests() throws Exception {
        byte[] image = generatedJpeg();
        Object photo = new Object();
        AtomicInteger charges = new AtomicInteger();
        MealPhotoQuota.Ledger counted = date -> {
            check(TODAY.equals(date), "approval reads date at gate");
            charges.incrementAndGet();
            return MealPhotoQuota.Status.AVAILABLE;
        };
        CoachSettings.save(app, CoachModels.Vendor.OPENAI, OPEN, null, List.of(), false, SYNTHETIC);
        cacheModels();
        var connection = requireConnection();
        var expired = new MealPhotoProvider.Attempt(connection, photo, () -> true, 9, () -> 10, () -> TODAY);
        denied(work(() -> expired.send(photo, image, counted)));
        check(http.opened.isEmpty() && charges.get() == 0, "expired consent sends nothing");
        var wrongPicture = attempt(photo);
        denied(work(() -> wrongPicture.send(new Object(), image, counted)));
        check(http.opened.isEmpty() && charges.get() == 0, "consent bound to photo");
        var stopped = attempt(photo);
        stopped.cancel();
        denied(work(() -> stopped.send(photo, image, counted)));
        check(http.opened.isEmpty() && charges.get() == 0, "cancellation before connection");
        var stale = attempt(photo);
        String generation = connection.chosen().generation;
        switchModel(1);
        switchModel(0);
        check(generation.equals(requireConnection().chosen().generation) && !connection.active(), "model-only ABA");
        denied(work(() -> stale.send(photo, image, counted)));
        check(http.opened.isEmpty() && charges.get() == 0, "ABA before request");

        CountDownLatch admitted = new CountDownLatch(1), release = new CountDownLatch(1);
        http.hold(new FakeHttp.Hold(admitted, release));
        var waiting = attempt(photo);
        FutureTask<?> unsent = work(() -> waiting.send(photo, image, counted));
        try {
            await(admitted);
            waiting.cancel();
        } finally { release.countDown(); }
        denied(unsent);
        check(http.last().sent.size() == 0 && charges.get() == 0, "cancel before approval opens no body");
        http.hold(null);

        for (boolean settings : new boolean[]{false, true}) {
            CountDownLatch claiming = new CountDownLatch(1), finishClaim = new CountDownLatch(1);
            var committing = attempt(photo);
            FutureTask<?> afterApproval = work(() -> committing.send(photo, image, date -> {
                claiming.countDown();
                await(finishClaim);
                return counted.claim(date);
            }));
            try {
                await(claiming);
                if (settings) { switchModel(1); switchModel(0); }
                else committing.cancel();
                check(http.last().disconnected && http.last().sent.size() == 0, "abort exact connection during commit");
            } finally { finishClaim.countDown(); }
            denied(afterApproval);
        }
        check(charges.get() == 2, "approval committing retained both charges");

        var completed = attempt(photo);
        var candidates = get(work(() -> completed.send(photo, image, counted)));
        check(candidates.size() == 2 && candidates.get(0).question() == MealPhotoResult.Question.NONE
                && candidates.get(1).question() == MealPhotoResult.Question.AMOUNT, "typed mixed meal");
        checkHttp(http.last(), image, true);
        switchModel(1);
        switchModel(0);
        check(!completed.publish(() -> { throw new AssertionError("late display"); }), "ABA before UI publication");

        for (boolean read : new boolean[]{false, true}) {
            AtomicReference<Pausable> opened = new AtomicReference<>();
            CountDownLatch blocked = new CountDownLatch(1);
            AtomicInteger opens = new AtomicInteger();
            CoachHttp.connector = url -> {
                Pausable transport = new Pausable(url, read, blocked);
                opened.set(transport);
                opens.incrementAndGet();
                return transport;
            };
            var pending = attempt(photo);
            FutureTask<?> result = work(() -> pending.send(photo, image, counted));
            try {
                await(blocked);
                switchModel(1);
                switchModel(0);
                check(opened.get().closed, "settings replacement disconnected held " + (read ? "reader" : "writer"));
            } finally {
                if (opened.get() != null) opened.get().unblock.countDown();
                CoachHttp.connector = http;
            }
            denied(result);
            check(opens.get() == 1 && (read ? opened.get().body.size() > 0 : opened.get().body.size() == 0),
                    "read/write abort has correct body boundary and no retry");
            check(!pending.publish(() -> { throw new AssertionError("cancelled result displayed"); }), "no stale display");
        }

        http.script(exchange -> FakeHttp.Answer.fail(new SocketTimeoutException("synthetic")));
        AtomicInteger durable = new AtomicInteger();
        MealPhotoQuota.Ledger slot = date -> durable.getAndIncrement() == 0
                ? MealPhotoQuota.Status.AVAILABLE : MealPhotoQuota.Status.DUPLICATE;
        var timed = attempt(photo);
        denied(work(() -> timed.send(photo, image, slot)));
        int requests = http.opened.size();
        http.script(this::reply);
        var repeated = attempt(photo);
        denied(work(() -> repeated.send(photo, image, slot)));
        check(http.opened.size() == requests + 1 && http.last().sent.size() == 0, "timeout retained one photo slot");

        CoachSettings.save(app, CoachModels.Vendor.ANTHROPIC, CLAUDE, null, List.of(), true, SYNTHETIC);
        var claude = attempt(photo);
        check(get(work(() -> claude.send(photo, image, counted))).size() == 2, "Claude thinking and single text");
        checkHttp(http.last(), image, false);
        ioFailure(() -> MealPhotoResult.parse(ROWS.replace("현미밥", "https://fixture.example")));
        ioFailure(() -> MealPhotoResult.parse(ROWS.replace("\"grams\":75", "\"grams\":10001")));
        ioFailure(() -> MealPhotoResult.parse(ROWS.replace("\"grams\":75", "\"grams\":\"75\"")));
        ioFailure(() -> MealPhotoResult.parse(ROWS.replace("\"kind\":\"oil\"", "\"kind\":\"oil\",\"note\":\"free\"")));
        CoachSettings.save(app, CoachModels.Vendor.OPENAI, OPEN + "-preview", null, List.of(), false, SYNTHETIC);
        check(MealPhotoProvider.capture(app) == null, "unverified configured model has no consent");
    }

    private FakeHttp.Answer reply(FakeHttp.Exchange exchange) throws Exception {
        boolean open = CoachHttp.OPENAI.equals(exchange.getURL().getHost());
        return FakeHttp.Answer.ok(open ? openAiReply() : new JSONObject().put("type", "message")
                .put("role", "assistant").put("stop_reason", "end_turn")
                .put("content", new JSONArray().put(new JSONObject().put("type", "thinking").put("thinking", "ignored"))
                        .put(new JSONObject().put("type", "text").put("text", ROWS))).toString());
    }

    private static String openAiReply() { return openAiReply(ROWS); }

    private static String openAiReply(String rows) {
        return "{\"status\":\"completed\",\"output\":[{\"type\":\"reasoning\"},"
                + "{\"type\":\"message\",\"role\":\"assistant\",\"status\":\"completed\","
                + "\"content\":[{\"type\":\"output_text\",\"text\":" + JSONObject.quote(rows) + "}]}]}";
    }

    private void checkHttp(FakeHttp.Exchange request, byte[] jpeg, boolean open) throws Exception {
        var url = request.getURL();
        check(!request.onMain && "https".equals(url.getProtocol()) && "POST".equals(request.getRequestMethod())
                && (open ? "/v1/responses" : "/v1/messages").equals(url.getPath())
                && !request.getInstanceFollowRedirects() && request.fixedLength() == request.sent.size(), "wire boundary");
        JSONObject data = new JSONObject(request.body());
        check((open ? OPEN : CLAUDE).equals(data.getString("model")) && !data.has("tools")
                && !data.has("metadata") && !data.has("thinking"), "exact chosen model and minimal fields");
        JSONArray content = data.getJSONArray(open ? "input" : "messages").getJSONObject(0).getJSONArray("content");
        check(content.length() == 2, "one instruction and one image");
        JSONObject photo = content.getJSONObject(1);
        String encoded = Base64.getEncoder().encodeToString(jpeg);
        if (open) {
            check(!data.getBoolean("store") && data.getInt("max_output_tokens") == 4096
                    && "input_text".equals(content.getJSONObject(0).getString("type"))
                    && "input_image".equals(photo.getString("type"))
                    && ("data:image/jpeg;base64," + encoded).equals(photo.getString("image_url")), "OpenAI single JPEG");
        } else {
            JSONObject source = photo.getJSONObject("source");
            check(data.getInt("max_tokens") == 4096 && "2023-06-01".equals(request.headers.get("anthropic-version"))
                    && "image".equals(photo.getString("type")) && "base64".equals(source.getString("type"))
                    && "image/jpeg".equals(source.getString("media_type")) && encoded.equals(source.getString("data")),
                    "Claude single JPEG");
        }
    }

    private MealPhotoProvider.Connection requireConnection() {
        MealPhotoProvider.Connection connection = MealPhotoProvider.capture(app);
        check(connection != null, "fixture connection is active");
        return connection;
    }

    private MealPhotoProvider.Attempt attempt(Object photo) {
        return new MealPhotoProvider.Attempt(requireConnection(), photo, () -> true,
                Long.MAX_VALUE, () -> 1, () -> TODAY);
    }

    private void cacheModels() throws Exception {
        var key = CoachSettings.savedKeys(app, CoachModels.Vendor.OPENAI).stream().filter(CoachSettings.SavedKey::active)
                .findFirst().orElseThrow();
        var snapshot = new JSONObject(key.snapshot());
        var digest = java.security.MessageDigest.getInstance("SHA-256");
        for (String field : List.of("key", "iv")) {
            byte[] value = android.util.Base64.decode(snapshot.getString(field), android.util.Base64.NO_WRAP);
            digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(value.length).array());
            digest.update(value);
        }
        var seal = android.util.Base64.encodeToString(digest.digest(), android.util.Base64.NO_WRAP);
        var owner = new CoachModelCatalog.Owner(CoachModels.Vendor.OPENAI, key.number(), seal);
        var choices = List.of(new CoachModels.Choice(OPEN, OPEN, List.of(), false),
                new CoachModels.Choice(ALT, ALT, List.of(), false));
        check(CoachModelCatalog.replace(app, owner, choices, () -> true, () -> Set.of(owner)), "model catalog fixture");
    }

    private void switchModel(int index) {
        var option = CoachSettings.readModelSettings(app).options().stream().filter(CoachSettings.ModelOption::active)
                .findFirst().orElseThrow();
        var session = new CoachSettings.ModelSession();
        session.select(option.selection());
        check(CoachSettings.saveModelSettings(app, session, option.selection(), option.catalogRevision(), index, null)
                == CoachSettings.ModelSave.SAVED, "preserved-key model selection");
    }

    private static final class Pausable extends java.net.HttpURLConnection {
        final CountDownLatch unblock = new CountDownLatch(1);
        final ByteArrayOutputStream body = new ByteArrayOutputStream();
        final boolean read;
        final CountDownLatch blocked;
        volatile boolean closed;

        Pausable(java.net.URL url, boolean read, CountDownLatch blocked) {
            super(url);
            this.read = read;
            this.blocked = blocked;
        }

        private void pause() throws IOException {
            blocked.countDown();
            await(unblock);
            if (closed) throw new IOException("closed");
        }

        @Override public java.io.OutputStream getOutputStream() throws IOException {
            if (!read) pause();
            return body;
        }

        @Override public int getResponseCode() { return 200; }

        @Override public java.io.InputStream getInputStream() {
            return new java.io.InputStream() {
                @Override public int read() throws IOException { pause(); return -1; }
            };
        }

        @Override public void connect() {}
        @Override public void disconnect() { closed = true; unblock.countDown(); }
        @Override public boolean usingProxy() { return false; }
    }

    private void previews() throws Exception {
        CoachSettings.save(app, CoachModels.Vendor.OPENAI, OPEN, null, List.of(), false, SYNTHETIC);
        var chosen = requireConnection();
        byte[] jpeg = generatedJpeg();
        int requests = http.opened.size();
        Class<?> prepared = Class.forName(MealPhotoActivity.class.getName() + "$Prepared");
        var build = prepared.getDeclaredConstructor(MealPhotoImage.class, MealPhotoClassifier.Decision.class,
                MealPhotoProvider.Connection.class, MealPhotoQuota.Status.class);
        var accept = MealPhotoActivity.class.getDeclaredMethod("accept", long.class, prepared);
        var selection = MealPhotoActivity.class.getDeclaredField("selection");
        build.setAccessible(true);
        accept.setAccessible(true);
        selection.setAccessible(true);
        for (MealPhotoClassifier.Decision decision : MealPhotoClassifier.Decision.values()) {
            MealPhotoActivity photo = (MealPhotoActivity) startActivitySync(MealPhotoActivity.launch(app, 1, TODAY, 0)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            MealPhotoImage image = MealPhotoImage.document(new ByteArrayInputStream(jpeg), () -> true);
            try {
                acceptFixture(photo, selection, accept,
                        build.newInstance(image, decision, chosen, MealPhotoQuota.Status.AVAILABLE));
                check(visible(photo, R.id.meal_photo_consent) == (decision == MealPhotoClassifier.Decision.FOOD),
                        "only firm food opens consent immediately");
                if (decision == MealPhotoClassifier.Decision.CONFIRM_FOOD
                        || decision == MealPhotoClassifier.Decision.FOOD) {
                    int previousAction = decision == MealPhotoClassifier.Decision.FOOD
                            ? R.id.meal_photo_consent : R.id.meal_photo_confirm_food;
                    AtomicReference<View> stale = new AtomicReference<>();
                    runOnMainSync(() -> stale.set(photo.findViewById(previousAction)));
                    click(photo, R.id.meal_photo_choose_again);
                    MealPhotoImage replacement = MealPhotoImage.document(new ByteArrayInputStream(jpeg), () -> true);
                    acceptFixture(photo, selection, accept, build.newInstance(replacement,
                            MealPhotoClassifier.Decision.CONFIRM_FOOD, chosen, MealPhotoQuota.Status.AVAILABLE));
                    runOnMainSync(() -> stale.get().performClick());
                    check(visible(photo, R.id.meal_photo_preview)
                            && visible(photo, R.id.meal_photo_confirm_food) && !visible(photo, R.id.meal_photo_consent)
                            && http.opened.size() == requests, "detached button cannot confirm or send replacement");
                    click(photo, R.id.meal_photo_confirm_food);
                    check(visible(photo, R.id.meal_photo_consent), "explicit food confirmation opens consent");
                }
                if (decision == MealPhotoClassifier.Decision.LABEL) {
                    check(visible(photo, R.id.meal_photo_label), "label reroutes toward local packaging");
                }
                runOnMainSync(() -> {
                    View queuedConsent = photo.findViewById(R.id.meal_photo_consent);
                    photo.findViewById(R.id.meal_photo_manual).performClick();
                    if (queuedConsent != null) queuedConsent.performClick();
                });
                waitForIdleSync();
                check(http.opened.size() == requests, "manual cancellation before pause prevents a queued send");
            } finally {
                runOnMainSync(photo::finish);
            }
        }
    }

    private void acceptFixture(MealPhotoActivity photo, java.lang.reflect.Field selection,
                               java.lang.reflect.Method accept, Object outcome) {
        runOnMainSync(() -> {
            try { accept.invoke(photo, selection.getLong(photo), outcome); }
            catch (ReflectiveOperationException e) { throw new AssertionError(e); }
        });
    }

    private boolean visible(Activity screen, int id) {
        AtomicReference<Boolean> shown = new AtomicReference<>(false);
        runOnMainSync(() -> {
            View target = screen.findViewById(id);
            shown.set(target != null && target.isShown());
        });
        return shown.get();
    }

    private void historyReview() throws Exception {
        CoachSettings.save(app, CoachModels.Vendor.OPENAI, OPEN, null, List.of(), false, SYNTHETIC);
        http.script(exchange -> FakeHttp.Answer.ok(openAiReply(HISTORY_ROWS)));
        try (MealStore store = new MealStore(app)) {
            long before = store.day(HISTORY_DAY).revision();
            var sauce = new MealLog.Food("스리라차", new BigDecimal("22"), "mL", "MANUAL", MealLog.Nutrients.UNKNOWN,
                    new MealLog.Source(null, null, "SYNTH_HISTORY_129_LOCAL", null, null, null, null, null,
                            "SYNTH_CORRECTION_129_LOCAL"));
            store.create(before, new MealLog.Entry(HISTORY_DAY.minusDays(1), MealLog.Slot.LUNCH, List.of(
                    MealActivity.photoSource(fixtureFood("두부부침", "1.5", "인분", MealLog.Basis.UNSPECIFIED), true),
                    fixtureFood("귀리", "40", "g", MealLog.Basis.DRY), sauce,
                    fixtureFood("합성두유", "125", "mL", MealLog.Basis.UNSPECIFIED))),
                    java.time.ZoneOffset.UTC, java.time.Instant.EPOCH);
            MealActivity editor = (MealActivity) startActivitySync(MealActivity.forDay(app, HISTORY_DAY)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            try {
                MealLog.Day baseline = store.day(HISTORY_DAY);
                click(editor, R.id.meal_add);
                setField(editor, R.id.meal_food_name, 0, "스리라차");
                setField(editor, R.id.meal_food_amount, 0, "9");
                setField(editor, R.id.meal_food_unit, 0, "mL");
                ActivityMonitor monitor = addMonitor(MealPhotoActivity.class.getName(), null, false);
                click(editor, R.id.meal_photo_open);
                MealPhotoActivity photo = (MealPhotoActivity) waitForMonitorWithTimeout(monitor, 8000);
                check(photo != null, "new draft launched photo");
                try {
                    CountDownLatch initialRead = holdHistory();
                    int claims = approvalCount(), requests = http.opened.size();
                    try {
                        sendFixture(photo, 1);
                        check(!visible(photo, R.id.meal_photo_history_meal), "base review shown before history");
                        clickAt(photo, R.id.meal_photo_sauce, 2);
                        choosePhotoItem(photo, 0);
                        check("케첩".equals(fieldText(photo, R.id.meal_photo_review_name, 2)), "high confidence sauce changes");
                        clickAt(photo, R.id.meal_photo_sauce, 2);
                        choosePhotoItem(photo, 2);
                        clickAt(photo, R.id.meal_photo_sauce, 2);
                        choosePhotoItem(photo, 3);
                        setField(photo, R.id.meal_photo_review_name, 2, "직접 소스");
                        clickAt(photo, R.id.meal_photo_review_adjust, 2);
                        setField(photo, R.id.meal_photo_review_amount, 2, "11");
                    } finally {
                        initialRead.countDown();
                    }
                    waitFor(() -> visible(photo, R.id.meal_photo_history_meal), "compatible history loaded");
                    check("직접 소스".equals(fieldText(photo, R.id.meal_photo_review_name, 2))
                            && "11".equals(fieldText(photo, R.id.meal_photo_review_amount, 2)), "late history keeps edits");
                    click(photo, R.id.meal_photo_history_hide);
                    check(!visible(photo, R.id.meal_photo_history_meal), "hide leaves review active");
                    click(photo, R.id.meal_photo_history_show);
                    waitFor(() -> visible(photo, R.id.meal_photo_history_meal), "history viewed again");
                    click(photo, R.id.meal_photo_history_meal);
                    pressPhotoDialog(photo, AlertDialog.BUTTON_NEGATIVE);
                    check("두부부침".equals(fieldText(photo, R.id.meal_photo_review_name, 0))
                            && "직접 소스".equals(fieldText(photo, R.id.meal_photo_review_name, 2)),
                            "declining whole history keeps original and edits");

                    clickAt(photo, R.id.meal_photo_history_choice, 0);
                    choosePhotoItem(photo, 0);
                    check(fieldText(photo, R.id.meal_photo_review_amount, 0).isEmpty(), "split duplicate blocks an individual choice");
                    checkToggle(photo, 3);

                    CountDownLatch pending = holdHistory();
                    try {
                        clickAt(photo, R.id.meal_photo_history_choice, 0);
                        choosePhotoItem(photo, 0);
                        setField(photo, R.id.meal_photo_review_name, 0, "그 사이에 이름 편집");
                    } finally {
                        pending.countDown();
                    }
                    waitFor(() -> screenText(photo, app.getString(R.string.meal_photo_history_changed)),
                            "delayed choice was discarded after same-row change");
                    waitFor(() -> visible(photo, R.id.meal_photo_history_meal), "history refreshed after same-row change");
                    check("그 사이에 이름 편집".equals(fieldText(photo, R.id.meal_photo_review_name, 0)),
                            "an individual choice cannot overwrite a same-row edit");
                    setField(photo, R.id.meal_photo_review_name, 0, "두부부침");
                    clickAt(photo, R.id.meal_photo_history_choice, 0);
                    choosePhotoItem(photo, 0);
                    waitFor(() -> "1.5".equals(fieldText(photo, R.id.meal_photo_review_amount, 0)), "history keeps servings");

                    clickAt(photo, R.id.meal_photo_review_adjust, 0);
                    setField(photo, R.id.meal_photo_review_amount, 1, "49");
                    clickAt(photo, R.id.meal_photo_review_basis, 1);
                    choosePhotoItem(photo, 1);
                    check(fieldText(photo, R.id.meal_photo_review_amount, 1).isEmpty(), "new preparation clears typed grams");
                    clickAt(photo, R.id.meal_photo_history_choice, 1);
                    choosePhotoItem(photo, 0);
                    waitFor(() -> "40".equals(fieldText(photo, R.id.meal_photo_review_amount, 1)),
                            "explicit dry history keeps actual grams");

                    clickText(photo, app.getString(R.string.meal_food_add));
                    choosePhotoItem(photo, 0);
                    setField(photo, R.id.meal_photo_review_name, 4, "직접추가오이");
                    setField(photo, R.id.meal_photo_review_amount, 4, "6");
                    click(photo, R.id.meal_photo_history_meal);
                    pressPhotoDialog(photo, AlertDialog.BUTTON_POSITIVE);
                    waitFor(() -> count(photo, R.id.meal_photo_review_name) == 5
                            && "합성두유".equals(fieldText(photo, R.id.meal_photo_review_name, 3)),
                            "whole choice replaces the photo rows and preserves direct addition");
                    check("직접추가오이".equals(fieldText(photo, R.id.meal_photo_review_name, 4)),
                            "direct addition is kept");
                    String payload = http.last().body();
                    check(http.opened.size() == requests + 1 && approvalCount() == claims + 1
                            && !payload.contains("SYNTH_HISTORY_129_LOCAL") && !payload.contains("SYNTH_CORRECTION_129_LOCAL")
                            && !payload.contains("합성두유"), "approved request sends no history or correction and local work uses zero additional slots");
                    click(photo, R.id.meal_photo_apply);
                    waitFor(() -> count(editor, R.id.meal_food_name) == 5, "only selected draft rows and protected existing row");
                    check("스리라차".equals(field(editor, 0)) && "9".equals(fieldText(editor, R.id.meal_food_amount, 0))
                            && "mL".equals(fieldText(editor, R.id.meal_food_unit, 0))
                            && "인분".equals(fieldText(editor, R.id.meal_food_unit, 1))
                            && "mL".equals(fieldText(editor, R.id.meal_food_unit, 3)), "actual mixed units and protected row");
                    check(store.day(HISTORY_DAY).meals().equals(baseline.meals())
                            && store.day(HISTORY_DAY).revision() == baseline.revision(), "meal data and intake are unchanged before save");
                    click(editor, R.id.meal_save);
                    waitFor(() -> store.day(HISTORY_DAY).meals().size() == baseline.meals().size() + 1,
                            "explicit save publishes the meal");
                    verifyHistorySaved(store);
                } finally {
                    runOnMainSync(photo::finish);
                }
            } finally {
                runOnMainSync(editor::finish);
            }
        } finally {
            http.script(this::reply);
        }
    }

    private void privateHistoryTransfer() {
        var original = new MealPhotoResult.Origin("귀리", new BigDecimal("75"));
        var signed = MealPhotoResult.Row.reviewed("귀리", new BigDecimal("50"), "g",
                MealLog.Basis.UNSPECIFIED, true, original);
        var unchanged = MealPhotoResult.Row.reviewed("귀리", new BigDecimal("75.00"), "g",
                MealLog.Basis.UNSPECIFIED, true, original);
        var actual = MealPhotoHistory.row(fixtureFood("합성두유＋수제", "1.23456", "mL", MealLog.Basis.UNSPECIFIED));
        Intent signedTransfer = MealPhotoActivity.resultIntent(1, List.of(signed, actual));
        check(MealPhotoActivity.rows(signedTransfer).equals(List.of(signed, actual)) && signed.corrected()
                && !unchanged.corrected() && signed.origin().visible().equals(new BigDecimal("75")),
                "private history preserves actual units and compares a user-edited 50 g to the original 75 g");
        check(MealPhotoActivity.rows(MealPhotoActivity.resultIntent(1, List.of(unchanged))).equals(List.of(unchanged)),
                "identical individual history retains photo confirmation");
        List<MealPhotoResult.Row> rows = new ArrayList<>();
        for (int i = 0; i < 20; i++) rows.add(MealPhotoHistory.row(fixtureFood("합성 " + i, "1", "인분", MealLog.Basis.UNSPECIFIED)));
        check(MealPhotoActivity.rows(MealPhotoActivity.resultIntent(1, rows)).equals(rows), "private transfer admits 20");
        rows.add(actual);
        check(MealPhotoActivity.rows(MealPhotoActivity.resultIntent(1, rows)).isEmpty(), "private transfer rejects 21");
    }

    private void historyRequestContext() throws Exception {
        try (MealStore store = new MealStore(app)) {
            long editId = store.day(HISTORY_DAY).meals().get(0).id();
            MealActivity editor = (MealActivity) startActivitySync(MealActivity.forDay(app, HISTORY_DAY)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            try {
                click(editor, R.id.meal_edit);
                assertPhotoTarget(editor, editId);
                click(editor, R.id.meal_cancel);
                click(editor, R.id.meal_recent);
                chooseRecentHistory(editor);
                assertPhotoTarget(editor, 0);
                click(editor, R.id.meal_cancel);
            } finally {
                runOnMainSync(editor::finish);
            }
        }
    }

    private void chooseRecentHistory(MealActivity editor) throws Exception {
        var field = MealActivity.class.getDeclaredField("dialog");
        field.setAccessible(true);
        AtomicReference<AlertDialog> current = new AtomicReference<>();
        waitFor(() -> {
            runOnMainSync(() -> {
                try { current.set((AlertDialog) field.get(editor)); }
                catch (IllegalAccessException error) { throw new AssertionError(error); }
            });
            return current.get() != null && current.get().isShowing();
        }, "recent copy dialog is available");
        runOnMainSync(() -> {
            var list = current.get().getListView();
            var adapter = list.getAdapter();
            list.performItemClick(adapter.getView(0, null, list), 0, adapter.getItemId(0));
        });
        waitForIdleSync();
    }

    private void assertPhotoTarget(MealActivity editor, long excluded) throws Exception {
        ActivityMonitor monitor = addMonitor(MealPhotoActivity.class.getName(), null, false);
        click(editor, R.id.meal_photo_open);
        MealPhotoActivity photo = (MealPhotoActivity) waitForMonitorWithTimeout(monitor, 8000);
        check(photo != null, "editor opens a photo review");
        try {
            var target = MealPhotoActivity.class.getDeclaredField("historyTarget");
            target.setAccessible(true);
            check(new MealPhotoHistory.Target(HISTORY_DAY, excluded).equals(target.get(photo)),
                    "photo launch captures past date and the correct edit or copy identity");
            click(photo, R.id.meal_photo_manual);
            waitFor(() -> visible(editor, R.id.meal_cancel), "manual photo exit returns to same editor");
        } finally {
            runOnMainSync(photo::finish);
        }
    }

    private void historyStaleRevision() throws Exception {
        http.script(exchange -> FakeHttp.Answer.ok(openAiReply(HISTORY_ROWS)));
        MealPhotoActivity photo = (MealPhotoActivity) startActivitySync(MealPhotoActivity
                .launch(app, 1, HISTORY_DAY, 0).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try (MealStore store = new MealStore(app)) {
            sendFixture(photo, 3);
            waitFor(() -> visible(photo, R.id.meal_photo_history_meal), "history before revision changes");
            setField(photo, R.id.meal_photo_review_name, 2, "검토 중 이름 편집");
            click(photo, R.id.meal_photo_history_meal);
            int approvals = approvalCount(), requests = http.opened.size();
            CountDownLatch stale = holdHistory();
            try {
                pressPhotoDialog(photo, AlertDialog.BUTTON_POSITIVE);
                store.markComplete(store.day(HISTORY_DAY).revision(), HISTORY_DAY.minusDays(1));
            } finally {
                stale.countDown();
            }
            long latest = store.day(HISTORY_DAY).revision();
            waitFor(() -> reviewRevision(photo) == latest, "latest database revision triggers refreshed suggestion");
            check("검토 중 이름 편집".equals(fieldText(photo, R.id.meal_photo_review_name, 2)),
                    "stale whole choice kept the current review");
            check(approvalCount() == approvals && http.opened.size() == requests,
                    "revision change and refresh use no additional approval or request");
            click(photo, R.id.meal_photo_manual);
        } finally {
            runOnMainSync(photo::finish);
            http.script(this::reply);
        }
    }

    private void historyFallback() throws Exception {
        File file = app.getDatabasePath(MealStore.DATABASE_NAME);
        MealStoreFixture.exec(file, "PRAGMA user_version=" + (MealStore.VERSION + 1));
        MealPhotoActivity photo = (MealPhotoActivity) startActivitySync(MealPhotoActivity
                .launch(app, 1, HISTORY_DAY, 0).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        int approvals = approvalCount(), requests = http.opened.size();
        try {
            sendFixture(photo, 2);
            waitFor(() -> screenText(photo, app.getString(R.string.meal_photo_history_unavailable)),
                    "history read failure is visible");
            setField(photo, R.id.meal_photo_review_name, 0, "수동 이름");
            check("수동 이름".equals(fieldText(photo, R.id.meal_photo_review_name, 0)), "fallback photo editing");
            click(photo, R.id.meal_photo_manual);
            check(http.opened.size() == requests + 1 && approvalCount() == approvals + 1,
                    "read failure and manual exit use no extra approval");
        } finally {
            runOnMainSync(photo::finish);
            MealStoreFixture.exec(file, "PRAGMA user_version=" + MealStore.VERSION);
        }
        try (MealStore store = new MealStore(app)) {
            verifyHistorySaved(store);
        }
    }

    private void historyAfterRestart() {
        try (MealStore store = new MealStore(app)) {
            verifyHistorySaved(store);
            var history = store.photoHistory(HISTORY_DAY, 0);
            check(!history.meals().isEmpty() && history.meals().get(0).entry().day().equals(HISTORY_DAY),
                    "restarted history uses saved row");
            check(http.opened.isEmpty(), "readback is local");
        }
    }

    private static void verifyHistorySaved(MealStore store) {
        var foods = store.day(HISTORY_DAY).meals().get(0).entry().foods();
        check(foods.size() == 5 && foods.get(1).unit().equals("인분")
                && foods.get(1).source().equals(MealLog.Source.UNKNOWN)
                && foods.get(2).basis() == MealLog.Basis.DRY && foods.get(2).amount().equals(new BigDecimal("40"))
                && foods.get(3).unit().equals("mL") && foods.get(3).amount().equals(new BigDecimal("125"))
                && foods.get(4).name().equals("직접추가오이"), "saved mixed amounts, basis, no earlier nutrition or photo lineage");
    }

    private static MealLog.Food fixtureFood(String name, String amount, String unit, MealLog.Basis basis) {
        return new MealLog.FoodInput(name, amount, unit, null, basis).confirmedFood();
    }

    private void sendFixture(MealPhotoActivity photo, int imageNumber) throws Exception {
        Class<?> prepared = Class.forName(MealPhotoActivity.class.getName() + "$Prepared");
        var build = prepared.getDeclaredConstructor(MealPhotoImage.class, MealPhotoClassifier.Decision.class,
                MealPhotoProvider.Connection.class, MealPhotoQuota.Status.class);
        var accept = MealPhotoActivity.class.getDeclaredMethod("accept", long.class, prepared);
        var selection = MealPhotoActivity.class.getDeclaredField("selection");
        build.setAccessible(true);
        accept.setAccessible(true);
        selection.setAccessible(true);
        MealPhotoImage image = MealPhotoImage.document(new ByteArrayInputStream(generatedJpeg(imageNumber)), () -> true);
        acceptFixture(photo, selection, accept, build.newInstance(image, MealPhotoClassifier.Decision.FOOD,
                requireConnection(), MealPhotoQuota.Status.AVAILABLE));
        click(photo, R.id.meal_photo_consent);
        waitFor(() -> visible(photo, R.id.meal_photo_apply), "fake reply opened review");
    }

    private int approvalCount() {
        File ledger = new File(app.getNoBackupFilesDir(), "meal-photo-quota.sqlite");
        return ledger.exists() ? MealStoreFixture.count(ledger, "SELECT photo FROM claims") : 0;
    }

    private CountDownLatch holdHistory() throws Exception {
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        MealPhotoActivity.HISTORY.execute(() -> {
            entered.countDown();
            await(release);
        });
        await(entered);
        return release;
    }

    private long reviewRevision(MealPhotoActivity photo) {
        AtomicReference<Long> revision = new AtomicReference<>(-1L);
        runOnMainSync(() -> {
            try {
                var review = MealPhotoActivity.class.getDeclaredField("review");
                review.setAccessible(true);
                var field = MealPhotoReview.class.getDeclaredField("historyRevision");
                field.setAccessible(true);
                revision.set(field.getLong(review.get(photo)));
            } catch (ReflectiveOperationException error) {
                throw new AssertionError(error);
            }
        });
        return revision.get();
    }

    private AlertDialog photoDialog(MealPhotoActivity photo) {
        try {
            var review = MealPhotoActivity.class.getDeclaredField("review");
            review.setAccessible(true);
            var dialog = MealPhotoReview.class.getDeclaredField("picker");
            dialog.setAccessible(true);
            AlertDialog current = (AlertDialog) dialog.get(review.get(photo));
            check(current != null && current.isShowing(), "review dialog shown");
            return current;
        } catch (ReflectiveOperationException error) {
            throw new AssertionError(error);
        }
    }

    private void choosePhotoItem(MealPhotoActivity photo, int index) {
        runOnMainSync(() -> {
            var list = photoDialog(photo).getListView();
            var adapter = list.getAdapter();
            list.performItemClick(adapter.getView(index, null, list), index, adapter.getItemId(index));
        });
        waitForIdleSync();
    }

    private void pressPhotoDialog(MealPhotoActivity photo, int button) {
        runOnMainSync(() -> photoDialog(photo).getButton(button).performClick());
        waitForIdleSync();
    }

    private void setField(Activity page, int id, int index, String value) {
        runOnMainSync(() -> fields(page, id).get(index).setText(value));
    }

    private String fieldText(Activity page, int id, int index) {
        AtomicReference<String> value = new AtomicReference<>();
        runOnMainSync(() -> value.set(fields(page, id).get(index).getText().toString()));
        return value.get();
    }

    private void clickAt(Activity page, int id, int index) {
        runOnMainSync(() -> {
            List<View> controls = new ArrayList<>();
            collect(page.getWindow().getDecorView(), id, View.class, controls);
            check(index < controls.size() && controls.get(index).isShown(), "row button " + id + " at " + index);
            controls.get(index).performClick();
        });
        waitForIdleSync();
    }

    private void checkToggle(Activity page, int index) {
        runOnMainSync(() -> {
            List<android.widget.CheckBox> boxes = new ArrayList<>();
            collect(page.getWindow().getDecorView(), View.NO_ID, android.widget.CheckBox.class, boxes);
            boxes.get(index).performClick();
        });
        waitForIdleSync();
    }

    private void clickText(Activity page, String text) {
        runOnMainSync(() -> {
            List<android.widget.Button> buttons = new ArrayList<>();
            collect(page.getWindow().getDecorView(), View.NO_ID, android.widget.Button.class, buttons);
            buttons.stream().filter(button -> button.isShown() && text.contentEquals(button.getText()))
                    .findFirst().orElseThrow().performClick();
        });
        waitForIdleSync();
    }

    private boolean screenText(Activity page, String text) {
        AtomicReference<Boolean> found = new AtomicReference<>();
        runOnMainSync(() -> {
            List<android.widget.TextView> labels = new ArrayList<>();
            collect(page.getWindow().getDecorView(), View.NO_ID, android.widget.TextView.class, labels);
            found.set(labels.stream().anyMatch(label -> label.isShown() && text.contentEquals(label.getText())));
        });
        return found.get();
    }

    private static <T extends View> void collect(View view, int id, Class<T> type, List<T> matches) {
        if ((id == View.NO_ID || id == view.getId()) && type.isInstance(view)) matches.add(type.cast(view));
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) collect(group.getChildAt(i), id, type, matches);
        }
    }

    private void draft() throws Exception {
        LocalDate day = TODAY.minusYears(10);
        MealActivity meal = (MealActivity) startActivitySync(MealActivity.forDay(app, day)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try (MealStore store = new MealStore(app)) {
            int old = store.day(day).meals().size();
            long revision = store.day(day).revision();
            click(meal, R.id.meal_add);
            String egg = "달걀_삶은것";
            String evidence = "R210-003000046-0000";
            var catalog = new MealNutrition(() -> app.getAssets().open(MealNutrition.ASSET));
            var candidate = catalog.lookup(egg).stream().filter(item -> item.id().equals(evidence)).findFirst().orElseThrow();
            var full = candidate.forInput(new MealLog.FoodInput(egg, "75", "g", null));
            check(full != null && full.calories().compareTo(new BigDecimal("108.75")) == 0, "catalog full serving");
            BigDecimal half = MealPhotoResult.eaten(new BigDecimal("75"), 50, 0, "");
            var photo = new MealPhotoResult.Row(egg, half, true, true);
            var unknown = new MealPhotoResult.Row("현미밥", new BigDecimal("40"), true, false);
            var manual = new MealPhotoResult.Row("소스", new BigDecimal("4"), false, false);
            deliver(meal, 1, List.of(photo, unknown, manual));
            waitFor(() -> count(meal, R.id.meal_food_name) == 3 && egg.equals(field(meal, 0)), "photo-only draft");
            chooseNutrition(meal, evidence);
            check(store.day(day).revision() == revision && store.day(day).meals().size() == old, "preview did not change aggregate");
            click(meal, R.id.meal_save);
            waitFor(() -> store.day(day).meals().size() == old + 1, "photo-only saves without blank row removal");
            var entries = store.day(day).meals();
            var foods = entries.get(entries.size() - 1).entry().foods();
            check(foods.size() == 3 && foods.get(0).amount().compareTo(new BigDecimal("37.5")) == 0
                    && foods.get(0).nutrients().calories().compareTo(new BigDecimal("54.375")) == 0
                    && MealNutrition.showsConversion(foods.get(0)) && candidate.sameSource(foods.get(0).source())
                    && MealPhotoResult.CORRECTED.equals(foods.get(0).source().correction())
                    && MealPhotoResult.CONFIRMED.equals(foods.get(1).source().recognition())
                    && foods.get(1).nutrients().equals(MealLog.Nutrients.UNKNOWN)
                    && foods.get(2).source().recognition() == null, "half-portion catalog, unconfirmed and manual records");

            click(meal, R.id.meal_add);
            runOnMainSync(() -> fields(meal, R.id.meal_food_name).get(0).setText("사용자가 작성한 행"));
            deliver(meal, 2, List.of(unknown));
            waitFor(() -> count(meal, R.id.meal_food_name) == 2 && "현미밥".equals(field(meal, 1)), "edited draft");
            check("사용자가 작성한 행".equals(field(meal, 0)), "partially completed existing row survived");
            check(store.day(day).meals().size() == old + 1, "second draft did not change aggregate");
            click(meal, R.id.meal_cancel);
        } finally {
            runOnMainSync(meal::finish);
        }
    }

    private void chooseNutrition(MealActivity meal, String evidence) throws Exception {
        click(meal, R.id.meal_nutrition_lookup);
        var field = MealActivity.class.getDeclaredField("dialog");
        field.setAccessible(true);
        AtomicReference<AlertDialog> choice = new AtomicReference<>();
        waitFor(() -> {
            runOnMainSync(() -> {
                try { choice.set((AlertDialog) field.get(meal)); }
                catch (IllegalAccessException e) { throw new AssertionError(e); }
            });
            return choice.get() != null && choice.get().isShowing();
        }, "photo row nutrition source picker");
        runOnMainSync(() -> {
            var list = choice.get().getListView();
            for (int i = 0; i < list.getCount(); i++) {
                if (list.getItemAtPosition(i).toString().contains(evidence)) {
                    list.performItemClick(list.getAdapter().getView(i, null, list), i, list.getItemIdAtPosition(i));
                    return;
                }
            }
            throw new AssertionError("food evidence missing");
        });
        waitForIdleSync();
    }

    private void deliver(MealActivity meal, long sequence, List<MealPhotoResult.Row> rows) throws Exception {
        ActivityMonitor monitor = addMonitor(MealPhotoActivity.class.getName(),
                new ActivityResult(Activity.RESULT_OK, MealPhotoActivity.resultIntent(sequence, rows)), true);
        try {
            click(meal, R.id.meal_photo_open);
            waitFor(() -> monitor.getHits() == 1, "photo result intercepted once");
        } finally {
            removeMonitor(monitor);
        }
    }

    private void cameraDenied() throws Exception {
        MealPhotoActivity photo = (MealPhotoActivity) startActivitySync(
                MealPhotoActivity.launch(app, 1, TODAY, 0).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try {
            check((photo.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE) != 0,
                    "photo window blocks screenshots");
            click(photo, R.id.meal_photo_camera);
            var ui = getUiAutomation();
            var service = ui.getServiceInfo();
            service.flags |= AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
            ui.setServiceInfo(service);
            waitFor(() -> {
                var root = ui.getRootInActiveWindow();
                if (root == null) return false;
                for (String pkg : List.of("com.android.permissioncontroller", "com.google.android.permissioncontroller")) {
                    var matches = root.findAccessibilityNodeInfosByViewId(pkg + ":id/permission_deny_button");
                    if (!matches.isEmpty()) return matches.get(0).performAction(
                            android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK);
                }
                return false;
            }, "deny camera permission via system prompt");
            waitFor(() -> {
                AtomicReference<Boolean> shown = new AtomicReference<>(false);
                runOnMainSync(() -> shown.set(photo.findViewById(R.id.meal_photo_shutter) == null));
                return shown.get();
            }, "manual recovery visible");
            check(http.opened.isEmpty(), "camera denied sends zero requests");
            click(photo, R.id.meal_photo_manual);
        } finally {
            runOnMainSync(photo::finish);
        }
    }

    private void click(Activity page, int id) throws Exception {
        waitFor(() -> {
            AtomicReference<Boolean> enabled = new AtomicReference<>(false);
            runOnMainSync(() -> {
                View view = page.findViewById(id);
                enabled.set(view != null && view.isEnabled());
            });
            return enabled.get();
        }, "enabled action " + app.getResources().getResourceEntryName(id));
        runOnMainSync(() -> page.findViewById(id).performClick());
        waitForIdleSync();
    }

    private String field(Activity page, int index) {
        AtomicReference<String> value = new AtomicReference<>();
        runOnMainSync(() -> value.set(fields(page, R.id.meal_food_name).get(index).getText().toString()));
        return value.get();
    }

    private int count(Activity page, int id) {
        AtomicInteger value = new AtomicInteger();
        runOnMainSync(() -> value.set(fields(page, id).size()));
        return value.get();
    }

    private static List<EditText> fields(Activity page, int id) {
        List<EditText> matches = new ArrayList<>();
        find(page.getWindow().getDecorView(), id, matches);
        return matches;
    }

    private static void find(View view, int id, List<EditText> matches) {
        if (view.getId() == id && view instanceof EditText text) matches.add(text);
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) find(group.getChildAt(i), id, matches);
        }
    }

    private static void waitFor(java.util.function.BooleanSupplier ready, String message) {
        long limit = SystemClock.uptimeMillis() + 8000;
        do {
            if (ready.getAsBoolean()) return;
            SystemClock.sleep(35);
        } while (SystemClock.uptimeMillis() < limit);
        throw new AssertionError(message);
    }

    private static <T> FutureTask<T> work(java.util.concurrent.Callable<T> operation) {
        FutureTask<T> task = new FutureTask<>(operation);
        new Thread(task, "meal-photo-synthetic").start();
        return task;
    }

    private static <T> T get(FutureTask<T> task) throws Exception { return task.get(12, TimeUnit.SECONDS); }

    private static void denied(FutureTask<?> request) throws Exception {
        try {
            get(request);
            throw new AssertionError("expected rejected request");
        } catch (java.util.concurrent.ExecutionException error) {
            Throwable cause = error.getCause();
            if (!(cause instanceof DailyCoach.Failure || cause instanceof MealPhotoProvider.Denied
                    || cause instanceof IOException)) throw error;
        }
    }

    private static void await(CountDownLatch signal) {
        try {
            check(signal.await(10, TimeUnit.SECONDS), "paused fake exchange timed out");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    private static void ioFailure(java.util.concurrent.Callable<?> operation) throws Exception {
        try {
            operation.call();
            throw new AssertionError("expected invalid local data");
        } catch (IOException expected) {
            // Entry denied before opening a stream or sending.
        }
    }

    private static void check(boolean valid, String message) {
        if (!valid) throw new AssertionError(message);
    }
}
