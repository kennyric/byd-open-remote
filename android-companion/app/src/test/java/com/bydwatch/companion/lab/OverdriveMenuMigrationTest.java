package com.bydwatch.companion.lab;

import android.content.Context;

import com.bydwatch.companion.data.BydRepositoryTest;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
public class OverdriveMenuMigrationTest {

    private Context context;
    private BydRepositoryTest.InMemoryConfigStore store;

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
        context.getSharedPreferences(OverdriveMenuMigration.PREFS, Context.MODE_PRIVATE)
                .edit().clear().commit();
        CarWebPrefs.reset(context);
        store = new BydRepositoryTest.InMemoryConfigStore();
    }

    @Test
    public void oldTrueMigratesOnceAndDoesNotUndoALaterDisable() {
        CarWebPrefs.setShowOverdrive(context, true);

        OverdriveMenuMigration.migrate(context, store);

        assertTrue("old true must become the single new pref", store.isShowOverdriveMenu());
        assertTrue("legacy pref must be left untouched", CarWebPrefs.showOverdrive(context));

        store.setShowOverdriveMenu(false);
        OverdriveMenuMigration.migrate(context, store);

        assertFalse("a second launch must not turn a user-disabled setting back on",
                store.isShowOverdriveMenu());
    }

    @Test
    public void oldFalseDoesNotEnableTheNewPref() {
        CarWebPrefs.setShowOverdrive(context, false);

        OverdriveMenuMigration.migrate(context, store);

        assertFalse(store.isShowOverdriveMenu());
    }
}
