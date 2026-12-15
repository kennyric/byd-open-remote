package com.bydwatch.companion.data;

import android.app.Application;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * The v4 upgrade must add soc_first to an existing v3 database, and reopening must not try to add
 * it a second time.
 */
@RunWith(RobolectricTestRunner.class)
public class LocationStoreMigrationTest {

    private Application app;
    private File dbFile;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        LocationStore.resetSingletonForTesting();
        dbFile = app.getDatabasePath("location_history.db");
        //noinspection ResultOfMethodCallIgnored
        dbFile.delete();
        File parent = dbFile.getParentFile();
        if (parent != null) {
            //noinspection ResultOfMethodCallIgnored
            parent.mkdirs();
        }
    }

    @After
    public void tearDown() {
        LocationStore.resetSingletonForTesting();
    }

    @Test
    public void socFirstColumnIsAddedExactlyOnce() {
        SQLiteDatabase legacy = SQLiteDatabase.openOrCreateDatabase(dbFile, null);
        legacy.execSQL("CREATE TABLE loc_ping ("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "vin TEXT NOT NULL,"
                + "first_ts INTEGER NOT NULL,"
                + "last_ts INTEGER NOT NULL,"
                + "lat REAL NOT NULL,"
                + "lng REAL NOT NULL,"
                + "heading REAL,"
                + "soc INTEGER,"
                + "charging INTEGER,"
                + "odo_km INTEGER,"
                + "samples INTEGER NOT NULL DEFAULT 1,"
                + "ts_source TEXT NOT NULL,"
                + "source TEXT NOT NULL,"
                + "recorded INTEGER NOT NULL)");
        legacy.setVersion(3);
        legacy.close();

        LocationStore store = LocationStore.get(app);
        store.pingsFor("VIN", 0L, Long.MAX_VALUE);
        assertEquals(1, socFirstColumns());

        LocationStore.resetSingletonForTesting();
        LocationStore reopened = LocationStore.get(app);
        reopened.pingsFor("VIN", 0L, Long.MAX_VALUE);
        assertEquals(1, socFirstColumns());
    }

    @Test
    public void batterySampleTableAndIndexesAreCreatedOnUpgradeFromVersion4() {
        SQLiteDatabase legacy = SQLiteDatabase.openOrCreateDatabase(dbFile, null);
        legacy.execSQL("CREATE TABLE loc_ping ("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "vin TEXT NOT NULL,"
                + "first_ts INTEGER NOT NULL,"
                + "last_ts INTEGER NOT NULL,"
                + "lat REAL NOT NULL,"
                + "lng REAL NOT NULL,"
                + "heading REAL,"
                + "soc INTEGER,"
                + "soc_first INTEGER,"
                + "charging INTEGER,"
                + "odo_km INTEGER,"
                + "samples INTEGER NOT NULL DEFAULT 1,"
                + "ts_source TEXT NOT NULL,"
                + "source TEXT NOT NULL,"
                + "recorded INTEGER NOT NULL)");
        legacy.execSQL("CREATE TABLE route_cache ("
                + "cache_key TEXT PRIMARY KEY,"
                + "points_blob TEXT NOT NULL,"
                + "cached_at_sec INTEGER NOT NULL)");
        legacy.setVersion(4);
        legacy.close();

        LocationStore store = LocationStore.get(app);
        assertTrue(store.batteryPoints("VIN", 0L, Long.MAX_VALUE).isEmpty());

        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(
                dbFile.getPath(), null, SQLiteDatabase.OPEN_READONLY)) {
            assertEquals(
                    Arrays.asList("id", "vin", "ts", "soc", "charging", "charge_kw",
                            "remaining_min", "odo_km", "range_km"),
                    columns(db, "battery_sample"));

            List<String> indexes = new ArrayList<>();
            try (Cursor c = db.rawQuery("PRAGMA index_list(battery_sample)", null)) {
                while (c.moveToNext()) {
                    indexes.add(c.getString(1) + ":" + c.getInt(2));
                }
            }
            assertTrue(indexes.contains("idx_batt_uniq:1"));
            assertTrue(indexes.contains("idx_batt_time:0"));

            String timeIndexSql = null;
            try (Cursor c = db.rawQuery(
                    "SELECT sql FROM sqlite_master WHERE type = 'index' AND name = 'idx_batt_time'",
                    null)) {
                if (c.moveToFirst()) timeIndexSql = c.getString(0);
            }
            assertTrue(String.valueOf(timeIndexSql).toUpperCase().contains("DESC"));
        }
    }

    private static List<String> columns(SQLiteDatabase db, String table) {
        List<String> out = new ArrayList<>();
        try (Cursor c = db.rawQuery("PRAGMA table_info(" + table + ")", null)) {
            while (c.moveToNext()) out.add(c.getString(1));
        }
        return out;
    }

    private int socFirstColumns() {
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(
                dbFile.getPath(), null, SQLiteDatabase.OPEN_READONLY);
             Cursor c = db.rawQuery("PRAGMA table_info(loc_ping)", null)) {
            int count = 0;
            while (c.moveToNext()) {
                if ("soc_first".equals(c.getString(1))) count++;
            }
            return count;
        }
    }
}
