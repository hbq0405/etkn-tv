package xyz.etkn.tv;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import org.json.JSONObject;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.URL;
import java.net.URI;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

final class LanDiscovery {
    private final ExecutorService pool=Executors.newFixedThreadPool(24);
    private volatile boolean stopped;
    void cancel() { stopped=true; pool.shutdownNow(); }
    static List<String> hosts(byte[] address,int prefix) {
        if(address.length!=4 || prefix<1 || prefix>30)return Collections.emptyList();
        int bits=(address[0]&255)<<24|(address[1]&255)<<16|(address[2]&255)<<8|address[3]&255;
        int mask=-1 << (32-Math.max(24,prefix)), base=bits&mask, end=base|~mask;
        List<String> hosts=new ArrayList<>();
        for(int ip=base+1;ip<end;ip++)hosts.add(((ip>>>24)&255)+"."+((ip>>>16)&255)+"."+((ip>>>8)&255)+"."+(ip&255));
        return hosts;
    }
    void scan(Context context, Consumer<JSONObject> found, Runnable complete) {
        TvActivity.IO.execute(() -> {
            try {
                Set<String> candidates=new LinkedHashSet<>();
                ConnectivityManager manager=(ConnectivityManager)context.getSystemService(Context.CONNECTIVITY_SERVICE);
                for(Network network:manager.getAllNetworks()) {
                    LinkProperties links=manager.getLinkProperties(network); if(links==null)continue;
                    for(LinkAddress link:links.getLinkAddresses())if(link.getAddress() instanceof Inet4Address && link.getAddress().isSiteLocalAddress()) candidates.addAll(hosts(link.getAddress().getAddress(),link.getPrefixLength()));
                }
                CountDownLatch latch=new CountDownLatch(candidates.size());
                for(String host:candidates) {
                    if(stopped)break;
                    pool.execute(() -> { try { if(!stopped) { for(int port:new int[]{8097,8096,5257}) { if(stopped)break; try { JSONObject server=resolve("http://"+host+":"+port,650); if(!stopped)found.accept(server); } catch(Exception ignored){} } } } finally {latch.countDown();} });
                }
                if(!stopped)latch.await(25,TimeUnit.SECONDS);
            }catch(Exception ignored){}finally{boolean completed=!stopped;stopped=true;pool.shutdownNow();if(completed)complete.run();}
        });
    }
    static JSONObject resolve(String address,int timeout)throws Exception {
        Instance found=probe(address,timeout);
        ServerRoute.register(address,found);
        JSONObject original=found.description(address);
        // A verified public entry must never be replaced by the advertised LAN address.
        if(!ServerRoute.identity(address).isEmpty())return original;
        JSONObject connection=found.connection;
        URI entered=new URI(address);
        String candidate=connection.optString("MediaServerAddress");
        URI advertised=candidate.isEmpty()?null:new URI(EtknApi.normalizeServer(candidate));
        if(advertised==null || !entered.getHost().equalsIgnoreCase(advertised.getHost())) {
            if(entered.getPort()!=connection.optInt("ApiPort",5257))return original;
            candidate=new URI(entered.getScheme(),null,entered.getHost(),connection.getInt("MediaServerPort"),entered.getPath(),null,null).toString();
        }
        candidate=EtknApi.normalizeServer(candidate);
        if(candidate.equals(address))return original;
        JSONObject media;
        try { media=identify(candidate,timeout,read(candidate+"/api/health",timeout),false).description(candidate); }
        catch(Exception error){throw new Exception("无法连接媒体服务器，请填写 OSM 媒体服务器地址",error);}
        if(original.optString("id").isEmpty() || !original.getString("id").equals(media.optString("id")))throw new Exception("媒体服务器身份不一致，请核对地址");
        return media;
    }
    static final class Instance {
        final String address, id, name;
        final JSONObject connection;
        Instance(String address,JSONObject info,JSONObject connection) {
            this.address=address;
            id=info.optString("Id").trim();
            name=info.optString("ServerName","OSM");
            this.connection=connection;
        }
        JSONObject description(String entry)throws Exception {
            return new JSONObject().put("url",entry).put("name",name).put("id",id);
        }
    }
    static Instance probe(String entry,int timeout)throws Exception {
        String address=entry;
        JSONObject health;
        try { health=read(entry+"/api/health",timeout); }
        catch(HealthRedirect redirect) {
            address=ServerRoute.destination(entry,redirect.location);
            health=read(address+"/api/health",timeout);
        }
        return identify(address,timeout,health,true);
    }
    private static Instance identify(String address,int timeout,JSONObject health,boolean discover)throws Exception {
        if(!"ok".equals(health.optString("status")))throw new Exception("该地址不是可用的 OSM");
        JSONObject info=read(address+"/api/tv/System/Info/Public",timeout);
        if(!isSupportedProduct(info.optString("ProductName"))||info.optInt("TvApiVersion")!=1)throw new Exception("请先更新 OSM 服务端以支持独立 TV 接口");
        if(!discover)return new Instance(address,info,null);
        JSONObject connection=read(address+"/api/system/tv-discovery",timeout);
        if(!isSupportedProduct(connection.optString("ProductName")))throw new Exception("请先更新 OSM 服务端");
        return new Instance(address,info,connection);
    }
    private static boolean isSupportedProduct(String product){return "ETKN".equals(product)||"OSM".equals(product);}
    private static final class HealthRedirect extends java.io.IOException {
        final String location;
        HealthRedirect(String location){super("媒体入口发生了额外跳转，请检查服务器地址");this.location=location;}
    }
    private static JSONObject read(String address,int timeout)throws Exception {
        HttpURLConnection conn=(HttpURLConnection)new URL(address).openConnection();conn.setConnectTimeout(timeout);conn.setReadTimeout(Math.max(timeout,1000));conn.setInstanceFollowRedirects(false);conn.setUseCaches(false);
        try {
            int code=conn.getResponseCode();
            if((code==307||code==308||code==302||code==301)&&address.endsWith("/api/health")) {
                String location=conn.getHeaderField("Location");
                if(location!=null)throw new HealthRedirect(location);
            }
            if(code!=200)throw new Exception("请检查媒体地址及 OSM 服务端版本");
            return new JSONObject(EtknApi.readText(conn.getInputStream()));
        }finally{conn.disconnect();}
    }
}
