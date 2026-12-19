package xyz.etkn.tv;

import java.io.IOException;
import java.net.ConnectException;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

public class ServerRouteTest {
    private static final String ENTRY = "https://media.example.org";
    private static final String DIRECT = "https://direct-media.example.org:";
    private static LanDiscovery.Instance instance(int port, String id) throws Exception {
        return new LanDiscovery.Instance(DIRECT + port, new JSONObject().put("Id", id), new JSONObject());
    }

    @Test public void acceptsOnlyMatchingHttpsHealthDestinations() throws Exception {
        for (String target : new String[]{DIRECT+"15123", "https://direct.media.example.org:51700", ENTRY+":8443"}) {
            assertEquals(target, ServerRoute.destination(ENTRY, target+"/api/health"));
        }
        assertEquals(DIRECT+"1234/tv", ServerRoute.destination(ENTRY+"/tv", DIRECT+"1234/tv/api/health"));
        for (String target : new String[]{
                "http://direct-media.example.org:15123/api/health",
                "https://other.example.org:123/api/health", "https://direct-media.example.org.evil.com/api/health",
                "https://name@direct.media.example.org/api/health", "//direct.media.example.org/api/health",
                DIRECT+"0/api/health", DIRECT+"65536/api/health", DIRECT+"123/admin",
                DIRECT+"123/api/health?inject=1", DIRECT+"123/api/health#fragment", ENTRY+"/api/health"}) {
            assertThrows(IOException.class, () -> ServerRoute.destination(ENTRY,target));
        }
        assertThrows(IOException.class, () -> ServerRoute.destination("http://media.example.org", DIRECT+"123/api/health"));
        assertThrows(IOException.class, () -> ServerRoute.destination("https://example.org", "https://direct-example.org/api/health"));
    }

    @Test public void staleReadersShareOneRefreshAndMismatchedIdentityFailsClosed() throws Exception {
        AtomicInteger count = new AtomicInteger();
        ServerRoute route = new ServerRoute(ENTRY, "a", (entry,timeout) -> {
            int n = count.incrementAndGet();
            return instance(10000+n, n==3 ? "b" : "a");
        });
        assertEquals(DIRECT+"10001",route.resolve(null));
        assertEquals(DIRECT+"10001",route.resolve(null));
        assertEquals(DIRECT+"10002",route.resolve(DIRECT+"10001"));
        assertEquals(DIRECT+"10002",route.resolve(DIRECT+"10001"));
        assertEquals(2,count.get());
        assertThrows(IOException.class, () -> route.resolve(DIRECT+"10002"));
        assertEquals(DIRECT+"10004", route.resolve(null));
    }

    private static Response response(Request request) {
        return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(206)
                .message("Partial Content").body(ResponseBody.create("",null)).build();
    }

    @Test public void rangeRetriesOnlyOnNewPortAndHlsKeepsStableBase() throws Exception {
        AtomicInteger probes = new AtomicInteger(), requests = new AtomicInteger();
        ServerRoute route = new ServerRoute(ENTRY, "same", (entry,timeout) -> instance(15000+probes.incrementAndGet(),"same"));
        Request original = new Request.Builder().url(ENTRY+"/api/tv/Transcodes/id/stream.m3u8?t=a%2Bb%26c")
                .header("Range","bytes=1024-").build();
        OkHttpClient client = new OkHttpClient.Builder()
                .addInterceptor(chain -> route.send(chain,chain.request()))
                .addInterceptor(chain -> {
                    Request sent = chain.request();
                    assertEquals("bytes=1024-",sent.header("Range"));
                    assertEquals("t=a%2Bb%26c",sent.url().encodedQuery());
                    assertEquals("direct-media.example.org",sent.url().host());
                    if (requests.incrementAndGet()==1) throw new ConnectException();
                    assertEquals(15002,sent.url().port());
                    return response(sent);
                }).build();
        try(Response received = client.newCall(original).execute()) {
            assertEquals(original.url(),received.request().url());
            assertEquals(206,received.code());
        }
        assertEquals(2,requests.get());
        assertEquals(2,probes.get());
    }

    @Test public void verifiedMediaOriginOnlyAndRealCdnResponseUntouched() throws Exception {
        String origin="https://film.example.org";
        ServerRoute.register(origin,new LanDiscovery.Instance("https://direct-film.example.org:17890",
                new JSONObject().put("Id","test"),new JSONObject()));
        String cdn="https://cdn.example.org/media";
        AtomicInteger calls=new AtomicInteger();
        OkHttpClient client=new OkHttpClient.Builder().addInterceptor(ServerRoute::media)
                .addInterceptor(chain -> {
                    Request sent=chain.request();
                    assertNull(sent.header("X-Emby-Token"));
                    if(calls.incrementAndGet()==1) {
                        assertEquals("https://direct-film.example.org:17890/api/tv/Videos/1/stream",sent.url().toString());
                        return response(sent.newBuilder().url(cdn).build());
                    }
                    assertEquals(cdn,sent.url().toString());
                    return response(sent);
                }).build();
        for(String url:new String[]{origin+"/api/tv/Videos/1/stream",cdn}){
            try(Response received=client.newCall(new Request.Builder().url(url).build()).execute()){
                assertEquals(cdn,received.request().url().toString());
            }
        }
        assertEquals(2,calls.get());
    }

    @Test public void publicGatewaySmokeTest() throws Exception {
        String entry=System.getenv("TV_PUBLIC_GATEWAY_TEST");
        assumeTrue(entry!=null&&!entry.isEmpty());
        JSONObject found=LanDiscovery.resolve(entry,7000);
        assertEquals(entry,found.getString("url"));
        assertFalse(ServerRoute.identity(entry).isEmpty());
        assertNotEquals(entry,ServerRoute.endpoint(entry));
        ServerRoute.invalidate(entry,ServerRoute.endpoint(entry));
        assertNotEquals(entry,ServerRoute.endpoint(entry));
    }
}
