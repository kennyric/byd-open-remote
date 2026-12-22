package com.bydwatch.companion.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;

import com.bydwatch.companion.R;
import com.bydwatch.companion.model.JourneyTimeline;
import com.bydwatch.companion.model.RoutedJourney;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(qualifiers = "en")
public class TimelapseFollowOverrideTest {

    private static final int FPS = TimelapseExporter.FPS;
    private static final int FRAMES_15S = 15 * FPS;

    private Context themedContext;
    private TimelapseExporter.ChromeLayout chrome;

    @Before
    public void setUp() {
        themedContext = new ContextThemeWrapper(
                RuntimeEnvironment.getApplication(), R.style.Theme_BydWatch);
        chrome = TimelapseExporter.chromeLayout(TimelapseExporter.WIDTH, TimelapseExporter.HEIGHT);
    }

    @Test
    public void normalRouteUsesSafeDefaultWithoutOverrideRetry() {
        RoutedJourney shortRoute = singleTripJourney(-6.20d, 106.80d, -6.195d, 106.805d, 300L);
        TimelapseActivity.FollowPlanResolution resolution =
                TimelapseActivity.planFollowWithAutoOverride(
                        shortRoute, FRAMES_15S, FPS, FollowCamera.DEFAULT_CONFIG, false, chrome);
        assertTrue(resolution.result.isSuccess());
        assertFalse(resolution.usedOverrideBudget);
        assertEquals(1, resolution.attemptCount);
        assertEquals(FollowCamera.DEFAULT_CONFIG, resolution.result.plan.config);
    }

    @Test
    public void budgetFailureAutoRetriesOnceWithOverrideWithoutWarningDialog() {
        RoutedJourney longRoute = singleTripJourney(-6.20d, 106.50d, -6.20d, 107.05d, 1200L);
        FollowCamera.PlanResult defaultResult = TimelapseActivity.planFollowAttempt(
                longRoute, FRAMES_15S, FPS, FollowCamera.DEFAULT_CONFIG, chrome);
        assertFalse(defaultResult.isSuccess());
        assertTrue(defaultResult.budgetFailure);
        assertTrue(TimelapseActivity.shouldAutoRetryFollowOverride(
                defaultResult.failureReason, defaultResult.budgetFailure, false));

        TimelapseActivity.FollowPlanResolution resolution =
                TimelapseActivity.planFollowWithAutoOverride(
                        longRoute, FRAMES_15S, FPS, FollowCamera.DEFAULT_CONFIG, false, chrome);
        assertTrue("expected override auto-retry to succeed, got "
                        + resolution.result.failureReason + " (" + resolution.result.detail + ")",
                resolution.result.isSuccess());
        assertEquals(2, resolution.attemptCount);
        assertTrue(resolution.usedOverrideBudget);
        assertEquals(FollowCamera.OVERRIDE_CONFIG, resolution.result.plan.config);
        assertEquals(FollowCamera.OVERRIDE_MAX_PATCH_COUNT,
                resolution.result.plan.config.maxPatchCount);
        assertEquals(FollowCamera.OVERRIDE_MAX_TOTAL_BITMAP_BYTES,
                resolution.result.plan.config.maxTotalBytes);
        assertEquals(FollowCamera.MAX_SNAPSHOT_DIM_PX,
                resolution.result.plan.config.maxPatchWidthPx);
        assertEquals(FollowCamera.MAX_SNAPSHOT_DIM_PX,
                resolution.result.plan.config.maxPatchHeightPx);
    }

    @Test
    public void budgetCaptureFailureReleasesPartialCapturesAndRetriesOnceWithOverride() {
        RoutedJourney shortRoute = singleTripJourney(-6.20d, 106.80d, -6.195d, 106.805d, 300L);
        FollowCamera.Plan plan = FollowCamera.planExport(
                shortRoute, FRAMES_15S, FPS, FollowCamera.DEFAULT_CONFIG, chrome).plan;
        FollowCamera.PatchSpec spec = plan.patches.get(0);

        Bitmap partial1 = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888);
        Bitmap partial2 = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888);
        FollowCamera.PatchSet owned = new FollowCamera.PatchSet();
        owned.add(new FollowCamera.CapturedPatch(spec, partial1, spec.bounds()));
        owned.add(new FollowCamera.CapturedPatch(spec, partial2, spec.bounds()));
        assertEquals(2, owned.count());
        assertTrue(owned.totalBytes() > 0L);

        AtomicBoolean cancelled = new AtomicBoolean(false);
        AtomicInteger cancelCalls = new AtomicInteger();
        AtomicInteger retryCalls = new AtomicInteger();
        AtomicInteger abortCalls = new AtomicInteger();
        AtomicBoolean recycledBeforeRetry = new AtomicBoolean(false);

        boolean retried = TimelapseActivity.handleFollowCaptureFailure(
                cancelled, owned, FollowCamera.FailureReason.MEMORY_LIMIT,
                true, false,
                cancelCalls::incrementAndGet,
                () -> {
                    recycledBeforeRetry.set(partial1.isRecycled() && partial2.isRecycled()
                            && owned.count() == 0 && owned.totalBytes() == 0L);
                    retryCalls.incrementAndGet();
                },
                abortCalls::incrementAndGet);

        assertTrue(retried);
        assertTrue(partial1.isRecycled());
        assertTrue(partial2.isRecycled());
        assertEquals(0, owned.count());
        assertEquals(0L, owned.totalBytes());
        assertTrue("partial captures must be recycled before retry", recycledBeforeRetry.get());
        assertEquals(1, cancelCalls.get());
        assertEquals(1, retryCalls.get());
        assertEquals(0, abortCalls.get());

        // Duplicate failure with the same cancellation token must be ignored.
        boolean duplicate = TimelapseActivity.handleFollowCaptureFailure(
                cancelled, owned, FollowCamera.FailureReason.MEMORY_LIMIT,
                true, false,
                cancelCalls::incrementAndGet,
                retryCalls::incrementAndGet,
                abortCalls::incrementAndGet);
        assertFalse(duplicate);
        assertEquals(1, cancelCalls.get());
        assertEquals(1, retryCalls.get());
        assertEquals(0, abortCalls.get());

        // Second budget failure while already on override budget must abort without looping.
        Bitmap overridePartial = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888);
        FollowCamera.PatchSet overrideOwned = new FollowCamera.PatchSet();
        overrideOwned.add(new FollowCamera.CapturedPatch(spec, overridePartial, spec.bounds()));

        AtomicBoolean overrideCancelled = new AtomicBoolean(false);
        AtomicInteger overrideCancelCalls = new AtomicInteger();
        AtomicInteger overrideRetryCalls = new AtomicInteger();
        AtomicInteger overrideAbortCalls = new AtomicInteger();

        boolean retriedAgain = TimelapseActivity.handleFollowCaptureFailure(
                overrideCancelled, overrideOwned, FollowCamera.FailureReason.MEMORY_LIMIT,
                true, true,
                overrideCancelCalls::incrementAndGet,
                overrideRetryCalls::incrementAndGet,
                overrideAbortCalls::incrementAndGet);

        assertFalse(retriedAgain);
        assertTrue(overridePartial.isRecycled());
        assertEquals(0, overrideOwned.count());
        assertEquals(0L, overrideOwned.totalBytes());
        assertEquals(1, overrideCancelCalls.get());
        assertEquals(0, overrideRetryCalls.get());
        assertEquals(1, overrideAbortCalls.get());
    }

    @Test
    public void overridePlanningFailureRetriesOnceThenShowsNormalFailureDialogWithoutProceed() {
        RoutedJourney extreme = longConnectedEastJourney(-6.20d, 106.00d, 107.80d, 12);
        FollowCamera.PlanResult first = TimelapseActivity.planFollowAttempt(
                extreme, FRAMES_15S, FPS, FollowCamera.DEFAULT_CONFIG, chrome);
        assertFalse(first.isSuccess());
        assertTrue(first.budgetFailure);

        TimelapseActivity.FollowPlanResolution resolution =
                TimelapseActivity.planFollowWithAutoOverride(
                        extreme, FRAMES_15S, FPS, FollowCamera.DEFAULT_CONFIG, false, chrome);
        assertFalse(resolution.result.isSuccess());
        assertEquals(2, resolution.attemptCount);
        assertTrue(resolution.usedOverrideBudget);
        assertTrue("expected EXTENT_TOO_LARGE or MEMORY_LIMIT, was "
                        + resolution.result.failureReason,
                resolution.result.failureReason == FollowCamera.FailureReason.EXTENT_TOO_LARGE
                        || resolution.result.failureReason == FollowCamera.FailureReason.MEMORY_LIMIT);

        // Already using override: must not retry again.
        TimelapseActivity.FollowPlanResolution secondPass =
                TimelapseActivity.planFollowWithAutoOverride(
                        extreme, FRAMES_15S, FPS, FollowCamera.OVERRIDE_CONFIG, true, chrome);
        assertFalse(secondPass.result.isSuccess());
        assertEquals(1, secondPass.attemptCount);
        assertTrue(secondPass.usedOverrideBudget);
        assertFalse(TimelapseActivity.shouldAutoRetryFollowOverride(
                resolution.result.failureReason, resolution.result.budgetFailure, true));

        AtomicInteger overviewCalls = new AtomicInteger();
        AlertDialog dialog = TimelapseActivity.showFollowUnavailableDialog(
                themedContext, resolution.result.failureReason, overviewCalls::incrementAndGet);

        TextView titleView = dialog.findViewById(androidx.appcompat.R.id.alertTitle);
        if (titleView != null) {
            assertEquals(themedContext.getString(R.string.timelapse_follow_export_unavailable_title),
                    titleView.getText().toString());
        }
        Button neutral = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
        assertTrue(neutral == null || neutral.getVisibility() == View.GONE);
        Button negative = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
        Button positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        assertEquals(View.VISIBLE, negative.getVisibility());
        assertEquals(themedContext.getString(android.R.string.cancel),
                negative.getText().toString());
        assertEquals(View.VISIBLE, positive.getVisibility());
        assertEquals(themedContext.getString(R.string.timelapse_follow_export_fallback_overview),
                positive.getText().toString());

        TextView msg = dialog.findViewById(android.R.id.message);
        assertNotNull(msg);
        String msgText = msg.getText().toString();
        assertEquals(themedContext.getString(R.string.timelapse_follow_reason_extent), msgText);
        String lower = msgText.toLowerCase(java.util.Locale.US);
        assertFalse(lower.contains("proceeding anyway"));
        assertFalse(lower.contains("freeze"));
        assertFalse(lower.contains("close"));
        assertEquals(0, overviewCalls.get());

        // Clicking Export Overview invokes callback once; Cancel does not.
        positive.performClick();
        ShadowLooper.idleMainLooper();
        assertEquals(1, overviewCalls.get());

        AtomicInteger cancelOverviewCalls = new AtomicInteger();
        AlertDialog cancelDialog = TimelapseActivity.showFollowUnavailableDialog(
                themedContext, resolution.result.failureReason, cancelOverviewCalls::incrementAndGet);
        cancelDialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertEquals(0, cancelOverviewCalls.get());
    }

    @Test
    public void unsupportedGeometryHardLimitsAndNonBudgetFailuresDoNotAutoRetry() {
        RoutedJourney polar = RoutedJourney.of(
                JourneyTimeline.of(Arrays.asList(
                        new JourneyTimeline.Point(0L, 84.995d, 10d),
                        new JourneyTimeline.Point(300L, 85.0d, 10.01d)),
                        JourneyTimeline.DEFAULT_GAP_SECONDS),
                Collections.singletonList(null));
        TimelapseActivity.FollowPlanResolution polarRes =
                TimelapseActivity.planFollowWithAutoOverride(
                        polar, FRAMES_15S, FPS, FollowCamera.DEFAULT_CONFIG, false, chrome);
        assertFalse(polarRes.result.isSuccess());
        assertEquals(FollowCamera.FailureReason.UNSUPPORTED_LATITUDE, polarRes.result.failureReason);
        assertEquals(1, polarRes.attemptCount);
        assertFalse(polarRes.usedOverrideBudget);

        RoutedJourney dateLine = RoutedJourney.of(
                JourneyTimeline.of(Arrays.asList(
                        new JourneyTimeline.Point(0L, 0d, 179.995d),
                        new JourneyTimeline.Point(300L, 0d, -179.995d)),
                        JourneyTimeline.DEFAULT_GAP_SECONDS),
                Collections.singletonList(null));
        TimelapseActivity.FollowPlanResolution dateLineRes =
                TimelapseActivity.planFollowWithAutoOverride(
                        dateLine, FRAMES_15S, FPS, FollowCamera.DEFAULT_CONFIG, false, chrome);
        assertFalse(dateLineRes.result.isSuccess());
        assertEquals(FollowCamera.FailureReason.UNSUPPORTED_ANTIMERIDIAN,
                dateLineRes.result.failureReason);
        assertFalse(dateLineRes.result.budgetFailure);
        assertEquals(1, dateLineRes.attemptCount);
        assertFalse(dateLineRes.usedOverrideBudget);

        RoutedJourney wideSpan = RoutedJourney.of(
                JourneyTimeline.of(Arrays.asList(
                        new JourneyTimeline.Point(0L, -6.20d, -100.0d),
                        new JourneyTimeline.Point(300L, -6.20d, -99.99d),
                        new JourneyTimeline.Point(4000L, -6.20d, 90.0d),
                        new JourneyTimeline.Point(4300L, -6.20d, 90.01d)),
                        JourneyTimeline.DEFAULT_GAP_SECONDS),
                Arrays.asList(null, null, null));
        TimelapseActivity.FollowPlanResolution wideRes =
                TimelapseActivity.planFollowWithAutoOverride(
                        wideSpan, FRAMES_15S, FPS, FollowCamera.DEFAULT_CONFIG, false, chrome);
        assertFalse(wideRes.result.isSuccess());
        assertEquals(FollowCamera.FailureReason.EXTENT_TOO_LARGE, wideRes.result.failureReason);
        assertFalse(wideRes.result.budgetFailure);
        assertEquals(1, wideRes.attemptCount);
        assertFalse(wideRes.usedOverrideBudget);

        assertFalse(TimelapseActivity.shouldAutoRetryFollowOverride(
                FollowCamera.FailureReason.TIMEOUT, true, false));
        assertFalse(TimelapseActivity.shouldAutoRetryFollowOverride(
                FollowCamera.FailureReason.SNAPSHOT_FAILED, true, false));
        assertFalse(TimelapseActivity.shouldAutoRetryFollowOverride(
                FollowCamera.FailureReason.COVERAGE_MISMATCH, true, false));
        assertFalse(TimelapseActivity.shouldAutoRetryFollowOverride(
                FollowCamera.FailureReason.INVALID_SNAPSHOT, true, false));
        assertFalse(TimelapseActivity.shouldAutoRetryFollowOverride(
                FollowCamera.FailureReason.UNSUPPORTED_LATITUDE, true, false));
        assertFalse(TimelapseActivity.shouldAutoRetryFollowOverride(
                FollowCamera.FailureReason.UNSUPPORTED_ANTIMERIDIAN, true, false));
        assertFalse(TimelapseActivity.shouldAutoRetryFollowOverride(
                FollowCamera.FailureReason.EXTENT_TOO_LARGE, false, false));
        assertFalse(TimelapseActivity.shouldAutoRetryFollowOverride(
                FollowCamera.FailureReason.MEMORY_LIMIT, false, false));

        // Capture failure with TIMEOUT must release partials and abort without retrying.
        RoutedJourney shortRoute = singleTripJourney(-6.20d, 106.80d, -6.195d, 106.805d, 300L);
        FollowCamera.PatchSpec spec = FollowCamera.planExport(
                shortRoute, FRAMES_15S, FPS, FollowCamera.DEFAULT_CONFIG, chrome).plan.patches.get(0);

        Bitmap timeoutBmp = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888);
        FollowCamera.PatchSet timeoutOwned = new FollowCamera.PatchSet();
        timeoutOwned.add(new FollowCamera.CapturedPatch(spec, timeoutBmp, spec.bounds()));
        AtomicInteger timeoutRetries = new AtomicInteger();
        AtomicInteger timeoutAborts = new AtomicInteger();
        assertFalse(TimelapseActivity.handleFollowCaptureFailure(
                new AtomicBoolean(false), timeoutOwned, FollowCamera.FailureReason.TIMEOUT,
                false, false, () -> {}, timeoutRetries::incrementAndGet, timeoutAborts::incrementAndGet));
        assertTrue(timeoutBmp.isRecycled());
        assertEquals(0, timeoutRetries.get());
        assertEquals(1, timeoutAborts.get());

        // Capture failure with hard-limit EXTENT_TOO_LARGE (budgetFailure == false) must not retry.
        Bitmap hardBmp = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888);
        FollowCamera.PatchSet hardOwned = new FollowCamera.PatchSet();
        hardOwned.add(new FollowCamera.CapturedPatch(spec, hardBmp, spec.bounds()));
        AtomicInteger hardRetries = new AtomicInteger();
        AtomicInteger hardAborts = new AtomicInteger();
        assertFalse(TimelapseActivity.handleFollowCaptureFailure(
                new AtomicBoolean(false), hardOwned, FollowCamera.FailureReason.EXTENT_TOO_LARGE,
                false, false, () -> {}, hardRetries::incrementAndGet, hardAborts::incrementAndGet));
        assertTrue(hardBmp.isRecycled());
        assertEquals(0, hardRetries.get());
        assertEquals(1, hardAborts.get());

        AlertDialog dialog = TimelapseActivity.showFollowUnavailableDialog(
                themedContext, FollowCamera.FailureReason.UNSUPPORTED_ANTIMERIDIAN, () -> {});
        assertEquals(View.VISIBLE, dialog.getButton(AlertDialog.BUTTON_NEGATIVE).getVisibility());
        assertEquals(View.VISIBLE, dialog.getButton(AlertDialog.BUTTON_POSITIVE).getVisibility());
        Button neutral = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
        assertTrue(neutral == null || neutral.getVisibility() == View.GONE);
        TextView msg = dialog.findViewById(android.R.id.message);
        assertNotNull(msg);
        String msgText = msg.getText().toString().toLowerCase(java.util.Locale.US);
        assertFalse(msgText.contains("proceeding anyway"));
        assertFalse(msgText.contains("freeze"));
    }

    @Test
    public void overrideMultiPatchFallbackPreservesElevatedBudget() {
        RoutedJourney longRoute = singleTripJourney(-6.20d, 106.50d, -6.20d, 107.05d, 1200L);

        FollowCamera.PlanResult defaultFallback = TimelapseActivity.planFollowMultiPatchFallback(
                longRoute, FRAMES_15S, FPS, FollowCamera.DEFAULT_CONFIG, chrome);
        assertFalse(defaultFallback.isSuccess());

        FollowCamera.PlanResult overrideFallback = TimelapseActivity.planFollowMultiPatchFallback(
                longRoute, FRAMES_15S, FPS, FollowCamera.OVERRIDE_CONFIG, chrome);
        assertTrue(overrideFallback.isSuccess());
        assertFalse(overrideFallback.plan.singleAtlas);
        assertEquals(FollowCamera.OVERRIDE_MAX_PATCH_COUNT,
                overrideFallback.plan.config.maxPatchCount);
        assertEquals(FollowCamera.OVERRIDE_MAX_TOTAL_BITMAP_BYTES,
                overrideFallback.plan.config.maxTotalBytes);
        assertEquals(FollowCamera.MAX_SNAPSHOT_DIM_PX,
                overrideFallback.plan.config.maxPatchWidthPx);
        assertEquals(FollowCamera.MAX_SNAPSHOT_DIM_PX,
                overrideFallback.plan.config.maxPatchHeightPx);
    }

    @Test
    public void timelapseActivityAndStringsRemoveProceedWarningAndWireAutoOverride()
            throws Exception {
        String activitySource = read("src/main/java/com/bydwatch/companion/ui/TimelapseActivity.java");
        assertTrue(activitySource.contains("FollowCamera.validateCaptureBudget"));
        assertTrue(activitySource.contains("FollowCamera.OVERRIDE_CONFIG"));
        assertTrue(activitySource.contains("plan.config"));
        assertTrue(activitySource.contains("planFollowWithAutoOverride"));
        assertTrue(activitySource.contains("handleFollowCaptureFailure"));
        assertFalse("capture path must not hardcode MAX_TOTAL_BITMAP_BYTES",
                activitySource.contains("FollowCamera.MAX_TOTAL_BITMAP_BYTES"));
        assertFalse("fallback path must not hardcode MULTI_PATCH_FALLBACK_CONFIG",
                activitySource.contains("FollowCamera.MULTI_PATCH_FALLBACK_CONFIG"));
        assertFalse(activitySource.contains("timelapse_follow_export_proceed_anyway"));
        assertFalse(activitySource.contains("timelapse_follow_reason_extent_override_warning"));
        assertFalse(activitySource.contains("setNeutralButton"));
        assertFalse(activitySource.contains("canOfferFollowOverride"));

        String enStrings = read("src/main/res/values/strings.xml");
        assertFalse(enStrings.contains("timelapse_follow_export_proceed_anyway"));
        assertFalse(enStrings.contains("timelapse_follow_reason_extent_override_warning"));

        String idStrings = read("src/main/res/values-in/strings.xml");
        assertFalse(idStrings.contains("timelapse_follow_export_proceed_anyway"));
        assertFalse(idStrings.contains("timelapse_follow_reason_extent_override_warning"));

        String followSource = read("src/main/java/com/bydwatch/companion/ui/FollowCamera.java");
        assertFalse(followSource.contains("Proceed anyway"));
    }

    private static RoutedJourney singleTripJourney(double lat0, double lng0,
                                                   double lat1, double lng1, long durationSec) {
        List<JourneyTimeline.Point> pts = Arrays.asList(
                new JourneyTimeline.Point(0L, lat0, lng0),
                new JourneyTimeline.Point(durationSec, lat1, lng1));
        JourneyTimeline timeline = JourneyTimeline.of(pts, JourneyTimeline.DEFAULT_GAP_SECONDS);
        return RoutedJourney.of(timeline, Collections.singletonList(null));
    }

    private static RoutedJourney longConnectedEastJourney(double lat, double startLng,
                                                          double endLng, int segments) {
        List<JourneyTimeline.Point> pts = new ArrayList<>(segments + 1);
        List<List<double[]>> routes = new ArrayList<>(segments);
        for (int i = 0; i <= segments; i++) {
            double lng = startLng + (endLng - startLng) * (i / (double) segments);
            pts.add(new JourneyTimeline.Point(i * 600L, lat, lng));
            if (i > 0) routes.add(null);
        }
        JourneyTimeline timeline = JourneyTimeline.of(pts, JourneyTimeline.DEFAULT_GAP_SECONDS);
        return RoutedJourney.of(timeline, routes);
    }

    private static String read(String relative) throws Exception {
        File file = new File(relative);
        if (!file.isFile()) file = new File("app/" + relative);
        assertTrue("missing " + relative, file.isFile());
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }
}
