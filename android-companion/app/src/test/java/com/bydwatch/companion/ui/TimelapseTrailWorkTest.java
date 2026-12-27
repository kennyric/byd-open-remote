package com.bydwatch.companion.ui;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.Assert.assertTrue;

public class TimelapseTrailWorkTest {
    @Test
    public void uniformVisibleLegsReuseTheirBucket() throws Exception {
        String exporter = new String(Files.readAllBytes(Paths.get(
                "src/main/java/com/bydwatch/companion/ui/TimelapseExporter.java")), StandardCharsets.UTF_8);
        assertTrue("Reuse uniform bucket before falling back to per-segment fade",
                exporter.contains("uniformBucket >= 0 ? uniformBucket"));
    }

    @Test
    public void hiddenUniformLegsRegisterOrderedColorsBeforeVertexLoop() throws Exception {
        String exporter = new String(Files.readAllBytes(Paths.get(
                "src/main/java/com/bydwatch/companion/ui/TimelapseExporter.java")), StandardCharsets.UTF_8);
        int start = exporter.indexOf("private static void drawTravelledTrail(");
        int loop = exporter.indexOf("for (int i = 1; i < count; i++)", start);
        String prefix = exporter.substring(start, loop);
        assertTrue("Uniform invisible legs must register ordered colors and bypass segment work",
                prefix.contains("prepared.orderedColors") && prefix.contains("continue;")
                        && prefix.contains("!visible") && prefix.contains("fadeBucket("));
    }

    @Test
    public void exportReusesCompletedLegColorsAndSkipsInvisiblePathGeometry() throws Exception {
        Path source = Paths.get("src/main/java/com/bydwatch/companion/ui/TimelapseExporter.java");
        if (!Files.isRegularFile(source)) source = Paths.get("app").resolve(source);
        String exporter = new String(Files.readAllBytes(source), StandardCharsets.UTF_8).replace("\r\n", "\n");
        int start = exporter.indexOf("private static void drawTravelledTrail(");
        int end = exporter.indexOf("static void drawEndCard(", start);
        String trail = exporter.substring(start, end);

        assertTrue("Both export modes must prepare a cache once, outside the frame callback",
                exporter.split("new TrailRenderCache\\(journey\\)", -1).length >= 3);
        assertTrue("Completed legs must reuse their original segment colors",
                trail.contains("prepared.colors[i]"));
        String visibleEndpointProjection = "if \\(visible\\) \\{\\s*if \\(prepared != null\\) \\{\\s*"
                + "projectMercatorPoint\\([^;()]*, b\\.lng, projection, to\\);\\s*\\} else \\{\\s*"
                + "projectPoint\\(b\\.lat, b\\.lng, projection, to\\);\\s*\\}\\s*\\} else \\{\\s*"
                + "to\\[0\\] = from\\[0\\];\\s*to\\[1\\] = from\\[1\\];\\s*\\}";
        assertTrue("Off-screen completed legs must skip endpoint projection and path geometry",
                Pattern.compile(visibleEndpointProjection).matcher(trail).find()
                        && trail.contains("if (visible) {\n                        casing.moveTo")
                        && trail.contains("if (visible) {\n                    activeCasing.lineTo"));
    }

    @Test
    public void trailReusesViewportProjectionAcrossVertices() throws Exception {
        Path source = Paths.get("src/main/java/com/bydwatch/companion/ui/TimelapseExporter.java");
        if (!Files.isRegularFile(source)) source = Paths.get("app").resolve(source);
        String exporter = new String(Files.readAllBytes(source), StandardCharsets.UTF_8).replace("\r\n", "\n");
        int start = exporter.indexOf("private static void drawTravelledTrail(");
        int end = exporter.indexOf("static void drawEndCard(", start);
        String trail = exporter.substring(start, end);
        int legLoop = trail.indexOf("for (RoutedJourney.TrailLeg leg : trailLegs)");
        int vertexLoop = trail.indexOf("for (int i = 1; i < count; i++)", legLoop);

        Matcher context = Pattern.compile(
                "\\b(\\w+)\\s+(\\w+)\\s*=\\s*new\\s+\\1\\(bounds,\\s*WIDTH,\\s*height,\\s*unwrap\\);")
                .matcher(trail.substring(0, legLoop));
        assertTrue("Prepare a viewport projection context once per trail render to avoid recomputing "
                + "north/south Mercator values for each projected vertex", context.find());
        String projection = context.group(2);
        assertTrue("Both the initial vertex and subsequent vertices must reuse the viewport projection context",
                trail.substring(legLoop, vertexLoop)
                        .contains("projectPoint(a.lat, a.lng, " + projection + ", from);")
                        && trail.substring(vertexLoop)
                        .contains("projectPoint(b.lat, b.lng, " + projection + ", to);"));
    }

    @Test
    public void completedLegVerticesReuseCachedMercatorLatitudes() throws Exception {
        Path source = Paths.get("src/main/java/com/bydwatch/companion/ui/TimelapseExporter.java");
        if (!Files.isRegularFile(source)) source = Paths.get("app").resolve(source);
        String exporter = new String(Files.readAllBytes(source), StandardCharsets.UTF_8).replace("\r\n", "\n");
        int cacheStart = exporter.indexOf("private static final class PreparedTrailLeg");
        int preparationStart = exporter.indexOf("for (int i = 0; i < leg.vertices.size(); i++)", cacheStart);
        String preparation = exporter.substring(preparationStart, exporter.indexOf("minLat = south;", preparationStart));
        int trailStart = exporter.indexOf("private static void drawTravelledTrail(", cacheStart);
        String trail = exporter.substring(trailStart, exporter.indexOf("static void drawEndCard(", trailStart));

        Matcher cachedLatitude = Pattern.compile(
                "\\b(\\w+)\\[i\\]\\s*=\\s*(?:FollowCamera\\.)?mercY\\(vertex\\.lat\\)")
                .matcher(preparation);
        boolean reusesCachedLatitude = false;
        while (cachedLatitude.find()) {
            String field = "prepared\\." + cachedLatitude.group(1);
            reusesCachedLatitude |= usesCachedMercatorEndpoint(trail, "from", "a", field + "\\[0\\]")
                    && usesCachedMercatorEndpoint(trail, "to", "b", field + "\\[i\\]");
        }

        assertTrue("Completed-leg Mercator latitudes must be prepared per vertex in the export cache "
                + "and reused for both endpoints; raw latitude projection must be limited to uncached legs",
                reusesCachedLatitude);
    }

    @Test
    public void trailProjectsVerticesIntoTwoReusablePointBuffers() throws Exception {
        Path source = Paths.get("src/main/java/com/bydwatch/companion/ui/TimelapseExporter.java");
        if (!Files.isRegularFile(source)) source = Paths.get("app").resolve(source);
        String exporter = new String(Files.readAllBytes(source), StandardCharsets.UTF_8).replace("\r\n", "\n");
        int start = exporter.indexOf("private static void drawTravelledTrail(");
        int end = exporter.indexOf("static void drawEndCard(", start);
        String trail = exporter.substring(start, end);
        int legLoop = trail.indexOf("for (RoutedJourney.TrailLeg leg : trailLegs)");
        int vertexLoop = trail.indexOf("for (int i = 1; i < count; i++)", legLoop);
        assertTrue("Find the trail leg and vertex loops", legLoop >= 0 && vertexLoop > legLoop);

        String beforeLegs = trail.substring(0, legLoop);
        String pointBuffer = "\\s*=\\s*new\\s+float\\s*\\[\\s*2\\s*\\]\\s*;";
        assertTrue("drawTravelledTrail must allocate exactly two reusable float[2] point buffers before the leg loop",
                trail.split("\\bnew\\s+float\\s*\\[", -1).length - 1 == 2
                        && Pattern.compile("\\bfloat\\s*\\[\\s*\\]\\s+from" + pointBuffer).matcher(beforeLegs).find()
                        && Pattern.compile("\\bfloat\\s*\\[\\s*\\]\\s+to" + pointBuffer).matcher(beforeLegs).find());

        String initialVertex = trail.substring(legLoop, vertexLoop);
        String subsequentVertices = trail.substring(vertexLoop);
        assertTrue("Both cached and uncached vertex projection must write into the reusable point buffers",
                projectsIntoPointBuffer(initialVertex, "a", "from")
                        && projectsIntoPointBuffer(subsequentVertices, "b", "to"));

        assertTrue("Trail vertex projection must avoid the array-returning projection overloads",
                !Pattern.compile("\\bproject(?:Mercator)?Point\\s*\\("
                                + "(?![^;()]*,\\s*projection\\s*,\\s*(?:from|to)\\s*\\))")
                        .matcher(trail.substring(legLoop)).find());
    }

    private static boolean projectsIntoPointBuffer(String source, String vertex, String buffer) {
        String destination = ",\\s*" + vertex + "\\.lng\\s*,\\s*projection\\s*,\\s*" + buffer + "\\s*\\)";
        return Pattern.compile("\\bprojectPoint(?:Into)?\\s*\\(\\s*" + vertex + "\\.lat\\s*" + destination)
                        .matcher(source).find()
                && Pattern.compile("\\bprojectMercatorPoint(?:Into)?\\s*\\([^;()]*" + destination)
                        .matcher(source).find();
    }

    private static boolean usesCachedMercatorEndpoint(String trail, String endpoint, String vertex,
                                                       String cachedLatitude) {
        String destination = ",\\s*" + vertex + "\\.lng,\\s*projection,\\s*" + endpoint + "\\);";
        String cachedProjection = "projectMercatorPoint\\([^;()]*" + cachedLatitude
                + "[^;()]*" + destination;
        String rawProjection = "projectPoint\\(" + vertex + "\\.lat" + destination;
        return Pattern.compile("if \\(prepared != null\\) \\{\\s*" + cachedProjection
                + "\\s*\\} else \\{\\s*" + rawProjection + "\\s*\\}").matcher(trail).find();
    }
}
