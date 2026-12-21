package xyz.etkn.tv;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.LruCache;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.LinearInterpolator;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONObject;

/** TV 端全屏照片幻灯播放页：支持 9 种过场（含横/竖百叶窗）、实时 GPU 美化、顺序/随机、自动翻页与音乐库歌单背景音乐。 */
public final class PhotoSlideshowActivity extends TvActivity {
    private static volatile List<JSONObject> pendingPhotos;

    private static final ExecutorService LOADER = Executors.newFixedThreadPool(2);
    private static final int BLINDS_VERTICAL_SLATS = 10;
    private static final int BLINDS_HORIZONTAL_SLATS = 8;

    private final List<JSONObject> photos = new ArrayList<>();
    private final List<Integer> playOrder = new ArrayList<>();
    private final Random random = new Random();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final LruCache<Long, Bitmap> bitmapCache = new LruCache<>(3);
    private final LruCache<String, Bitmap> beautifiedCache = new LruCache<>(3);
    private final PhotoBeautifier beautifier = new PhotoBeautifier();

    // 懒加载后续分页所需筛选参数
    private String libraryId = "", sort = PhotoLogic.SORT_TAKEN_AT, order = "desc";
    private long randomSeed = 0L;
    private String semanticQuery = "", country = "", admin1 = "", city = "", dateFrom = "", dateTo = "";
    private long personId = 0L;
    private int serverTotal = 0;
    private boolean loadingMore = false;

    // 播放状态
    private int orderCursor = 0;
    private boolean playing = true;
    private boolean randomOrder = false;
    private String transition = "fade";
    private int intervalMs = 5000;
    private String beautifyPreset = PhotoBeautifyMath.PRESET_AUTO;
    private int beautifyStrength = PhotoBeautifyMath.DEFAULT_STRENGTH;
    private boolean comparingOriginal = false;
    private int slideTicket = 0;
    private int beautifyTicket = 0;
    private boolean hudVisible = false;

    // 背景音乐状态（仅限音乐库歌单）
    private boolean bgmOwnedBySlideshow = false;
    private String bgmPlaylistKey = "";
    private String bgmPlaylistName = "";
    private final List<JSONObject> cachedPlaylists = new ArrayList<>();
    private boolean playlistsLoaded = false;

    // 视图
    private BlindsPhotoView backView, frontView;
    private LinearLayout hudContainer;
    private TextView captionView, counterView, bgmBadgeView, compareBadgeView, centerBadgeView;
    private Button playPauseButton, beautifyButton, strengthButton, compareButton, orderButton, transitionButton, intervalButton, bgmButton, infoButton;
    private ValueAnimator activeBlindsAnimator;

    private final Runnable autoAdvanceTask = () -> {
        if (playing && !isFinishing() && !isDestroyed()) {
            stepSlide(1);
        }
    };
    private final Runnable autoHideHudTask = () -> setHudVisible(false);
    private final Runnable hideCenterBadgeTask = () -> {
        if (centerBadgeView != null) {
            centerBadgeView.animate().alpha(0f).setDuration(260).withEndAction(() -> centerBadgeView.setVisibility(View.GONE)).start();
        }
    };
    private final MusicPlayback.Listener bgmListener = () -> runOnUiThread(this::updateHudTexts);

    static void open(
            Context context,
            List<JSONObject> initialPhotos,
            int total,
            int startIndex,
            String libraryId,
            String sort,
            String order,
            long seed,
            String query,
            long personId,
            String country,
            String admin1,
            String city,
            String dateFrom,
            String dateTo) {
        pendingPhotos = new ArrayList<>(initialPhotos);
        Intent intent = new Intent(context, PhotoSlideshowActivity.class)
                .putExtra("startIndex", startIndex)
                .putExtra("total", total)
                .putExtra("libraryId", libraryId == null ? "" : libraryId)
                .putExtra("sort", sort == null ? PhotoLogic.SORT_TAKEN_AT : sort)
                .putExtra("order", order == null ? "desc" : order)
                .putExtra("seed", seed)
                .putExtra("query", query == null ? "" : query)
                .putExtra("personId", personId)
                .putExtra("country", country == null ? "" : country)
                .putExtra("admin1", admin1 == null ? "" : admin1)
                .putExtra("city", city == null ? "" : city)
                .putExtra("dateFrom", dateFrom == null ? "" : dateFrom)
                .putExtra("dateTo", dateTo == null ? "" : dateTo);
        context.startActivity(intent);
    }

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        Intent intent = getIntent();
        List<JSONObject> handoff = pendingPhotos;
        pendingPhotos = null;
        if (handoff != null) photos.addAll(handoff);

        serverTotal = Math.max(photos.size(), intent.getIntExtra("total", photos.size()));
        int startIndex = Math.max(0, Math.min(Math.max(0, photos.size() - 1), intent.getIntExtra("startIndex", 0)));
        libraryId = str(intent, "libraryId", "");
        sort = str(intent, "sort", PhotoLogic.SORT_TAKEN_AT);
        order = str(intent, "order", "desc");
        randomSeed = intent.getLongExtra("seed", System.currentTimeMillis());
        semanticQuery = str(intent, "query", "");
        personId = intent.getLongExtra("personId", 0L);
        country = str(intent, "country", "");
        admin1 = str(intent, "admin1", "");
        city = str(intent, "city", "");
        dateFrom = str(intent, "dateFrom", "");
        dateTo = str(intent, "dateTo", "");

        TvPreferences prefs = new TvPreferences(this, api);
        transition = prefs.photoSlideshowTransition();
        intervalMs = PhotoLogic.clampIntervalMs(prefs.photoSlideshowInterval());
        randomOrder = "random".equals(prefs.photoSlideshowOrder());
        beautifyPreset = prefs.photoSlideshowBeautify();
        beautifyStrength = prefs.photoSlideshowBeautifyStrength();

        FrameLayout stage = new FrameLayout(this);
        stage.setBackgroundColor(Color.BLACK);

        backView = new BlindsPhotoView(this);
        frontView = new BlindsPhotoView(this);
        stage.addView(backView, new FrameLayout.LayoutParams(-1, -1));
        stage.addView(frontView, new FrameLayout.LayoutParams(-1, -1));

        // 左上角原图对比提示（仅在开启对比原图时显示）
        compareBadgeView = text("原图对比中 · 点「恢复美化」或切图恢复", 12, Color.WHITE);
        compareBadgeView.setPadding(dp(14), dp(6), dp(14), dp(6));
        GradientDrawable compareBg = new GradientDrawable();
        compareBg.setColor(Color.argb(175, 22, 28, 40));
        compareBg.setCornerRadius(dp(18));
        compareBadgeView.setBackground(compareBg);
        compareBadgeView.setVisibility(View.GONE);
        FrameLayout.LayoutParams compareParams = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
        compareParams.setMargins(dp(24), dp(20), dp(24), 0);
        stage.addView(compareBadgeView, compareParams);

        // 右上角轻量 BGM 状态提示
        bgmBadgeView = text("", 12, Color.WHITE);
        bgmBadgeView.setPadding(dp(14), dp(6), dp(14), dp(6));
        GradientDrawable bgmBg = new GradientDrawable();
        bgmBg.setColor(Color.argb(150, 12, 16, 24));
        bgmBg.setCornerRadius(dp(18));
        bgmBadgeView.setBackground(bgmBg);
        bgmBadgeView.setVisibility(View.GONE);
        FrameLayout.LayoutParams bgmParams = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
        bgmParams.setMargins(dp(24), dp(20), dp(24), 0);
        stage.addView(bgmBadgeView, bgmParams);

        // 中央短暂状态徽标（暂停/播放/切换提示）
        centerBadgeView = text("", 18, Color.WHITE);
        centerBadgeView.setPadding(dp(24), dp(12), dp(24), dp(12));
        GradientDrawable centerBg = new GradientDrawable();
        centerBg.setColor(Color.argb(190, 12, 16, 24));
        centerBg.setCornerRadius(dp(24));
        centerBadgeView.setBackground(centerBg);
        centerBadgeView.setVisibility(View.GONE);
        stage.addView(centerBadgeView, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));

        // 底部半透明 HUD 控制栏
        hudContainer = column();
        GradientDrawable hudBg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{Color.TRANSPARENT, Color.argb(235, 8, 12, 18)});
        hudContainer.setBackground(hudBg);
        hudContainer.setPadding(dp(36), dp(32), dp(36), dp(24));

        LinearLayout infoRow = row();
        infoRow.setGravity(Gravity.CENTER_VERTICAL);
        captionView = text("", 16, Color.WHITE);
        captionView.setTypeface(null, android.graphics.Typeface.BOLD);
        captionView.setMaxLines(1);
        captionView.setEllipsize(TextUtils.TruncateAt.END);
        counterView = text("", 14, Color.argb(220, 210, 220, 232));
        counterView.setPadding(dp(16), 0, 0, 0);
        infoRow.addView(captionView, new LinearLayout.LayoutParams(0, -2, 1));
        infoRow.addView(counterView);
        hudContainer.addView(infoRow);

        HorizontalScrollView btnScroll = new FocusScroll.Row(this);
        btnScroll.setHorizontalScrollBarEnabled(false);
        btnScroll.setClipToPadding(false);
        btnScroll.setPadding(0, dp(10), 0, dp(4));
        LinearLayout btnRow = row();
        btnScroll.addView(btnRow);

        playPauseButton = button("暂停", this::togglePlayPause);
        beautifyButton = button("", this::chooseBeautifyPreset);
        strengthButton = button("", this::chooseBeautifyStrength);
        compareButton = button("对比原图", this::toggleCompareOriginal);
        orderButton = button("", this::toggleOrder);
        transitionButton = button("", this::chooseTransition);
        intervalButton = button("", this::chooseInterval);
        bgmButton = button("", this::chooseBgmPlaylist);
        infoButton = button("照片信息", this::showCurrentPhotoInfo);

        btnRow.addView(playPauseButton);
        btnRow.addView(beautifyButton);
        btnRow.addView(strengthButton);
        btnRow.addView(compareButton);
        btnRow.addView(orderButton);
        btnRow.addView(transitionButton);
        btnRow.addView(intervalButton);
        btnRow.addView(bgmButton);
        btnRow.addView(infoButton);
        hudContainer.addView(btnScroll);

        TextView remoteHint = text("确认键暂停/继续  ·  左右键切图  ·  上下/菜单键显示控制栏  ·  返回键退出", 12, Color.argb(185, 195, 208, 222));
        remoteHint.setPadding(0, dp(4), 0, 0);
        hudContainer.addView(remoteHint);

        hudContainer.setVisibility(View.GONE);
        stage.addView(hudContainer, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));

        status = text("", 13, MUTED);
        status.setVisibility(View.GONE);
        stage.addView(status, new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.START));

        setContentView(stage);

        if (photos.isEmpty()) {
            showCenterBadge("没有可播放的照片");
            handler.postDelayed(this::finish, 1200);
            return;
        }

        rebuildPlayOrder(startIndex);
        updateHudTexts();
        updateKeepScreenOn();

        MusicPlayback.get(this).addListener(bgmListener);

        showCurrentSlide(0, true);
        // 首次进入短暂展示 HUD，方便用户了解遥控器快捷键和选择背景音乐
        setHudVisible(true);
        scheduleHudAutoHide();
    }

    private static String str(Intent intent, String key, String fallback) {
        String value = intent.getStringExtra(key);
        return value == null ? fallback : value;
    }

    private void rebuildPlayOrder(int keepPhotoIndex) {
        playOrder.clear();
        playOrder.addAll(PhotoLogic.buildPlayOrder(photos.size(), keepPhotoIndex, randomOrder, random));
        orderCursor = randomOrder ? 0 : Math.max(0, Math.min(playOrder.size() - 1, keepPhotoIndex));
    }

    private JSONObject currentPhoto() {
        if (playOrder.isEmpty() || orderCursor < 0 || orderCursor >= playOrder.size()) return null;
        int idx = playOrder.get(orderCursor);
        return idx >= 0 && idx < photos.size() ? photos.get(idx) : null;
    }

    private int currentPhotoIndex() {
        if (playOrder.isEmpty() || orderCursor < 0 || orderCursor >= playOrder.size()) return 0;
        return playOrder.get(orderCursor);
    }

    private void updateKeepScreenOn() {
        if (playing) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
    }

    private void scheduleAutoAdvance() {
        handler.removeCallbacks(autoAdvanceTask);
        if (playing && photos.size() > 1) {
            handler.postDelayed(autoAdvanceTask, intervalMs);
        }
    }

    private void scheduleHudAutoHide() {
        handler.removeCallbacks(autoHideHudTask);
        if (hudVisible) {
            handler.postDelayed(autoHideHudTask, 6000);
        }
    }

    private void setHudVisible(boolean visible) {
        hudVisible = visible;
        handler.removeCallbacks(autoHideHudTask);
        if (visible) {
            updateHudTexts();
            hudContainer.setVisibility(View.VISIBLE);
            hudContainer.setAlpha(0f);
            hudContainer.animate().cancel();
            hudContainer.animate().alpha(1f).setDuration(180).start();
            if (getCurrentFocus() == null || !isDescendantOf(getCurrentFocus(), hudContainer)) {
                playPauseButton.requestFocus();
            }
            scheduleHudAutoHide();
        } else {
            hudContainer.animate().cancel();
            hudContainer.animate().alpha(0f).setDuration(180).withEndAction(() -> {
                if (!hudVisible) hudContainer.setVisibility(View.GONE);
            }).start();
        }
    }

    private boolean isDescendantOf(View view, View ancestor) {
        if (view == null || ancestor == null) return false;
        android.view.ViewParent parent = view.getParent();
        while (parent instanceof View) {
            if (parent == ancestor) return true;
            parent = parent.getParent();
        }
        return false;
    }

    private void showCenterBadge(String text) {
        if (centerBadgeView == null) return;
        handler.removeCallbacks(hideCenterBadgeTask);
        centerBadgeView.animate().cancel();
        centerBadgeView.setText(text);
        centerBadgeView.setAlpha(1f);
        centerBadgeView.setVisibility(View.VISIBLE);
        handler.postDelayed(hideCenterBadgeTask, 1400);
    }

    private void updateHudTexts() {
        JSONObject photo = currentPhoto();
        if (photo != null) {
            String caption = PhotoLogic.shortCaption(photo);
            captionView.setText(caption.isEmpty() ? photo.optString("filename", "照片") : caption);
        } else {
            captionView.setText("");
        }
        int totalDisplay = Math.max(serverTotal, photos.size());
        counterView.setText((orderCursor + 1) + " / " + totalDisplay);

        playPauseButton.setText(playing ? "暂停" : "播放");
        boolean beautifyOn = isBeautifyActive();
        beautifyButton.setText("美化 · " + PhotoBeautifyMath.presetShortLabel(beautifyPreset));
        strengthButton.setText("强度 · " + beautifyStrength + "%");
        strengthButton.setVisibility(beautifyOn ? View.VISIBLE : View.GONE);
        compareButton.setText(comparingOriginal ? "恢复美化" : "对比原图");
        compareButton.setVisibility(beautifyOn ? View.VISIBLE : View.GONE);
        if (compareBadgeView != null) {
            compareBadgeView.setVisibility(beautifyOn && comparingOriginal ? View.VISIBLE : View.GONE);
        }
        orderButton.setText("顺序 · " + (randomOrder ? "随机" : "顺序"));
        transitionButton.setText("过场 · " + PhotoLogic.transitionLabel(transition));
        intervalButton.setText("间隔 · " + PhotoLogic.intervalLabel(intervalMs));

        if (!bgmPlaylistKey.isEmpty()) {
            MusicPlayback playback = MusicPlayback.get(this);
            JSONObject track = playback.queue.current();
            String song = track != null ? EtknApi.title(track) : "";
            bgmButton.setText("音乐 · " + bgmPlaylistName);
            bgmBadgeView.setText("♪ " + bgmPlaylistName + (song.isEmpty() ? "" : " · " + song) + (randomOrder ? "（随机）" : "（顺序）"));
            bgmBadgeView.setVisibility(View.VISIBLE);
        } else {
            bgmButton.setText("背景音乐 · 关闭");
            bgmBadgeView.setVisibility(View.GONE);
        }
    }

    private void stepSlide(int delta) {
        if (playOrder.isEmpty()) return;
        int nextCursor = orderCursor + delta;
        if (nextCursor < 0) {
            nextCursor = playOrder.size() - 1;
        } else if (nextCursor >= playOrder.size()) {
            if (photos.size() < serverTotal) {
                loadMorePhotosIfNeeded(true);
            }
            nextCursor = 0;
        }
        orderCursor = nextCursor;
        showCurrentSlide(delta, false);
        loadMorePhotosIfNeeded(false);
    }

    private boolean isBeautifyActive() {
        return !PhotoBeautifyMath.PRESET_OFF.equals(beautifyPreset) && beautifyStrength > 0;
    }

    private static String beautifyCacheKey(long assetId, String preset, int strength) {
        return assetId + "|" + preset + "|" + strength;
    }

    private void showCurrentSlide(int direction, boolean immediate) {
        JSONObject photo = currentPhoto();
        if (photo == null) return;
        final long assetId = photo.optLong("id", 0);
        comparingOriginal = false;
        final int ticket = ++slideTicket;
        ++beautifyTicket;
        updateHudTexts();
        handler.removeCallbacks(autoAdvanceTask);

        loadSlideBitmap(assetId, isBeautifyActive(), bitmap -> {
            if (ticket != slideTicket || isFinishing() || isDestroyed()) return;
            if (bitmap == null) {
                if (photos.size() > 1 && playing) {
                    handler.postDelayed(() -> stepSlide(direction == 0 ? 1 : direction), 1200);
                }
                return;
            }
            displayWithTransition(bitmap, direction, immediate);
            preloadNeighbor(1);
            scheduleAutoAdvance();
        });
    }

    private void applyBeautifyToCurrentSlide() {
        JSONObject photo = currentPhoto();
        if (photo == null) return;
        final long assetId = photo.optLong("id", 0);
        final int sTicket = slideTicket;
        final int bTicket = ++beautifyTicket;
        boolean wantBeautify = isBeautifyActive() && !comparingOriginal;
        loadSlideBitmap(assetId, wantBeautify, bitmap -> {
            if (sTicket != slideTicket || bTicket != beautifyTicket || isFinishing() || isDestroyed()) return;
            if (bitmap != null && !bitmap.isRecycled()) {
                frontView.setBitmap(bitmap);
                if (wantBeautify) preloadNeighbor(1);
            }
        });
    }

    private void preloadNeighbor(int offset) {
        if (playOrder.size() <= 1) return;
        int nextIdx = (orderCursor + offset + playOrder.size()) % playOrder.size();
        int photoIdx = playOrder.get(nextIdx);
        if (photoIdx >= 0 && photoIdx < photos.size()) {
            long assetId = photos.get(photoIdx).optLong("id", 0);
            if (assetId <= 0) return;
            boolean wantBeautify = isBeautifyActive();
            if (!wantBeautify) {
                if (bitmapCache.get(assetId) == null) {
                    loadPhotoBitmap(assetId, ignored -> {});
                }
                return;
            }
            String bKey = beautifyCacheKey(assetId, beautifyPreset, beautifyStrength);
            if (beautifiedCache.get(bKey) == null) {
                loadSlideBitmap(assetId, true, ignored -> {});
            }
        }
    }

    private void loadSlideBitmap(long assetId, boolean applyBeautify, Consumer<Bitmap> callback) {
        if (!applyBeautify || !isBeautifyActive()) {
            loadPhotoBitmap(assetId, callback);
            return;
        }
        final String preset = beautifyPreset;
        final int strength = beautifyStrength;
        final String bKey = beautifyCacheKey(assetId, preset, strength);
        Bitmap cachedEnhanced = beautifiedCache.get(bKey);
        if (cachedEnhanced != null && !cachedEnhanced.isRecycled()) {
            callback.accept(cachedEnhanced);
            return;
        }
        loadPhotoBitmap(assetId, original -> {
            if (original == null || original.isRecycled() || isFinishing() || isDestroyed()) {
                callback.accept(original);
                return;
            }
            Bitmap hit = beautifiedCache.get(bKey);
            if (hit != null && !hit.isRecycled()) {
                callback.accept(hit);
                return;
            }
            beautifier.beautifyAsync(original, preset, strength, rendered -> runOnUiThread(() -> {
                Bitmap chosen = (rendered != null && !rendered.isRecycled()) ? rendered : original;
                if (chosen != original && !chosen.isRecycled()) {
                    beautifiedCache.put(bKey, chosen);
                }
                if (!isFinishing() && !isDestroyed()) {
                    callback.accept(chosen);
                }
            }));
        });
    }

    private void loadPhotoBitmap(long assetId, Consumer<Bitmap> callback) {
        if (assetId <= 0) {
            callback.accept(null);
            return;
        }
        Bitmap cached = bitmapCache.get(assetId);
        if (cached != null && !cached.isRecycled()) {
            callback.accept(cached);
            return;
        }
        final int maxW = Math.max(1280, getResources().getDisplayMetrics().widthPixels);
        final int maxH = Math.max(720, getResources().getDisplayMetrics().heightPixels);
        final String url = PhotoLogic.imageUrl(api.server, api.userPath(), assetId, "preview");
        LOADER.execute(() -> {
            Bitmap decoded = null;
            HttpURLConnection conn = null;
            try {
                conn = Http.image(url, api, api.token);
                try (InputStream stream = conn.getInputStream();
                     ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = stream.read(buf)) != -1) out.write(buf, 0, n);
                    byte[] payload = out.toByteArray();
                    decoded = decodeFitScreen(payload, maxW, maxH);
                }
            } catch (Exception ignored) {
            } finally {
                if (conn != null) conn.disconnect();
            }
            final Bitmap result = decoded;
            runOnUiThread(() -> {
                if (result != null) bitmapCache.put(assetId, result);
                if (!isFinishing() && !isDestroyed()) callback.accept(result);
            });
        });
    }

    private static Bitmap decodeFitScreen(byte[] payload, int maxW, int maxH) {
        if (payload == null || payload.length == 0) return null;
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(payload, 0, payload.length, opts);
        int sample = 1;
        while (opts.outWidth / (sample * 2) >= maxW && opts.outHeight / (sample * 2) >= maxH) {
            sample *= 2;
        }
        opts.inJustDecodeBounds = false;
        opts.inSampleSize = sample;
        return BitmapFactory.decodeByteArray(payload, 0, payload.length, opts);
    }

    private void cancelSlideAnimations() {
        if (activeBlindsAnimator != null) {
            activeBlindsAnimator.cancel();
            activeBlindsAnimator = null;
        }
        frontView.animate().cancel();
        backView.animate().cancel();
        frontView.setAlpha(1f);
        frontView.setTranslationX(0f);
        frontView.setScaleX(1f);
        frontView.setScaleY(1f);
        frontView.setRotationY(0f);
        frontView.clearBlinds();
        backView.setAlpha(1f);
        backView.setTranslationX(0f);
        backView.setScaleX(1f);
        backView.setScaleY(1f);
        backView.setRotationY(0f);
        backView.clearBlinds();
    }

    private void displayWithTransition(Bitmap nextBitmap, int direction, boolean immediate) {
        cancelSlideAnimations();
        Bitmap prevBitmap = frontView.getBitmap();
        if (immediate || prevBitmap == null || "none".equals(transition)) {
            backView.setBitmap(null);
            frontView.setBitmap(nextBitmap);
            return;
        }

        String effect = PhotoLogic.resolveTransition(transition, random);
        backView.setBitmap(prevBitmap);
        frontView.setBitmap(nextBitmap);

        if ("blinds".equals(effect) || "blinds-h".equals(effect)) {
            boolean horizontal = "blinds-h".equals(effect);
            int slats = horizontal ? BLINDS_HORIZONTAL_SLATS : BLINDS_VERTICAL_SLATS;
            frontView.setBlinds(horizontal, slats, 0f);
            activeBlindsAnimator = ValueAnimator.ofFloat(0f, 1f);
            activeBlindsAnimator.setDuration(760);
            activeBlindsAnimator.setInterpolator(new AccelerateDecelerateInterpolator());
            activeBlindsAnimator.addUpdateListener(anim -> frontView.setBlinds(horizontal, slats, (Float) anim.getAnimatedValue()));
            activeBlindsAnimator.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator animation) {
                    frontView.clearBlinds();
                    backView.setBitmap(null);
                }
            });
            activeBlindsAnimator.start();
            return;
        }

        if ("slide".equals(effect)) {
            int width = Math.max(frontView.getWidth(), getResources().getDisplayMetrics().widthPixels);
            float startX = direction < 0 ? -width : width;
            frontView.setTranslationX(startX);
            frontView.animate()
                    .translationX(0f)
                    .setDuration(520)
                    .setInterpolator(new DecelerateInterpolator())
                    .withEndAction(() -> backView.setBitmap(null))
                    .start();
            backView.animate()
                    .translationX(-startX * 0.25f)
                    .alpha(0.35f)
                    .setDuration(520)
                    .setInterpolator(new DecelerateInterpolator())
                    .start();
            return;
        }

        if ("zoom-fade".equals(effect)) {
            frontView.setAlpha(0f);
            frontView.setScaleX(1.08f);
            frontView.setScaleY(1.08f);
            frontView.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(640)
                    .setInterpolator(new DecelerateInterpolator())
                    .withEndAction(() -> backView.setBitmap(null))
                    .start();
            return;
        }

        if ("kenburns".equals(effect)) {
            frontView.setAlpha(0f);
            frontView.setScaleX(1.0f);
            frontView.setScaleY(1.0f);
            frontView.animate()
                    .alpha(1f)
                    .setDuration(550)
                    .withEndAction(() -> {
                        backView.setBitmap(null);
                        frontView.animate()
                                .scaleX(1.07f)
                                .scaleY(1.07f)
                                .setDuration(Math.max(2000, intervalMs))
                                .setInterpolator(new LinearInterpolator())
                                .start();
                    })
                    .start();
            return;
        }

        if ("flip".equals(effect)) {
            float cameraDistance = 8000f * getResources().getDisplayMetrics().density;
            backView.setCameraDistance(cameraDistance);
            frontView.setCameraDistance(cameraDistance);
            frontView.setAlpha(0f);
            frontView.setRotationY(direction < 0 ? -90f : 90f);
            backView.animate()
                    .rotationY(direction < 0 ? 90f : -90f)
                    .setDuration(280)
                    .setInterpolator(new AccelerateDecelerateInterpolator())
                    .withEndAction(() -> {
                        backView.setBitmap(null);
                        frontView.setAlpha(1f);
                        frontView.animate()
                                .rotationY(0f)
                                .setDuration(320)
                                .setInterpolator(new DecelerateInterpolator())
                                .start();
                    })
                    .start();
            return;
        }

        // 默认 fade 淡入淡出
        frontView.setAlpha(0f);
        frontView.animate()
                .alpha(1f)
                .setDuration(560)
                .setInterpolator(new DecelerateInterpolator())
                .withEndAction(() -> backView.setBitmap(null))
                .start();
    }

    private void loadMorePhotosIfNeeded(boolean force) {
        if (loadingMore || photos.size() >= serverTotal) return;
        if (!force && playOrder.size() - orderCursor > 12) return;
        loadingMore = true;
        final int start = photos.size();
        String path = PhotoLogic.listQuery(
                api.userPath(), libraryId, sort, order, randomSeed,
                start, 100, semanticQuery, personId, country, admin1, city, dateFrom, dateTo);
        async(() -> api.get(path), result -> {
            loadingMore = false;
            List<JSONObject> extra = EtknApi.rows(result);
            serverTotal = result.optInt("total", Math.max(serverTotal, start + extra.size()));
            if (extra.isEmpty()) {
                serverTotal = photos.size();
                return;
            }
            int oldSize = photos.size();
            photos.addAll(extra);
            List<Integer> extraIndices = new ArrayList<>(extra.size());
            for (int i = oldSize; i < photos.size(); i++) extraIndices.add(i);
            if (randomOrder) java.util.Collections.shuffle(extraIndices, random);
            playOrder.addAll(extraIndices);
            updateHudTexts();
        });
    }

    private void togglePlayPause() {
        playing = !playing;
        updateKeepScreenOn();
        updateHudTexts();
        showCenterBadge(playing ? "▶ 继续幻灯播放" : "⏸ 已暂停");
        if (playing) {
            scheduleAutoAdvance();
        } else {
            handler.removeCallbacks(autoAdvanceTask);
        }
        // 背景音乐跟随暂停/继续
        if (bgmOwnedBySlideshow && !bgmPlaylistKey.isEmpty()) {
            MusicPlayback playback = MusicPlayback.get(this);
            if (playback.queue.current() != null && playback.playing() != playing) {
                playback.toggle();
            }
        }
        if (hudVisible) scheduleHudAutoHide();
    }

    private void toggleOrder() {
        int currentIdx = currentPhotoIndex();
        randomOrder = !randomOrder;
        new TvPreferences(this, api).savePhotoSlideshowOrder(randomOrder ? "random" : "sequence");
        rebuildPlayOrder(currentIdx);
        // 同步音乐库歌单 BGM 播放模式（严格跟随幻灯片顺序/随机）
        if (bgmOwnedBySlideshow && !bgmPlaylistKey.isEmpty()) {
            MusicPlayback.get(this).mode(PhotoLogic.bgmModeForOrder(randomOrder));
        }
        updateHudTexts();
        showCenterBadge(randomOrder ? "随机播放（背景音乐已同步随机）" : "顺序播放（背景音乐已同步顺序）");
        if (hudVisible) scheduleHudAutoHide();
    }

    private void chooseBeautifyPreset() {
        handler.removeCallbacks(autoHideHudTask);
        int selected = Math.max(0, Arrays.asList(PhotoBeautifyMath.PRESET_KEYS).indexOf(beautifyPreset));
        AlertDialog dialog = PlayerChoiceDialog.create(
                this,
                "幻灯片实时美化",
                PhotoBeautifyMath.PRESET_LABELS,
                selected,
                (choice, index) -> {
                    choice.dismiss();
                    beautifyPreset = PhotoBeautifyMath.PRESET_KEYS[index];
                    comparingOriginal = false;
                    new TvPreferences(this, api).savePhotoSlideshowBeautify(beautifyPreset);
                    updateHudTexts();
                    showCenterBadge(PhotoBeautifyMath.PRESET_OFF.equals(beautifyPreset)
                            ? "已关闭实时美化（显示原图）"
                            : "美化：" + PhotoBeautifyMath.presetShortLabel(beautifyPreset) + "（" + beautifyStrength + "%）");
                    applyBeautifyToCurrentSlide();
                    scheduleHudAutoHide();
                },
                460);
        dialog.setOnDismissListener(d -> scheduleHudAutoHide());
        dialog.show();
    }

    private void chooseBeautifyStrength() {
        if (!isBeautifyActive()) return;
        handler.removeCallbacks(autoHideHudTask);
        int selected = 2;
        for (int i = 0; i < PhotoBeautifyMath.STRENGTH_OPTIONS.length; i++) {
            if (PhotoBeautifyMath.STRENGTH_OPTIONS[i] == beautifyStrength) {
                selected = i;
                break;
            }
        }
        AlertDialog dialog = PlayerChoiceDialog.create(
                this,
                "美化强度",
                PhotoBeautifyMath.STRENGTH_LABELS,
                selected,
                (choice, index) -> {
                    choice.dismiss();
                    beautifyStrength = PhotoBeautifyMath.STRENGTH_OPTIONS[index];
                    comparingOriginal = false;
                    new TvPreferences(this, api).savePhotoSlideshowBeautifyStrength(beautifyStrength);
                    updateHudTexts();
                    showCenterBadge("美化强度：" + beautifyStrength + "%");
                    applyBeautifyToCurrentSlide();
                    scheduleHudAutoHide();
                },
                400);
        dialog.setOnDismissListener(d -> scheduleHudAutoHide());
        dialog.show();
    }

    private void toggleCompareOriginal() {
        if (!isBeautifyActive()) return;
        comparingOriginal = !comparingOriginal;
        updateHudTexts();
        showCenterBadge(comparingOriginal
                ? "对比原图"
                : "恢复美化：" + PhotoBeautifyMath.presetShortLabel(beautifyPreset));
        applyBeautifyToCurrentSlide();
        if (hudVisible) scheduleHudAutoHide();
    }

    private void chooseTransition() {
        handler.removeCallbacks(autoHideHudTask);
        int selected = Math.max(0, Arrays.asList(PhotoLogic.TRANSITION_KEYS).indexOf(transition));
        AlertDialog dialog = PlayerChoiceDialog.create(
                this,
                "幻灯片过场效果",
                PhotoLogic.TRANSITION_LABELS,
                selected,
                (choice, index) -> {
                    choice.dismiss();
                    transition = PhotoLogic.TRANSITION_KEYS[index];
                    new TvPreferences(this, api).savePhotoSlideshowTransition(transition);
                    updateHudTexts();
                    showCenterBadge("过场：" + PhotoLogic.transitionLabel(transition));
                    scheduleHudAutoHide();
                },
                440);
        dialog.setOnDismissListener(d -> scheduleHudAutoHide());
        dialog.show();
    }

    private void chooseInterval() {
        handler.removeCallbacks(autoHideHudTask);
        int selected = 1;
        for (int i = 0; i < PhotoLogic.INTERVAL_OPTIONS_MS.length; i++) {
            if (PhotoLogic.INTERVAL_OPTIONS_MS[i] == intervalMs) {
                selected = i;
                break;
            }
        }
        AlertDialog dialog = PlayerChoiceDialog.create(
                this,
                "幻灯片切换间隔",
                PhotoLogic.INTERVAL_LABELS,
                selected,
                (choice, index) -> {
                    choice.dismiss();
                    intervalMs = PhotoLogic.INTERVAL_OPTIONS_MS[index];
                    new TvPreferences(this, api).savePhotoSlideshowInterval(intervalMs);
                    updateHudTexts();
                    scheduleAutoAdvance();
                    scheduleHudAutoHide();
                },
                360);
        dialog.setOnDismissListener(d -> scheduleHudAutoHide());
        dialog.show();
    }

    private void chooseBgmPlaylist() {
        handler.removeCallbacks(autoHideHudTask);
        if (playlistsLoaded) {
            showBgmDialog();
            return;
        }
        showCenterBadge("正在读取音乐库歌单…");
        async(() -> api.get(api.userPath() + "/Music?Tab=playlists"), result -> {
            cachedPlaylists.clear();
            JSONArray arr = result.optJSONArray("Playlists");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject obj = arr.optJSONObject(i);
                    if (obj != null && obj.optInt("Count", 0) > 0) cachedPlaylists.add(obj);
                }
            }
            playlistsLoaded = true;
            showBgmDialog();
        });
    }

    private void showBgmDialog() {
        List<String> labels = new ArrayList<>();
        labels.add("无背景音乐（关闭）");
        int selected = 0;
        for (int i = 0; i < cachedPlaylists.size(); i++) {
            JSONObject pl = cachedPlaylists.get(i);
            String key = pl.optString("Key", "");
            labels.add(pl.optString("Name", "歌单") + "  ·  " + pl.optInt("Count", 0) + " 首");
            if (!bgmPlaylistKey.isEmpty() && bgmPlaylistKey.equals(key)) selected = i + 1;
        }
        if (cachedPlaylists.isEmpty()) {
            showCenterBadge("音乐库暂无可用歌单");
            scheduleHudAutoHide();
            return;
        }
        AlertDialog dialog = PlayerChoiceDialog.create(
                this,
                "选择幻灯片背景音乐（仅音乐库歌单）",
                labels.toArray(new String[0]),
                selected,
                (choice, index) -> {
                    choice.dismiss();
                    if (index == 0) {
                        stopBgm();
                        showCenterBadge("已关闭背景音乐");
                    } else {
                        JSONObject pl = cachedPlaylists.get(index - 1);
                        startBgmPlaylist(pl.optString("Key", ""), pl.optString("Name", "歌单"));
                    }
                    scheduleHudAutoHide();
                },
                520);
        dialog.setOnDismissListener(d -> scheduleHudAutoHide());
        dialog.show();
    }

    private void startBgmPlaylist(String key, String name) {
        if (key == null || key.isEmpty()) return;
        bgmPlaylistKey = key;
        bgmPlaylistName = name;
        showCenterBadge("正在加载歌单：" + name);
        String trackPath = api.userPath() + "/Music?Tab=playlists&Key=" + EtknApi.encode(key)
                + "&AudioOnly=1&SortBy=SortName&SortOrder=Ascending";
        async(() -> api.get(trackPath + "&StartIndex=0&Limit=200"), result -> {
            List<JSONObject> tracks = new ArrayList<>();
            for (JSONObject item : EtknApi.rows(result)) {
                if ("Audio".equals(item.optString("Type"))) tracks.add(item);
            }
            if (tracks.isEmpty()) {
                bgmPlaylistKey = "";
                bgmPlaylistName = "";
                showCenterBadge("该歌单暂无可播放歌曲");
                updateHudTexts();
                return;
            }
            bgmOwnedBySlideshow = true;
            MusicPlayback playback = MusicPlayback.get(this);
            playback.mode(PhotoLogic.bgmModeForOrder(randomOrder));
            int firstIdx = randomOrder ? random.nextInt(tracks.size()) : 0;
            playback.play(tracks, tracks.get(firstIdx), trackPath, result.optInt("TotalRecordCount", tracks.size()));
            if (!playing && playback.playing()) playback.toggle();
            updateHudTexts();
            showCenterBadge("♪ 背景音乐：" + name + (randomOrder ? "（随机）" : "（顺序）"));
        });
    }

    private void stopBgm() {
        bgmPlaylistKey = "";
        bgmPlaylistName = "";
        if (bgmOwnedBySlideshow) {
            bgmOwnedBySlideshow = false;
            MusicPlayback.stop();
        }
        updateHudTexts();
    }

    private void showCurrentPhotoInfo() {
        JSONObject photo = currentPhoto();
        if (photo == null) return;
        handler.removeCallbacks(autoHideHudTask);
        String summary = PhotoLogic.exifSummary(photo);
        AlertDialog dialog = dialogBuilder()
                .setTitle(photo.optString("filename", "照片信息"))
                .setMessage(summary.isEmpty() ? "暂无详细信息" : summary)
                .setNegativeButton("关闭", null)
                .create();
        dialog.setOnDismissListener(d -> scheduleHudAutoHide());
        dialog.show();
        themeDialog(dialog);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            int code = event.getKeyCode();
            if (code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
                togglePlayPause();
                return true;
            }
            if (code == KeyEvent.KEYCODE_MENU) {
                setHudVisible(!hudVisible);
                return true;
            }
            if (!hudVisible) {
                if (code == KeyEvent.KEYCODE_DPAD_LEFT) {
                    stepSlide(-1);
                    return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    stepSlide(1);
                    return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) {
                    togglePlayPause();
                    return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN) {
                    setHudVisible(true);
                    return true;
                }
            } else {
                scheduleHudAutoHide();
                if (code == KeyEvent.KEYCODE_DPAD_UP) {
                    setHudVisible(false);
                    return true;
                }
            }
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public void onBackPressed() {
        if (hudVisible) {
            setHudVisible(false);
            return;
        }
        stopBgm();
        super.onBackPressed();
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(autoAdvanceTask);
        handler.removeCallbacks(autoHideHudTask);
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (playing && !photos.isEmpty()) {
            scheduleAutoAdvance();
        }
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        cancelSlideAnimations();
        if (MusicPlayback.active() || bgmOwnedBySlideshow) {
            MusicPlayback.get(this).removeListener(bgmListener);
        }
        if (bgmOwnedBySlideshow) {
            bgmOwnedBySlideshow = false;
            MusicPlayback.stop();
        }
        beautifier.release();
        beautifiedCache.evictAll();
        bitmapCache.evictAll();
        super.onDestroy();
    }

    /** 支持横/竖百叶窗分条裁剪与等比居中绘制的自定义照片视图。 */
    private static final class BlindsPhotoView extends View {
        private Bitmap bitmap;
        private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        private final Rect srcRect = new Rect();
        private final RectF dstRect = new RectF();
        private boolean blindsActive = false;
        private boolean blindsHorizontal = false;
        private int blindsSlats = BLINDS_VERTICAL_SLATS;
        private float blindsProgress = 1f;

        BlindsPhotoView(Context context) {
            super(context);
        }

        Bitmap getBitmap() {
            return bitmap;
        }

        void setBitmap(Bitmap next) {
            this.bitmap = next;
            invalidate();
        }

        void setBlinds(boolean horizontal, int slats, float progress) {
            this.blindsActive = true;
            this.blindsHorizontal = horizontal;
            this.blindsSlats = Math.max(1, slats);
            this.blindsProgress = Math.max(0f, Math.min(1f, progress));
            invalidate();
        }

        void clearBlinds() {
            if (blindsActive) {
                blindsActive = false;
                blindsProgress = 1f;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (bitmap == null || bitmap.isRecycled()) return;
            int vw = getWidth();
            int vh = getHeight();
            int bw = bitmap.getWidth();
            int bh = bitmap.getHeight();
            if (vw <= 0 || vh <= 0 || bw <= 0 || bh <= 0) return;

            float scale = Math.min((float) vw / bw, (float) vh / bh);
            float dw = bw * scale;
            float dh = bh * scale;
            float left = (vw - dw) * 0.5f;
            float top = (vh - dh) * 0.5f;
            srcRect.set(0, 0, bw, bh);
            dstRect.set(left, top, left + dw, top + dh);

            if (!blindsActive) {
                canvas.drawBitmap(bitmap, srcRect, dstRect, paint);
                return;
            }

            if (blindsProgress <= 0f) return;
            if (blindsHorizontal) {
                float slatH = (float) vh / blindsSlats;
                float revealH = slatH * blindsProgress;
                for (int i = 0; i < blindsSlats; i++) {
                    float y0 = i * slatH;
                    canvas.save();
                    canvas.clipRect(0f, y0, vw, y0 + revealH + 1f);
                    canvas.drawBitmap(bitmap, srcRect, dstRect, paint);
                    canvas.restore();
                }
            } else {
                float slatW = (float) vw / blindsSlats;
                float revealW = slatW * blindsProgress;
                for (int i = 0; i < blindsSlats; i++) {
                    float x0 = i * slatW;
                    canvas.save();
                    canvas.clipRect(x0, 0f, x0 + revealW + 1f, vh);
                    canvas.drawBitmap(bitmap, srcRect, dstRect, paint);
                    canvas.restore();
                }
            }
        }
    }
}
