package xyz.etkn.tv;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** TV 端照片媒体库浏览页：支持照片墙、时间轴、人物、地点、中文场景语义搜索与幻灯播放。 */
public final class PhotoActivity extends TvActivity {
    private static final String[] TABS = {"wall", "timeline", "people", "places"};
    private static final String[] TAB_LABELS = {"照片墙", "时间轴", "人物", "地点"};
    private static final int PAGE_SIZE = 60;

    private String libraryId = "";
    private String libraryTitle = "照片库";
    private String tab = "wall";
    private String viewMode = PhotoLogic.VIEW_PORTRAIT;
    private String sort = PhotoLogic.SORT_TAKEN_AT;
    private String order = "desc";
    private long randomSeed = System.currentTimeMillis();

    // 当前照片墙筛选条件
    private String semanticQuery = "";
    private long personId = 0;
    private String personName = "";
    private String monthFilter = "";
    private String countryFilter = "";
    private String admin1Filter = "";
    private String cityFilter = "";
    private String placeFilterLabel = "";

    private final ArrayDeque<PhotoLogic.BrowseState> backStack = new ArrayDeque<>();
    private final List<JSONObject> libraries = new ArrayList<>();
    private final List<JSONObject> loadedPhotos = new ArrayList<>();

    private int revision, offset, total;
    private boolean loading, pageFailed;
    private android.os.CancellationSignal pageRequest;

    private TextView headingLabel;
    private LinearLayout tabMenu;
    private HorizontalScrollView controlBar;
    private Button libraryButton, viewButton, sortButton, orderButton, slideshowButton, clearFilterButton;
    private GridLayout listing;
    private Button retryMoreButton;
    private HorizontalScrollView mainMenu;
    private View previousFocus;
    private int menuTransitionKey;

    static void open(Context context, String libraryId, String title) {
        context.startActivity(new Intent(context, PhotoActivity.class)
                .putExtra("libraryId", libraryId == null ? "" : libraryId)
                .putExtra("title", title == null || title.isEmpty() ? "照片库" : title));
    }

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        Intent intent = getIntent();
        libraryId = PhotoLogic.normalizeLibraryId(intent.getStringExtra("libraryId"));
        String passedTitle = intent.getStringExtra("title");
        if (passedTitle != null && !passedTitle.trim().isEmpty()) libraryTitle = passedTitle.trim();

        TvPreferences prefs = new TvPreferences(this, api);
        String prefKey = libraryId.isEmpty() ? "all" : libraryId;
        viewMode = prefs.photoView(prefKey);
        String[] savedSort = prefs.photoSort(prefKey);
        sort = savedSort[0];
        order = savedSort[1];

        FrameLayout stage = new FrameLayout(this);
        screenScroll = new FocusScroll.Vertical(this);
        screenScroll.setFillViewport(true);
        screenScroll.setClipToPadding(false);
        root = column();
        root.setPadding(dp(36), dp(20), dp(36), dp(28));
        screenScroll.addView(root);
        stage.addView(screenScroll, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout heading = row();
        heading.setGravity(Gravity.CENTER_VERTICAL);
        headingLabel = text(libraryTitle, 25, TEXT);
        headingLabel.setTypeface(null, android.graphics.Typeface.BOLD);
        headingLabel.setPadding(dp(8), 0, dp(24), 0);
        heading.addView(headingLabel);

        HorizontalScrollView navigation = new FocusScroll.Row(this);
        navigation.setHorizontalScrollBarEnabled(false);
        navigation.setClipToPadding(false);
        navigation.setPadding(dp(8), dp(10), dp(8), dp(10));
        tabMenu = row();
        navigation.addView(tabMenu);
        heading.addView(navigation, new LinearLayout.LayoutParams(0, -2, 1));
        root.addView(heading);

        for (int i = 0; i < TABS.length; i++) {
            final int at = i;
            Button choice = button(TAB_LABELS[i], () -> switchTab(TABS[at]));
            choice.setBackground(transparentFocusBackground());
            tabMenu.addView(choice);
        }
        Button searchTabButton = button("场景搜索", this::openSceneSearchDialog);
        searchTabButton.setBackground(transparentFocusBackground());
        tabMenu.addView(searchTabButton);

        controlBar = new FocusScroll.Row(this);
        controlBar.setHorizontalScrollBarEnabled(false);
        controlBar.setClipToPadding(false);
        controlBar.setPadding(dp(8), dp(4), dp(8), dp(6));
        LinearLayout controls = row();
        controlBar.addView(controls);
        root.addView(controlBar);

        libraryButton = button("照片库 ▾", this::chooseLibrary);
        libraryButton.setVisibility(View.GONE);
        slideshowButton = button("幻灯播放", () -> startSlideshow(0));
        viewButton = button("", this::chooseViewMode);
        sortButton = button("", this::chooseSort);
        orderButton = button("", this::toggleOrderOrReshuffle);
        clearFilterButton = button("", this::clearFiltersAndReload);
        clearFilterButton.setVisibility(View.GONE);

        controls.addView(libraryButton);
        controls.addView(slideshowButton);
        controls.addView(viewButton);
        controls.addView(sortButton);
        controls.addView(orderButton);
        controls.addView(clearFilterButton);

        status = text("", 13, MUTED);
        status.setPadding(dp(8), dp(4), dp(8), dp(4));
        root.addView(status);

        content = column();
        content.setPadding(dp(8), dp(8), dp(8), dp(16));
        root.addView(content);

        nav = row();
        nav.setGravity(Gravity.CENTER_VERTICAL);
        nav.setBaselineAligned(false);
        nav.setPadding(dp(12), dp(8), dp(12), dp(8));
        mainMenu = new HorizontalScrollView(this);
        mainMenu.setHorizontalScrollBarEnabled(false);
        mainMenu.setBackground(capsuleSurface(TvAppearance.surface(appearanceDark())));
        mainMenu.addView(nav, new FrameLayout.LayoutParams(-2, -1));
        mainMenu.setVisibility(View.GONE);
        FrameLayout.LayoutParams menuBounds = new FrameLayout.LayoutParams(-2, dp(68), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        menuBounds.topMargin = dp(12);
        stage.addView(mainMenu, menuBounds);

        mainMenuItem("首页", () -> openHome("home"));
        mainMenuItem("媒体库", () -> openHome("library"));
        mainMenuItem("音乐", () -> MusicActivity.open(this, "", "recommended", "", "音乐"));
        mainMenuItem("照片", () -> {
            backStack.clear();
            clearFiltersOnly();
            tab = "wall";
            load();
        });
        mainMenuItem("收藏", () -> openHome("favorites"));
        mainMenuItem("搜索", () -> openHome("search"));
        mainMenuItem("设置", () -> open(SettingsActivity.class));

        screenScroll.setOnScrollChangeListener((view, x, y, oldX, oldY) -> nextPageIfNeeded());
        root.addOnLayoutChangeListener((view, l, t, r, b, ol, ot, or, ob) -> nextPageIfNeeded());
        stage.getViewTreeObserver().addOnGlobalFocusChangeListener((prev, focused) -> nextPageIfNeeded());

        setContentView(stage);
        tabMenu.getChildAt(0).requestFocus();

        async(() -> api.get("/api/tv/auth/check_status"), result -> {
            JSONObject user = result.optJSONObject("user");
            if (user != null && user.optBoolean("can_access_discovery")) {
                int index = nav.getChildCount() - 1;
                mainMenuItem("影视探索", () -> open(DiscoveryActivity.class));
                View entry = nav.getChildAt(nav.getChildCount() - 1);
                nav.removeView(entry);
                nav.addView(entry, index);
            }
        });

        loadLibrariesMeta();
        load();
    }

    private void loadLibrariesMeta() {
        async(() -> api.get(api.userPath() + "/Photos/Libraries"), result -> {
            libraries.clear();
            libraries.addAll(EtknApi.rows(result));
            if (libraries.size() > 1) {
                libraryButton.setVisibility(View.VISIBLE);
                updateLibraryButtonLabel();
            } else {
                libraryButton.setVisibility(View.GONE);
                if (libraries.size() == 1 && libraryId.isEmpty()) {
                    JSONObject only = libraries.get(0);
                    libraryId = String.valueOf(only.optLong("id", 0));
                    String name = only.optString("name", "").trim();
                    if (!name.isEmpty()) {
                        libraryTitle = name;
                        headingLabel.setText(libraryTitle);
                    }
                }
            }
        });
    }

    private void updateLibraryButtonLabel() {
        if (libraryId.isEmpty()) {
            libraryButton.setText("照片库 · 全部");
            headingLabel.setText("照片库");
            return;
        }
        for (JSONObject lib : libraries) {
            if (libraryId.equals(String.valueOf(lib.optLong("id", 0)))) {
                String name = lib.optString("name", "照片库");
                libraryButton.setText("照片库 · " + name);
                headingLabel.setText(name);
                return;
            }
        }
        libraryButton.setText("照片库 · " + libraryTitle);
    }

    private void chooseLibrary() {
        if (libraries.size() <= 1) return;
        List<String> labels = new ArrayList<>();
        List<String> ids = new ArrayList<>();
        labels.add("全部照片库");
        ids.add("");
        int selected = 0;
        for (int i = 0; i < libraries.size(); i++) {
            JSONObject lib = libraries.get(i);
            String id = String.valueOf(lib.optLong("id", 0));
            labels.add(lib.optString("name", "照片库") + " (" + lib.optInt("count", 0) + ")");
            ids.add(id);
            if (id.equals(libraryId)) selected = i + 1;
        }
        AlertDialog dialog = PlayerChoiceDialog.create(
                this,
                "切换照片库",
                labels.toArray(new String[0]),
                selected,
                (choice, index) -> {
                    choice.dismiss();
                    libraryId = ids.get(index);
                    libraryTitle = index == 0 ? "照片库" : libraries.get(index - 1).optString("name", "照片库");
                    updateLibraryButtonLabel();
                    backStack.clear();
                    clearFiltersOnly();
                    load();
                },
                460);
        dialog.show();
    }

    private PhotoLogic.BrowseState snapshotState() {
        return new PhotoLogic.BrowseState(
                tab, semanticQuery, personId, personName,
                monthFilter, countryFilter, admin1Filter, cityFilter, placeFilterLabel);
    }

    private void restoreState(PhotoLogic.BrowseState state) {
        tab = state.tab;
        semanticQuery = state.query;
        personId = state.personId;
        personName = state.personName;
        monthFilter = state.month;
        countryFilter = state.country;
        admin1Filter = state.admin1;
        cityFilter = state.city;
        placeFilterLabel = state.placeLabel;
    }

    private void clearFiltersOnly() {
        semanticQuery = "";
        personId = 0;
        personName = "";
        monthFilter = "";
        countryFilter = "";
        admin1Filter = "";
        cityFilter = "";
        placeFilterLabel = "";
    }

    private void clearFiltersAndReload() {
        backStack.clear();
        clearFiltersOnly();
        tab = "wall";
        load();
    }

    private void switchTab(String nextTab) {
        if (!tab.equals(nextTab)) {
            backStack.clear();
        }
        if (!"wall".equals(nextTab)) {
            clearFiltersOnly();
        }
        tab = nextTab;
        load();
    }

    private void enterFilteredWall(Runnable applyFilter) {
        backStack.push(snapshotState());
        clearFiltersOnly();
        applyFilter.run();
        tab = "wall";
        load();
    }

    private void updateControls() {
        boolean isWall = "wall".equals(tab);
        controlBar.setVisibility(isWall || libraries.size() > 1 ? View.VISIBLE : View.GONE);
        slideshowButton.setVisibility(isWall ? View.VISIBLE : View.GONE);
        viewButton.setVisibility(isWall ? View.VISIBLE : View.GONE);
        sortButton.setVisibility(isWall ? View.VISIBLE : View.GONE);
        orderButton.setVisibility(isWall ? View.VISIBLE : View.GONE);

        viewButton.setText("视图 · " + PhotoLogic.viewLabel(viewMode));
        sortButton.setText("排序 · " + PhotoLogic.sortLabel(sort));
        if (PhotoLogic.SORT_RANDOM.equals(sort)) {
            orderButton.setText("换一批");
        } else {
            orderButton.setText("顺序 · " + ("asc".equalsIgnoreCase(order) ? "升序" : "降序"));
        }

        PhotoLogic.BrowseState current = snapshotState();
        if (isWall && current.hasFilter()) {
            clearFilterButton.setVisibility(View.VISIBLE);
            clearFilterButton.setText("✕ 清除筛选 · " + current.filterDescription());
        } else {
            clearFilterButton.setVisibility(View.GONE);
        }

        slideshowButton.setEnabled(!loadedPhotos.isEmpty());

        for (int i = 0; i < TABS.length; i++) {
            Button choice = (Button) tabMenu.getChildAt(i);
            boolean active = TABS[i].equals(tab);
            themeText(choice, active ? ACCENT : TEXT);
            choice.setTypeface(null, active ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
        }
        Button searchBtn = (Button) tabMenu.getChildAt(TABS.length);
        boolean searchActive = !semanticQuery.isEmpty();
        themeText(searchBtn, searchActive ? ACCENT : TEXT);
        searchBtn.setTypeface(null, searchActive ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
    }

    private void chooseViewMode() {
        int current = Math.max(0, Arrays.asList(PhotoLogic.VIEW_KEYS).indexOf(viewMode));
        AlertDialog dialog = PlayerChoiceDialog.create(
                this,
                "照片卡片视图",
                PhotoLogic.VIEW_LABELS,
                current,
                (choice, index) -> {
                    choice.dismiss();
                    viewMode = PhotoLogic.VIEW_KEYS[index];
                    new TvPreferences(this, api).savePhotoView(libraryId.isEmpty() ? "all" : libraryId, viewMode);
                    load();
                },
                380);
        dialog.show();
    }

    private void chooseSort() {
        int current = Math.max(0, Arrays.asList(PhotoLogic.SORT_KEYS).indexOf(sort));
        AlertDialog dialog = PlayerChoiceDialog.create(
                this,
                "照片排序方式",
                PhotoLogic.SORT_LABELS,
                current,
                (choice, index) -> {
                    choice.dismiss();
                    sort = PhotoLogic.SORT_KEYS[index];
                    if (PhotoLogic.SORT_RANDOM.equals(sort)) {
                        randomSeed = System.currentTimeMillis();
                    }
                    new TvPreferences(this, api).savePhotoSort(libraryId.isEmpty() ? "all" : libraryId, sort, order);
                    load();
                },
                380);
        dialog.show();
    }

    private void toggleOrderOrReshuffle() {
        if (PhotoLogic.SORT_RANDOM.equals(sort)) {
            randomSeed = System.currentTimeMillis();
        } else {
            order = "asc".equalsIgnoreCase(order) ? "desc" : "asc";
            new TvPreferences(this, api).savePhotoSort(libraryId.isEmpty() ? "all" : libraryId, sort, order);
        }
        load();
    }

    private void openSceneSearchDialog() {
        LinearLayout panel = column();
        panel.setPadding(dp(20), dp(8), dp(20), dp(8));

        EditText field = input("输入中文画面描述，例如：海边、生日蛋糕、雪山…", false);
        field.setText(semanticQuery);
        field.setSelection(field.getText().length());
        panel.addView(field);

        TextView hint = text("或直接按遥控器选择常用场景：", 13, MUTED);
        hint.setPadding(0, dp(10), 0, dp(6));
        panel.addView(hint);

        GridLayout presetGrid = new GridLayout(this);
        presetGrid.setColumnCount(4);
        panel.addView(presetGrid);

        AlertDialog dialog = dialogBuilder()
                .setTitle("中文场景语义搜索")
                .setView(panel)
                .setPositiveButton("搜索", (d, which) -> applySceneSearch(field.getText().toString()))
                .setNeutralButton("清除", (d, which) -> {
                    if (!semanticQuery.isEmpty()) clearFiltersAndReload();
                })
                .setNegativeButton("取消", null)
                .create();

        for (String preset : PhotoLogic.SCENE_PRESETS) {
            Button chip = button(preset, () -> {
                dialog.dismiss();
                applySceneSearch(preset);
            });
            chip.setMinHeight(dp(40));
            chip.setPadding(dp(14), dp(6), dp(14), dp(6));
            GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
            lp.setMargins(dp(4), dp(4), dp(4), dp(4));
            presetGrid.addView(chip, lp);
        }

        dialog.show();
        themeDialog(dialog);
    }

    private void applySceneSearch(String raw) {
        String q = raw == null ? "" : raw.trim();
        if (q.isEmpty()) {
            clearFiltersAndReload();
            return;
        }
        enterFilteredWall(() -> semanticQuery = q);
    }

    private String wallQuery(int start, int limit) {
        String[] range = PhotoLogic.monthDateRange(monthFilter);
        return PhotoLogic.listQuery(
                api.userPath(),
                libraryId,
                sort,
                order,
                randomSeed,
                start,
                limit,
                semanticQuery,
                personId,
                countryFilter,
                admin1Filter,
                cityFilter,
                range[0],
                range[1]);
    }

    private void load() {
        revision++;
        if (pageRequest != null) {
            pageRequest.cancel();
            pageRequest = null;
        }
        offset = 0;
        total = 0;
        loading = false;
        pageFailed = false;
        loadedPhotos.clear();
        listing = null;
        retryMoreButton = null;
        content.removeAllViews();
        screenScroll.scrollTo(0, 0);
        updateControls();

        if ("timeline".equals(tab)) {
            loadTimeline();
            return;
        }
        if ("people".equals(tab)) {
            loadPeople();
            return;
        }
        if ("places".equals(tab)) {
            loadPlaces();
            return;
        }

        status.setText("正在加载照片…");
        int baseWidth = PhotoLogic.baseWidthDpForView(viewMode);
        int gap = PhotoLogic.gapDpForView(viewMode);
        listing = grid(content, baseWidth, gap, 88 + 2 * FocusScroll.MARGIN_DP);
        listing.setPadding(dp(FocusScroll.MARGIN_DP), dp(FocusScroll.MARGIN_DP), dp(FocusScroll.MARGIN_DP), dp(FocusScroll.MARGIN_DP));
        retryMoreButton = button("重试加载", this::loadWallPage);
        retryMoreButton.setVisibility(View.GONE);
        content.addView(retryMoreButton);
        loadWallPage();
    }

    private void nextPageIfNeeded() {
        if (!"wall".equals(tab) || listing == null || loading || pageFailed || offset >= total || !screenScroll.isShown()) {
            return;
        }
        int focused = listing.indexOfChild(getCurrentFocus());
        int cols = Math.max(1, listing.getColumnCount());
        boolean nearBottomRow = focused >= 0 && focused / cols >= Math.max(0, (listing.getChildCount() - 1) / cols - 1);
        boolean nearScrollEnd = root.getHeight() - screenScroll.getScrollY() - screenScroll.getHeight() <= screenScroll.getHeight() / 2;
        if (nearBottomRow || nearScrollEnd) {
            loadWallPage();
        }
    }

    private void loadWallPage() {
        if (loading || listing == null) return;
        loading = true;
        pageFailed = false;
        if (retryMoreButton != null) retryMoreButton.setVisibility(View.GONE);
        final int ticket = revision;
        final int start = offset;
        final String path = wallQuery(start, PAGE_SIZE);
        android.os.CancellationSignal cancellation = new android.os.CancellationSignal();
        pageRequest = cancellation;

        IO.execute(() -> {
            try {
                JSONObject result = api.get(path, cancellation);
                runOnUiThread(() -> {
                    if (ticket != revision || isFinishing() || isDestroyed() || !TvAppearance.sameSession(api, api.userId)) return;
                    loading = false;
                    pageRequest = null;
                    List<JSONObject> rows = EtknApi.rows(result);
                    total = result.optInt("total", start + rows.size());
                    offset = start + rows.size();
                    if (rows.isEmpty()) total = offset;

                    for (JSONObject photo : rows) {
                        final int photoIndex = loadedPhotos.size();
                        loadedPhotos.add(photo);
                        View card = PhotoViews.photoCard(
                                this,
                                listing,
                                photo,
                                viewMode,
                                () -> startSlideshow(photoIndex),
                                () -> showPhotoDetailDialog(photo, photoIndex));
                        card.setTag(photo);
                        card.setOnKeyListener((v, code, event) -> {
                            if (code == KeyEvent.KEYCODE_MENU && event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                                showPhotoDetailDialog(photo, photoIndex);
                                return true;
                            }
                            return false;
                        });
                    }

                    updateControls();
                    PhotoLogic.BrowseState st = snapshotState();
                    String prefix = st.hasFilter() ? st.filterDescription() + "  ·  " : "";
                    if (loadedPhotos.isEmpty()) {
                        status.setText(prefix + "暂无符合条件的照片");
                        content.addView(text("暂无符合条件的照片", 16, MUTED));
                    } else {
                        status.setText(prefix + (offset < total ? "已加载 " + offset + " / " + total + " 张" : "共 " + total + " 张照片"));
                    }
                    if (start == 0 && listing.getChildCount() > 0 && mainMenu.getVisibility() != View.VISIBLE) {
                        View first = listing.getChildAt(0);
                        screenScroll.post(() -> {
                            if (ticket == revision && first.getParent() == listing && mainMenu.getVisibility() != View.VISIBLE) {
                                first.requestFocus();
                            }
                        });
                    }
                    afterLayout(listing, () -> {
                        if (ticket == revision) nextPageIfNeeded();
                    });
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (ticket != revision || cancellation.isCanceled() || isFinishing() || isDestroyed()) return;
                    loading = false;
                    pageRequest = null;
                    pageFailed = true;
                    if (retryMoreButton != null) retryMoreButton.setVisibility(View.VISIBLE);
                    status.setText(error.getMessage() == null ? "照片加载失败，请重试" : error.getMessage());
                    if (error instanceof EtknApi.AuthException) {
                        api.session.clear();
                        open(SetupActivity.class);
                        finish();
                    }
                });
            }
        });
    }

    private void loadTimeline() {
        final int ticket = revision;
        status.setText("正在加载时间轴…");
        String path = PhotoLogic.scopedSubPath(api.userPath(), "/Photos/Timeline", libraryId);
        async(() -> api.get(path), result -> {
            if (ticket != revision) return;
            List<JSONObject> months = EtknApi.rows(result);
            if (months.isEmpty()) {
                status.setText("暂无时间轴记录");
                content.addView(text("暂无照片时间轴记录", 16, MUTED));
                return;
            }
            status.setText("时间轴  ·  共 " + months.size() + " 个月份");
            GridLayout grid = grid(content, 192, 10, 88 + 2 * FocusScroll.MARGIN_DP);
            grid.setPadding(dp(FocusScroll.MARGIN_DP), dp(FocusScroll.MARGIN_DP), dp(FocusScroll.MARGIN_DP), dp(FocusScroll.MARGIN_DP));
            for (JSONObject item : months) {
                String month = item.optString("month", "");
                int count = item.optInt("count", 0);
                long coverId = item.optLong("cover_asset_id", 0);
                PhotoViews.bucketCard(
                        this,
                        grid,
                        PhotoLogic.formatMonthLabel(month),
                        count + " 张照片",
                        coverId,
                        () -> enterFilteredWall(() -> monthFilter = month));
            }
            if (grid.getChildCount() > 0 && mainMenu.getVisibility() != View.VISIBLE) {
                grid.getChildAt(0).requestFocus();
            }
        });
    }

    private void loadPeople() {
        final int ticket = revision;
        status.setText("正在加载人物…");
        String path = PhotoLogic.scopedSubPath(api.userPath(), "/Photos/People", libraryId);
        async(() -> api.get(path), result -> {
            if (ticket != revision) return;
            List<JSONObject> people = EtknApi.rows(result);
            if (people.isEmpty()) {
                status.setText("暂无已识别人物");
                content.addView(text("暂无已识别人物（可在服务端开启人脸识别并等待后台分析完成）", 15, MUTED));
                return;
            }
            status.setText("人物  ·  共 " + people.size() + " 位人物（点击进入该人物照片墙）");
            GridLayout grid = grid(content, 148, 10, 88 + 2 * FocusScroll.MARGIN_DP);
            grid.setPadding(dp(FocusScroll.MARGIN_DP), dp(FocusScroll.MARGIN_DP), dp(FocusScroll.MARGIN_DP), dp(FocusScroll.MARGIN_DP));
            for (JSONObject person : people) {
                long id = person.optLong("id", 0);
                String name = PhotoLogic.personDisplayName(person);
                PhotoViews.personCard(this, grid, person, () -> enterFilteredWall(() -> {
                    personId = id;
                    personName = name;
                }));
            }
            if (grid.getChildCount() > 0 && mainMenu.getVisibility() != View.VISIBLE) {
                grid.getChildAt(0).requestFocus();
            }
        });
    }

    private void loadPlaces() {
        final int ticket = revision;
        status.setText("正在加载地点…");
        String path = PhotoLogic.scopedSubPath(api.userPath(), "/Photos/Places", libraryId);
        async(() -> api.get(path), result -> {
            if (ticket != revision) return;
            JSONArray citiesArr = result.optJSONArray("cities");
            List<JSONObject> cities = new ArrayList<>();
            if (citiesArr != null) {
                for (int i = 0; i < citiesArr.length(); i++) {
                    JSONObject obj = citiesArr.optJSONObject(i);
                    if (obj != null) cities.add(obj);
                }
            }
            if (cities.isEmpty()) {
                status.setText("暂无地点记录");
                content.addView(text("暂无带地理位置的照片记录", 15, MUTED));
                return;
            }
            status.setText("地点  ·  共 " + cities.size() + " 个城市");
            GridLayout grid = grid(content, 192, 10, 88 + 2 * FocusScroll.MARGIN_DP);
            grid.setPadding(dp(FocusScroll.MARGIN_DP), dp(FocusScroll.MARGIN_DP), dp(FocusScroll.MARGIN_DP), dp(FocusScroll.MARGIN_DP));
            for (JSONObject cityObj : cities) {
                String country = cityObj.optString("country", "");
                String admin1 = cityObj.optString("admin1", "");
                String city = cityObj.optString("city", "");
                int count = cityObj.optInt("count", 0);
                long coverId = cityObj.optLong("cover_asset_id", 0);
                String title = !city.isEmpty() ? city : (!admin1.isEmpty() ? admin1 : (country.isEmpty() ? "未知地点" : country));
                String region = !admin1.isEmpty() && !admin1.equals(title) ? admin1 + " · " + count + " 张" : count + " 张照片";
                PhotoViews.bucketCard(
                        this,
                        grid,
                        title,
                        region,
                        coverId,
                        () -> enterFilteredWall(() -> {
                            countryFilter = country;
                            admin1Filter = admin1;
                            cityFilter = city;
                            placeFilterLabel = title;
                        }));
            }
            if (grid.getChildCount() > 0 && mainMenu.getVisibility() != View.VISIBLE) {
                grid.getChildAt(0).requestFocus();
            }
        });
    }

    private void showPhotoDetailDialog(JSONObject photo, int photoIndex) {
        String summary = PhotoLogic.exifSummary(photo);
        AlertDialog dialog = dialogBuilder()
                .setTitle(photo.optString("filename", "照片信息"))
                .setMessage(summary.isEmpty() ? "暂无详细信息" : summary)
                .setPositiveButton("从此张幻灯播放", (d, which) -> startSlideshow(photoIndex))
                .setNegativeButton("关闭", null)
                .create();
        dialog.show();
        themeDialog(dialog);
    }

    private void startSlideshow(int startIndex) {
        if (loadedPhotos.isEmpty()) {
            status.setText("当前列表没有可播放的照片");
            return;
        }
        String[] range = PhotoLogic.monthDateRange(monthFilter);
        PhotoSlideshowActivity.open(
                this,
                loadedPhotos,
                total,
                startIndex,
                libraryId,
                sort,
                order,
                randomSeed,
                semanticQuery,
                personId,
                countryFilter,
                admin1Filter,
                cityFilter,
                range[0],
                range[1]);
    }

    private void mainMenuItem(String title, Runnable action) {
        nav(title, () -> {
            hideMainMenu();
            action.run();
        });
    }

    private void openHome(String target) {
        Intent intent = new Intent(this, HomeActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        if (!"home".equals(target)) intent.putExtra("mainMenuTarget", target);
        startActivity(intent);
        finish();
    }

    private void showMainMenu() {
        previousFocus = getCurrentFocus();
        screenScroll.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        animateMenuIn(mainMenu);
        if (nav.getChildCount() > 0) nav.getChildAt(0).requestFocus();
    }

    private void hideMainMenu() {
        mainMenu.animate().cancel();
        mainMenu.setTranslationY(-dp(84));
        mainMenu.setVisibility(View.GONE);
        screenScroll.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        if (previousFocus == null || !previousFocus.isShown() || !previousFocus.requestFocus()) {
            tabMenu.getChildAt(Math.max(0, Arrays.asList(TABS).indexOf(tab))).requestFocus();
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (menuTransitionKey != 0 && event.getKeyCode() == menuTransitionKey) {
            if (event.getAction() == KeyEvent.ACTION_UP) menuTransitionKey = 0;
            return true;
        }
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            if (event.getKeyCode() == KeyEvent.KEYCODE_DPAD_UP && mainMenu.getVisibility() == View.VISIBLE) {
                return true;
            }
            if (event.getKeyCode() == KeyEvent.KEYCODE_DPAD_UP && mainMenu.getVisibility() != View.VISIBLE) {
                View focused = getCurrentFocus();
                if (focused == null || focused.focusSearch(View.FOCUS_UP) == null) {
                    showMainMenu();
                    menuTransitionKey = event.getKeyCode();
                    return true;
                }
            }
            if (event.getKeyCode() == KeyEvent.KEYCODE_DPAD_DOWN && mainMenu.getVisibility() == View.VISIBLE) {
                hideMainMenu();
                menuTransitionKey = event.getKeyCode();
                return true;
            }
            if (event.getKeyCode() == KeyEvent.KEYCODE_DPAD_DOWN) {
                nextPageIfNeeded();
            }
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public void onBackPressed() {
        if (mainMenu.getVisibility() == View.VISIBLE) {
            hideMainMenu();
            return;
        }
        if (!backStack.isEmpty()) {
            restoreState(backStack.pop());
            load();
            return;
        }
        super.onBackPressed();
    }

    @Override
    void appearanceChanged() {
        if (mainMenu != null) mainMenu.setBackground(capsuleSurface(TvAppearance.surface(appearanceDark())));
    }

    @Override
    void imageSizeChanged() {
        load();
    }

    @Override
    protected void onDestroy() {
        if (pageRequest != null) {
            pageRequest.cancel();
            pageRequest = null;
        }
        super.onDestroy();
    }
}
