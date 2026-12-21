package xyz.etkn.tv;

/**
 * 纯 Java 照片实时美化核心：与 Web 端 photoBeautify.js 同源的直方图/灰世界白平衡分析、
 * 6 套风格配置及高性能 CPU 兜底渲染（零 Android 依赖，便于直接跑 JVM 单测）。
 */
final class PhotoBeautifyMath {
    static final String PRESET_OFF = "off";
    static final String PRESET_AUTO = "auto";
    static final String PRESET_PORTRAIT = "portrait";
    static final String PRESET_HDR = "hdr";
    static final String PRESET_VIVID = "vivid";
    static final String PRESET_FILM = "film";

    static final String[] PRESET_KEYS = {
        PRESET_OFF, PRESET_AUTO, PRESET_PORTRAIT, PRESET_HDR, PRESET_VIVID, PRESET_FILM
    };
    static final String[] PRESET_LABELS = {
        "关闭（原图）",
        "智能通透（推荐）",
        "人像自然",
        "逆光救星",
        "风景鲜明",
        "胶片暖韵"
    };
    static final String[] PRESET_SHORT_LABELS = {
        "关闭", "智能通透", "人像自然", "逆光救星", "风景鲜明", "胶片暖韵"
    };

    static final int[] STRENGTH_OPTIONS = {45, 65, 75, 90, 100};
    static final String[] STRENGTH_LABELS = {
        "轻度（45%）", "自然（65%）", "标准（75% · 推荐）", "浓郁（90%）", "满格（100%）"
    };
    static final int DEFAULT_STRENGTH = 75;

    private PhotoBeautifyMath() {}

    static String normalizePreset(String raw) {
        if (raw == null) return PRESET_AUTO;
        String v = raw.trim();
        for (String key : PRESET_KEYS) {
            if (key.equals(v)) return key;
        }
        return PRESET_AUTO;
    }

    static String presetLabel(String preset) {
        String key = normalizePreset(preset);
        for (int i = 0; i < PRESET_KEYS.length; i++) {
            if (PRESET_KEYS[i].equals(key)) return PRESET_LABELS[i];
        }
        return PRESET_LABELS[1];
    }

    static String presetShortLabel(String preset) {
        String key = normalizePreset(preset);
        for (int i = 0; i < PRESET_KEYS.length; i++) {
            if (PRESET_KEYS[i].equals(key)) return PRESET_SHORT_LABELS[i];
        }
        return PRESET_SHORT_LABELS[1];
    }

    static int clampStrength(int pct) {
        for (int opt : STRENGTH_OPTIONS) {
            if (opt == pct) return opt;
        }
        if (pct < 20 || pct > 100) return DEFAULT_STRENGTH;
        int best = DEFAULT_STRENGTH;
        int bestDiff = Integer.MAX_VALUE;
        for (int opt : STRENGTH_OPTIONS) {
            int diff = Math.abs(opt - pct);
            if (diff < bestDiff) {
                bestDiff = diff;
                best = opt;
            }
        }
        return best;
    }

    static String strengthLabel(int pct) {
        int clamped = clampStrength(pct);
        for (int i = 0; i < STRENGTH_OPTIONS.length; i++) {
            if (STRENGTH_OPTIONS[i] == clamped) return STRENGTH_LABELS[i];
        }
        return STRENGTH_LABELS[2];
    }

    static final class Stats {
        final float p2;
        final float p15;
        final float p50;
        final float p85;
        final float p98;
        final float darkFraction;
        final float brightFraction;
        final float avgR;
        final float avgG;
        final float avgB;

        Stats(
                float p2,
                float p15,
                float p50,
                float p85,
                float p98,
                float darkFraction,
                float brightFraction,
                float avgR,
                float avgG,
                float avgB) {
            this.p2 = p2;
            this.p15 = p15;
            this.p50 = p50;
            this.p85 = p85;
            this.p98 = p98;
            this.darkFraction = darkFraction;
            this.brightFraction = brightFraction;
            this.avgR = avgR;
            this.avgG = avgG;
            this.avgB = avgB;
        }
    }

    static final class Adjustments {
        final float wbR;
        final float wbG;
        final float wbB;
        final float exposure;
        final float shadowLift;
        final float highlightCompress;
        final float blackPoint;
        final float whitePoint;
        final float contrast;
        final float vibrance;
        final float warmth;
        final float clarity;
        final float skinLift;
        final float skinSmooth;
        final float filmMood;

        Adjustments(
                float wbR,
                float wbG,
                float wbB,
                float exposure,
                float shadowLift,
                float highlightCompress,
                float blackPoint,
                float whitePoint,
                float contrast,
                float vibrance,
                float warmth,
                float clarity,
                float skinLift,
                float skinSmooth,
                float filmMood) {
            this.wbR = wbR;
            this.wbG = wbG;
            this.wbB = wbB;
            this.exposure = exposure;
            this.shadowLift = shadowLift;
            this.highlightCompress = highlightCompress;
            this.blackPoint = blackPoint;
            this.whitePoint = whitePoint;
            this.contrast = contrast;
            this.vibrance = vibrance;
            this.warmth = warmth;
            this.clarity = clarity;
            this.skinLift = skinLift;
            this.skinSmooth = skinSmooth;
            this.filmMood = filmMood;
        }
    }

    private static final class Profile {
        final float wbStrength;
        final float exposureGain;
        final float shadowBoost;
        final float highlightRoll;
        final float contrast;
        final float vibrance;
        final float warmth;
        final float clarity;
        final float skinLift;
        final float skinSmooth;
        final float filmMood;
        final float levelStrength;

        Profile(
                float wbStrength,
                float exposureGain,
                float shadowBoost,
                float highlightRoll,
                float contrast,
                float vibrance,
                float warmth,
                float clarity,
                float skinLift,
                float skinSmooth,
                float filmMood,
                float levelStrength) {
            this.wbStrength = wbStrength;
            this.exposureGain = exposureGain;
            this.shadowBoost = shadowBoost;
            this.highlightRoll = highlightRoll;
            this.contrast = contrast;
            this.vibrance = vibrance;
            this.warmth = warmth;
            this.clarity = clarity;
            this.skinLift = skinLift;
            this.skinSmooth = skinSmooth;
            this.filmMood = filmMood;
            this.levelStrength = levelStrength;
        }
    }

    private static Profile profileFor(String presetId) {
        if (PRESET_PORTRAIT.equals(presetId)) {
            return new Profile(0.46f, 1.05f, 0.18f, 0.16f, 0.06f, 0.14f, 0.055f, 0.10f, 0.14f, 0.42f, 0.08f, 0.42f);
        }
        if (PRESET_HDR.equals(presetId)) {
            return new Profile(0.36f, 1.12f, 0.34f, 0.28f, 0.13f, 0.24f, 0.015f, 0.26f, 0.10f, 0.08f, 0.0f, 0.65f);
        }
        if (PRESET_VIVID.equals(presetId)) {
            return new Profile(0.38f, 1.02f, 0.16f, 0.18f, 0.16f, 0.38f, -0.01f, 0.26f, 0.04f, 0.0f, 0.0f, 0.68f);
        }
        if (PRESET_FILM.equals(presetId)) {
            return new Profile(0.30f, 0.96f, 0.10f, 0.22f, 0.12f, 0.12f, 0.08f, 0.12f, 0.05f, 0.14f, 0.72f, 0.35f);
        }
        return new Profile(0.42f, 1.00f, 0.14f, 0.14f, 0.10f, 0.22f, 0.02f, 0.18f, 0.06f, 0.12f, 0.0f, 0.55f);
    }

    static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    static float smoothstep(float edge0, float edge1, float x) {
        float t = clamp((x - edge0) / (edge1 - edge0), 0f, 1f);
        return t * t * (3f - 2f * t);
    }

    static Stats defaultStats() {
        return new Stats(0.02f, 0.18f, 0.48f, 0.80f, 0.96f, 0.10f, 0.05f, 0.50f, 0.50f, 0.50f);
    }

    /** 统计缩略 ARGB 像素的亮度分位数与中间调灰世界均值（96x96 耗时 < 1ms）。 */
    static Stats analyzeArgbStats(int[] pixels, int width, int height) {
        int count = pixels == null ? 0 : Math.min(pixels.length, Math.max(0, width * height));
        if (count <= 0) return defaultStats();

        int[] hist = new int[256];
        int darkCount = 0;
        int brightCount = 0;
        long midR = 0;
        long midG = 0;
        long midB = 0;
        int midCount = 0;

        for (int i = 0; i < count; i++) {
            int c = pixels[i];
            int r = (c >>> 16) & 0xff;
            int g = (c >>> 8) & 0xff;
            int b = c & 0xff;
            int luma = Math.round(0.2126f * r + 0.7152f * g + 0.0722f * b);
            if (luma < 0) luma = 0;
            else if (luma > 255) luma = 255;
            hist[luma]++;
            if (luma < 42) darkCount++;
            if (luma > 220) brightCount++;
            if (luma >= 28 && luma <= 232) {
                midR += r;
                midG += g;
                midB += b;
                midCount++;
            }
        }

        float p2 = percentile(hist, count, 0.02f);
        float p15 = percentile(hist, count, 0.15f);
        float p50 = percentile(hist, count, 0.50f);
        float p85 = percentile(hist, count, 0.85f);
        float p98 = percentile(hist, count, 0.98f);

        float avgR = midCount > 0 ? (float) midR / (midCount * 255f) : 0.5f;
        float avgG = midCount > 0 ? (float) midG / (midCount * 255f) : 0.5f;
        float avgB = midCount > 0 ? (float) midB / (midCount * 255f) : 0.5f;

        return new Stats(
                p2, p15, p50, p85, p98,
                (float) darkCount / count,
                (float) brightCount / count,
                avgR, avgG, avgB);
    }

    private static float percentile(int[] hist, int total, float p) {
        float target = total * p;
        int acc = 0;
        for (int i = 0; i < 256; i++) {
            acc += hist[i];
            if (acc >= target) return i / 255f;
        }
        return 1f;
    }

    /** 根据单张照片统计值与所选预设生成保守自然的自适应美化参数。 */
    static Adjustments computeAdjustments(Stats stats, String presetId) {
        Stats s = stats == null ? defaultStats() : stats;
        Profile profile = profileFor(normalizePreset(presetId));

        // 夜景保护：保留暗夜氛围，避免强行拉亮成灰蒙噪点
        boolean isNight = (s.p50 < 0.22f && s.darkFraction > 0.48f)
                || (s.p50 < 0.16f && s.p98 > 0.68f);
        float targetMid = isNight ? Math.max(s.p50, 0.24f) : 0.49f;

        float ev = 0f;
        if (s.p50 > 0.03f) {
            float rawEv = (float) (Math.log(targetMid / s.p50) / Math.log(2.0)) * 0.45f * profile.exposureGain;
            ev = clamp(rawEv, -0.22f, isNight ? 0.22f : 0.44f);
            if (ev > 0f && s.p98 > 0.93f) {
                ev *= clamp(1f - s.brightFraction * 1.4f, 0.35f, 1f);
            }
        }

        float shadowDeficit = clamp((0.28f - s.p15) * 1.15f, 0f, 0.32f);
        float shadowLift = clamp(
                profile.shadowBoost + shadowDeficit * (isNight ? 0.35f : 0.85f),
                0f,
                isNight ? 0.24f : 0.48f);

        float hiExcess = clamp((s.p98 - 0.86f) * 1.5f, 0f, 0.24f);
        float highlightCompress = clamp(profile.highlightRoll + hiExcess, 0f, 0.42f);

        float blackPoint = clamp(s.p2 * profile.levelStrength * (isNight ? 0.25f : 0.72f), 0f, 0.065f);
        float whitePoint = clamp(1f - (1f - s.p98) * profile.levelStrength * 0.55f, 0.90f, 1.0f);

        float meanGray = (s.avgR + s.avgG + s.avgB) / 3f;
        float wbR = calcGain(s.avgR, meanGray, profile.wbStrength);
        float wbG = calcGain(s.avgG, meanGray, profile.wbStrength);
        float wbB = calcGain(s.avgB, meanGray, profile.wbStrength);

        return new Adjustments(
                wbR, wbG, wbB,
                ev, shadowLift, highlightCompress, blackPoint, whitePoint,
                profile.contrast, profile.vibrance, profile.warmth,
                profile.clarity, profile.skinLift, profile.skinSmooth, profile.filmMood);
    }

    private static float calcGain(float ch, float meanGray, float wbStrength) {
        if (ch < 0.06f || meanGray < 0.06f) return 1.0f;
        float ideal = meanGray / ch;
        float damped = 1f + (ideal - 1f) * wbStrength;
        return clamp(damped, 0.91f, 1.11f);
    }

    static float skinMask(float r, float g, float b) {
        float y = 0.299f * r + 0.587f * g + 0.114f * b;
        float cb = -0.168736f * r - 0.331264f * g + 0.5f * b + 0.5f;
        float cr = 0.5f * r - 0.418688f * g - 0.081312f * b + 0.5f;
        float yOk = smoothstep(0.14f, 0.32f, y) * (1f - smoothstep(0.86f, 0.98f, y));
        float cbOk = smoothstep(0.28f, 0.36f, cb) * (1f - smoothstep(0.47f, 0.54f, cb));
        float crOk = smoothstep(0.51f, 0.56f, cr) * (1f - smoothstep(0.66f, 0.73f, cr));
        return yOk * cbOk * crOk;
    }

    /**
     * 高性能纯 Java CPU 美化兜底（无超越函数内循环，1080p 后台线程约 40-80ms）。
     * 当极少数电视芯片离屏 EGL 不可用时无缝接管，保留完整的色调/白平衡/暗部/高光/肤色保护与胶片曲线。
     */
    static void beautifyArgbCpu(int[] src, int[] dst, int length, Adjustments adj, float strength) {
        if (src == null || dst == null || length <= 0) return;
        float s = clamp(strength, 0f, 1f);
        if (s <= 0.001f || adj == null) {
            System.arraycopy(src, 0, dst, 0, length);
            return;
        }

        // 预计算暗部遮罩查找表（避免百万像素内循环调用 Math.pow）
        float[] shadowLut = new float[256];
        for (int i = 0; i < 256; i++) {
            float l = i / 255f;
            float base = 1f - smoothstep(0f, 0.62f, l);
            shadowLut[i] = base > 0.0001f
                    ? (float) Math.pow(base, 1.65) * smoothstep(0.006f, 0.075f, l)
                    : 0f;
        }

        float expMul = (float) Math.pow(2.0, adj.exposure);
        float gainR = adj.wbR * expMul;
        float gainG = adj.wbG * expMul;
        float gainB = adj.wbB * expMul;
        float invSpan = 1f / Math.max(0.25f, adj.whitePoint - adj.blackPoint);
        float bp = adj.blackPoint;
        float shadowAmt = adj.shadowLift * 0.36f;
        float hiComp = adj.highlightCompress;
        float hiSlope = 1.8f + hiComp * 3.2f;
        float contrastMix = clamp(adj.contrast * 1.35f, -0.3f, 0.45f);
        boolean doContrast = Math.abs(adj.contrast) > 0.001f;
        boolean doWarmth = Math.abs(adj.warmth) > 0.001f;
        boolean doFilm = adj.filmMood > 0.01f;
        boolean doVibrance = Math.abs(adj.vibrance) > 0.001f;
        boolean doSkinLift = adj.skinLift > 0.001f;
        float inv255 = 1f / 255f;
        float invS = 1f - s;

        for (int i = 0; i < length; i++) {
            int argb = src[i];
            int a = argb & 0xff000000;
            float or = ((argb >>> 16) & 0xff) * inv255;
            float og = ((argb >>> 8) & 0xff) * inv255;
            float ob = (argb & 0xff) * inv255;

            float skin = (doSkinLift || doVibrance) ? skinMask(or, og, ob) : 0f;

            // 1. 白平衡 + 曝光
            float r = clamp(or * gainR, 0f, 1.45f);
            float g = clamp(og * gainG, 0f, 1.45f);
            float b = clamp(ob * gainB, 0f, 1.45f);

            // 2. 黑白场去灰
            r = clamp((r - bp) * invSpan, 0f, 1.4f);
            g = clamp((g - bp) * invSpan, 0f, 1.4f);
            b = clamp((b - bp) * invSpan, 0f, 1.4f);

            // 3. 暗部提亮 + 高光柔和压制 + 人像面部自然提亮
            float luma = Math.max(0.0001f, 0.2126f * r + 0.7152f * g + 0.0722f * b);
            int lumaIdx = (int) (clamp(luma, 0f, 1f) * 255f + 0.5f);
            float targetLuma = luma + shadowAmt * shadowLut[lumaIdx];

            if (targetLuma > 0.68f && hiComp > 0.001f) {
                float over = targetLuma - 0.68f;
                float comp = over / (1f + over * hiSlope);
                targetLuma = 0.68f + over + (comp - over) * hiComp;
            }
            if (doSkinLift && skin > 0.01f) {
                float faceDark = 1f - smoothstep(0.55f, 0.88f, targetLuma);
                targetLuma += skin * adj.skinLift * faceDark * 0.18f;
            }

            float ratio = clamp(targetLuma / luma, 0.55f, 2.25f);
            r = clamp(r * ratio, 0f, 1f);
            g = clamp(g * ratio, 0f, 1f);
            b = clamp(b * ratio, 0f, 1f);

            // 4. 电影感 S 曲线对比度
            if (doContrast) {
                r += (r * r * (3f - 2f * r) - r) * contrastMix;
                g += (g * g * (3f - 2f * g) - g) * contrastMix;
                b += (b * b * (3f - 2f * b) - b) * contrastMix;
            }

            // 5. 色温与胶片质感
            if (doWarmth) {
                r = clamp(r + adj.warmth * 0.14f * (1f - r * 0.4f), 0f, 1f);
                b = clamp(b - adj.warmth * 0.12f * (1f - b * 0.3f), 0f, 1f);
            }
            if (doFilm) {
                float fl = 0.2126f * r + 0.7152f * g + 0.0722f * b;
                float sToe = 1f - smoothstep(0f, 0.42f, fl);
                float hGlow = smoothstep(0.48f, 0.95f, fl);
                r = clamp(r * 0.96f + 0.02f + 0.014f * sToe + 0.028f * hGlow, 0f, 1f);
                g = clamp(g * 0.96f + 0.02f + 0.020f * sToe + 0.014f * hGlow, 0f, 1f);
                b = clamp(b * 0.96f + 0.02f + 0.028f * sToe - 0.012f * hGlow, 0f, 1f);
            }

            // 6. 肤色保护自然鲜活度
            if (doVibrance) {
                float mx = Math.max(r, Math.max(g, b));
                float mn = Math.min(r, Math.min(g, b));
                float sat = mx - mn;
                float vibAmt = adj.vibrance * (1f - sat) * (1f - skin * 0.58f);
                float gray = 0.2126f * r + 0.7152f * g + 0.0722f * b;
                float factor = 1f + vibAmt;
                r = clamp(gray + (r - gray) * factor, 0f, 1f);
                g = clamp(gray + (g - gray) * factor, 0f, 1f);
                b = clamp(gray + (b - gray) * factor, 0f, 1f);
            }

            float fr = clamp(or * invS + r * s, 0f, 1f);
            float fg = clamp(og * invS + g * s, 0f, 1f);
            float fb = clamp(ob * invS + b * s, 0f, 1f);
            int ri = (int) (fr * 255f + 0.5f);
            int gi = (int) (fg * 255f + 0.5f);
            int bi = (int) (fb * 255f + 0.5f);
            dst[i] = a | (ri << 16) | (gi << 8) | bi;
        }
    }
}
