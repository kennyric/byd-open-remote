package com.bydwatch.companion.ui;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowPendingIntent;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class QuickControlTileServiceTest {

    @Test
    public void subtitleIsNotSetBelowApi29() {
        AtomicBoolean called = new AtomicBoolean(false);
        QuickControlTileService.applySubtitle("Working\u2026", Build.VERSION_CODES.P,
                subtitle -> called.set(true));
        assertFalse(called.get());
    }

    @Test
    public void subtitleIsSetOnApi29AndAbove() {
        AtomicReference<String> received = new AtomicReference<>();
        QuickControlTileService.applySubtitle("Working\u2026", Build.VERSION_CODES.Q,
                received::set);
        assertEquals("Working\u2026", received.get());
    }

    @Test
    public void collapseBelowApi34UsesLegacyIntentOverload() {
        Context context = RuntimeEnvironment.getApplication();
        Intent intent = new Intent(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        AtomicReference<Intent> legacy = new AtomicReference<>();
        AtomicBoolean pendingCalled = new AtomicBoolean(false);

        QuickControlTileService.startActivityAndCollapseCompat(context, intent,
                Build.VERSION_CODES.TIRAMISU,
                legacy::set,
                pending -> pendingCalled.set(true));

        assertNotNull(legacy.get());
        assertEquals(MainActivity.class.getName(), legacy.get().getComponent().getClassName());
        assertFalse(pendingCalled.get());
    }

    @Test
    public void collapseOnApi34UsesExplicitImmutablePendingIntent() {
        Context context = RuntimeEnvironment.getApplication();
        Intent intent = new Intent(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        AtomicReference<PendingIntent> pending = new AtomicReference<>();
        AtomicBoolean legacyCalled = new AtomicBoolean(false);

        QuickControlTileService.startActivityAndCollapseCompat(context, intent,
                Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
                legacyIntent -> legacyCalled.set(true),
                pending::set);

        assertFalse(legacyCalled.get());
        PendingIntent result = pending.get();
        assertNotNull(result);
        ShadowPendingIntent shadow = shadowOf(result);
        Intent saved = shadow.getSavedIntent();
        assertEquals(MainActivity.class.getName(), saved.getComponent().getClassName());
        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK,
                saved.getFlags() & Intent.FLAG_ACTIVITY_NEW_TASK);
        assertTrue((shadow.getFlags() & PendingIntent.FLAG_IMMUTABLE) != 0);
    }
}
