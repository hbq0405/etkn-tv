package xyz.etkn.tv;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;

/** Foreground SSE, with bounded reconnect and an explicit close on pause. */
final class HomeUpdates implements AutoCloseable {
    private volatile boolean closed;
    private volatile HttpURLConnection connection;
    private final Thread worker;
    HomeUpdates(EtknApi api,java.util.function.Consumer<String> update,Runnable expired){
        this(api,"",value->update.accept(value.optString("revision")),expired);
    }
    static HomeUpdates detail(EtknApi api,String itemId,java.util.function.Consumer<JSONObject> update,Runnable expired){
        return new HomeUpdates(api,itemId,update,expired);
    }
    private HomeUpdates(EtknApi api,String itemId,java.util.function.Consumer<JSONObject> update,Runnable expired){
        worker=new Thread(()->{
            while(!closed){
                String endpoint=null;
                boolean connected=false;
                try{
                    endpoint=ServerRoute.endpoint(api.server);
                    if(closed)return;
                    HttpURLConnection current=(HttpURLConnection)new URL(endpoint+api.userPath()+"/Home/Events"+(itemId.isEmpty()?"":"?ItemId="+EtknApi.encode(itemId))).openConnection();
                    connection=current;current.setInstanceFollowRedirects(false);current.setConnectTimeout(7000);current.setReadTimeout(25000);
                    current.setRequestProperty("Accept","text/event-stream");current.setRequestProperty("X-Emby-Token",api.token);
                    if(current.getResponseCode()==401){expired.run();return;}
                    if(current.getResponseCode()!=200||!String.valueOf(current.getContentType()).startsWith("text/event-stream"))throw new java.io.IOException("Notification stream unavailable");
                    connected=true;
                    try(BufferedReader reader=new BufferedReader(new InputStreamReader(current.getInputStream(),StandardCharsets.UTF_8))){
                        String event="",data="",line;
                        while(!closed&&(line=reader.readLine())!=null){
                            if(line.startsWith("event:"))event=line.substring(6).trim();
                            else if(line.startsWith("data:"))data=line.substring(5).trim();
                            else if(line.isEmpty()){
                                if("auth-expired".equals(event)){expired.run();return;}
                                if((itemId.isEmpty()?"home":"items").equals(event)&&!data.isEmpty())update.accept(new JSONObject(data));
                                event="";data="";
                            }
                        }
                    }
                }catch(Exception ignored){
                    if(!closed&&!connected&&endpoint!=null)ServerRoute.invalidate(api.server,endpoint);
                }finally{HttpURLConnection current=connection;connection=null;if(current!=null)current.disconnect();}
                if(!closed)try{Thread.sleep(3000);}catch(InterruptedException ignored){return;}
            }
        },"home-updates");worker.setDaemon(true);worker.start();
    }
    @Override public void close(){closed=true;HttpURLConnection current=connection;if(current!=null)current.disconnect();worker.interrupt();}
}
