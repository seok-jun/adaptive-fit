package org.adaptivefit.mobile;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import java.io.File;
import java.util.Collections;
import java.util.List;

/** The existing workout actions can be offered without opening a writable store. */
record WorkoutTabStatus(long openWeight, long weightReceipt, long cardioReceipt,
                        WorkoutStore.CardioDraft draft, List<CardioTypes.Type> types, boolean cardioError) {
    private static final WorkoutTabStatus EMPTY =
            new WorkoutTabStatus(0, 0, 0, null, Collections.emptyList(), false);

    static WorkoutTabStatus read(Context context) {
        File file = new File(context.getDataDir(), "databases/workouts.db");
        if (!file.isFile()) return EMPTY;
        try (WorkoutStore store = new WorkoutStore(context)) {
            return store.read(WorkoutTabStatus::read);
        }
    }

    static WorkoutTabStatus read(SQLiteDatabase db, int version) {
        if (version < 2) return EMPTY;
        try (Cursor row = db.rawQuery("SELECT"
                + " (SELECT id FROM workout_session WHERE kind='weight' AND ended_at IS NULL),"
                + " (SELECT session_id FROM receipt WHERE kind='weight'),"
                + " (SELECT session_id FROM receipt WHERE kind='cardio')", null)) {
            row.moveToFirst();
            long weight = row.getLong(0), weightReceipt = row.getLong(1), cardioReceipt = row.getLong(2);
            try {
                WorkoutStore.CardioDraft draft = WorkoutStore.readDraft(db, version);
                return new WorkoutTabStatus(weight, weightReceipt, cardioReceipt, draft,
                        WorkoutStore.checkedTypes(db, version, draft), false);
            } catch (RuntimeException unreadable) {
                return new WorkoutTabStatus(weight, weightReceipt, cardioReceipt, null, Collections.emptyList(), true);
            }
        }
    }

    String cardioSummary(Context context) {
        String duration = context.getString(R.string.cardio_duration, draft.minutes());
        if (draft.type() == null) return duration;
        int index = 0;
        while (types.get(index).id() != draft.type()) index++;
        String name = FeedbackActivity.cardioTypeLabels(context, types).get(index + 1);
        return draft.minutes().isEmpty() ? name : context.getString(R.string.cardio_summary, name, duration);
    }
}
