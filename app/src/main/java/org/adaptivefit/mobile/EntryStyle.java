package org.adaptivefit.mobile;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;

/** Visual treatments shared by the four entry screens. */
final class EntryStyle {
    private EntryStyle() {}

    static int dp(Context context, int value) {
        return Math.round(context.getResources().getDisplayMetrics().density * value);
    }

    static void highlight(View panel) {
        Context context = panel.getContext();
        GradientDrawable background = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{context.getColor(R.color.entry_start), context.getColor(R.color.entry_end)});
        background.setCornerRadius(dp(context, 22));
        panel.setBackground(background);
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
        text.setCompoundDrawablePadding(dp(context, 10));
        text.setCompoundDrawablesRelative(icon(context, icons[0], 22, color), null,
                icon(context, icons[2], 18, color), null);
    }

    static void surface(View view, int fill, boolean outlined) {
        Context context = view.getContext();
        GradientDrawable shape = new GradientDrawable();
        shape.setCornerRadius(dp(context, 14));
        shape.setColor(context.getColor(fill));
        if (outlined) shape.setStroke(dp(context, 1), context.getColor(R.color.entry_line));
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(context.getColor(R.color.control_track)),
                shape, null));
    }

    static void link(Button button, int icon, int fill) {
        Context context = button.getContext();
        surface(button, fill, false);
        button.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        button.setPaddingRelative(dp(context, 14), dp(context, 8), dp(context, 12), dp(context, 8));
        symbols(button, icon, R.drawable.entry_next, R.color.active);
    }
}
