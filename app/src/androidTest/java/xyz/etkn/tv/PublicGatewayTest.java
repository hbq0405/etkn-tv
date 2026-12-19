package xyz.etkn.tv;

import androidx.test.platform.app.InstrumentationRegistry;
import java.net.URL;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/** Optional real TLS test with public discovery only. Never send an account token. */
public class PublicGatewayTest {
    @Test public void discoveryAndApiUseVerifiedPort() throws Exception {
        String entry = InstrumentationRegistry.getArguments().getString("gateway");
        assumeTrue(entry != null && entry.startsWith("https://"));
        JSONObject server = LanDiscovery.resolve(entry, 7000);
        assertEquals(entry, server.getString("url"));
        assertFalse(server.getString("id").isEmpty());
        String direct = ServerRoute.endpoint(entry);
        assertNotEquals(entry, direct);
        assertEquals("https", new URL(direct).getProtocol());
        EtknApi api = new EtknApi(InstrumentationRegistry.getInstrumentation().getTargetContext());
        JSONObject info = api.request(entry,"","GET","/api/tv/System/Info/Public",null);
        assertEquals(server.getString("id"), info.getString("Id"));
        ServerRoute.invalidate(entry,direct);
        JSONObject health = api.request(entry,"","GET","/api/health",null);
        assertEquals("ok",health.getString("status"));
        assertEquals(server.getString("id"), ServerRoute.identity(entry));
    }
}
