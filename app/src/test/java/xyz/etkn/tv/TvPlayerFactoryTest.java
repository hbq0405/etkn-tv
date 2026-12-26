package xyz.etkn.tv;

import android.net.Uri;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.datasource.TransferListener;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import okhttp3.OkHttpClient;
import org.junit.Test;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
public class TvPlayerFactoryTest {
    private static Uri mockUri(String value) {
        Uri uri = mock(Uri.class);
        when(uri.toString()).thenReturn(value);
        return uri;
    }

    private interface HttpHandler {
        void handle(String target, Map<String, String> headers, OutputStream out) throws IOException;
    }

    private static final class MiniHttpServer implements AutoCloseable {
        final ServerSocket socket;
        final Thread thread;

        MiniHttpServer(HttpHandler handler) throws IOException {
            socket = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
            thread = new Thread(() -> {
                while (!socket.isClosed()) {
                    try (Socket client = socket.accept()) {
                        client.setSoTimeout(5000);
                        BufferedReader reader = new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.US_ASCII));
                        String line = reader.readLine();
                        if (line == null) continue;
                        String[] parts = line.split(" ");
                        String target = parts.length > 1 ? parts[1] : "/";
                        Map<String, String> headers = new HashMap<>();
                        while ((line = reader.readLine()) != null && !line.isEmpty()) {
                            int sep = line.indexOf(':');
                            if (sep > 0) headers.put(line.substring(0, sep).trim().toLowerCase(Locale.ROOT), line.substring(sep + 1).trim());
                        }
                        OutputStream out = client.getOutputStream();
                        handler.handle(target, headers, out);
                        out.flush();
                    } catch (IOException ignored) {
                    }
                }
            }, "mini-http-test");
            thread.setDaemon(true);
            thread.start();
        }

        int port() { return socket.getLocalPort(); }

        @Override public void close() throws IOException {
            socket.close();
        }
    }

    private static void writeResponse(OutputStream out, String status, String extraHeaders, byte[] body) throws IOException {
        String raw = "HTTP/1.1 " + status + "\r\n"
                + extraHeaders
                + "Content-Length: " + body.length + "\r\n"
                + "Connection: close\r\n\r\n";
        out.write(raw.getBytes(StandardCharsets.US_ASCII));
        if (body.length > 0) out.write(body);
    }

    @Test public void onlyTranscodeMediaWaitsForEncoder(){
        assertEquals(65,TvPlayerFactory.mediaReadTimeoutSeconds("/api/tv/Transcodes/session/58.ts"));
        assertEquals(10,TvPlayerFactory.mediaReadTimeoutSeconds("/api/tv/Transcodes/session/master.m3u8"));
        assertEquals(10,TvPlayerFactory.mediaReadTimeoutSeconds("/api/tv/Videos/1/stream"));
        assertEquals(10,TvPlayerFactory.mediaReadTimeoutSeconds("/cdn/58.ts"));
    }

    @Test public void redirectToCdnPreservesUserAgentStripsAuthHeadersAndTracksFinal403Url() throws Exception {
        AtomicReference<Map<String, String>> osmHeaders = new AtomicReference<>();
        AtomicReference<Map<String, String>> cdnHeaders = new AtomicReference<>();
        try (MiniHttpServer cdn = new MiniHttpServer((target, headers, out) -> {
            cdnHeaders.set(headers);
            writeResponse(out, "403 Forbidden", "", "expired".getBytes(StandardCharsets.UTF_8));
        }); MiniHttpServer osm = new MiniHttpServer((target, headers, out) -> {
            if (target.startsWith("/api/tv/Videos/item-1/stream")) {
                osmHeaders.set(headers);
                String location = "http://127.0.0.1:" + cdn.port() + "/cdn/video.mkv?sign=expired";
                writeResponse(out, "302 Found", "Location: " + location + "\r\n", new byte[0]);
            } else {
                writeResponse(out, "403 Forbidden", "", "denied".getBytes(StandardCharsets.UTF_8));
            }
        })) {
            String cdnUrl = "http://127.0.0.1:" + cdn.port() + "/cdn/video.mkv?sign=expired";
            String osmOrigin = "http://127.0.0.1:" + osm.port();
            OkHttpClient client = TvPlayerFactory.buildMediaClient();
            DataSource.Factory factory = TvPlayerFactory.httpDataSourceFactory(client, EtknApi.USER_AGENT);

            // 1) Cross-origin 302 -> CDN 403
            Map<String, String> injectedHeaders = new HashMap<>();
            injectedHeaders.put("Authorization", "Bearer leaked");
            injectedHeaders.put("X-Emby-Token", "secret-token");
            injectedHeaders.put("X-MediaBrowser-Token", "secret-token-2");
            injectedHeaders.put("X-Emby-Authorization", "MediaBrowser Token=secret");
            injectedHeaders.put("Cookie", "session=secret");
            DataSpec redirectSpec = new DataSpec.Builder()
                    .setUri(mockUri(osmOrigin + "/api/tv/Videos/item-1/stream?X-Emby-Token=secret"))
                    .setHttpRequestHeaders(injectedHeaders)
                    .build();

            DataSource source = factory.createDataSource();
            HttpDataSource.InvalidResponseCodeException cdnError = assertThrows(
                    HttpDataSource.InvalidResponseCodeException.class,
                    () -> source.open(redirectSpec));
            assertEquals(403, cdnError.responseCode);
            assertEquals(cdnUrl, DirectLinkRecovery.failedUrl(cdnError));
            assertTrue(DirectLinkRecovery.isEligibleDirectLinkError(cdnError, osmOrigin, true));

            // User-Agent is consistent across hops and no origin auth header leaks to CDN.
            assertEquals(EtknApi.USER_AGENT, osmHeaders.get().get("user-agent"));
            assertEquals(EtknApi.USER_AGENT, cdnHeaders.get().get("user-agent"));
            for (String forbidden : new String[]{"authorization", "x-emby-token", "x-mediabrowser-token", "x-emby-authorization", "cookie"}) {
                assertNull("CDN must never receive " + forbidden, cdnHeaders.get().get(forbidden));
            }

            // 2) Same-origin OSM 403 (no redirect) must NOT be treated as CDN failure.
            DataSpec originSpec = new DataSpec.Builder()
                    .setUri(mockUri(osmOrigin + "/api/tv/Videos/item-2/stream?X-Emby-Token=bad"))
                    .build();
            DataSource originSource = factory.createDataSource();
            HttpDataSource.InvalidResponseCodeException osmError = assertThrows(
                    HttpDataSource.InvalidResponseCodeException.class,
                    () -> originSource.open(originSpec));
            assertEquals(403, osmError.responseCode);
            assertEquals(osmOrigin + "/api/tv/Videos/item-2/stream?X-Emby-Token=bad", DirectLinkRecovery.failedUrl(osmError));
            assertFalse(DirectLinkRecovery.isEligibleDirectLinkError(osmError, osmOrigin, true));
        }
    }

    @Test public void trackingDataSourcePreservesTransferListenerCallbacksOnRedirectSuccess() throws Exception {
        byte[] payload = "0123456789abcdef".getBytes(StandardCharsets.UTF_8);
        try (MiniHttpServer cdn = new MiniHttpServer((target, headers, out) -> {
            writeResponse(out, "206 Partial Content",
                    "Content-Range: bytes 0-" + (payload.length - 1) + "/" + payload.length + "\r\n", payload);
        }); MiniHttpServer osm = new MiniHttpServer((target, headers, out) -> {
            String location = "http://127.0.0.1:" + cdn.port() + "/cdn/ok.mp4";
            writeResponse(out, "302 Found", "Location: " + location + "\r\n", new byte[0]);
        })) {
            AtomicInteger initCalls = new AtomicInteger();
            AtomicInteger startCalls = new AtomicInteger();
            AtomicInteger transferredBytes = new AtomicInteger();
            AtomicInteger endCalls = new AtomicInteger();
            TransferListener listener = new TransferListener() {
                @Override public void onTransferInitializing(DataSource source, DataSpec dataSpec, boolean isNetwork) { initCalls.incrementAndGet(); }
                @Override public void onTransferStart(DataSource source, DataSpec dataSpec, boolean isNetwork) { startCalls.incrementAndGet(); }
                @Override public void onBytesTransferred(DataSource source, DataSpec dataSpec, boolean isNetwork, int bytesTransferred) { transferredBytes.addAndGet(bytesTransferred); }
                @Override public void onTransferEnd(DataSource source, DataSpec dataSpec, boolean isNetwork) { endCalls.incrementAndGet(); }
            };

            String osmOrigin = "http://127.0.0.1:" + osm.port();
            DataSource source = TvPlayerFactory.httpDataSourceFactory(TvPlayerFactory.buildMediaClient(), EtknApi.USER_AGENT).createDataSource();
            source.addTransferListener(listener);
            DataSpec spec = new DataSpec(mockUri(osmOrigin + "/api/tv/Videos/item-ok/stream"));
            long length = source.open(spec);
            assertEquals(payload.length, length);
            byte[] buf = new byte[32];
            int total = 0, n;
            while ((n = source.read(buf, total, buf.length - total)) != -1) total += n;
            source.close();

            assertEquals(payload.length, total);
            assertEquals(1, initCalls.get());
            assertEquals(1, startCalls.get());
            assertEquals(payload.length, transferredBytes.get());
            assertEquals(1, endCalls.get());
        }
    }
}
