package xyz.etkn.tv;

import androidx.media3.datasource.HttpDataSource;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;
import okhttp3.HttpUrl;

/** Bounded in-place recovery when a 302-redirected CDN link rejects playback with 401/403/410. */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class DirectLinkRecovery {
    static final long WINDOW_MS = 30_000L;
    static final int MAX_RETRIES = 2;
    static final long[] BACKOFF_MS = {300L, 800L};
    static final long STABLE_PLAYBACK_RESET_MS = 10_000L;
    static final String RETRY_NOTICE = "直链已失效，正在重新解析…";

    /** Carries the final redirected response URL without exposing query tokens in exception messages. */
    static final class ResolvedUrlCause extends IOException {
        final String url;

        ResolvedUrlCause(String url, Throwable cause) {
            super(cause);
            this.url = url == null ? "" : url;
        }
    }

    static final class ResumeState {
        final long positionMs;
        final boolean playWhenReady;
        final int audioIndex;
        final int subtitleIndex;
        final float playbackSpeed;

        ResumeState(long positionMs, boolean playWhenReady, int audioIndex, int subtitleIndex, float playbackSpeed) {
            this.positionMs = positionMs;
            this.playWhenReady = playWhenReady;
            this.audioIndex = audioIndex;
            this.subtitleIndex = subtitleIndex;
            this.playbackSpeed = playbackSpeed;
        }
    }

    private final Deque<Long> retryTimestamps = new ArrayDeque<>();
    private long stableSinceMs = -1L;

    static boolean isRetryableStatus(int statusCode) {
        return statusCode == 401 || statusCode == 403 || statusCode == 410;
    }

    static HttpDataSource.InvalidResponseCodeException findInvalidResponse(Throwable error) {
        Throwable current = error;
        for (int depth = 0; current != null && depth < 16; depth++, current = current.getCause()) {
            if (current instanceof HttpDataSource.InvalidResponseCodeException) {
                return (HttpDataSource.InvalidResponseCodeException) current;
            }
        }
        return null;
    }

    static int responseCode(Throwable error) {
        HttpDataSource.InvalidResponseCodeException invalid = findInvalidResponse(error);
        return invalid == null ? -1 : invalid.responseCode;
    }

    static String failedUrl(HttpDataSource.InvalidResponseCodeException error) {
        if (error == null) return "";
        Throwable current = error.getCause();
        for (int depth = 0; current != null && depth < 8; depth++, current = current.getCause()) {
            if (current instanceof ResolvedUrlCause) {
                String resolved = ((ResolvedUrlCause) current).url;
                if (!resolved.isEmpty()) return resolved;
            }
        }
        if (error.dataSpec != null && error.dataSpec.uri != null) {
            String raw = error.dataSpec.uri.toString();
            if (raw != null) return raw;
        }
        return "";
    }

    static boolean isNonMediaPath(String url) {
        if (url == null || url.isEmpty()) return false;
        HttpUrl parsed = HttpUrl.parse(url);
        String path = parsed != null ? parsed.encodedPath() : url;
        int query = path.indexOf('?');
        if (query >= 0) path = path.substring(0, query);
        String lower = path.toLowerCase(Locale.ROOT);
        return lower.endsWith(".m3u8")
                || lower.endsWith(".vtt")
                || lower.endsWith(".srt")
                || lower.endsWith(".ass")
                || lower.endsWith(".ssa")
                || lower.endsWith(".sup");
    }

    static boolean isCrossOriginUrl(String url, String server) {
        if (url == null || url.isEmpty() || server == null || server.isEmpty()) return false;
        HttpUrl parsed = HttpUrl.parse(url);
        if (parsed == null) return false;
        if (!"http".equalsIgnoreCase(parsed.scheme()) && !"https".equalsIgnoreCase(parsed.scheme())) return false;
        if (HttpUrl.parse(server) == null) return false;
        return !ServerRoute.isOrigin(parsed.toString(), server);
    }

    static boolean isEligibleDirectLinkError(Throwable error, String server, boolean directPlay) {
        if (!directPlay) return false;
        HttpDataSource.InvalidResponseCodeException invalid = findInvalidResponse(error);
        if (invalid == null || !isRetryableStatus(invalid.responseCode)) return false;
        String requestUrl = invalid.dataSpec != null && invalid.dataSpec.uri != null ? invalid.dataSpec.uri.toString() : "";
        if (requestUrl != null && !requestUrl.isEmpty() && isNonMediaPath(requestUrl)) return false;
        String actualUrl = failedUrl(invalid);
        if (isNonMediaPath(actualUrl)) return false;
        return isCrossOriginUrl(actualUrl, server);
    }

    static long preservedPosition(long fallbackPositionMs, long currentPositionMs, boolean reportedStart) {
        long current = Math.max(0L, currentPositionMs);
        if (reportedStart || current > 0L) return current;
        return Math.max(0L, fallbackPositionMs);
    }

    static ResumeState captureState(long fallbackPositionMs, long currentPositionMs, boolean reportedStart,
                                    boolean playWhenReady, int audioIndex, int subtitleIndex, float playbackSpeed) {
        return new ResumeState(
                preservedPosition(fallbackPositionMs, currentPositionMs, reportedStart),
                playWhenReady,
                audioIndex,
                subtitleIndex,
                playbackSpeed
        );
    }

    private void pruneExpired(long nowMs) {
        while (!retryTimestamps.isEmpty() && nowMs - retryTimestamps.peekFirst() >= WINDOW_MS) {
            retryTimestamps.removeFirst();
        }
    }

    long scheduleRetryDelayMs(Throwable error, String server, boolean directPlay, long nowMs) {
        if (!isEligibleDirectLinkError(error, server, directPlay)) return -1L;
        stableSinceMs = -1L;
        pruneExpired(nowMs);
        if (retryTimestamps.size() >= MAX_RETRIES) return -1L;
        int attemptIndex = retryTimestamps.size();
        retryTimestamps.addLast(nowMs);
        return BACKOFF_MS[Math.min(attemptIndex, BACKOFF_MS.length - 1)];
    }

    void onPlaybackTick(long nowMs, boolean activelyPlaying) {
        if (!activelyPlaying) {
            stableSinceMs = -1L;
            return;
        }
        if (stableSinceMs < 0L) {
            stableSinceMs = nowMs;
        } else if (nowMs - stableSinceMs >= STABLE_PLAYBACK_RESET_MS) {
            retryTimestamps.clear();
            stableSinceMs = nowMs;
        }
    }

    void onPlaybackStopped() {
        stableSinceMs = -1L;
    }

    void reset() {
        retryTimestamps.clear();
        stableSinceMs = -1L;
    }

    int recentAttempts(long nowMs) {
        pruneExpired(nowMs);
        return retryTimestamps.size();
    }
}
