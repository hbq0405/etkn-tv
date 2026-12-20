package xyz.etkn.tv;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import org.json.JSONObject;

/** 照片库与幻灯播放的纯业务逻辑：URL 构造、时间/地点格式化、过场与 BGM 模式同步、返回栈状态。 */
final class PhotoLogic {
    static final String VIEW_PORTRAIT = "portrait";
    static final String VIEW_LANDSCAPE = "landscape";
    static final String VIEW_SQUARE = "square";

    static final String[] VIEW_KEYS = {VIEW_PORTRAIT, VIEW_LANDSCAPE, VIEW_SQUARE};
    static final String[] VIEW_LABELS = {"竖幅 3:4", "横幅 4:3", "方形 1:1"};

    static final String SORT_TAKEN_AT = "taken_at";
    static final String SORT_CREATED_AT = "created_at";
    static final String SORT_RANDOM = "random";

    static final String[] SORT_KEYS = {SORT_TAKEN_AT, SORT_CREATED_AT, SORT_RANDOM};
    static final String[] SORT_LABELS = {"拍摄日期", "最新入库", "随机"};

    static final String[] TRANSITION_KEYS = {
        "fade", "blinds", "blinds-h", "slide", "kenburns", "zoom-fade", "flip", "random", "none"
    };
    static final String[] TRANSITION_LABELS = {
        "淡入淡出", "百叶窗（竖向）", "百叶窗（横向）", "左右滑动", "轻微缩放", "交叉溶解", "立体翻转", "随机过场", "无过场"
    };
    static final String[] REAL_TRANSITIONS = {
        "fade", "blinds", "blinds-h", "slide", "kenburns", "zoom-fade", "flip"
    };

    static final int[] INTERVAL_OPTIONS_MS = {3000, 5000, 8000, 12000};
    static final String[] INTERVAL_LABELS = {"3 秒", "5 秒", "8 秒", "12 秒"};

    static final String[] SCENE_PRESETS = {
        "海边", "生日", "雪山", "夜景", "美食", "宝宝", "风景", "合影"
    };

    private PhotoLogic() {}

    static String normalizeLibraryId(String raw) {
        if (raw == null) return "";
        String value = raw.trim();
        if (value.startsWith("library-")) value = value.substring("library-".length());
        return value;
    }

    static String imageUrl(String server, String userPath, long assetId, String size) {
        String s = (size == null || size.isEmpty()) ? "small" : size;
        return server + userPath + "/Photos/" + assetId + "/Image?size=" + EtknApi.encode(s);
    }

    static String faceThumbUrl(String server, String userPath, long faceId) {
        return server + userPath + "/Photos/Faces/" + faceId + "/Thumb";
    }

    static String personAvatarUrl(String server, String userPath, JSONObject person) {
        long faceId = person.optLong("cover_face_id", 0);
        if (faceId > 0) return faceThumbUrl(server, userPath, faceId);
        long assetId = person.optLong("cover_asset_id", 0);
        if (assetId > 0) return imageUrl(server, userPath, assetId, "small");
        return "";
    }

    static String listQuery(
            String userPath,
            String libraryId,
            String sort,
            String order,
            long seed,
            int start,
            int limit,
            String query,
            long personId,
            String country,
            String admin1,
            String city,
            String dateFrom,
            String dateTo) {
        StringBuilder sb = new StringBuilder();
        sb.append(userPath).append("/Photos?start=").append(Math.max(0, start))
                .append("&limit=").append(Math.max(1, limit));
        String lib = normalizeLibraryId(libraryId);
        if (!lib.isEmpty()) sb.append("&library_id=").append(EtknApi.encode(lib));
        String sortField = (sort == null || sort.isEmpty()) ? SORT_TAKEN_AT : sort;
        sb.append("&sort=").append(EtknApi.encode(sortField));
        if (!SORT_RANDOM.equals(sortField)) {
            String dir = "asc".equalsIgnoreCase(order) ? "asc" : "desc";
            sb.append("&order=").append(dir);
        } else {
            sb.append("&seed=").append(seed);
        }
        if (query != null && !query.trim().isEmpty()) {
            sb.append("&q=").append(EtknApi.encode(query.trim()));
        }
        if (personId > 0) {
            sb.append("&person_ids=").append(personId);
        }
        if (country != null && !country.isEmpty()) sb.append("&country=").append(EtknApi.encode(country));
        if (admin1 != null && !admin1.isEmpty()) sb.append("&admin1=").append(EtknApi.encode(admin1));
        if (city != null && !city.isEmpty()) sb.append("&city=").append(EtknApi.encode(city));
        if (dateFrom != null && !dateFrom.isEmpty()) sb.append("&date_from=").append(EtknApi.encode(dateFrom));
        if (dateTo != null && !dateTo.isEmpty()) sb.append("&date_to=").append(EtknApi.encode(dateTo));
        return sb.toString();
    }

    static String scopedSubPath(String userPath, String suffix, String libraryId) {
        String lib = normalizeLibraryId(libraryId);
        if (lib.isEmpty()) return userPath + suffix;
        return userPath + suffix + (suffix.contains("?") ? "&" : "?") + "library_id=" + EtknApi.encode(lib);
    }

    static String[] monthDateRange(String month) {
        if (month == null) return new String[]{"", ""};
        String trimmed = month.trim();
        if (trimmed.length() < 7 || trimmed.charAt(4) != '-') return new String[]{"", ""};
        try {
            int y = Integer.parseInt(trimmed.substring(0, 4));
            int m = Integer.parseInt(trimmed.substring(5, 7));
            if (y < 1900 || y > 9999 || m < 1 || m > 12) return new String[]{"", ""};
            int days = daysInMonth(y, m);
            String start = String.format(Locale.ROOT, "%04d-%02d-01T00:00:00Z", y, m);
            String end = String.format(Locale.ROOT, "%04d-%02d-%02dT23:59:59Z", y, m, days);
            return new String[]{start, end};
        } catch (Exception invalid) {
            return new String[]{"", ""};
        }
    }

    private static int daysInMonth(int year, int month) {
        switch (month) {
            case 2:
                return ((year % 4 == 0 && year % 100 != 0) || (year % 400 == 0)) ? 29 : 28;
            case 4:
            case 6:
            case 9:
            case 11:
                return 30;
            default:
                return 31;
        }
    }

    static String formatMonthLabel(String month) {
        if (month == null || month.length() < 7) return month == null ? "" : month;
        return month.substring(0, 4) + "年" + month.substring(5, 7) + "月";
    }

    static String shortDate(String iso) {
        if (iso == null) return "";
        String value = iso.trim();
        if (value.length() >= 10 && value.charAt(4) == '-' && value.charAt(7) == '-') {
            return value.substring(0, 10);
        }
        return value;
    }

    static String fullDateTime(String iso) {
        if (iso == null) return "";
        String value = iso.trim();
        if (value.length() >= 16 && value.charAt(4) == '-' && value.charAt(7) == '-') {
            return value.substring(0, 10) + " " + value.substring(11, 16);
        }
        return shortDate(value);
    }

    static String placeLabel(JSONObject photo) {
        if (photo == null) return "";
        String landmark = photo.optString("loc_landmark", "").trim();
        String city = photo.optString("loc_city", "").trim();
        String district = photo.optString("loc_district", "").trim();
        String admin1 = photo.optString("loc_admin1", "").trim();
        String country = photo.optString("loc_country", "").trim();
        if (!landmark.isEmpty() && !city.isEmpty() && !landmark.equals(city)) {
            return city + " · " + landmark;
        }
        if (!landmark.isEmpty()) return landmark;
        if (!city.isEmpty() && !district.isEmpty() && !city.equals(district)) {
            return city + " " + district;
        }
        if (!city.isEmpty()) return city;
        if (!admin1.isEmpty()) return admin1;
        return country;
    }

    static String shortCaption(JSONObject photo) {
        if (photo == null) return "";
        String date = shortDate(photo.optString("taken_at", photo.optString("created_at", "")));
        String place = placeLabel(photo);
        if (!date.isEmpty() && !place.isEmpty()) return date + " · " + place;
        if (!date.isEmpty()) return date;
        if (!place.isEmpty()) return place;
        return photo.optString("filename", "");
    }

    static String personDisplayName(JSONObject person) {
        if (person == null) return "未命名人物";
        String name = person.optString("name", "").trim();
        if (!name.isEmpty()) return name;
        long id = person.optLong("id", 0);
        return id > 0 ? "未命名 #" + id : "未命名人物";
    }

    static String exifSummary(JSONObject photo) {
        if (photo == null) return "";
        List<String> lines = new ArrayList<>();
        String filename = photo.optString("filename", "").trim();
        if (!filename.isEmpty()) lines.add("文件：" + filename);
        String taken = fullDateTime(photo.optString("taken_at", ""));
        if (!taken.isEmpty()) lines.add("拍摄时间：" + taken);
        String place = placeLabel(photo);
        if (!place.isEmpty()) lines.add("拍摄地点：" + place);
        String make = photo.optString("camera_make", "").trim();
        String model = photo.optString("camera_model", "").trim();
        String camera = !model.isEmpty() ? (model.toLowerCase(Locale.ROOT).startsWith(make.toLowerCase(Locale.ROOT)) ? model : (make.isEmpty() ? model : make + " " + model)) : make;
        if (!camera.isEmpty()) lines.add("相机：" + camera);
        String lens = photo.optString("lens_model", "").trim();
        if (!lens.isEmpty()) lines.add("镜头：" + lens);
        List<String> params = new ArrayList<>();
        if (photo.has("focal_length") && !photo.isNull("focal_length")) {
            double fl = photo.optDouble("focal_length", 0);
            if (fl > 0) params.add(String.format(Locale.ROOT, "%.0fmm", fl));
        }
        if (photo.has("aperture") && !photo.isNull("aperture")) {
            double ap = photo.optDouble("aperture", 0);
            if (ap > 0) params.add(String.format(Locale.ROOT, "f/%.1f", ap));
        }
        String exp = photo.optString("exposure_time", "").trim();
        if (!exp.isEmpty()) params.add(exp + "s");
        if (photo.has("iso") && !photo.isNull("iso")) {
            int iso = photo.optInt("iso", 0);
            if (iso > 0) params.add("ISO " + iso);
        }
        if (!params.isEmpty()) lines.add("参数：" + String.join("  ·  ", params));
        int width = photo.optInt("width", 0);
        int height = photo.optInt("height", 0);
        long size = photo.optLong("file_size", 0);
        if (width > 0 && height > 0) {
            String dim = width + " × " + height;
            if (size > 0) dim += "  (" + formatFileSize(size) + ")";
            lines.add("尺寸：" + dim);
        }
        if (!photo.optString("raw_companion_path", "").trim().isEmpty()) {
            lines.add("格式：RAW + JPG 合并展示");
        }
        return String.join("\n", lines);
    }

    static String formatFileSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024) return String.format(Locale.ROOT, "%.1f KB", kb);
        double mb = kb / 1024.0;
        if (mb < 1024) return String.format(Locale.ROOT, "%.1f MB", mb);
        return String.format(Locale.ROOT, "%.2f GB", mb / 1024.0);
    }

    static float aspectRatioForView(String viewMode) {
        if (VIEW_LANDSCAPE.equals(viewMode)) return 3f / 4f;
        if (VIEW_SQUARE.equals(viewMode)) return 1f;
        return 4f / 3f; // default 3:4 portrait (height / width = 4/3)
    }

    static int baseWidthDpForView(String viewMode) {
        if (VIEW_LANDSCAPE.equals(viewMode)) return 192;
        if (VIEW_SQUARE.equals(viewMode)) return 152;
        return 132;
    }

    static int gapDpForView(String viewMode) {
        if (VIEW_LANDSCAPE.equals(viewMode)) return 10;
        if (VIEW_SQUARE.equals(viewMode)) return 8;
        return 6;
    }

    static String viewLabel(String viewMode) {
        for (int i = 0; i < VIEW_KEYS.length; i++) {
            if (VIEW_KEYS[i].equals(viewMode)) return VIEW_LABELS[i];
        }
        return VIEW_LABELS[0];
    }

    static String sortLabel(String sort) {
        for (int i = 0; i < SORT_KEYS.length; i++) {
            if (SORT_KEYS[i].equals(sort)) return SORT_LABELS[i];
        }
        return SORT_LABELS[0];
    }

    static String transitionLabel(String transition) {
        for (int i = 0; i < TRANSITION_KEYS.length; i++) {
            if (TRANSITION_KEYS[i].equals(transition)) return TRANSITION_LABELS[i];
        }
        return TRANSITION_LABELS[0];
    }

    static String resolveTransition(String selected, Random random) {
        if (!"random".equals(selected)) {
            for (String key : TRANSITION_KEYS) {
                if (key.equals(selected)) return key;
            }
            return "fade";
        }
        Random rng = random == null ? new Random() : random;
        return REAL_TRANSITIONS[rng.nextInt(REAL_TRANSITIONS.length)];
    }

    static int clampIntervalMs(int intervalMs) {
        for (int option : INTERVAL_OPTIONS_MS) {
            if (option == intervalMs) return option;
        }
        return 5000;
    }

    static String intervalLabel(int intervalMs) {
        int clamped = clampIntervalMs(intervalMs);
        for (int i = 0; i < INTERVAL_OPTIONS_MS.length; i++) {
            if (INTERVAL_OPTIONS_MS[i] == clamped) return INTERVAL_LABELS[i];
        }
        return "5 秒";
    }

    /** 幻灯片背景音乐播放模式严格跟随幻灯片顺序/随机设置（1=随机播放，2=列表循环）。 */
    static int bgmModeForOrder(boolean randomOrder) {
        return randomOrder ? 1 : 2;
    }

    /** 构建幻灯片播放索引序列：随机模式下保持当前张在首位，其余洗牌，避免切换瞬间跳图。 */
    static List<Integer> buildPlayOrder(int size, int currentPhotoIndex, boolean randomOrder, Random random) {
        List<Integer> order = new ArrayList<>(Math.max(0, size));
        if (size <= 0) return order;
        if (!randomOrder) {
            for (int i = 0; i < size; i++) order.add(i);
            return order;
        }
        int safeCurrent = Math.max(0, Math.min(size - 1, currentPhotoIndex));
        List<Integer> rest = new ArrayList<>(size - 1);
        for (int i = 0; i < size; i++) {
            if (i != safeCurrent) rest.add(i);
        }
        Collections.shuffle(rest, random == null ? new Random() : random);
        order.add(safeCurrent);
        order.addAll(rest);
        return order;
    }

    /** 浏览状态快照，用于 TV 遥控器返回键逐级回退（如人物照片墙 -> 人物列表）。 */
    static final class BrowseState {
        final String tab;
        final String query;
        final long personId;
        final String personName;
        final String month;
        final String country;
        final String admin1;
        final String city;
        final String placeLabel;

        BrowseState(
                String tab,
                String query,
                long personId,
                String personName,
                String month,
                String country,
                String admin1,
                String city,
                String placeLabel) {
            this.tab = tab == null ? "wall" : tab;
            this.query = query == null ? "" : query;
            this.personId = personId;
            this.personName = personName == null ? "" : personName;
            this.month = month == null ? "" : month;
            this.country = country == null ? "" : country;
            this.admin1 = admin1 == null ? "" : admin1;
            this.city = city == null ? "" : city;
            this.placeLabel = placeLabel == null ? "" : placeLabel;
        }

        boolean hasFilter() {
            return !query.isEmpty() || personId > 0 || !month.isEmpty()
                    || !country.isEmpty() || !admin1.isEmpty() || !city.isEmpty();
        }

        String filterDescription() {
            List<String> parts = new ArrayList<>();
            if (!personName.isEmpty()) parts.add("人物：" + personName);
            if (!month.isEmpty()) parts.add("月份：" + formatMonthLabel(month));
            if (!placeLabel.isEmpty()) parts.add("地点：" + placeLabel);
            if (!query.isEmpty()) parts.add("场景：" + query);
            return String.join("  ·  ", parts);
        }
    }
}
