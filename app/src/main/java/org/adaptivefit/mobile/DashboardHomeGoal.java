package org.adaptivefit.mobile;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteDatabaseCorruptException;
import android.util.Xml;
import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;

final class DashboardHomeGoal {
    private DashboardHomeGoal() {}

    // Keep the coaching DB's precedence over legacy preferences without creating the DB
    // or triggering SharedPreferences backup recovery.
    static String read(Context context) throws IOException, XmlPullParserException {
        File data = context.getDataDir();
        File database = new File(data, "databases/coaching.db");
        if (database.exists()) {
            try (SQLiteDatabase db = SQLiteDatabase.openDatabase(database.getPath(), null,
                    SQLiteDatabase.OPEN_READONLY,
                    damaged -> { throw new SQLiteDatabaseCorruptException("Cannot read dashboard purpose"); });
                 Cursor row = db.rawQuery("SELECT value FROM coaching WHERE key = ?", new String[]{"goal"})) {
                if (row.moveToFirst()) return row.getString(0);
            }
        }
        File prefs = new File(data, "shared_prefs");
        File file = new File(prefs, "coaching.xml.bak");
        if (!file.exists()) file = new File(prefs, "coaching.xml");
        if (!file.exists()) return null;
        try (FileInputStream input = new FileInputStream(file)) {
            XmlPullParser parser = Xml.newPullParser();
            parser.setInput(input, null);
            parser.nextTag();
            parser.require(XmlPullParser.START_TAG, null, "map");
            while (parser.next() != XmlPullParser.END_DOCUMENT) {
                if (parser.getEventType() == XmlPullParser.START_TAG && parser.getDepth() == 2
                        && "goal".equals(parser.getAttributeValue(null, "name"))) {
                    parser.require(XmlPullParser.START_TAG, null, "string");
                    return parser.nextText();
                }
            }
        }
        return null;
    }
}
