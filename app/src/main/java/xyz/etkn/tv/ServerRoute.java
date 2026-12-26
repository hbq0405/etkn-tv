package xyz.etkn.tv;

import java.io.IOException;
import java.net.URI;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import okhttp3.HttpUrl;
import okhttp3.Interceptor;
import okhttp3.Request;
import okhttp3.Response;

/** Accounts and media URIs use the stable entry. Only the transport sees the current port. */
final class ServerRoute {
    private static final ConcurrentHashMap<String, ServerRoute> routes = new ConcurrentHashMap<>();
    private static final long TTL = TimeUnit.MINUTES.toNanos(2);
    private final String entry, id;
    private final HttpUrl base;
    private final Probe probe;
    private String target;
    private long checked;

    interface Probe { LanDiscovery.Instance get(String entry, int timeout) throws Exception; }

    ServerRoute(String entry, String id, Probe probe) {
        this.entry = entry;
        this.id = id;
        this.probe = probe;
        base = HttpUrl.get(entry);
    }

    // Only the public health probe may redirect. Do not forward a password, token or
    // arbitrary path to a Location supplied by a login page, captive portal or CDN.
    static String destination(String entry, String location) throws IOException {
        try {
            URI from = URI.create(entry), to = URI.create(location);
            String host = from.getHost(), next = to.getHost();
            if ("https".equalsIgnoreCase(from.getScheme()) && "https".equalsIgnoreCase(to.getScheme())
                    && host != null && next != null && to.getRawUserInfo() == null
                    && to.getRawQuery() == null && to.getRawFragment() == null
                    && to.getPort() != 0 && to.getPort() <= 65535
                    && (host.equalsIgnoreCase(next) || ("direct." + host).equalsIgnoreCase(next)
                        || host.indexOf('.') != host.lastIndexOf('.') && ("direct-" + host).equalsIgnoreCase(next))
                    && (from.getRawPath() + "/api/health").equals(to.getRawPath())) {
                String address = "https://" + to.getRawAuthority() + from.getRawPath();
                if (!Http.sameOrigin(entry, address)) return address;
            }
        } catch (IllegalArgumentException ignored) { }
        throw new IOException("重定向地址不可信，请检查 HTTPS 媒体入口和直连域名");
    }

    static void restore(String entry, String id) {
        if (!id.isEmpty() && entry.startsWith("https://"))
            routes.putIfAbsent(entry, new ServerRoute(entry, id, LanDiscovery::probe));
    }

    static String identity(String entry) {
        ServerRoute route = routes.get(entry);
        return route == null ? "" : route.id;
    }

    static void register(String entry, LanDiscovery.Instance instance) throws IOException {
        if (!entry.equals(instance.address)) {
            if (instance.id.isEmpty()) throw new IOException("缺少媒体服务器身份");
            restore(entry, instance.id);
        }
        ServerRoute route = routes.get(entry);
        if (route != null) route.accept(instance);
    }

    private synchronized String accept(LanDiscovery.Instance instance) throws IOException {
        if (!id.equals(instance.id)) {
            target = null;
            throw new IOException("媒体服务器身份不一致，请核对入口地址");
        }
        target = instance.address;
        checked = System.nanoTime();
        return target;
    }

    synchronized String resolve(String failed) throws IOException {
        if (target != null && !target.equals(failed) && System.nanoTime() - checked < TTL) return target;
        try {
            target = null;
            return accept(probe.get(entry, 7000));
        } catch (IOException error) {
            throw error;
        } catch (Exception error) {
            throw new IOException("无法验证媒体入口，请检查网络穿透状态", error);
        }
    }

    static String endpoint(String entry) throws IOException {
        ServerRoute route = routes.get(entry);
        return route == null ? entry : route.resolve(null);
    }

    static String refresh(String entry, String failed) throws IOException {
        ServerRoute route = routes.get(entry);
        return route == null ? entry : route.resolve(failed);
    }

    static void invalidate(String entry, String failed) {
        ServerRoute route = routes.get(entry);
        if (route != null) synchronized (route) {
            if (failed.equals(route.target)) route.target = null;
        }
    }

    static boolean isOrigin(String url, String entry) {
        if (url == null || url.isEmpty() || entry == null || entry.isEmpty()) return false;
        HttpUrl candidate = HttpUrl.parse(url), baseUrl = HttpUrl.parse(entry);
        if (candidate == null || baseUrl == null) return false;
        if (sameOrigin(candidate, baseUrl)) return true;
        ServerRoute route = routes.get(entry);
        if (route == null) return false;
        String current;
        synchronized (route) { current = route.target; }
        return current != null && !current.isEmpty() && sameOrigin(candidate, HttpUrl.parse(current));
    }

    private static boolean sameOrigin(HttpUrl a, HttpUrl b) {
        return a != null && b != null
                && a.scheme().equalsIgnoreCase(b.scheme())
                && a.host().equalsIgnoreCase(b.host())
                && a.port() == b.port();
    }

    // Intercept before OkHttp handles real media / CDN redirects. Keep relative HLS
    // segments and the Blu-ray seek cache on the logical URL across port changes.
    static Response media(Interceptor.Chain chain) throws IOException {
        Request original = chain.request();
        HttpUrl url = original.url();
        if (url.isHttps() && ("GET".equals(original.method()) || "HEAD".equals(original.method()))) {
            for (ServerRoute route : routes.values()) {
                String prefix = route.base.encodedPath();
                if (route.base.host().equals(url.host()) && route.base.port() == url.port()
                        && url.encodedPath().startsWith(("/".equals(prefix) ? "" : prefix) + "/api/")) {
                    return route.send(chain, original);
                }
            }
        }
        return chain.proceed(original);
    }

    Response send(Interceptor.Chain chain, Request original) throws IOException {
        String address = resolve(null);
        for (int attempt = 0; ; attempt++) {
            HttpUrl endpoint = HttpUrl.get(address);
            HttpUrl url = original.url().newBuilder().host(endpoint.host()).port(endpoint.port()).build();
            try {
                Response response = chain.proceed(original.newBuilder().url(url).build());
                return response.request().url().equals(url)
                        ? response.newBuilder().request(original).build() : response;
            } catch (IOException error) {
                if (attempt != 0 || chain.call().isCanceled()) throw error;
                String updated = resolve(address);
                if (address.equals(updated)) throw error;
                address = updated;
            }
        }
    }
}
