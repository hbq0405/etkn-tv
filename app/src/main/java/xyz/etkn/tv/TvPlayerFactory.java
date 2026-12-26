package xyz.etkn.tv;

import android.app.ActivityManager;
import android.content.Context;
import android.net.Uri;
import androidx.media3.common.*;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.datasource.TransferListener;
import androidx.media3.datasource.okhttp.OkHttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.ExoPlaybackException;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.RenderersFactory;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.extractor.*;
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory;
import androidx.media3.extractor.mkv.MatroskaExtractor;
import androidx.media3.extractor.text.DefaultSubtitleParserFactory;
import androidx.media3.extractor.text.SubtitleParser;
import androidx.media3.ui.SubtitleView;
import io.github.peerless2012.ass.media.AssHandler;
import io.github.peerless2012.ass.media.AssHandlerConfig;
import io.github.peerless2012.ass.media.extractor.AssMatroskaExtractor;
import io.github.peerless2012.ass.media.factory.AssRenderersFactory;
import io.github.peerless2012.ass.media.parser.AssSubtitleParserFactory;
import io.github.peerless2012.ass.media.type.AssRenderType;
import io.github.peerless2012.ass.media.widget.AssSubtitleView;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.ConnectionPool;
import okhttp3.Interceptor;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okio.Timeout;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Playback policies verified against ChaiChai alpha4, adapted to ETKN's pinned JNI. */
@androidx.annotation.OptIn(markerClass=androidx.media3.common.util.UnstableApi.class)
final class TvPlayerFactory {
    private static final OkHttpClient HTTP=buildMediaClient();
    static OkHttpClient buildMediaClient(){
        return new OkHttpClient.Builder().connectTimeout(30,TimeUnit.SECONDS)
            .readTimeout(10,TimeUnit.SECONDS).connectionPool(new ConnectionPool(5,5,TimeUnit.MINUTES))
            .addInterceptor(ServerRoute::media)
            .addInterceptor(chain->chain.withReadTimeout(mediaReadTimeoutSeconds(chain.request().url().encodedPath()),TimeUnit.SECONDS).proceed(chain.request()))
            .addNetworkInterceptor(TvPlayerFactory::sanitizeMediaRequest).build();
    }
    static Response sanitizeMediaRequest(Interceptor.Chain chain)throws IOException{
        Request request=chain.request().newBuilder()
            .header("User-Agent",EtknApi.USER_AGENT)
            .removeHeader("Authorization")
            .removeHeader("X-Emby-Token")
            .removeHeader("X-MediaBrowser-Token")
            .removeHeader("X-Emby-Authorization")
            .removeHeader("Cookie").build();
        return chain.proceed(request);
    }
    static DataSource.Factory httpDataSourceFactory(Call.Factory callFactory,String userAgent){
        return ()->{
            AtomicReference<String> finalUrl=new AtomicReference<>();
            Call.Factory tracking=request->new TrackingCall(callFactory.newCall(request),finalUrl);
            HttpDataSource delegate=new OkHttpDataSource.Factory(tracking).setUserAgent(userAgent).createDataSource();
            return new TrackingHttpDataSource(delegate,finalUrl);
        };
    }
    static int mediaReadTimeoutSeconds(String path){
        return path.startsWith("/api/tv/Transcodes/")&&path.endsWith(".ts")?65:10;
    }
    static ExoPlayer create(Context context,SubtitleView subtitleView,boolean softwareVideo,boolean softwareAudio,boolean enhancedSubtitles){
        return create(context,subtitleView,softwareVideo,softwareAudio,enhancedSubtitles,null);
    }
    static ExoPlayer create(Context context,SubtitleView subtitleView,boolean softwareVideo,boolean softwareAudio,boolean enhancedSubtitles,SubtitleTranslation translation){
        return create(context,subtitleView,softwareVideo,softwareAudio,enhancedSubtitles,translation,null);
    }
    static ExoPlayer create(Context context,SubtitleView subtitleView,boolean softwareVideo,boolean softwareAudio,boolean enhancedSubtitles,SubtitleTranslation translation,PlaybackTiming timing){
        return create(context,subtitleView,softwareVideo,softwareAudio,enhancedSubtitles,translation,timing,null);
    }
    static ExoPlayer create(Context context,SubtitleView subtitleView,boolean softwareVideo,boolean softwareAudio,boolean enhancedSubtitles,SubtitleTranslation translation,PlaybackTiming timing,PlaybackNetwork network){
        return create(context,subtitleView,softwareVideo,softwareAudio,enhancedSubtitles,translation,timing,network,null);
    }
    static ExoPlayer create(Context context,SubtitleView subtitleView,boolean softwareVideo,boolean softwareAudio,boolean enhancedSubtitles,SubtitleTranslation translation,PlaybackTiming timing,PlaybackNetwork network,SubtitleOffsetClock subtitleClock){
        if(subtitleView!=null)subtitleView.setStyle(new androidx.media3.ui.CaptionStyleCompat(android.graphics.Color.WHITE,android.graphics.Color.TRANSPARENT,android.graphics.Color.TRANSPARENT,androidx.media3.ui.CaptionStyleCompat.EDGE_TYPE_OUTLINE,android.graphics.Color.BLACK,null));
        // Authentication stays in same-origin media URIs; never attach ETKN headers to CDN requests.
        DefaultDataSource.Factory data=new DefaultDataSource.Factory(context,httpDataSourceFactory(HTTP,EtknApi.USER_AGENT));
        if(timing!=null)data.setTransferListener(timing);
        androidx.media3.datasource.DataSource.Factory observed=()->{
            androidx.media3.datasource.DataSource value=data.createDataSource();if(network!=null)value.addTransferListener(network);return value;
        };
        ActivityManager memory=(ActivityManager)context.getSystemService(Context.ACTIVITY_SERVICE);
        int bufferMb=memory!=null&&memory.isLowRamDevice()?128:256;
        ExoPlayer.Builder builder=new ExoPlayer.Builder(context).setLoadControl(new DefaultLoadControl.Builder()
            .setBufferDurationsMs(50000,120000,2000,5000).setPrioritizeTimeOverSizeThresholds(false)
            .setBackBuffer(12000,false).setTargetBufferBytes(bufferMb*1024*1024).build());
        RenderersFactory renderers=new TvRenderersFactory(context,softwareVideo,softwareAudio);
        AssHandler ass=enhancedSubtitles&&translation==null?new AssHandler(AssRenderType.OVERLAY_CANVAS,new AssHandlerConfig(10000,64,1920*1080)):null;
        // Keep embedded PGS raw for the decoder worker; external SUP still needs extraction parsing.
        SubtitleParser.Factory delegate=ass==null?new DefaultSubtitleParserFactory():new AssSubtitleParserFactory(ass);
        SubtitleParser.Factory parsers=new TvSubtitleParserFactory(delegate,false);
        DefaultExtractorsFactory defaults=new DefaultExtractorsFactory().setTsExtractorFlags(DefaultTsPayloadReaderFactory.FLAG_IGNORE_SPLICE_INFO_STREAM).setSubtitleParserFactory(parsers);
        ExtractorsFactory extractors=defaults;
        if(ass!=null){
            extractors=()->{
                Extractor[] result=defaults.createExtractors();
                for(int i=0;i<result.length;i++)if(result[i] instanceof MatroskaExtractor)result[i]=new AssMatroskaExtractor(parsers,ass,0);
                return result;
            };
            renderers=new AssRenderersFactory(ass,renderers);
        }
        ExtractorsFactory videoExtractors=new TvExtractorsFactory(extractors,translation);
        SubtitleParser.Factory externalParsers=new TvSubtitleParserFactory(delegate);
        DefaultMediaSourceFactory sources=new DefaultMediaSourceFactory(observed,videoExtractors).setSubtitleParserFactory(externalParsers);
        RenderersFactory originalRenderers=renderers;
        RenderersFactory timedRenderers=(handler,videoListener,audioListener,textOutput,metadataOutput)->{
            androidx.media3.exoplayer.Renderer[] values=originalRenderers.createRenderers(handler,videoListener,audioListener,textOutput,metadataOutput);
            if(subtitleClock!=null)for(int i=0;i<values.length;i++)values[i]=subtitleClock.wrap(values[i]);
            return values;
        };
        ExoPlayer player=builder.setRenderersFactory(timedRenderers).setMediaSourceFactory(new BlurayMediaSourceFactory(sources,observed,videoExtractors,externalParsers)).build();
        try{
            if(ass!=null){ass.init(player);if(subtitleView!=null){subtitleView.addView(new AssSubtitleView(context,ass));SubtitleSize.bindAss(subtitleView,ass);}}
            return player;
        }catch(RuntimeException|LinkageError failure){player.release();clearAssView(subtitleView);throw failure;}
    }
    static void clearAssView(SubtitleView view){if(view!=null){view.setTag(R.id.subtitle_ass_handler,null);for(int i=view.getChildCount()-1;i>=0;i--)if(view.getChildAt(i) instanceof AssSubtitleView)view.removeViewAt(i);}}
    static boolean rendererFailure(PlaybackException error,int type){
        if(!(error instanceof ExoPlaybackException))return false;
        ExoPlaybackException failure=(ExoPlaybackException)error;
        if(failure.type!=ExoPlaybackException.TYPE_RENDERER)return false;
        if(failure.rendererFormat!=null)return MimeTypes.getTrackType(failure.rendererFormat.sampleMimeType)==type;
        String name=failure.rendererName==null?"":failure.rendererName;
        return type==C.TRACK_TYPE_TEXT?name.contains("Text")||name.contains("Ass"):type==C.TRACK_TYPE_VIDEO?name.contains("Video"):type==C.TRACK_TYPE_AUDIO&&name.contains("Audio");
    }
    static boolean subtitleFailure(PlaybackException error){
        if(rendererFailure(error,C.TRACK_TYPE_TEXT))return true;
        for(Throwable cause=error;cause!=null;cause=cause.getCause())for(StackTraceElement frame:cause.getStackTrace())
            if(frame.getClassName().startsWith("io.github.peerless2012.ass."))return true;
        return false;
    }

    private static final class TrackingCall implements Call {
        private final Call delegate;
        private final AtomicReference<String> finalUrl;

        TrackingCall(Call delegate, AtomicReference<String> finalUrl) {
            this.delegate = delegate;
            this.finalUrl = finalUrl;
        }

        @Override public Request request() { return delegate.request(); }

        @Override public Response execute() throws IOException {
            Response response = delegate.execute();
            finalUrl.set(response.request().url().toString());
            return response;
        }

        @Override public void enqueue(Callback responseCallback) {
            delegate.enqueue(new Callback() {
                @Override public void onFailure(Call call, IOException e) {
                    responseCallback.onFailure(call, e);
                }

                @Override public void onResponse(Call call, Response response) throws IOException {
                    finalUrl.set(response.request().url().toString());
                    responseCallback.onResponse(call, response);
                }
            });
        }

        @Override public void cancel() { delegate.cancel(); }
        @Override public boolean isExecuted() { return delegate.isExecuted(); }
        @Override public boolean isCanceled() { return delegate.isCanceled(); }
        @Override public Timeout timeout() { return delegate.timeout(); }
        @Override public Call clone() { return new TrackingCall(delegate.clone(), finalUrl); }
    }

    private static final class TrackingHttpDataSource implements HttpDataSource {
        private final HttpDataSource delegate;
        private final AtomicReference<String> finalUrl;

        TrackingHttpDataSource(HttpDataSource delegate, AtomicReference<String> finalUrl) {
            this.delegate = delegate;
            this.finalUrl = finalUrl;
        }

        @Override public void addTransferListener(TransferListener transferListener) { delegate.addTransferListener(transferListener); }

        @Override public long open(DataSpec dataSpec) throws HttpDataSourceException {
            finalUrl.set(null);
            try {
                return delegate.open(dataSpec);
            } catch (InvalidResponseCodeException error) {
                String resolved = finalUrl.get();
                if (resolved != null && !resolved.isEmpty()) {
                    throw new InvalidResponseCodeException(
                            error.responseCode,
                            error.responseMessage,
                            new DirectLinkRecovery.ResolvedUrlCause(resolved, error.getCause()),
                            error.headerFields,
                            error.dataSpec,
                            error.responseBody
                    );
                }
                throw error;
            }
        }

        @Override public int read(byte[] buffer, int offset, int length) throws HttpDataSourceException { return delegate.read(buffer, offset, length); }
        @Override public Uri getUri() { return delegate.getUri(); }
        @Override public Map<String, List<String>> getResponseHeaders() { return delegate.getResponseHeaders(); }
        @Override public int getResponseCode() { return delegate.getResponseCode(); }
        @Override public void close() throws HttpDataSourceException { delegate.close(); }
        @Override public void setRequestProperty(String name, String value) { delegate.setRequestProperty(name, value); }
        @Override public void clearRequestProperty(String name) { delegate.clearRequestProperty(name); }
        @Override public void clearAllRequestProperties() { delegate.clearAllRequestProperties(); }
    }
}
