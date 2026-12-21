package xyz.etkn.tv;

import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class PhotoLogicTest {
    @Test
    public void buildsPhotoAndFaceUrlsAndScopedQueries() throws Exception {
        assertEquals("42", PhotoLogic.normalizeLibraryId("library-42"));
        assertEquals("http://10.0.0.2:8096/api/tv/Users/u1/Photos/99/Image?size=preview",
                PhotoLogic.imageUrl("http://10.0.0.2:8096", "/api/tv/Users/u1", 99, "preview"));
        assertEquals("http://10.0.0.2:8096/api/tv/Users/u1/Photos/Faces/77/Thumb",
                PhotoLogic.faceThumbUrl("http://10.0.0.2:8096", "/api/tv/Users/u1", 77));

        JSONObject personWithFace = new JSONObject().put("cover_face_id", 15).put("cover_asset_id", 88);
        assertTrue(PhotoLogic.personAvatarUrl("http://h", "/api/tv/Users/u1", personWithFace).endsWith("/Photos/Faces/15/Thumb"));

        JSONObject personFallback = new JSONObject().put("cover_face_id", 0).put("cover_asset_id", 88);
        assertTrue(PhotoLogic.personAvatarUrl("http://h", "/api/tv/Users/u1", personFallback).endsWith("/Photos/88/Image?size=small"));

        String query = PhotoLogic.listQuery(
                "/api/tv/Users/u1", "library-5", PhotoLogic.SORT_TAKEN_AT, "asc", 123L,
                60, 60, "海边", 9L, "中国", "浙江省", "杭州市", "2024-05-01T00:00:00Z", "2024-05-31T23:59:59Z");
        assertTrue(query.contains("library_id=5"));
        assertTrue(query.contains("sort=taken_at"));
        assertTrue(query.contains("order=asc"));
        assertTrue(query.contains("person_ids=9"));
        assertTrue(query.contains("start=60&limit=60"));
        assertTrue(query.contains("q="));
    }

    @Test
    public void formatsDatesMonthsPlacesAndExif() throws Exception {
        String[] range = PhotoLogic.monthDateRange("2024-02");
        assertEquals("2024-02-01T00:00:00Z", range[0]);
        assertEquals("2024-02-29T23:59:59Z", range[1]);
        assertEquals("2024年02月", PhotoLogic.formatMonthLabel("2024-02"));

        JSONObject photo = new JSONObject()
                .put("filename", "IMG_001.JPG")
                .put("taken_at", "2024-08-15T14:30:00Z")
                .put("loc_city", "杭州市")
                .put("loc_landmark", "西湖")
                .put("camera_make", "Sony")
                .put("camera_model", "ILCE-7M4")
                .put("focal_length", 35.0)
                .put("aperture", 1.8)
                .put("exposure_time", "1/250")
                .put("iso", 100)
                .put("width", 7008)
                .put("height", 4672)
                .put("file_size", 5 * 1024 * 1024L)
                .put("raw_companion_path", "/photos/IMG_001.ARW");

        assertEquals("2024-08-15 · 杭州市 · 西湖", PhotoLogic.shortCaption(photo));
        String exif = PhotoLogic.exifSummary(photo);
        assertTrue(exif.contains("Sony ILCE-7M4"));
        assertTrue(exif.contains("35mm"));
        assertTrue(exif.contains("f/1.8"));
        assertTrue(exif.contains("ISO 100"));
        assertTrue(exif.contains("RAW + JPG"));
    }

    @Test
    public void slideshowTransitionsPlayOrderAndBgmSync() {
        // 3:4 portrait is the default photo card ratio
        assertEquals(4f / 3f, PhotoLogic.aspectRatioForView(PhotoLogic.VIEW_PORTRAIT), 0.001f);
        assertEquals(3f / 4f, PhotoLogic.aspectRatioForView(PhotoLogic.VIEW_LANDSCAPE), 0.001f);
        assertEquals(1f, PhotoLogic.aspectRatioForView(PhotoLogic.VIEW_SQUARE), 0.001f);

        // Venetian blinds vertical & horizontal are first-class transitions
        assertEquals("blinds", PhotoLogic.resolveTransition("blinds", new Random(1)));
        assertEquals("blinds-h", PhotoLogic.resolveTransition("blinds-h", new Random(1)));
        String randomPick = PhotoLogic.resolveTransition("random", new Random(7));
        assertNotEquals("random", randomPick);
        assertNotEquals("none", randomPick);

        // BGM mode strictly follows slideshow sequential (2=loop) / random (1=shuffle)
        assertEquals(2, PhotoLogic.bgmModeForOrder(false));
        assertEquals(1, PhotoLogic.bgmModeForOrder(true));

        // Random play order preserves current photo at position 0 and visits every photo once
        List<Integer> shuffled = PhotoLogic.buildPlayOrder(8, 3, true, new Random(42));
        assertEquals(8, shuffled.size());
        assertEquals(Integer.valueOf(3), shuffled.get(0));
        Set<Integer> unique = new HashSet<>(shuffled);
        assertEquals(8, unique.size());

        List<Integer> seq = PhotoLogic.buildPlayOrder(5, 2, false, new Random(42));
        assertEquals(List.of(0, 1, 2, 3, 4), seq);
    }

    @Test
    public void photoBeautifyMathAnalyzesScenesAndTransformsPixelsConservatively() {
        // Preset normalization and strength clamping
        assertEquals(PhotoBeautifyMath.PRESET_AUTO, PhotoBeautifyMath.normalizePreset(null));
        assertEquals(PhotoBeautifyMath.PRESET_AUTO, PhotoBeautifyMath.normalizePreset("unknown"));
        assertEquals(PhotoBeautifyMath.PRESET_PORTRAIT, PhotoBeautifyMath.normalizePreset("portrait"));
        assertEquals(75, PhotoBeautifyMath.clampStrength(0));
        assertEquals(45, PhotoBeautifyMath.clampStrength(45));
        assertEquals(90, PhotoBeautifyMath.clampStrength(88));

        // Dark underexposed frame gets positive exposure & shadow lift
        int[] dark = makeSolidArgb(52, 52, 52, 64);
        PhotoBeautifyMath.Stats darkStats = PhotoBeautifyMath.analyzeArgbStats(dark, 8, 8);
        PhotoBeautifyMath.Adjustments darkAdj = PhotoBeautifyMath.computeAdjustments(darkStats, PhotoBeautifyMath.PRESET_AUTO);
        assertTrue("expected positive exposure boost", darkAdj.exposure > 0.1f);
        assertTrue("expected shadow lift", darkAdj.shadowLift > 0.2f);

        // Night frame with small bright lights stays conservatively capped
        int[] night = makeSolidArgb(12, 12, 16, 100);
        for (int i = 0; i < 4; i++) night[i] = 0xff000000 | (245 << 16) | (235 << 8) | 200;
        PhotoBeautifyMath.Stats nightStats = PhotoBeautifyMath.analyzeArgbStats(night, 10, 10);
        PhotoBeautifyMath.Adjustments nightAdj = PhotoBeautifyMath.computeAdjustments(nightStats, PhotoBeautifyMath.PRESET_AUTO);
        assertTrue("night exposure capped", nightAdj.exposure <= 0.22f);
        assertTrue("night shadow lift capped", nightAdj.shadowLift <= 0.24f);

        // Strong yellow indoor color cast produces dampened blue lift and red trim
        int[] warm = makeSolidArgb(170, 150, 95, 64);
        PhotoBeautifyMath.Stats warmStats = PhotoBeautifyMath.analyzeArgbStats(warm, 8, 8);
        PhotoBeautifyMath.Adjustments warmAdj = PhotoBeautifyMath.computeAdjustments(warmStats, PhotoBeautifyMath.PRESET_AUTO);
        assertTrue("blue WB gain", warmAdj.wbB > 1.04f && warmAdj.wbB <= 1.11f);
        assertTrue("red WB trim", warmAdj.wbR < 0.98f && warmAdj.wbR >= 0.91f);

        // CPU beautifier preserves alpha, lifts dark pixels, and produces valid RGB for every preset
        int[] dst = new int[dark.length];
        for (String preset : PhotoBeautifyMath.PRESET_KEYS) {
            if (PhotoBeautifyMath.PRESET_OFF.equals(preset)) continue;
            PhotoBeautifyMath.Adjustments adj = PhotoBeautifyMath.computeAdjustments(darkStats, preset);
            PhotoBeautifyMath.beautifyArgbCpu(dark, dst, dark.length, adj, 0.75f);
            int p = dst[0];
            assertEquals(0xff, (p >>> 24) & 0xff);
            int lumaOut = Math.round(0.2126f * ((p >>> 16) & 0xff)
                    + 0.7152f * ((p >>> 8) & 0xff)
                    + 0.0722f * (p & 0xff));
            assertTrue("dark image should brighten under preset " + preset, lumaOut > 55);
        }

        // Strength=0 leaves original pixels bit-for-bit intact
        int[] untouched = new int[warm.length];
        PhotoBeautifyMath.beautifyArgbCpu(warm, untouched, warm.length, warmAdj, 0f);
        assertArrayEquals(warm, untouched);
    }

    private static int[] makeSolidArgb(int r, int g, int b, int count) {
        int[] arr = new int[count];
        int color = 0xff000000 | ((r & 0xff) << 16) | ((g & 0xff) << 8) | (b & 0xff);
        java.util.Arrays.fill(arr, color);
        return arr;
    }
}
