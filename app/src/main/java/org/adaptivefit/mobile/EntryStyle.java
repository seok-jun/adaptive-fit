package org.adaptivefit.mobile;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Flat list treatments shared by every screen. Hairlines separate content instead of boxes. */
final class EntryStyle {
    private EntryStyle() {}

    static int dp(Context context, int value) {
        return Math.round(context.getResources().getDisplayMetrics().density * value);
    }

    static boolean largeText(Context context) {
        return context.getResources().getConfiguration().fontScale > 1.3f;
    }

    private static Drawable icon(Context context, Drawable icon, int size, int color) {
        if (icon == null) return null;
        Drawable drawable = icon.mutate();
        drawable.setTint(context.getColor(color));
        int side = dp(context, size);
        drawable.setBounds(0, 0, side, side);
        return drawable;
    }

    static void symbols(TextView text, int leading, int trailing, int color) {
        Context context = text.getContext();
        text.setCompoundDrawablesRelativeWithIntrinsicBounds(leading, 0, trailing, 0);
        Drawable[] icons = text.getCompoundDrawablesRelative();
        text.setCompoundDrawablePadding(dp(context, 12));
        text.setCompoundDrawablesRelative(icon(context, icons[0], 22, color), null,
                icon(context, icons[2], 18, color), null);
    }

    /** Keeps an icon next to its centred label. A plain button pins the icon to its far edge. */
    static void centered(Button button) {
        button.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        button.addOnLayoutChangeListener((view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            Drawable icon = button.getCompoundDrawablesRelative()[0];
            float content = button.getPaint().measureText(button.getText().toString())
                    + (icon == null ? 0 : icon.getBounds().width() + button.getCompoundDrawablePadding());
            int space = Math.max(dp(button.getContext(), 8), (int) (right - left - content) / 2);
            if (button.getPaddingStart() == space) return;
            button.post(() -> button.setPaddingRelative(space, button.getPaddingTop(), 0, button.getPaddingBottom()));
        });
    }

    /** A message line that takes no room until it has something to say. */
    static void hideWhenEmpty(TextView message) {
        message.setVisibility(message.length() == 0 ? View.GONE : View.VISIBLE);
        message.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {}
            @Override public void afterTextChanged(android.text.Editable text) {
                message.setVisibility(text.length() == 0 ? View.GONE : View.VISIBLE);
            }
        });
    }

    private static RippleDrawable touch(Context context, Drawable content, Drawable mask) {
        return new RippleDrawable(ColorStateList.valueOf(context.getColor(R.color.control_track)), content, mask);
    }

    /** One line of a list. The hairline sits below it and the full width responds to touch. */
    static void row(View view) {
        row(view, true);
    }

    static void row(View view, boolean ruled) {
        Context context = view.getContext();
        view.setBackground(touch(context, ruled ? new Rule(context, false) : null, new ColorDrawable(0xffffffff)));
        int space = dp(context, 12);
        view.setPadding(0, space, 0, space);
        view.setMinimumHeight(Foundation.size(context, R.dimen.touch));
    }

    /** A list line that opens another screen. */
    static void link(Button button, int icon) {
        flat(button, R.color.ink);
        row(button);
        button.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        symbols(button, icon, R.drawable.entry_next, R.color.active);
    }

    /** A less important action. Its color marks it as touchable without another filled box. */
    static void quiet(Button button) {
        Context context = button.getContext();
        flat(button, R.color.active);
        button.setTypeface(Typeface.DEFAULT_BOLD);
        GradientDrawable mask = new GradientDrawable();
        mask.setCornerRadius(Foundation.size(context, R.dimen.radius_control));
        mask.setColor(0xffffffff);
        button.setBackground(touch(context, null, mask));
        Foundation.pad(button, R.dimen.space_small);
    }

    private static void flat(Button button, int color) {
        Context context = button.getContext();
        button.setAllCaps(false);
        button.setSingleLine(false);
        button.setTextAppearance(R.style.FitBody);
        button.setTextColor(new ColorStateList(new int[][]{{-android.R.attr.state_enabled}, {}},
                new int[]{context.getColor(R.color.inactive), context.getColor(color)}));
        button.setStateListAnimator(null);
        button.setBackgroundTintList(null);
        button.setMinWidth(Foundation.size(context, R.dimen.touch));
        button.setMinimumWidth(0);
        button.setMinHeight(Foundation.size(context, R.dimen.touch));
        Foundation.koreanLines(button);
    }

    /** One of several alternatives. The pill is compact while its touch area stays 48dp high. */
    static void choice(Button button, boolean selected) {
        Context context = button.getContext();
        flat(button, selected ? R.color.on_active : R.color.ink);
        button.setTextSize(14);
        button.setTypeface(selected ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        button.setSelected(selected);
        GradientDrawable pill = new GradientDrawable();
        pill.setCornerRadius(dp(context, 18));
        pill.setColor(context.getColor(selected ? R.color.active : R.color.action_secondary));
        int inset = dp(context, 5);
        button.setBackground(touch(context, new InsetDrawable(pill, 0, inset, 0, inset), null));
        int side = dp(context, 14);
        button.setPadding(side, dp(context, 8), side, dp(context, 8));
    }

    /** A name and its value on one line, stacked when the text is large. */
    static LinearLayout value(Context context, CharSequence name, CharSequence value) {
        LinearLayout row = new LinearLayout(context);
        TextView label = Foundation.text(context, R.style.FitBody, false);
        label.setTextColor(context.getColor(R.color.muted));
        label.setText(name);
        TextView amount = Foundation.text(context, R.style.FitBody, false);
        amount.setText(value);
        row.setTag(amount);
        if (largeText(context)) {
            row.setOrientation(LinearLayout.VERTICAL);
            row.addView(label);
            row.addView(amount);
        } else {
            row.setBaselineAligned(true);
            row.addView(label);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
            params.setMarginStart(dp(context, 16));
            amount.setGravity(Gravity.END);
            row.addView(amount, params);
        }
        if (Build.VERSION.SDK_INT >= 28) row.setScreenReaderFocusable(true);
        return row;
    }

    /** A hairline along the top or bottom edge. */
    static final class Rule extends Drawable {
        private final Paint paint = new Paint();
        private final int height;
        private final boolean top;

        Rule(Context context, boolean top) {
            this.top = top;
            height = Math.max(1, dp(context, 1));
            paint.setColor(context.getColor(R.color.entry_line));
        }

        @Override public void draw(Canvas canvas) {
            Rect area = getBounds();
            int start = top ? area.top : area.bottom - height;
            canvas.drawRect(area.left, start, area.right, start + height, paint);
        }

        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }

        @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }

        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
