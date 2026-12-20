package xyz.etkn.tv;

import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import org.json.JSONObject;

/** 照片库卡片视图构造器：遵循 1px 黑色圆角描边、外阴影与 5 档卡片缩放规范。 */
final class PhotoViews {
    private PhotoViews() {}

    static View photoCard(
            TvActivity host,
            GridLayout grid,
            JSONObject photo,
            String viewMode,
            Runnable click,
            Runnable longClick) {
        boolean adaptive = host.isAdaptiveGrid(grid);
        int baseWidthDp = PhotoLogic.baseWidthDpForView(viewMode);
        int gapDp = PhotoLogic.gapDpForView(viewMode);
        float aspect = PhotoLogic.aspectRatioForView(viewMode);
        int baseHeightDp = Math.round(baseWidthDp * aspect);

        LinearLayout card = host.column();
        card.setFocusable(true);
        card.setClickable(true);
        card.setBackgroundColor(Color.TRANSPARENT);
        card.setClipChildren(false);
        card.setClipToPadding(false);
        grid.setClipChildren(false);
        grid.setClipToPadding(false);
        card.setOnClickListener(v -> click.run());
        if (longClick != null) {
            card.setOnLongClickListener(v -> {
                longClick.run();
                return true;
            });
        }
        String captionText = PhotoLogic.shortCaption(photo);
        card.setContentDescription("照片 · " + captionText);

        FrameLayout artwork = new FrameLayout(host);
        artwork.setBackground(host.shape(TvActivity.PANEL, 0));
        artwork.setClipToOutline(true);
        host.shadow(artwork, 4);
        artwork.setForeground(Images.border(host.dp(12)));
        artwork.setForegroundGravity(Gravity.FILL);

        ImageView image = new ImageView(host);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        Images.rounded(image, host.dp(9));
        artwork.addView(image, new FrameLayout.LayoutParams(-1, -1));

        // 底部柔和渐变 + 拍摄日期/地点
        if (!captionText.isEmpty()) {
            GradientDrawable fade = new GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{Color.TRANSPARENT, Color.argb(215, 0, 0, 0)});
            TextView caption = host.text(captionText, 11, Color.WHITE);
            caption.setMaxLines(1);
            caption.setEllipsize(TextUtils.TruncateAt.END);
            caption.setGravity(Gravity.BOTTOM | Gravity.START);
            caption.setPadding(host.dp(8), host.dp(16), host.dp(8), host.dp(6));
            caption.setBackground(fade);
            artwork.addView(caption, new FrameLayout.LayoutParams(-1, host.dp(40), Gravity.BOTTOM));
        }

        // RAW+JPG 徽标
        if (!photo.optString("raw_companion_path", "").trim().isEmpty()) {
            TextView rawBadge = host.text("RAW+JPG", 9, Color.WHITE);
            rawBadge.setGravity(Gravity.CENTER);
            rawBadge.setPadding(host.dp(6), host.dp(2), host.dp(6), host.dp(2));
            GradientDrawable badgeBg = new GradientDrawable();
            badgeBg.setColor(Color.argb(190, 20, 24, 34));
            badgeBg.setCornerRadius(host.dp(6));
            rawBadge.setBackground(badgeBg);
            FrameLayout.LayoutParams badgeParams = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
            badgeParams.setMargins(0, host.dp(6), host.dp(6), 0);
            artwork.addView(rawBadge, badgeParams);
        }

        card.addView(artwork, new LinearLayout.LayoutParams(-1, adaptive ? host.dp(baseHeightDp) : host.imageDp(baseHeightDp)));

        if (adaptive) {
            host.addAdaptiveGridItem(grid, card, gapDp, 6);
            host.fitArtworkHeight(card, artwork, aspect);
        } else {
            GridLayout.LayoutParams layout = new GridLayout.LayoutParams();
            layout.width = host.imageDp(baseWidthDp);
            layout.height = host.imageDp(baseHeightDp);
            layout.setMargins(host.imageDp(gapDp), host.dp(6), host.imageDp(gapDp), host.dp(6));
            grid.addView(card, layout);
            host.imageSizeUpdater(card, () -> {
                ((LinearLayout.LayoutParams) artwork.getLayoutParams()).height = host.imageDp(baseHeightDp);
                artwork.requestLayout();
                GridLayout.LayoutParams bounds = (GridLayout.LayoutParams) card.getLayoutParams();
                bounds.width = host.imageDp(baseWidthDp);
                bounds.height = host.imageDp(baseHeightDp);
                bounds.setMargins(host.imageDp(gapDp), host.dp(6), host.imageDp(gapDp), host.dp(6));
                card.setLayoutParams(bounds);
            });
        }

        long assetId = photo.optLong("id", 0);
        if (assetId > 0) {
            String url = PhotoLogic.imageUrl(host.api.server, host.api.userPath(), assetId, "small");
            Images.visibleArtwork(host.api, width -> url, image, ok -> {});
        }

        card.setOnFocusChangeListener((view, focused) -> {
            card.setScaleX(focused ? TvActivity.FOCUS_SCALE : 1f);
            card.setScaleY(focused ? TvActivity.FOCUS_SCALE : 1f);
            card.setTranslationZ(0);
            host.shadow(artwork, focused ? 8 : 4);
            artwork.setForeground(focused ? host.focusOutline() : Images.border(host.dp(12)));
        });
        return card;
    }

    static View personCard(TvActivity host, GridLayout grid, JSONObject person, Runnable click) {
        String name = PhotoLogic.personDisplayName(person);
        int count = person.optInt("photo_count", 0);
        LinearLayout card = host.column();
        card.setFocusable(true);
        card.setClickable(true);
        card.setBackgroundColor(Color.TRANSPARENT);
        card.setClipChildren(false);
        card.setClipToPadding(false);
        grid.setClipChildren(false);
        grid.setClipToPadding(false);
        card.setOnClickListener(v -> click.run());
        card.setContentDescription("人物 · " + name + " · " + count + " 张");

        FrameLayout artwork = new FrameLayout(host);
        artwork.setBackground(host.shape(TvActivity.PANEL, 0));
        artwork.setClipToOutline(true);
        host.shadow(artwork, 4);
        artwork.setForeground(Images.border(host.dp(12)));
        artwork.setForegroundGravity(Gravity.FILL);

        ImageView avatar = new ImageView(host);
        avatar.setScaleType(ImageView.ScaleType.CENTER_CROP);
        Images.rounded(avatar, host.dp(9));
        artwork.addView(avatar, new FrameLayout.LayoutParams(-1, -1));

        card.addView(artwork, new LinearLayout.LayoutParams(-1, host.dp(140)));

        TextView titleView = host.text(name, 14, TvActivity.TEXT);
        titleView.setGravity(Gravity.CENTER);
        titleView.setMaxLines(1);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        titleView.setPadding(host.dp(2), host.dp(6), host.dp(2), 0);
        card.addView(titleView, new LinearLayout.LayoutParams(-1, host.dp(24)));

        TextView countView = host.text(count + " 张", 12, TvActivity.MUTED);
        countView.setGravity(Gravity.CENTER);
        countView.setMaxLines(1);
        countView.setPadding(0, 0, 0, host.dp(2));
        card.addView(countView, new LinearLayout.LayoutParams(-1, host.dp(20)));

        host.addAdaptiveGridItem(grid, card, 10, 8);
        host.fitArtworkHeight(card, artwork, 1f);

        String url = PhotoLogic.personAvatarUrl(host.api.server, host.api.userPath(), person);
        if (!url.isEmpty()) {
            Images.visibleArtwork(host.api, width -> url, avatar, ok -> {});
        }

        card.setOnFocusChangeListener((view, focused) -> {
            card.setScaleX(focused ? TvActivity.FOCUS_SCALE : 1f);
            card.setScaleY(focused ? TvActivity.FOCUS_SCALE : 1f);
            card.setTranslationZ(0);
            host.shadow(artwork, focused ? 8 : 4);
            artwork.setForeground(focused ? host.focusOutline() : Images.border(host.dp(12)));
        });
        return card;
    }

    static View bucketCard(
            TvActivity host,
            GridLayout grid,
            String title,
            String subtitle,
            long coverAssetId,
            Runnable click) {
        LinearLayout card = host.column();
        card.setFocusable(true);
        card.setClickable(true);
        card.setBackgroundColor(Color.TRANSPARENT);
        card.setClipChildren(false);
        card.setClipToPadding(false);
        grid.setClipChildren(false);
        grid.setClipToPadding(false);
        card.setOnClickListener(v -> click.run());
        card.setContentDescription(title + " · " + subtitle);

        FrameLayout artwork = new FrameLayout(host);
        artwork.setBackground(host.shape(TvActivity.PANEL, 0));
        artwork.setClipToOutline(true);
        host.shadow(artwork, 4);
        artwork.setForeground(Images.border(host.dp(12)));
        artwork.setForegroundGravity(Gravity.FILL);

        ImageView cover = new ImageView(host);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        Images.rounded(cover, host.dp(9));
        artwork.addView(cover, new FrameLayout.LayoutParams(-1, -1));

        GradientDrawable fade = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{Color.TRANSPARENT, Color.argb(225, 0, 0, 0)});
        LinearLayout labelBox = host.column();
        labelBox.setBackground(fade);
        labelBox.setGravity(Gravity.BOTTOM);
        labelBox.setPadding(host.dp(10), host.dp(18), host.dp(10), host.dp(8));

        TextView titleView = host.text(title, 15, Color.WHITE);
        titleView.setTypeface(null, android.graphics.Typeface.BOLD);
        titleView.setMaxLines(1);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        titleView.setPadding(0, 0, 0, 0);
        labelBox.addView(titleView);

        TextView subView = host.text(subtitle, 12, Color.argb(220, 230, 236, 244));
        subView.setMaxLines(1);
        subView.setEllipsize(TextUtils.TruncateAt.END);
        subView.setPadding(0, host.dp(2), 0, 0);
        labelBox.addView(subView);

        artwork.addView(labelBox, new FrameLayout.LayoutParams(-1, host.dp(74), Gravity.BOTTOM));

        card.addView(artwork, new LinearLayout.LayoutParams(-1, host.dp(144)));
        host.addAdaptiveGridItem(grid, card, 10, 8);
        host.fitArtworkHeight(card, artwork, 3f / 4f);

        if (coverAssetId > 0) {
            String url = PhotoLogic.imageUrl(host.api.server, host.api.userPath(), coverAssetId, "small");
            Images.visibleArtwork(host.api, width -> url, cover, ok -> {});
        }

        card.setOnFocusChangeListener((view, focused) -> {
            card.setScaleX(focused ? TvActivity.FOCUS_SCALE : 1f);
            card.setScaleY(focused ? TvActivity.FOCUS_SCALE : 1f);
            card.setTranslationZ(0);
            host.shadow(artwork, focused ? 8 : 4);
            artwork.setForeground(focused ? host.focusOutline() : Images.border(host.dp(12)));
        });
        return card;
    }
}
