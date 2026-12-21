package xyz.etkn.tv;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;

/** Device preferences are isolated by server and account. Track priorities live on the server. */
final class TvPreferences {
    static final int SKIP_BUTTON=0,SKIP_AUTO=1,SKIP_OFF=2;
    static final String[] SKIP_LABELS={"显示跳过按钮","自动跳过","关闭"};
    static final String MUSIC_VIDEO_AUDIO="prefer_music_video_audio";
    static final int IMAGE_EXTREMELY_SMALL=0,IMAGE_SMALL=1,IMAGE_MEDIUM=2,IMAGE_LARGE=3,IMAGE_EXTREMELY_LARGE=4;
    static final String[] IMAGE_SIZE_LABELS={"极小","小","中","大","极大"};
    private final SharedPreferences prefs;
    private final String scope;
    private final Context context;
    private final EtknApi api;
    TvPreferences(Context context,EtknApi api){
        this.context=context;this.api=api;
        prefs=context.getSharedPreferences("tv_preferences",Context.MODE_PRIVATE);
        scope=new JSONArray().put(api.server).put(api.session.userId()).toString()+"/";
    }
    org.json.JSONObject danmaku(){
        try{return new org.json.JSONObject(prefs.getString(scope+"danmaku","{\"enabled\":false,\"rows\":8,\"font_size\":21,\"opacity\":85,\"speed\":1}"));}
        catch(org.json.JSONException invalid){return new org.json.JSONObject();}
    }
    void saveDanmaku(org.json.JSONObject settings){prefs.edit().putString(scope+"danmaku",settings.toString()).apply();}
    int subtitleSize(){return SubtitleSize.clamp(prefs.getInt(scope+"subtitle-size",100));}
    void setSubtitleSize(int value){prefs.edit().putInt(scope+"subtitle-size",SubtitleSize.clamp(value)).apply();}
    int bitrateLimit(){return prefs.getInt(scope+"bitrate-limit",0);}
    void setBitrateLimit(int value){prefs.edit().putInt(scope+"bitrate-limit",value).apply();}
    int skipMode(){int value=shared().optInt("skip_mode",prefs.getInt(scope+"skip",SKIP_BUTTON));return value>=0&&value<SKIP_LABELS.length?value:SKIP_BUTTON;}
    void setSkipMode(int value){prefs.edit().putInt(scope+"skip",value).apply();}
    int seasonAudio(String season){return season==null||season.isEmpty()?-1:prefs.getInt(scope+"season-audio/"+season,-1);}
    void saveSeasonAudio(String season,int ordinal){if(season==null||season.isEmpty())return;SharedPreferences.Editor edit=prefs.edit();String key=scope+"season-audio/"+season;if(ordinal<0)edit.remove(key);else edit.putInt(key,ordinal);edit.apply();}
    String[] librarySort(String id){return new String[]{prefs.getString(scope+id+"/sort","SortName"),prefs.getString(scope+id+"/order","Ascending")};}
    void saveLibrarySort(String id,String field,String direction){prefs.edit().putString(scope+id+"/sort",field).putString(scope+id+"/order",direction).apply();}
    String libraryView(String id){return prefs.getString(scope+id+"/view","portrait");}
    void saveLibraryView(String id,String view){prefs.edit().putString(scope+id+"/view",view).apply();}
    String libraryPlayMode(String id){return prefs.getString(scope+id+"/playmode","sequence");}
    void saveLibraryPlayMode(String id,String mode){prefs.edit().putString(scope+id+"/playmode",mode).apply();}
    boolean libraryFolders(String id){return prefs.getBoolean(scope+id+"/folders",false);}
    void saveLibraryFolders(String id,boolean folders){prefs.edit().putBoolean(scope+id+"/folders",folders).apply();}
    String photoView(String id){return prefs.getString(scope+"photo/"+id+"/view",PhotoLogic.VIEW_PORTRAIT);}
    void savePhotoView(String id,String view){prefs.edit().putString(scope+"photo/"+id+"/view",view).apply();}
    String[] photoSort(String id){return new String[]{prefs.getString(scope+"photo/"+id+"/sort",PhotoLogic.SORT_TAKEN_AT),prefs.getString(scope+"photo/"+id+"/order","desc")};}
    void savePhotoSort(String id,String field,String direction){prefs.edit().putString(scope+"photo/"+id+"/sort",field).putString(scope+"photo/"+id+"/order",direction).apply();}
    String photoSlideshowTransition(){return prefs.getString(scope+"photo/slideshow/transition","fade");}
    void savePhotoSlideshowTransition(String value){prefs.edit().putString(scope+"photo/slideshow/transition",value).apply();}
    int photoSlideshowInterval(){return PhotoLogic.clampIntervalMs(prefs.getInt(scope+"photo/slideshow/interval",5000));}
    void savePhotoSlideshowInterval(int ms){prefs.edit().putInt(scope+"photo/slideshow/interval",PhotoLogic.clampIntervalMs(ms)).apply();}
    String photoSlideshowOrder(){return prefs.getString(scope+"photo/slideshow/order","sequence");}
    void savePhotoSlideshowOrder(String value){prefs.edit().putString(scope+"photo/slideshow/order",value).apply();}
    String photoSlideshowBeautify(){return PhotoBeautifyMath.normalizePreset(prefs.getString(scope+"photo/slideshow/beautify",PhotoBeautifyMath.PRESET_AUTO));}
    void savePhotoSlideshowBeautify(String value){prefs.edit().putString(scope+"photo/slideshow/beautify",PhotoBeautifyMath.normalizePreset(value)).apply();}
    int photoSlideshowBeautifyStrength(){return PhotoBeautifyMath.clampStrength(prefs.getInt(scope+"photo/slideshow/beautify-strength",PhotoBeautifyMath.DEFAULT_STRENGTH));}
    void savePhotoSlideshowBeautifyStrength(int pct){prefs.edit().putInt(scope+"photo/slideshow/beautify-strength",PhotoBeautifyMath.clampStrength(pct)).apply();}
    private org.json.JSONObject shared(){return TvAppearance.account(context,api.server,api.session.userId());}
    boolean showHomeLibraries(){return shared().optBoolean("show_home_libraries",true);}
    boolean preferMusicVideoAudio(){return shared().optBoolean(MUSIC_VIDEO_AUDIO);}
    boolean smartCarousel(){return shared().optBoolean("home_carousel",prefs.getBoolean(scope+"smart-carousel",false));}
    void setSmartCarousel(boolean on){prefs.edit().putBoolean(scope+"smart-carousel",on).apply();}
    int imageSize(){
        if(shared().has("card_size")){int size=shared().optInt("card_size",IMAGE_MEDIUM);return Math.max(0,Math.min(4,size));}
        String migratedKey=scope+"image-size-five-level";
        if(!prefs.getBoolean(migratedKey,false)){
            int legacy=prefs.getInt(scope+"image-size",1);
            int migrated=legacy==0?IMAGE_SMALL:legacy==2?IMAGE_LARGE:IMAGE_MEDIUM;
            prefs.edit().putInt(scope+"image-size",migrated).putBoolean(migratedKey,true).apply();
            return migrated;
        }
        int value=prefs.getInt(scope+"image-size",IMAGE_MEDIUM);return value>=0&&value<IMAGE_SIZE_LABELS.length?value:IMAGE_MEDIUM;
    }
    void setImageSize(int value){if(value>=0&&value<IMAGE_SIZE_LABELS.length)prefs.edit().putInt(scope+"image-size",value).putBoolean(scope+"image-size-five-level",true).apply();}
}
