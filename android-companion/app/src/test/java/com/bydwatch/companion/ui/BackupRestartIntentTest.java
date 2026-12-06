package com.bydwatch.companion.ui;

import android.content.ComponentName;
import android.content.Intent;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

/**
 * Guards the forced relaunch after a successful restore: the intent must resolve to this
 * flavor's launcher and start a fresh, cleared task.
 */
@RunWith(RobolectricTestRunner.class)
public class BackupRestartIntentTest {

    @Test
    public void buildRestartIntentTargetsLauncherAndClearsTheTask() {
        BackupActivity activity = Robolectric.buildActivity(BackupActivity.class).create().get();

        Intent intent = activity.buildRestartIntent();

        assertNotNull("launcher intent must resolve for this flavor", intent);
        assertEquals("restart must start a new task",
                Intent.FLAG_ACTIVITY_NEW_TASK,
                intent.getFlags() & Intent.FLAG_ACTIVITY_NEW_TASK);
        assertEquals("restart must clear the old task",
                Intent.FLAG_ACTIVITY_CLEAR_TASK,
                intent.getFlags() & Intent.FLAG_ACTIVITY_CLEAR_TASK);
        ComponentName component = intent.getComponent();
        assertNotNull("launcher intent must be explicit", component);
        assertEquals("launcher intent must target this app",
                activity.getPackageName(), component.getPackageName());
    }
}
