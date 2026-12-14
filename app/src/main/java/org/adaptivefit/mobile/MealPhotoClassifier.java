package org.adaptivefit.mobile;

import android.content.res.AssetFileDescriptor;
import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;

import java.io.DataInputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.function.BooleanSupplier;

final class MealPhotoClassifier {
    private static final int SIDE = 224;
    private static final int DIMENSION = 512;
    private static final float[] MEAN = {0.48145466f, 0.4578275f, 0.40821073f};
    private static final float[] STD = {0.26862954f, 0.26130258f, 0.27577711f};
    private static final int[] GROUPS = {0, 0, 1, 1, 2, 2, 2, 3, 3, 4};

    enum Decision { FOOD, CONFIRM_FOOD, LABEL, MANUAL }
    record Scores(double food, double label, double privateContent, double unrelated, double blank) {
        boolean valid() {
            return finite(food) && finite(label) && finite(privateContent) && finite(unrelated) && finite(blank);
        }

        private static boolean finite(double value) {
            return Double.isFinite(value) && value >= -1.0001 && value <= 1.0001;
        }

        boolean sensitive() {
            return privateContent >= .26 || (privateContent >= .235 && privateContent >= food - .02);
        }

        boolean labelPositive() {
            return label >= .28 || (label >= .255 && label >= food - .015);
        }
    }

    record Window(int x, int y, int width, int height) {}

    private MealPhotoClassifier() {}

    static List<Window> windows(int width, int height) {
        int longer = Math.max(width, height), shorter = Math.min(width, height);
        if (shorter <= 0 || longer > 4L * shorter) return Collections.emptyList();
        List<Window> windows = new ArrayList<>();
        windows.add(new Window(0, 0, width, height));
        if (4L * longer <= 5L * shorter) return windows;
        int stride = (shorter + 1) / 2;
        int end = longer - shorter;
        for (int offset = 0;; offset = Math.min(end, offset + stride)) {
            windows.add(new Window(width >= height ? offset : 0, height > width ? offset : 0,
                    shorter, shorter));
            if (offset == end) return windows;
        }
    }

    static Decision decide(List<Scores> windows) {
        if (windows.isEmpty()) return Decision.MANUAL;
        for (Scores window : windows) {
            if (window == null || !window.valid() || window.sensitive()) return Decision.MANUAL;
        }
        Scores whole = windows.get(0);
        double competitor = Math.max(Math.max(whole.label(), whole.privateContent()),
                Math.max(whole.unrelated(), whole.blank()));
        if ((whole.blank() >= .26 && whole.blank() - whole.food() >= .02 && whole.blank() >= whole.label())
                || (whole.unrelated() >= .27 && whole.unrelated() - whole.food() >= .03
                        && whole.unrelated() > whole.label())) return Decision.MANUAL;
        for (Scores window : windows) {
            if (window.labelPositive()) return Decision.LABEL;
        }
        if (whole.food() < .25) return Decision.MANUAL;
        return whole.food() - competitor >= .02 ? Decision.FOOD : Decision.CONFIRM_FOOD;
    }

    static Decision classify(AssetManager assets, Bitmap photo, BooleanSupplier current)
            throws IOException, OrtException {
        List<Window> regions = windows(photo.getWidth(), photo.getHeight());
        if (regions.isEmpty() || !current.getAsBoolean()) return Decision.MANUAL;
        float[] text = readText(assets);
        OrtEnvironment env = OrtEnvironment.getEnvironment();
        env.setTelemetry(false);
        List<Scores> scores = new ArrayList<>();
        try (AssetFileDescriptor file = assets.openFd("shape/vision_model_q4.onnx");
             FileInputStream stream = file.createInputStream();
             OrtSession.SessionOptions options = new OrtSession.SessionOptions()) {
            options.setIntraOpNumThreads(2);
            options.setInterOpNumThreads(1);
            ByteBuffer model = stream.getChannel().map(FileChannel.MapMode.READ_ONLY,
                    file.getStartOffset(), file.getDeclaredLength());
            try (OrtSession session = env.createSession(model, options)) {
                for (Window window : regions) {
                    if (!current.getAsBoolean()) return Decision.MANUAL;
                    float[] input = tensor(photo, window);
                    try (OnnxTensor pixels = OnnxTensor.createTensor(env, FloatBuffer.wrap(input),
                                 new long[]{1, 3, SIDE, SIDE});
                         OrtSession.Result output = session.run(Collections.singletonMap("pixel_values", pixels))) {
                        if (!output.get("image_embeds").isPresent()) throw new IOException();
                        float[][] vectors = (float[][]) output.get("image_embeds").get().getValue();
                        if (vectors.length != 1 || vectors[0].length != DIMENSION) throw new IOException();
                        Scores score = score(vectors[0], text);
                        Arrays.fill(vectors[0], 0);
                        if (!score.valid()) throw new IOException();
                        scores.add(score);
                    } finally {
                        Arrays.fill(input, 0);
                    }
                }
            }
        }
        return current.getAsBoolean() ? decide(scores) : Decision.MANUAL;
    }

    static float[] tensor(Bitmap source, Window window) {
        int width = window.width(), height = window.height();
        float scale = (float) SIDE / Math.max(width, height);
        int w = Math.round(width * scale), h = Math.round(height * scale);
        int left = (SIDE - w) / 2, top = (SIDE - h) / 2;
        Bitmap image = Bitmap.createBitmap(SIDE, SIDE, Bitmap.Config.ARGB_8888);
        int[] rgb = new int[SIDE * SIDE];
        try {
            Canvas canvas = new Canvas(image);
            canvas.drawColor(0xff7b7468);
            canvas.drawBitmap(source, new Rect(window.x(), window.y(), window.x() + width, window.y() + height),
                    new Rect(left, top, left + w, top + h), new Paint(Paint.FILTER_BITMAP_FLAG));
            image.getPixels(rgb, 0, SIDE, 0, 0, SIDE, SIDE);
        } finally {
            image.recycle();
        }
        float[] input = new float[3 * rgb.length];
        for (int channel = 0; channel < 3; channel++) {
            int shift = (2 - channel) * 8;
            for (int i = 0; i < rgb.length; i++) {
                input[channel * rgb.length + i] = (((rgb[i] >> shift) & 255) / 255f - MEAN[channel]) / STD[channel];
            }
        }
        Arrays.fill(rgb, 0);
        return input;
    }

    private static float[] readText(AssetManager assets) throws IOException {
        byte[] bytes = new byte[GROUPS.length * DIMENSION * Float.BYTES];
        try (DataInputStream stream = new DataInputStream(assets.open("meal-photo/text-embeddings.bin"))) {
            stream.readFully(bytes);
            if (stream.read() != -1) throw new IOException();
        }
        float[] text = new float[GROUPS.length * DIMENSION];
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(text);
        return text;
    }

    private static Scores score(float[] image, float[] text) {
        double norm = 0;
        for (float v : image) norm += (double) v * v;
        norm = Math.sqrt(norm);
        double[] best = new double[5];
        Arrays.fill(best, Double.NEGATIVE_INFINITY);
        for (int row = 0; row < GROUPS.length; row++) {
            double dot = 0;
            for (int i = 0; i < DIMENSION; i++) dot += (double) image[i] * text[row * DIMENSION + i];
            int group = GROUPS[row];
            best[group] = Math.max(best[group], dot / norm);
        }
        return new Scores(best[0], best[1], best[2], best[3], best[4]);
    }
}
