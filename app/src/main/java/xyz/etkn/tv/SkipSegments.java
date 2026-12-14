package xyz.etkn.tv;

import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.TreeSet;

/** Only explicit server markers are skippable; ordinary chapter names are never guessed. */
final class SkipSegments {
    static final long ADJACENT_MERGE_GAP_MS = 5_000L;
    static final long PREVIEW_AD_MAX_GAP_MS = 150_000L;
    static final long PREVIEW_AD_CHAIN_GAP_MS = 20_000L;
    static final double PREVIEW_AD_MIN_RATIO = 0.55;

    static final class Region {
        final String type;
        final String label;
        final long start;
        final long end;

        Region(String type, String label, long start, long end) {
            this.type = type;
            this.label = label;
            this.start = start;
            this.end = end;
        }
    }

    static final class Segment {
        final String type;
        final String label;
        final String notice;
        final String target;
        final long start;
        final long end;

        Segment(String label, long end) {
            this("credits", label, "已" + label, "片尾", 0, end);
        }

        Segment(String type, String label, String notice, String target, long start, long end) {
            this.type = type;
            this.label = label;
            this.notice = notice;
            this.target = target;
            this.start = start;
            this.end = end;
        }

        String key() {
            return type + ":" + (start / 1000L) + ":" + (end / 1000L);
        }
    }

    static long initialPosition(JSONArray chapters, long position, long duration, boolean autoSkip) {
        long start = Math.max(0, position);
        Segment segment = autoSkip ? at(chapters, start, duration) : null;
        return segment != null && segment.end < duration ? segment.end : start;
    }

    static List<Region> regions(JSONArray chapters, long duration) {
        if (chapters == null || duration <= 0) return Collections.emptyList();
        long introStart = -1, introEnd = -1, credits = -1;
        boolean creditsIsPreview = false;
        List<long[]> adEvents = new ArrayList<>();
        for (int i = 0; i < chapters.length(); i++) {
            JSONObject chapter = chapters.optJSONObject(i);
            if (chapter == null) continue;
            long ticks = chapter.optLong("StartPositionTicks", -1);
            if (ticks < 0) continue;
            long time = ticks / 10000L;
            String marker = chapter.optString("MarkerType");
            switch (marker) {
                case "IntroStart":
                    introStart = time;
                    break;
                case "IntroEnd":
                    introEnd = time;
                    break;
                case "CreditsStart":
                    credits = time;
                    creditsIsPreview = "下集预告".equals(chapter.optString("Name").trim());
                    break;
                case "CommercialStart":
                    adEvents.add(new long[]{time, 0L});
                    break;
                case "CommercialEnd":
                    adEvents.add(new long[]{time, 1L});
                    break;
                default:
                    break;
            }
        }

        Region intro = (introStart >= 0 && introEnd > introStart && introEnd < duration)
                ? new Region("intro", "片头", introStart, introEnd)
                : null;
        Region tail = (credits >= 0 && credits < duration)
                ? new Region(creditsIsPreview ? "preview" : "credits", creditsIsPreview ? "下集预告" : "片尾", credits, duration)
                : null;

        Collections.sort(adEvents, (a, b) -> {
            int cmp = Long.compare(a[0], b[0]);
            return cmp != 0 ? cmp : Long.compare(a[1], b[1]);
        });
        List<Region> rawAds = new ArrayList<>();
        long pendingAdStart = -1;
        for (long[] ev : adEvents) {
            if (ev[1] == 0L) {
                pendingAdStart = ev[0];
            } else if (pendingAdStart >= 0 && ev[0] > pendingAdStart && ev[0] < duration) {
                rawAds.add(new Region("commercial", "广告", pendingAdStart, ev[0]));
                pendingAdStart = -1;
            }
        }

        // Merge back-to-back commercials separated by <= 5s.
        List<Region> commercials = new ArrayList<>();
        for (Region ad : rawAds) {
            if (!commercials.isEmpty()) {
                Region prev = commercials.get(commercials.size() - 1);
                if (ad.start <= prev.end + ADJACENT_MERGE_GAP_MS) {
                    commercials.set(commercials.size() - 1, new Region("commercial", "广告", prev.start, Math.max(prev.end, ad.end)));
                    continue;
                }
            }
            commercials.add(ad);
        }

        // Merge commercials within <= 5s before/after Intro directly into Intro.
        if (intro != null && !commercials.isEmpty()) {
            boolean changed = true;
            while (changed) {
                changed = false;
                List<Region> remaining = new ArrayList<>();
                for (Region ad : commercials) {
                    boolean beforeIntro = ad.start < intro.start
                            && ad.end <= intro.start + ADJACENT_MERGE_GAP_MS
                            && intro.start - ad.end <= ADJACENT_MERGE_GAP_MS;
                    boolean afterIntro = ad.start >= intro.start
                            && ad.start <= intro.end + ADJACENT_MERGE_GAP_MS
                            && (tail == null || ad.end < tail.start);
                    if (beforeIntro || afterIntro) {
                        intro = new Region("intro", "片头", Math.min(intro.start, ad.start), Math.max(intro.end, ad.end));
                        changed = true;
                    } else {
                        remaining.add(ad);
                    }
                }
                commercials = remaining;
            }
        }

        // Merge trailing commercial(s) within <= 150s before CreditsStart into "下集预告".
        if (tail != null && !commercials.isEmpty()) {
            long minPreviewStart = Math.max((long) (duration * PREVIEW_AD_MIN_RATIO), intro != null ? intro.end + 30_000L : 0L);
            long previewStart = -1;
            while (!commercials.isEmpty()) {
                Region cand = commercials.get(commercials.size() - 1);
                if (cand.start < minPreviewStart) break;
                if (previewStart < 0) {
                    if (cand.end <= tail.start + 15_000L && tail.start - cand.end <= PREVIEW_AD_MAX_GAP_MS) {
                        previewStart = cand.start;
                        commercials.remove(commercials.size() - 1);
                        continue;
                    }
                    break;
                }
                if (cand.end <= previewStart + 5_000L && previewStart - cand.end <= PREVIEW_AD_CHAIN_GAP_MS) {
                    previewStart = cand.start;
                    commercials.remove(commercials.size() - 1);
                    continue;
                }
                break;
            }
            if (previewStart >= 0) {
                tail = new Region("preview", "下集预告", previewStart, duration);
            }
        }

        List<Region> result = new ArrayList<>();
        if (intro != null) result.add(intro);
        result.addAll(commercials);
        if (tail != null) result.add(tail);
        Collections.sort(result, Comparator.comparingLong(r -> r.start));
        return result;
    }

    static long[] boundaries(JSONArray chapters, long duration) {
        List<Region> list = regions(chapters, duration);
        if (list.isEmpty()) return new long[0];
        TreeSet<Long> points = new TreeSet<>();
        for (Region region : list) {
            points.add(region.start);
            points.add(region.end);
        }
        long[] result = new long[points.size()];
        int index = 0;
        for (long point : points) result[index++] = point;
        return result;
    }

    static Segment at(JSONArray chapters, long position, long duration) {
        if (chapters == null || position < 0 || duration <= 0 || position >= duration) return null;
        for (Region region : regions(chapters, duration)) {
            if (position < region.start || position >= region.end) continue;
            switch (region.type) {
                case "intro":
                    return new Segment("intro", "跳过片头", "已跳过片头", "片头", region.start, region.end);
                case "commercial":
                    return new Segment("commercial", "跳过广告", "已跳过广告", "广告", region.start, region.end);
                case "preview":
                    return new Segment("preview", "跳过下集预告", "已跳过下集预告", "下集预告", region.start, duration);
                default:
                    return new Segment("credits", "跳过片尾", "已跳过片尾", "片尾", region.start, duration);
            }
        }
        return null;
    }
}
