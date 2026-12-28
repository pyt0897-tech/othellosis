package com.othellosis.app;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Penyimpanan lokal SQLite 100% offline untuk riwayat permainan OTHELLOSIS.
 * Skema metadata mengikuti struct GameMetadata pada engine/main/bindings.h.
 */
public class GameDatabaseHelper extends SQLiteOpenHelper {
    private static final String DB_NAME = "othellosis_games.db";
    private static final int DB_VERSION = 1;
    private static final String TABLE_GAMES = "saved_games";

    public GameDatabaseHelper(Context context) {
        super(context, DB_NAME, null, DB_VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS " + TABLE_GAMES + " ("
            + "id INTEGER PRIMARY KEY AUTOINCREMENT, "
            + "black TEXT NOT NULL, "
            + "white TEXT NOT NULL, "
            + "tournament TEXT DEFAULT '', "
            + "notes TEXT DEFAULT '', "
            + "black_disks INTEGER DEFAULT 0, "
            + "year INTEGER DEFAULT 0, "
            + "round TEXT DEFAULT '', "
            + "sequence TEXT NOT NULL, "
            + "review_json TEXT DEFAULT '', "
            + "created_at INTEGER NOT NULL, "
            + "updated_at INTEGER NOT NULL"
            + ")"
        );
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        // Tambahkan migrasi di sini saat DB_VERSION dinaikkan.
    }

    private static String clip(String value, int maxLen) {
        if (value == null) return "";
        return value.length() <= maxLen ? value : value.substring(0, maxLen);
    }

    public long saveGame(JSONObject data) {
        long now = System.currentTimeMillis();
        ContentValues values = new ContentValues();
        values.put("black", clip(data.optString("black", "Hitam"), 19));
        values.put("white", clip(data.optString("white", "Putih"), 19));
        values.put("tournament", clip(data.optString("tournament", ""), 25));
        values.put("notes", clip(data.optString("notes", ""), 299));
        values.put("black_disks", data.optInt("black_disks", 0));
        values.put("year", data.optInt("year", 0));
        values.put("round", clip(data.optString("round", ""), 9));
        values.put("sequence", data.optString("sequence", ""));
        values.put("review_json", data.optString("review_json", ""));
        values.put("updated_at", now);

        long id = data.optLong("id", -1L);
        if (id > 0L) {
            getWritableDatabase().update(TABLE_GAMES, values, "id = ?", new String[]{String.valueOf(id)});
            return id;
        }
        values.put("created_at", now);
        return getWritableDatabase().insert(TABLE_GAMES, null, values);
    }

    public JSONArray listGames(int limit) throws JSONException {
        int safeLimit = Math.max(1, Math.min(500, limit));
        JSONArray arr = new JSONArray();
        Cursor c = getReadableDatabase().query(
            TABLE_GAMES,
            new String[]{"id", "black", "white", "tournament", "black_disks", "year", "round", "sequence", "updated_at"},
            null, null, null, null,
            "updated_at DESC",
            String.valueOf(safeLimit)
        );
        try {
            while (c.moveToNext()) {
                JSONObject item = new JSONObject();
                item.put("id", c.getLong(0));
                item.put("black", c.getString(1));
                item.put("white", c.getString(2));
                item.put("tournament", c.getString(3));
                item.put("black_disks", c.getInt(4));
                item.put("year", c.getInt(5));
                item.put("round", c.getString(6));
                item.put("sequence", c.getString(7));
                item.put("updated_at", c.getLong(8));
                arr.put(item);
            }
        } finally {
            c.close();
        }
        return arr;
    }

    public JSONObject getGame(long id) throws JSONException {
        Cursor c = getReadableDatabase().query(
            TABLE_GAMES,
            new String[]{"id", "black", "white", "tournament", "notes", "black_disks", "year", "round", "sequence", "review_json", "created_at", "updated_at"},
            "id = ?",
            new String[]{String.valueOf(id)},
            null, null, null
        );
        try {
            if (!c.moveToFirst()) return null;
            JSONObject obj = new JSONObject();
            obj.put("id", c.getLong(0));
            obj.put("black", c.getString(1));
            obj.put("white", c.getString(2));
            obj.put("tournament", c.getString(3));
            obj.put("notes", c.getString(4));
            obj.put("black_disks", c.getInt(5));
            obj.put("year", c.getInt(6));
            obj.put("round", c.getString(7));
            obj.put("sequence", c.getString(8));
            obj.put("review_json", c.getString(9));
            obj.put("created_at", c.getLong(10));
            obj.put("updated_at", c.getLong(11));
            return obj;
        } finally {
            c.close();
        }
    }

    public boolean deleteGame(long id) {
        int rows = getWritableDatabase().delete(TABLE_GAMES, "id = ?", new String[]{String.valueOf(id)});
        return rows > 0;
    }
}
