package org.adaptivefit.mobile;

import android.content.res.ColorStateList;
import android.graphics.Insets;
import android.os.Build;
import android.os.Bundle;
import android.view.WindowInsets;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

public final class ThemeSettingsActivity extends AppThemeActivity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        setTitle(R.string.settings_theme);

        ScrollView scroll = new ScrollView(this);
        scroll.setId(R.id.theme_scroll);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(getColor(R.color.canvas));
        scroll.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                Insets safe = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            } else {
                view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                        insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            }
            return insets;
        });

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        Foundation.pad(page, R.dimen.page_margin);
        scroll.addView(page);

        TextView title = Foundation.text(this, R.style.FitTitle, true);
        title.setId(R.id.theme_title);
        title.setText(R.string.settings_theme);
        page.addView(title);

        RadioGroup choices = new RadioGroup(this);
        choices.setSaveEnabled(false);
        Foundation.card(choices);
        addOption(choices, AppTheme.Choice.LIGHT, R.id.theme_light);
        addOption(choices, AppTheme.Choice.DARK, R.id.theme_dark);
        addOption(choices, AppTheme.Choice.DEVICE, R.id.theme_device);
        choices.check(optionId(AppTheme.selected(this)));
        Foundation.add(page, choices, R.dimen.space_medium);
        setContentView(scroll);
        Foundation.applySystemBars(getWindow(), scroll, true);
    }

    private void addOption(RadioGroup choices, AppTheme.Choice choice, int id) {
        RadioButton option = new RadioButton(this);
        option.setId(id);
        option.setSaveEnabled(false);
        option.setText(choice.label);
        option.setTextAppearance(R.style.FitBody);
        option.setButtonTintList(new ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{getColor(R.color.active), getColor(R.color.muted)}));
        option.setCompoundDrawablePadding(Foundation.size(this, R.dimen.space_small));
        option.setMinHeight(Foundation.size(this, R.dimen.touch));
        option.setOnClickListener(view -> {
            if (!selectTheme(choice)) {
                choices.check(optionId(AppTheme.selected(this)));
                Toast.makeText(this, R.string.theme_save_failed, Toast.LENGTH_SHORT).show();
            }
        });
        choices.addView(option, new RadioGroup.LayoutParams(-1, -2));
    }

    private static int optionId(AppTheme.Choice choice) {
        return switch (choice) {
            case LIGHT -> R.id.theme_light;
            case DARK -> R.id.theme_dark;
            case DEVICE -> R.id.theme_device;
        };
    }
}
