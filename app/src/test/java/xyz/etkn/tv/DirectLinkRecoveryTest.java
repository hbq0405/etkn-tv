package xyz.etkn.tv;

import android.net.Uri;
import android.os.Bundle;
import androidx.media3.common.PlaybackException;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.HttpDataSource;
import java.io.IOException;
import java.util.Collections;
import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
public class DirectLinkRecoveryTest {
    private static final String OSM_SERVER = "https://osm.example.com";
    private static final String OSM_MEDIA_URL = "https://osm.example.com/api/tv/Videos/item-1/stream?X-Emby-Token=secret";
    private static final String CDN_URL = "https://cdn-115.example.net/file/video.mkv?t=expired&sign=abc";

    private static DataSpec dataSpec(String uriString) {
        Uri uri = mock(Uri.class);
        when(uri.toString()).thenReturn(uriString);
        return new DataSpec(uri);
    }

    private static PlaybackException playbackError(String message, Throwable cause, int errorCode) {
        return new PlaybackException(message, cause, errorCode, mock(Bundle.class), 0L) {};
    }

    private static PlaybackException httpPlaybackError(int statusCode, String requestUrl, String resolvedUrl) {
        IOException cause = resolvedUrl == null ? null : new DirectLinkRecovery.ResolvedUrlCause(resolvedUrl, null);
        HttpDataSource.InvalidResponseCodeException invalid = new HttpDataSource.InvalidResponseCodeException(
                statusCode,
                "HTTP " + statusCode,
                cause,
                Collections.emptyMap(),
                dataSpec(requestUrl),
                new byte[0]
        );
        return playbackError("HTTP failure", invalid, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS);
    }

    @Test public void crossOriginCdn401_403_410TriggerRecovery() {
        for (int code : new int[]{401, 403, 410}) {
            DirectLinkRecovery recovery = new DirectLinkRecovery();
            PlaybackException error = httpPlaybackError(code, OSM_MEDIA_URL, CDN_URL);
            assertTrue("HTTP " + code + " from CDN must be eligible",
                    DirectLinkRecovery.isEligibleDirectLinkError(error, OSM_SERVER, true));
            assertEquals(300L, recovery.scheduleRetryDelayMs(error, OSM_SERVER, true, 1_000L));
            assertEquals(code, DirectLinkRecovery.responseCode(error));
        }
    }

    @Test public void sameOriginOsmAuthFailureNeverTriggersRecovery() throws Exception {
        for (int code : new int[]{401, 403, 410}) {
            DirectLinkRecovery recovery = new DirectLinkRecovery();
            PlaybackException error = httpPlaybackError(code, OSM_MEDIA_URL, OSM_MEDIA_URL);
            assertFalse("Same-origin OSM HTTP " + code + " must not retry",
                    DirectLinkRecovery.isEligibleDirectLinkError(error, OSM_SERVER, true));
            assertEquals(-1L, recovery.scheduleRetryDelayMs(error, OSM_SERVER, true, 1_000L));
            assertEquals(0, recovery.recentAttempts(1_000L));
        }

        // Also treat Cloudflare 307 / ServerRoute active direct endpoint as OSM origin.
        String gateway = "https://direct-test.example.org";
        String directTarget = "https://direct-direct-test.example.org:18443";
        ServerRoute.register(gateway, new LanDiscovery.Instance(
                directTarget, new JSONObject().put("Id", "server-direct-test"), new JSONObject()));
        PlaybackException directPort403 = httpPlaybackError(
                403,
                gateway + "/api/tv/Videos/item-9/stream?X-Emby-Token=secret",
                directTarget + "/api/tv/Videos/item-9/stream?X-Emby-Token=secret"
        );
        assertFalse("ServerRoute direct endpoint belongs to OSM origin",
                DirectLinkRecovery.isEligibleDirectLinkError(directPort403, gateway, true));

        PlaybackException gatewayToCdn403 = httpPlaybackError(
                403,
                gateway + "/api/tv/Videos/item-9/stream?X-Emby-Token=secret",
                CDN_URL
        );
        assertTrue("CDN redirected from ServerRoute gateway must still be eligible",
                DirectLinkRecovery.isEligibleDirectLinkError(gatewayToCdn403, gateway, true));
    }

    @Test public void transcodeModeAndNonRetryableStatusOrNonMediaNeverTriggerRecovery() {
        PlaybackException cdn403 = httpPlaybackError(403, OSM_MEDIA_URL, CDN_URL);
        assertFalse("Transcode session must not trigger direct-link recovery",
                DirectLinkRecovery.isEligibleDirectLinkError(cdn403, OSM_SERVER, false));

        for (int code : new int[]{400, 404, 416, 429, 500, 502, 503}) {
            assertFalse("HTTP " + code + " must not trigger direct-link recovery",
                    DirectLinkRecovery.isEligibleDirectLinkError(
                            httpPlaybackError(code, OSM_MEDIA_URL, CDN_URL), OSM_SERVER, true));
        }

        for (String nonMedia : new String[]{
                "https://osm.example.com/api/tv/Videos/1/subtitles.vtt",
                "https://osm.example.com/api/tv/Videos/1/subtitles.srt",
                "https://osm.example.com/api/tv/Videos/1/subtitles.ass",
                "https://osm.example.com/api/tv/Videos/1/subtitles.sup",
                "https://osm.example.com/api/tv/Transcodes/s1/master.m3u8"
        }) {
            assertFalse("Non-media path must not trigger direct-link recovery: " + nonMedia,
                    DirectLinkRecovery.isEligibleDirectLinkError(
                            httpPlaybackError(403, nonMedia, CDN_URL), OSM_SERVER, true));
        }

        PlaybackException genericIo = playbackError("Timeout", new IOException("reset"), PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED);
        assertFalse(DirectLinkRecovery.isEligibleDirectLinkError(genericIo, OSM_SERVER, true));
    }

    @Test public void slidingWindowLimitsToTwoRetriesWithinThirtySecondsAndRecoversAfterExpiry() {
        DirectLinkRecovery recovery = new DirectLinkRecovery();
        PlaybackException error = httpPlaybackError(403, OSM_MEDIA_URL, CDN_URL);

        assertEquals(300L, recovery.scheduleRetryDelayMs(error, OSM_SERVER, true, 10_000L));
        assertEquals(800L, recovery.scheduleRetryDelayMs(error, OSM_SERVER, true, 12_000L));
        assertEquals(-1L, recovery.scheduleRetryDelayMs(error, OSM_SERVER, true, 15_000L));
        assertEquals(-1L, recovery.scheduleRetryDelayMs(error, OSM_SERVER, true, 39_999L));
        assertEquals(2, recovery.recentAttempts(39_999L));

        // Once the first attempt ages out at t = 40_000 (30s after 10_000), one slot opens.
        assertEquals(800L, recovery.scheduleRetryDelayMs(error, OSM_SERVER, true, 40_000L));
        assertEquals(-1L, recovery.scheduleRetryDelayMs(error, OSM_SERVER, true, 41_000L));

        // Once both earlier attempts age out (>= 70_000), full 2-retry quota is available again.
        assertEquals(300L, recovery.scheduleRetryDelayMs(error, OSM_SERVER, true, 70_000L));
        assertEquals(800L, recovery.scheduleRetryDelayMs(error, OSM_SERVER, true, 71_000L));
        assertEquals(-1L, recovery.scheduleRetryDelayMs(error, OSM_SERVER, true, 72_000L));
    }

    @Test public void stablePlaybackOverTenSecondsAndSourceSwitchResetQuota() {
        DirectLinkRecovery recovery = new DirectLinkRecovery();
        PlaybackException error = httpPlaybackError(403, OSM_MEDIA_URL, CDN_URL);

        // Exhaust both retries.
        assertEquals(300L, recovery.scheduleRetryDelayMs(error, OSM_SERVER, true, 0L));
        assertEquals(800L, recovery.scheduleRetryDelayMs(error, OSM_SERVER, true, 1_000L));
        assertEquals(-1L, recovery.scheduleRetryDelayMs(error, OSM_SERVER, true, 2_000L));

        // 8 seconds of playback interrupted by buffering/pause must NOT reset quota.
        recovery.onPlaybackTick(3_000L, true);
        recovery.onPlaybackTick(11_000L, true);
        assertEquals(2, recovery.recentAttempts(11_000L));
        recovery.onPlaybackTick(12_000L, false);
        recovery.onPlaybackTick(13_000L, true);
        recovery.onPlaybackTick(22_999L, true);
        assertEquals(2, recovery.recentAttempts(22_999L));
        assertEquals(-1L, recovery.scheduleRetryDelayMs(error, OSM_SERVER, true, 22_999L));

        // Continuous 10 seconds of active playback resets quota.
        recovery.onPlaybackTick(23_000L, true);
        recovery.onPlaybackTick(33_000L, true);
        assertEquals(0, recovery.recentAttempts(33_000L));
        assertEquals(300L, recovery.scheduleRetryDelayMs(error, OSM_SERVER, true, 33_500L));

        // Switching source / version / episode clears quota immediately.
        assertEquals(800L, recovery.scheduleRetryDelayMs(error, OSM_SERVER, true, 34_000L));
        assertEquals(-1L, recovery.scheduleRetryDelayMs(error, OSM_SERVER, true, 34_500L));
        recovery.reset();
        assertEquals(0, recovery.recentAttempts(34_500L));
        assertEquals(300L, recovery.scheduleRetryDelayMs(error, OSM_SERVER, true, 34_600L));
    }

    @Test public void resumeStatePreservesPositionPlayWhenReadyTracksAndSpeed() {
        // Mid-stream failure after playback started preserves live player position.
        DirectLinkRecovery.ResumeState midStream = DirectLinkRecovery.captureState(
                10_000L, 485_200L, true, true, 2, 5, 1.5f);
        assertEquals(485_200L, midStream.positionMs);
        assertTrue(midStream.playWhenReady);
        assertEquals(2, midStream.audioIndex);
        assertEquals(5, midStream.subtitleIndex);
        assertEquals(1.5f, midStream.playbackSpeed, 0.0001f);

        // Early failure before STATE_READY with player reporting 0 keeps previous resume position.
        DirectLinkRecovery.ResumeState earlyFailure = DirectLinkRecovery.captureState(
                600_000L, 0L, false, false, 1, -1, 1.25f);
        assertEquals(600_000L, earlyFailure.positionMs);
        assertFalse(earlyFailure.playWhenReady);
        assertEquals(1, earlyFailure.audioIndex);
        assertEquals(-1, earlyFailure.subtitleIndex);
        assertEquals(1.25f, earlyFailure.playbackSpeed, 0.0001f);

        // Explicitly seeking back to 0 after start still records 0.
        assertEquals(0L, DirectLinkRecovery.preservedPosition(600_000L, 0L, true));
        assertEquals(0L, DirectLinkRecovery.preservedPosition(-500L, -100L, false));
    }
}
