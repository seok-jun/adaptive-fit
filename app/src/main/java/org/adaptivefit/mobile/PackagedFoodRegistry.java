package org.adaptivefit.mobile;

import android.content.ContentValues;
import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.database.sqlite.SQLiteOpenHelper;

import java.math.BigDecimal;

import org.adaptivefit.mobile.PackagedFood.Basis;
import org.adaptivefit.mobile.PackagedFood.Product;
import org.adaptivefit.mobile.PackagedFood.Unit;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class PackagedFoodRegistry extends SQLiteOpenHelper {
    static final String DATABASE_NAME = "packaged_food.db";
    private static final String TABLE = "confirmed_products";
    private static final int SCHEMA = 1;

    record Mapping(Product product, long revision) {}

    PackagedFoodRegistry(Context context) {
        super(context, DATABASE_NAME, null, SCHEMA, database -> {
            // Keep an unreadable registry available for recovery. Do not silently replace it.
        });
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE " + TABLE + " (code TEXT PRIMARY KEY, product TEXT NOT NULL,"
                + " revision INTEGER NOT NULL)");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int from, int to) {
        throw new SQLiteException("Unsupported product registry version");
    }

    Mapping read(String code) {
        requireKey(code);
        return read(getReadableDatabase(), code);
    }

    // A reviewed mapping identifies the exact revision the user was shown, even after A -> B -> A.
    boolean save(String code, Mapping expected, Product product) {
        requireKey(code);
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            Mapping latest = read(db, code);
            if (expected == null ? latest != null : latest == null || expected.revision() != latest.revision()) {
                return false;
            }
            ContentValues values = new ContentValues();
            values.put("product", encode(product));
            values.put("revision", latest == null ? 1 : Math.addExact(latest.revision(), 1));
            if (latest == null) {
                values.put("code", code);
                db.insertOrThrow(TABLE, null, values);
            } else if (db.update(TABLE, values, "code=?", new String[]{code}) != 1) {
                return false;
            }
            db.setTransactionSuccessful();
            return true;
        } finally {
            db.endTransaction();
        }
    }

    private static Mapping read(SQLiteDatabase db, String code) {
        try (var rows = db.query(TABLE, new String[]{"product", "revision"}, "code=?",
                new String[]{code}, null, null, null)) {
            if (!rows.moveToFirst()) return null;
            return new Mapping(decode(rows.getString(0)), rows.getLong(1));
        }
    }

    static String encode(Product product) {
        try {
            JSONArray values = new JSONArray();
            for (BigDecimal value : PackagedFood.fields(product.nutrients())) {
                values.put(value == null ? JSONObject.NULL : value.toPlainString());
            }
            return new JSONObject().put("schema", SCHEMA).put("name", product.name())
                    .put("basis", product.basis().quantity().toPlainString())
                    .put("unit", product.basis().unit().text).put("values", values)
                    .put("label", product.label()).put("corrected", product.corrected()).toString();
        } catch (JSONException invalid) {
            throw new IllegalArgumentException("Invalid product", invalid);
        }
    }

    static Product decode(String text) {
        try {
            JSONObject record = new JSONObject(text);
            if (record.getInt("schema") != SCHEMA) throw new IllegalArgumentException("Unknown product schema");
            Basis basis = new Basis(new BigDecimal(record.getString("basis")), Unit.of(record.getString("unit")));
            JSONArray fields = record.getJSONArray("values");
            BigDecimal[] values = new BigDecimal[PackagedFood.fields(MealLog.Nutrients.UNKNOWN).length];
            if (fields.length() != values.length) throw new IllegalArgumentException("Unknown nutrition fields");
            for (int i = 0; i < values.length; i++) {
                if (!fields.isNull(i)) values[i] = new BigDecimal(fields.getString(i));
            }
            return new Product(record.getString("name"), basis, PackagedFood.nutrients(values),
                    record.getBoolean("label"), record.getBoolean("corrected"));
        } catch (JSONException | NullPointerException invalid) {
            throw new IllegalArgumentException("Invalid product", invalid);
        }
    }

    private static void requireKey(String code) {
        if (!PackagedFood.validKey(code)) throw new IllegalArgumentException("Invalid barcode");
    }
}
