package org.adaptivefit.mobile;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorSpace;
import android.graphics.ImageFormat;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.YuvImage;
import android.media.ExifInterface;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.function.BooleanSupplier;

final class MealPhotoImage implements AutoCloseable {
    static final int MAX_JPEG = 1_572_864;
    static final int MAX_SOURCE = 24 * 1024 * 1024;
    private static final int MAX_DIMENSION = 12_000;
    private static final long MAX_PIXELS = 48_000_000L;
    private static final int LONG_SIDE = 1280;

    final Bitmap bitmap;
    final byte[] jpeg;
    final byte[] fingerprint;

    private MealPhotoImage(Bitmap bitmap, byte[] jpeg, byte[] fingerprint) {
        this.bitmap = bitmap;
        this.jpeg = jpeg;
        this.fingerprint = fingerprint;
    }

    static MealPhotoImage document(InputStream stream, BooleanSupplier current) throws IOException {
        try (Buffer raw = new Buffer()) {
            byte[] chunk = new byte[16_384];
            try {
                while (current.getAsBoolean()) {
                    int count = stream.read(chunk);
                    if (!current.getAsBoolean()) break;
                    if (count == -1) return decode(raw, null);
                    if (count > MAX_SOURCE - raw.size()) throw new IOException();
                    raw.write(chunk, 0, count);
                }
                throw new InterruptedIOException();
            } finally {
                Arrays.fill(chunk, (byte) 0);
            }
        }
    }

    static MealPhotoImage camera(byte[] nv21, int width, int height, int rotation) throws IOException {
        if (!dimensions(width, height) || (width & 1) != 0 || (height & 1) != 0
                || nv21.length < (long) width * height * 3 / 2) throw new IOException();
        try (Buffer raw = new Buffer()) {
            YuvImage frame = new YuvImage(nv21, ImageFormat.NV21, width, height, null);
            if (!frame.compressToJpeg(new Rect(0, 0, width, height), 96, raw)) throw new IOException();
            Matrix orientation = new Matrix();
            orientation.setRotate(rotation);
            return decode(raw, orientation);
        }
    }

    private static MealPhotoImage decode(Buffer raw, Matrix cameraOrientation) throws IOException {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        raw.decode(bounds);
        int w = bounds.outWidth, h = bounds.outHeight;
        if (!dimensions(w, h)) throw new IOException();
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB);
        options.inPreferredConfig = Bitmap.Config.ARGB_8888;
        options.inSampleSize = 1;
        while (Math.max(w, h) / options.inSampleSize >= 2 * LONG_SIDE) options.inSampleSize *= 2;
        Matrix orientation = cameraOrientation;
        if (orientation == null) {
            int exif = new ExifInterface(raw.input()).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
            orientation = orientation(exif);
        }

        Bitmap source = raw.decode(options);
        if (source == null) throw new IOException();
        Bitmap upright = null, canonical = null;
        try {
            upright = Bitmap.createBitmap(source, 0, 0, source.getWidth(), source.getHeight(),
                    orientation, true);
            float scale = Math.min(1f, LONG_SIDE / (float) Math.max(upright.getWidth(), upright.getHeight()));
            int width = Math.max(1, Math.round(upright.getWidth() * scale));
            int height = Math.max(1, Math.round(upright.getHeight() * scale));
            canonical = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888, false,
                    ColorSpace.get(ColorSpace.Named.SRGB));
            Canvas canvas = new Canvas(canonical);
            canvas.drawColor(Color.WHITE);
            canvas.drawBitmap(upright, null, new Rect(0, 0, width, height),
                    new Paint(Paint.FILTER_BITMAP_FLAG));

            byte[] digest = fingerprint(canonical);
            try (Buffer output = new Buffer()) {
                for (int quality : new int[]{92, 80, 65, 45}) {
                    output.reset();
                    if (!canonical.compress(Bitmap.CompressFormat.JPEG, quality, output)) throw new IOException();
                    if (output.size() <= MAX_JPEG) {
                        MealPhotoImage result = new MealPhotoImage(canonical, output.toByteArray(), digest);
                        canonical = null;
                        return result;
                    }
                }
            }
            throw new IOException();
        } finally {
            if (canonical != null) canonical.recycle();
            if (upright != null && upright != source) upright.recycle();
            source.recycle();
        }
    }

    private static boolean dimensions(int w, int h) {
        return w >= 16 && h >= 16 && w <= MAX_DIMENSION && h <= MAX_DIMENSION
                && (long) w * h <= MAX_PIXELS && Math.max(w, h) <= 4L * Math.min(w, h);
    }

    private static Matrix orientation(int exif) {
        Matrix matrix = new Matrix();
        switch (exif) {
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL: matrix.setScale(-1, 1); break;
            case ExifInterface.ORIENTATION_ROTATE_180: matrix.setRotate(180); break;
            case ExifInterface.ORIENTATION_FLIP_VERTICAL: matrix.setScale(1, -1); break;
            case ExifInterface.ORIENTATION_TRANSPOSE: matrix.setRotate(90); matrix.postScale(-1, 1); break;
            case ExifInterface.ORIENTATION_ROTATE_90: matrix.setRotate(90); break;
            case ExifInterface.ORIENTATION_TRANSVERSE: matrix.setRotate(270); matrix.postScale(-1, 1); break;
            case ExifInterface.ORIENTATION_ROTATE_270: matrix.setRotate(270); break;
            default: break;
        }
        return matrix;
    }

    private static byte[] fingerprint(Bitmap bitmap) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
        int w = bitmap.getWidth(), h = bitmap.getHeight();
        digest.update(ByteBuffer.allocate(8).putInt(w).putInt(h).array());
        int[] row = new int[w];
        byte[] rgb = new byte[w * 3];
        int variation = 0;
        int first = bitmap.getPixel(0, 0);
        for (int y = 0; y < h; y++) {
            bitmap.getPixels(row, 0, w, 0, y, w, 1);
            for (int x = 0; x < w; x++) {
                int pixel = row[x];
                rgb[x * 3] = (byte) (pixel >> 16);
                rgb[x * 3 + 1] = (byte) (pixel >> 8);
                rgb[x * 3 + 2] = (byte) pixel;
                if (Math.abs(((pixel >> 16) & 255) - ((first >> 16) & 255)) > 8
                        || Math.abs(((pixel >> 8) & 255) - ((first >> 8) & 255)) > 8
                        || Math.abs((pixel & 255) - (first & 255)) > 8) variation++;
            }
            digest.update(rgb);
        }
        Arrays.fill(row, 0);
        Arrays.fill(rgb, (byte) 0);
        if (variation < Math.max(16, w * h / 1000)) throw new IOException();
        return digest.digest();
    }

    @Override public void close() {
        bitmap.recycle();
        Arrays.fill(jpeg, (byte) 0);
        Arrays.fill(fingerprint, (byte) 0);
    }

    private static final class Buffer extends ByteArrayOutputStream {
        Bitmap decode(BitmapFactory.Options options) {
            return BitmapFactory.decodeByteArray(buf, 0, count, options);
        }

        InputStream input() { return new ByteArrayInputStream(buf, 0, count); }

        @Override public void close() {
            Arrays.fill(buf, (byte) 0);
            reset();
        }
    }
}
