package com.bydwatch.companion.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.TextView;

import androidx.appcompat.widget.SwitchCompat;

import com.bydwatch.companion.R;
import com.bydwatch.companion.model.JourneyTimeline;
import com.bydwatch.companion.model.LocationMath;
import com.bydwatch.companion.model.RoutedJourney;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(qualifiers = "en")
public class TimelapseFollowPacingTest {

    private static final int FPS = TimelapseExporter.FPS;
    private static final int FRAMES_15S = 15 * FPS;
    private static final int FRAMES_5S = 5 * FPS;

    private Context themedContext;
    private TimelapseExporter.ChromeLayout chrome;

    @Before
    public void setUp() {
        themedContext = new ContextThemeWrapper(
                RuntimeEnvironment.getApplication(), R.style.Theme_BydWatch);
        chrome = TimelapseExporter.chromeLayout(TimelapseExporter.WIDTH, TimelapseExporter.HEIGHT);
    }

    @Test
    public void followUsesTravelTimeAndPullsBackForTheFullRoute() {
        RoutedJourney trip = singleTripJourney(-6.2, 106.8, -6.2, 106.86, 10333L);
        View dialog = inflateExportDialog();
        TimelapseActivity.bindExportDialog(dialog, trip, FollowCamera.Mode.FOLLOW, false);
        EditText input = dialog.findViewById(R.id.etExportDurationSeconds);
        assertEquals("15", input.getText().toString());
        assertTrue(dialog.findViewById(R.id.btnPreset15s).isSelected());
        FollowCamera.PlanResult result = FollowCamera.planExport(trip, FRAMES_15S, FPS,
                FollowCamera.OVERRIDE_CONFIG.withCalmerFollow(true), chrome);
        assertTrue(result.isSuccess());
        assertEquals(13.474840071745337, result.plan.frameViewports[0].zoom, 1e-6);
        assertTrue(result.plan.frameViewports[FRAMES_15S - 1].zoom < result.plan.frameViewports[0].zoom);
        View longer = inflateExportDialog();
        TimelapseActivity.bindExportDialog(longer,
                singleTripJourney(-6.2, 106.8, -6.2, 106.86, 10401L), FollowCamera.Mode.FOLLOW, false);
        EditText longerInput = longer.findViewById(R.id.etExportDurationSeconds);
        assertEquals("30", longerInput.getText().toString());
    }

    @Test
    public void recommendationBoundariesMatchTarget40xRoundedUpTo15s() {
        TimelapseActivity.ExportDurationRecommendation zero =
                TimelapseActivity.recommendExportDuration(0L);
        assertEquals(15, zero.recommendedSeconds);
        assertEquals(15L, zero.uncappedSeconds);
        assertFalse(zero.tooLongForSocialClip);

        TimelapseActivity.ExportDurationRecommendation oneMin =
                TimelapseActivity.recommendExportDuration(60L);
        assertEquals(15, oneMin.recommendedSeconds);
        assertEquals(15L, oneMin.uncappedSeconds);
        assertEquals(4, oneMin.effectiveSpeedX);
        assertFalse(oneMin.tooLongForSocialClip);

        TimelapseActivity.ExportDurationRecommendation tenMin =
                TimelapseActivity.recommendExportDuration(600L);
        assertEquals(15, tenMin.recommendedSeconds);
        assertEquals(15L, tenMin.uncappedSeconds);
        assertEquals(40, tenMin.effectiveSpeedX);
        assertFalse(tenMin.tooLongForSocialClip);

        TimelapseActivity.ExportDurationRecommendation tenMinPlusOne =
                TimelapseActivity.recommendExportDuration(601L);
        assertEquals(30, tenMinPlusOne.recommendedSeconds);
        assertEquals(30L, tenMinPlusOne.uncappedSeconds);
        assertFalse(tenMinPlusOne.tooLongForSocialClip);

        TimelapseActivity.ExportDurationRecommendation twentyMin =
                TimelapseActivity.recommendExportDuration(1200L);
        assertEquals(30, twentyMin.recommendedSeconds);
        assertEquals(30L, twentyMin.uncappedSeconds);
        assertFalse(twentyMin.tooLongForSocialClip);

        TimelapseActivity.ExportDurationRecommendation twentyMinPlusOne =
                TimelapseActivity.recommendExportDuration(1201L);
        assertEquals(45, twentyMinPlusOne.recommendedSeconds);
        assertEquals(45L, twentyMinPlusOne.uncappedSeconds);
        assertFalse(twentyMinPlusOne.tooLongForSocialClip);

        TimelapseActivity.ExportDurationRecommendation fortyMin =
                TimelapseActivity.recommendExportDuration(2400L);
        assertEquals(60, fortyMin.recommendedSeconds);
        assertEquals(60L, fortyMin.uncappedSeconds);
        assertFalse(fortyMin.tooLongForSocialClip);

        // 56.35-min leg (3381s) -> 90s (~38x)
        TimelapseActivity.ExportDurationRecommendation leg5635 =
                TimelapseActivity.recommendExportDuration(singleTripJourney(
                        -6.20d, 106.80d, -6.10d, 106.90d, 3381L));
        assertEquals(90, leg5635.recommendedSeconds);
        assertEquals(90L, leg5635.uncappedSeconds);
        assertEquals(38, leg5635.effectiveSpeedX);
        assertFalse(leg5635.tooLongForSocialClip);

        TimelapseActivity.ExportDurationRecommendation eightyMin =
                TimelapseActivity.recommendExportDuration(4800L);
        assertEquals(120, eightyMin.recommendedSeconds);
        assertEquals(120L, eightyMin.uncappedSeconds);
        assertEquals(40, eightyMin.effectiveSpeedX);
        assertFalse(eightyMin.tooLongForSocialClip);

        TimelapseActivity.ExportDurationRecommendation eightyMinPlusOne =
                TimelapseActivity.recommendExportDuration(4801L);
        assertEquals(120, eightyMinPlusOne.recommendedSeconds);
        assertEquals(135L, eightyMinPlusOne.uncappedSeconds);
        assertTrue(eightyMinPlusOne.tooLongForSocialClip);

        // 25h range (90000s) -> uncapped 2250s, clamped 120s (~750x), flagged too long
        TimelapseActivity.ExportDurationRecommendation range25h =
                TimelapseActivity.recommendExportDuration(singleTripJourney(
                        -6.20d, 106.80d, -6.10d, 106.90d, 90_000L));
        assertEquals(120, range25h.recommendedSeconds);
        assertEquals(2250L, range25h.uncappedSeconds);
        assertEquals(750, range25h.effectiveSpeedX);
        assertTrue(range25h.tooLongForSocialClip);
    }

    @Test
    public void exportDialogPresetsStayInSyncWithTypedDuration() {
        assertArrayEquals(new int[]{15, 30, 60, 90, 120}, TimelapseActivity.EXPORT_DURATIONS_SEC);
        assertEquals(Integer.valueOf(5), TimelapseActivity.parseCustomExportSeconds("5"));
        assertEquals(Integer.valueOf(120), TimelapseActivity.parseCustomExportSeconds("120"));
        assertNull(TimelapseActivity.parseCustomExportSeconds("4"));
        assertNull(TimelapseActivity.parseCustomExportSeconds("121"));

        // 56.35-min leg prefills 90s and selects btnPreset90s
        View content5635 = inflateExportDialog();
        TimelapseActivity.bindExportDialog(
                content5635,
                singleTripJourney(-6.20d, 106.80d, -6.10d, 106.90d, 3381L),
                FollowCamera.Mode.OVERVIEW,
                false);

        ViewGroup presetRow = content5635.findViewById(R.id.rowExportPresets);
        assertNotNull(presetRow);
        assertEquals(5, presetRow.getChildCount());
        int[] expectedTags = {15, 30, 60, 90, 120};
        for (int i = 0; i < expectedTags.length; i++) {
            assertEquals(expectedTags[i],
                    TimelapseActivity.exportSecondsForPresetChip(presetRow.getChildAt(i)));
        }

        EditText input = content5635.findViewById(R.id.etExportDurationSeconds);
        assertEquals("90", input.getText().toString());
        assertFalse(content5635.findViewById(R.id.btnPreset15s).isSelected());
        assertFalse(content5635.findViewById(R.id.btnPreset30s).isSelected());
        assertFalse(content5635.findViewById(R.id.btnPreset60s).isSelected());
        assertTrue(content5635.findViewById(R.id.btnPreset90s).isSelected());
        assertFalse(content5635.findViewById(R.id.btnPreset120s).isSelected());

        // Clicking 60s preset updates input and moves selection
        content5635.findViewById(R.id.btnPreset60s).performClick();
        assertEquals("60", input.getText().toString());
        assertTrue(content5635.findViewById(R.id.btnPreset60s).isSelected());
        assertFalse(content5635.findViewById(R.id.btnPreset90s).isSelected());

        // Typing custom non-preset value clears selection; typing preset value re-selects it
        input.setText("75");
        for (int i = 0; i < presetRow.getChildCount(); i++) {
            assertFalse("no preset should be selected for 75s", presetRow.getChildAt(i).isSelected());
        }
        input.setText("30");
        assertTrue(content5635.findViewById(R.id.btnPreset30s).isSelected());
        assertFalse(content5635.findViewById(R.id.btnPreset60s).isSelected());

        // 25-min leg (1500s) -> 45s (non-preset), no chip selected
        View content25m = inflateExportDialog();
        TimelapseActivity.bindExportDialog(
                content25m,
                singleTripJourney(-6.20d, 106.80d, -6.10d, 106.90d, 1500L),
                FollowCamera.Mode.OVERVIEW,
                false);
        EditText input25m = content25m.findViewById(R.id.etExportDurationSeconds);
        ViewGroup presetRow25m = content25m.findViewById(R.id.rowExportPresets);
        assertEquals("45", input25m.getText().toString());
        for (int i = 0; i < presetRow25m.getChildCount(); i++) {
            assertFalse("no preset should be selected for 45s",
                    presetRow25m.getChildAt(i).isSelected());
        }

    }

    @Test
    public void followDialogShowsRouteAndRecommendationAboveDurationControls() {
        ViewGroup content = (ViewGroup) inflateExportDialog();
        TimelapseActivity.bindExportDialog(content,
                singleTripJourney(0d, 106.8d, 0d, 107.052d, 3381L),
                FollowCamera.Mode.FOLLOW, false);

        TextView summary = view(content, "tvExportRouteSummary");
        ViewGroup card = view(content, "cardExportRecommendation");
        TextView label = view(content, "tvExportRecommendationLabel");
        TextView seconds = view(content, "tvExportRecommendationSeconds");
        TextView detail = view(content, "tvExportRecommendationDetail");
        assertEquals("Follow car · 28 km · 56 min", summary.getText().toString());
        assertEquals("RECOMMENDED FOR THIS ROUTE", label.getText().toString());
        assertSame(card, label.getParent());
        assertSame(seconds.getParent(), detail.getParent());
        assertSame(card, ((View) seconds.getParent()).getParent());
        assertEquals("15 sec", seconds.getText().toString());
        assertEquals("about 260× speed\nfor a 56-minute drive", detail.getText().toString());
        assertTrue(seconds.getTextSize() > label.getTextSize());
        assertTrue(seconds.getTextSize() > detail.getTextSize());
        assertEquals(Gravity.END, detail.getGravity() & Gravity.RELATIVE_HORIZONTAL_GRAVITY_MASK);
        assertEquals(themedContext.getColor(R.color.accent_emerald), label.getCurrentTextColor());

        TextView durationLabel = view(content, "tvExportDurationLabel");
        ViewGroup inputPanel = view(content, "rowExportDurationInput");
        TextView unit = view(content, "tvExportDurationUnit");
        View input = content.findViewById(R.id.etExportDurationSeconds);
        assertEquals("Export duration", durationLabel.getText().toString());
        assertEquals("seconds", unit.getText().toString());
        assertNotNull(inputPanel.getBackground());
        assertBefore(inputPanel, input, unit);
        assertBefore(content, summary, card);
        assertBefore(content, card, durationLabel);
        assertBefore(content, durationLabel, inputPanel);
        View presets = content.findViewById(R.id.rowExportPresets);
        View brandingDivider = view(content, "dividerExportBranding");
        View branding = view(content, "rowExportBranding");
        assertBefore(content, inputPanel, presets);
        assertBefore(content, presets, brandingDivider);
        assertBefore(content, brandingDivider, branding);
    }

    @Test
    public void longRangeShowsMaxAndAmberWarningInsteadOfRecommendation() {
        View content = inflateExportDialog();
        TimelapseActivity.bindExportDialog(content,
                singleTripJourney(0d, 106.8d, 0d, 107.052d, 100_000L),
                FollowCamera.Mode.FOLLOW, true);
        TextView summary = view(content, "tvExportRouteSummary");
        TextView label = view(content, "tvExportRecommendationLabel");
        TextView seconds = view(content, "tvExportRecommendationSeconds");
        TextView detail = view(content, "tvExportRecommendationDetail");
        TextView warning = view(content, "tvExportRecommendationWarning");
        EditText input = content.findViewById(R.id.etExportDurationSeconds);
        assertEquals("Follow car · 28 km · 27 h 47 min", summary.getText().toString());
        assertEquals(View.GONE, label.getVisibility());
        assertEquals(View.GONE, detail.getVisibility());
        assertEquals("120 sec max", seconds.getText().toString());
        assertEquals(View.VISIBLE, warning.getVisibility());
        assertEquals(themedContext.getColor(R.color.accent_amber), warning.getCurrentTextColor());
        String message = warning.getText().toString().toLowerCase(Locale.US);
        assertTrue(message.contains("too long for a social clip"));
        assertTrue(message.contains("one trip"));
        assertFalse(message.contains("recommended"));
        assertEquals("120", input.getText().toString());
        assertTrue(content.findViewById(R.id.btnPreset120s).isSelected());
    }

    @Test
    public void calmerFollowToggleAbsentAndBrandingWorksInFollowAndOverview() {
        String pkg = themedContext.getPackageName();
        assertEquals(0, themedContext.getResources().getIdentifier(
                "dividerExportCalmerFollow", "id", pkg));
        assertEquals(0, themedContext.getResources().getIdentifier(
                "rowExportCalmerFollow", "id", pkg));
        assertEquals(0, themedContext.getResources().getIdentifier(
                "switchExportCalmerFollow", "id", pkg));

        View followContent = inflateExportDialog();
        TimelapseActivity.bindExportDialog(
                followContent,
                singleTripJourney(-6.20d, 106.80d, -6.19d, 106.81d, 600L),
                FollowCamera.Mode.FOLLOW,
                false);
        assertEquals(View.VISIBLE, view(followContent, "dividerExportBranding").getVisibility());
        SwitchCompat followBranding = followContent.findViewById(R.id.switchExportBranding);
        assertNotNull(followBranding);
        assertFalse(followBranding.isChecked());
        followBranding.performClick();
        assertTrue(followBranding.isChecked());

        View overviewContent = inflateExportDialog();
        TimelapseActivity.bindExportDialog(
                overviewContent,
                singleTripJourney(-6.20d, 106.80d, -6.19d, 106.81d, 600L),
                FollowCamera.Mode.OVERVIEW,
                true);
        assertEquals(View.VISIBLE, view(overviewContent, "dividerExportBranding").getVisibility());
        SwitchCompat overviewBranding = overviewContent.findViewById(R.id.switchExportBranding);
        assertNotNull(overviewBranding);
        assertTrue(overviewBranding.isChecked());
        overviewBranding.performClick();
        assertFalse(overviewBranding.isChecked());
        TextView summary = view(overviewContent, "tvExportRouteSummary");
        assertEquals("Overview · 2 km · 10 min", summary.getText().toString());
        EditText input = overviewContent.findViewById(R.id.etExportDurationSeconds);
        assertEquals("15", input.getText().toString());
    }

    @Test
    public void calmerFollowUsesMotionLimitedZoomAndPreservesSilentOverride() {
        assertEquals(FollowCamera.FOLLOW_ZOOM, FollowCamera.CALMER_FOLLOW_ZOOM, 1e-9d);
        assertSame(FollowCamera.DEFAULT_CONFIG, FollowCamera.DEFAULT_CONFIG.withCalmerFollow(false));
        assertSame(FollowCamera.OVERRIDE_CONFIG, FollowCamera.OVERRIDE_CONFIG.withCalmerFollow(false));

        FollowCamera.Viewport calmerEq = FollowCamera.resolveExportViewport(0d, 106.8d, true);
        double calmerSpanMeters = LocationMath.distanceMeters(
                calmerEq.targetLat, calmerEq.bounds[1], calmerEq.targetLat, calmerEq.bounds[3]);
        assertEquals(3300d, calmerSpanMeters, 10d);
        assertEquals(FollowCamera.CALMER_FOLLOW_ZOOM, calmerEq.zoom, 1e-9d);
        assertEquals(0.5d, calmerEq.anchorX, 1e-9d);
        assertEquals(0.43d, calmerEq.anchorY, 1e-9d);

        FollowCamera.Viewport normalEq = FollowCamera.resolveExportViewport(0d, 106.8d, false);
        double normalSpanMeters = LocationMath.distanceMeters(
                normalEq.targetLat, normalEq.bounds[1], normalEq.targetLat, normalEq.bounds[3]);
        assertEquals(3300d, normalSpanMeters, 5d);
        assertEquals(FollowCamera.FOLLOW_ZOOM, normalEq.zoom, 1e-9d);

        RoutedJourney shortRoute = singleTripJourney(-6.20d, 106.80d, -6.195d, 106.805d, 300L);
        FollowCamera.PlannerConfig calmerConfig = FollowCamera.DEFAULT_CONFIG.withCalmerFollow(true);
        assertTrue(calmerConfig.calmerFollow);
        FollowCamera.PlanResult planResult = FollowCamera.planExport(
                shortRoute, FRAMES_15S, FPS, calmerConfig, chrome);
        assertTrue(planResult.isSuccess());
        FollowCamera.Plan plan = planResult.plan;
        assertTrue(plan.config.calmerFollow);
        int animationFrames = TimelapseExporter.animationFrames(FRAMES_15S, FPS);
        double compression = shortRoute.activeDurationSeconds() / (animationFrames / (double) FPS);
        double ramp = Math.log10(compression / 10d) / 3d;
        double expectedScale = 1d + 2d * ramp;
        double expectedZoom = FollowCamera.CALMER_FOLLOW_ZOOM - Math.log(expectedScale) / Math.log(2d);
        assertEquals(expectedScale, plan.profile.scale, 1e-9d);
        assertEquals(1d + 7d * ramp, plan.profile.comfortScale, 1e-9d);
        for (int f = 0; f < animationFrames; f++) {
            assertEquals(expectedZoom, plan.frameViewports[f].zoom, 1e-9d);
        }
        assertTrue(plan.frameViewports[FRAMES_15S - 1].zoom <= expectedZoom + 1e-9d);

        // Captured patch validation accepts adaptive bounds and rejects standard Follow bounds.
        FollowCamera.PatchSpec spec = plan.patches.get(0);
        Bitmap validBmp = Bitmap.createBitmap(spec.pixelWidth, spec.pixelHeight, Bitmap.Config.ARGB_8888);
        assertNull(FollowCamera.validateCapturedPatch(
                spec, validBmp, spec.bounds(), plan.viewportsForPatch(0), plan.config));
        FollowCamera.PatchSpec narrowSpec = FollowCamera.planExport(
                shortRoute, FRAMES_15S, FPS, FollowCamera.DEFAULT_CONFIG, chrome).plan.patches.get(0);
        assertEquals(FollowCamera.FailureReason.COVERAGE_MISMATCH,
                FollowCamera.validateCapturedPatch(
                        spec, validBmp, narrowSpec.bounds(), plan.viewportsForPatch(0), plan.config));
        validBmp.recycle();

        // Force the silent override through a budget limit, not the old fixed-zoom route size.
        RoutedJourney veryLongRoute = singleTripJourney(-6.20d, 106.00d, -6.20d, 107.30d, 2400L);
        FollowCamera.PlannerConfig restricted = new FollowCamera.PlannerConfig(
                calmerConfig.maxAtlasDimPx, calmerConfig.maxAtlasBytes, calmerConfig.maxPatchWidthPx,
                calmerConfig.maxPatchHeightPx, 0, calmerConfig.maxTotalBytes,
                calmerConfig.pixelRatio, false, true);
        FollowCamera.PlanResult defaultAttempt = TimelapseActivity.planFollowAttempt(
                veryLongRoute, FRAMES_15S, FPS, restricted, chrome);
        assertFalse(defaultAttempt.isSuccess());
        assertTrue(defaultAttempt.budgetFailure);

        TimelapseActivity.FollowPlanResolution resolution =
                TimelapseActivity.planFollowWithAutoOverride(
                        veryLongRoute, FRAMES_15S, FPS, restricted, false, chrome);
        assertTrue("expected calmer override retry to succeed, got "
                        + resolution.result.failureReason + " (" + resolution.result.detail + ")",
                resolution.result.isSuccess());
        assertEquals(2, resolution.attemptCount);
        assertTrue(resolution.usedOverrideBudget);
        assertTrue(resolution.result.plan.config.calmerFollow);
        assertEquals(FollowCamera.OVERRIDE_MAX_PATCH_COUNT,
                resolution.result.plan.config.maxPatchCount);
        assertEquals(1.5d, resolution.result.plan.profile.scale, 1e-9d);
        assertEquals(FollowCamera.CALMER_FOLLOW_ZOOM - Math.log(1.5d) / Math.log(2d),
                resolution.result.plan.profile.zoom, 1e-9d);
        assertEquals(resolution.result.plan.profile.zoom,
                resolution.result.plan.frameViewports[0].zoom, 1e-9d);
    }

    @Test
    public void calmerFollowCapsHeadingChangeAt5DegWhileOverviewStays10Deg() throws Exception {
        assertEquals(10d, TimelapseExporter.HEADING_MAX_STEP_DEG, 0d);
        assertEquals(10d, TimelapseExporter.followHeadingMaxStepDeg(false), 0d);
        assertEquals(5d, TimelapseExporter.followHeadingMaxStepDeg(true), 0d);

        // Sharp 90° corner: 1 km north then 1 km east in 60s.
        RoutedJourney cornerJourney = RoutedJourney.of(
                JourneyTimeline.of(Arrays.asList(
                        new JourneyTimeline.Point(0L, 0d, 0d),
                        new JourneyTimeline.Point(30L, 0.009d, 0d),
                        new JourneyTimeline.Point(60L, 0.009d, 0.009d)),
                        JourneyTimeline.DEFAULT_GAP_SECONDS),
                Arrays.asList(null, null));

        float[] calmerHeadings = TimelapseExporter.computeSmoothHeadings(
                cornerJourney, FRAMES_5S, FPS, TimelapseExporter.followHeadingMaxStepDeg(true));
        float[] standardFollowHeadings = TimelapseExporter.computeSmoothHeadings(
                cornerJourney, FRAMES_5S, FPS, TimelapseExporter.followHeadingMaxStepDeg(false));
        float[] overviewHeadings = TimelapseExporter.computeSmoothHeadings(
                cornerJourney, FRAMES_5S, FPS);

        assertArrayEquals(overviewHeadings, standardFollowHeadings, 0f);

        double maxCalmerStep = maxAdjacentStep(calmerHeadings);
        double maxOverviewStep = maxAdjacentStep(overviewHeadings);
        assertTrue("calmer follow must cap step at 5 deg/frame, got " + maxCalmerStep,
                maxCalmerStep <= 5.01d);
        assertTrue("calmer follow test route must actually hit cap (>4 deg), got " + maxCalmerStep,
                maxCalmerStep > 4.0d);
        assertTrue("overview must stay unchanged at 10 deg/frame (>5.5 deg), got " + maxOverviewStep,
                maxOverviewStep > 5.5d);
        assertTrue("overview must not exceed 10 deg/frame, got " + maxOverviewStep,
                maxOverviewStep <= 10.01d);

        String exporterSource = read("src/main/java/com/bydwatch/companion/ui/TimelapseExporter.java");
        assertTrue(exporterSource.contains("computeFollowHeadings(journey, plan, totalFrames, FPS), listener"));
        assertTrue(exporterSource.contains("HEADING_MAX_STEP_DEG"));
    }

    private static <T extends View> T view(View content, String name) {
        int id = content.getResources().getIdentifier(name, "id", content.getContext().getPackageName());
        T result = content.findViewById(id);
        assertNotNull("Missing " + name, result);
        return result;
    }

    private static void assertBefore(ViewGroup parent, View first, View second) {
        int firstIndex = parent.indexOfChild(first);
        assertTrue(firstIndex >= 0 && firstIndex < parent.indexOfChild(second));
    }

    private View inflateExportDialog() {
        return LayoutInflater.from(themedContext).inflate(R.layout.dialog_timelapse_export, null);
    }

    private static double maxAdjacentStep(float[] headings) {
        double max = 0d;
        for (int i = 1; i < headings.length; i++) {
            double delta = Math.abs(LocationMath.shortestAngleDelta(headings[i - 1], headings[i]));
            if (delta > max) max = delta;
        }
        return max;
    }

    private static RoutedJourney singleTripJourney(double lat0, double lng0,
                                                   double lat1, double lng1, long durationSec) {
        long maxLegSec = 600L;
        int legs = Math.max(1, (int) Math.ceil(durationSec / (double) maxLegSec));
        java.util.ArrayList<JourneyTimeline.Point> pts = new java.util.ArrayList<>(legs + 1);
        java.util.ArrayList<List<double[]>> routes = new java.util.ArrayList<>(legs);
        for (int i = 0; i <= legs; i++) {
            long ts = Math.round(durationSec * (i / (double) legs));
            double f = i / (double) legs;
            pts.add(new JourneyTimeline.Point(
                    ts,
                    lat0 + (lat1 - lat0) * f,
                    lng0 + (lng1 - lng0) * f));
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
