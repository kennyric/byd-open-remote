package com.bydwatch.companion.car;

import android.support.v4.media.session.PlaybackStateCompat;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

/** Only the Android Auto host and our own app may browse the media tree. */
@RunWith(RobolectricTestRunner.class)
public class ClimateMediaServiceTest {

    private static final String OWN = "com.bydopenremote.app";

    @Test
    public void theGearheadHostIsAllowedToBrowse() {
        assertTrue(ClimateMediaService.isAllowedRootCaller(
                "com.google.android.projection.gearhead", OWN));
    }

    @Test
    public void ourOwnPackageIsAllowedToBrowse() {
        assertTrue(ClimateMediaService.isAllowedRootCaller(OWN, OWN));
    }

    @Test
    public void everyOtherCallerIsRejected() {
        assertFalse(ClimateMediaService.isAllowedRootCaller("com.example.other", OWN));
        assertFalse(ClimateMediaService.isAllowedRootCaller(null, OWN));
    }

    @Test
    public void theHostIsOfferedPlayAndTheTwoSkips() {
        PlaybackStateCompat state = ClimateMediaService.buildPlaybackState();

        assertNotEquals("the centre pill shows a play glyph",
                0, state.getActions() & PlaybackStateCompat.ACTION_PLAY);
        assertEquals("no play/pause toggle in the pane",
                0, state.getActions() & PlaybackStateCompat.ACTION_PLAY_PAUSE);
        assertNotEquals("skip next is advertised",
                0, state.getActions() & PlaybackStateCompat.ACTION_SKIP_TO_NEXT);
        assertNotEquals("skip previous is advertised",
                0, state.getActions() & PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS);
    }

    @Test
    public void theHostSeesPausedSoNothingStartsByItself() {
        assertEquals(PlaybackStateCompat.STATE_PAUSED,
                ClimateMediaService.buildPlaybackState().getState());
    }
}
