package org.adaptivefit.mobile;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Path;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.ShapeDrawable;
import android.graphics.drawable.shapes.PathShape;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.RelativeSizeSpan;
import android.widget.Button;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.View;
import android.view.Window;
import android.view.WindowInsetsController;
import android.widget.LinearLayout;
import android.widget.TextView;

final class Foundation {
    private Foundation() {}

    static void applySystemBars(Window window, View content, boolean lightNavigationBar) {
        int mode = content.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        boolean light = mode != Configuration.UI_MODE_NIGHT_YES;
        if (Build.VERSION.SDK_INT >= 29) {
            // The window and inset content already supply the theme's canvas behind the bar.
            window.setNavigationBarContrastEnforced(false);
        }
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController controller = window.getInsetsController();
            if (controller != null) {
                int status = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS;
                int navigation = WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                int appearance = light ? status | (lightNavigationBar ? navigation : 0) : 0;
                controller.setSystemBarsAppearance(appearance, status | navigation);
                return;
            }
        }
        int status = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        int navigation = View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        int appearance = light ? status | (lightNavigationBar ? navigation : 0) : 0;
        content.setSystemUiVisibility((content.getSystemUiVisibility() & ~(status | navigation)) | appearance);
    }

    static int size(Context context, int resource) {
        return context.getResources().getDimensionPixelSize(resource);
    }

    static void pad(View view, int resource) {
        int pixels = size(view.getContext(), resource);
        // The status bar or the back button already separates a page from the top edge.
        int top = resource == R.dimen.page_margin ? size(view.getContext(), R.dimen.space_small) : pixels;
        view.setPadding(pixels, top, pixels, pixels);
    }

    static void add(LinearLayout column, View child, int spacing) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = size(column.getContext(), spacing);
        column.addView(child, params);
    }

    /** A flat part of the page: a hairline and space above it, and no box around it. */
    static void card(LinearLayout column) {
        column.setOrientation(LinearLayout.VERTICAL);
        column.setBackground(new EntryStyle.Rule(column.getContext(), true));
        column.setPadding(0, size(column.getContext(), R.dimen.space_medium), 0, 0);
    }

    static TextView text(Context context, int style, boolean heading) {
        TextView text = new TextView(context);
        text.setTextAppearance(style);
        koreanLines(text);
        if (heading && Build.VERSION.SDK_INT >= 28) text.setAccessibilityHeading(true);
        return text;
    }

    static void koreanLines(TextView view) {
        if (Build.VERSION.SDK_INT >= 33) {
            // Keep Korean particles and units with the preceding word, even on English devices.
            view.setTextLocale(java.util.Locale.KOREAN);
            view.setLineBreakWordStyle(android.graphics.text.LineBreakConfig.LINE_BREAK_WORD_STYLE_PHRASE);
        }
    }

    static CharSequence measurement(String value) {
        SpannableString result = new SpannableString(value);
        Matcher units = Pattern.compile("kg|회|×").matcher(value);
        while (units.find()) {
            result.setSpan(new RelativeSizeSpan(0.65f), units.start(), units.end(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return result;
    }

    private static GradientDrawable fill(Context context, int color) {
        GradientDrawable shape = new GradientDrawable();
        shape.setCornerRadius(size(context, R.dimen.radius_control));
        shape.setColor(context.getColor(color));
        return shape;
    }

    static void repAction(Button button, boolean recommended) {
        setAction(button, recommended, R.style.FitRep, R.dimen.rep_touch);
    }

    /** A decorative, non-animated check. The label carries the full meaning for screen readers. */
    static void checkmark(TextView label) {
        Path path = new Path();
        path.moveTo(1, 12);
        path.lineTo(4, 9);
        path.lineTo(9, 14);
        path.lineTo(20, 3);
        path.lineTo(23, 6);
        path.lineTo(9, 20);
        path.close();
        ShapeDrawable mark = new ShapeDrawable(new PathShape(path, 24, 24));
        mark.getPaint().setColor(label.getContext().getColor(R.color.active));
        int size = size(label.getContext(), R.dimen.space_medium);
        mark.setBounds(0, 0, size, size);
        label.setCompoundDrawablePadding(size(label.getContext(), R.dimen.space_small));
        label.setCompoundDrawablesRelative(mark, null, null, null);
    }

    static void actionIcon(TextView label, int icon) {
        Context context = label.getContext();
        Drawable symbol = context.getDrawable(icon).mutate();
        symbol.setTint(context.getColor(R.color.ink));
        int size = size(context, R.dimen.chooser_icon);
        symbol.setBounds(0, 0, size, size);
        label.setCompoundDrawablePadding(size(context, R.dimen.space_small));
        if (context.getResources().getConfiguration().fontScale > 1.5f) {
            label.setCompoundDrawables(null, symbol, null, null);
        } else {
            label.setCompoundDrawablesRelative(symbol, null, null, null);
        }
    }

    static void setAction(Button button, boolean primary, int style, int height) {
        Context context = button.getContext();
        int[] disabled = {-android.R.attr.state_enabled};
        StateListDrawable surface = new StateListDrawable();
        surface.addState(disabled, fill(context, R.color.disabled_surface));
        surface.addState(new int[]{}, fill(context, primary ? R.color.active : R.color.action_secondary));
        button.setBackgroundTintList(null);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(context.getColor(
                primary ? R.color.action_secondary : R.color.muted)), surface, null));
        button.setTextAppearance(style);
        button.setTextColor(new ColorStateList(new int[][]{disabled, {}}, new int[]{
                context.getColor(R.color.inactive), context.getColor(primary ? R.color.on_active : R.color.ink)}));
        button.setStateListAnimator(null);
        button.setMinHeight(size(context, height));
        pad(button, R.dimen.space_small);
    }
}
