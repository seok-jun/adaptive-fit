package org.adaptivefit.mobile;

import android.content.Context;
import android.content.Intent;
import android.content.res.TypedArray;
import android.os.Bundle;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.StringJoiner;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class SettingsActivity extends AppThemeActivity {
    private static final String SCROLL_POSITION = "settings_scroll";

    private final ExecutorService reader = Executors.newSingleThreadExecutor();
    private ScrollView scroll;
    private SettingRow connection;
    private SettingRow theme;
    private TextView themeChoice;
    private TextView provider;
    private TextView model;
    private TextView status;
    private int request;
    private int restorePosition;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (state != null) restorePosition = state.getInt(SCROLL_POSITION);
        scroll = new ScrollView(this);
        scroll.setClipToPadding(true);
        scroll.setBackgroundColor(getColor(R.color.canvas));
        scroll.setOnApplyWindowInsetsListener((view, insets) -> {
            view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        Foundation.pad(page, R.dimen.page_margin);
        scroll.addView(page);

        TextView title = Foundation.text(this, R.style.FitTitle, true);
        title.setId(R.id.settings_title);
        title.setText(R.string.my_settings);
        title.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        page.addView(title);

        connection = row(R.id.settings_connection, R.string.coach_settings_title);
        provider = label(connection, R.style.FitBody, R.id.settings_provider);
        model = label(connection, R.style.FitBody, R.id.settings_model);
        status = label(connection, R.style.FitLabel, R.id.settings_status);
        bind(new SettingsSummary(R.string.my_loading, 0, null));
        connection.setOnClickListener(view -> startActivity(new Intent(this, CoachSettingsActivity.class)));
        Foundation.add(page, connection, R.dimen.space_medium);

        SettingRow models = row(R.id.settings_model_inference, R.string.settings_model_inference);
        models.setContentDescription(getString(R.string.settings_model_inference));
        models.setOnClickListener(view -> startActivity(new Intent(this, CoachModelSettingsActivity.class)));
        Foundation.add(page, models, R.dimen.space_small);
        theme = row(R.id.settings_theme, R.string.settings_theme);
        themeChoice = label(theme, R.style.FitLabel, View.NO_ID);
        bindTheme();
        theme.setOnClickListener(view -> startActivity(new Intent(this, ThemeSettingsActivity.class)));
        Foundation.add(page, theme, R.dimen.space_small);
        setContentView(scroll);
        Foundation.applySystemBars(getWindow(), scroll, true);
    }

    @Override protected void onResume() {
        super.onResume();
        bindTheme();
        int reading = ++request;
        reader.execute(() -> {
            SettingsSummary summary = SettingsSummary.from(CoachSettings.cardConnection(getApplicationContext()));
            runOnUiThread(() -> {
                if (reading != request) return;
                bind(summary);
                restoreScroll();
            });
        });
    }

    @Override protected void onPause() {
        request++;
        super.onPause();
    }

    @Override protected void onDestroy() {
        reader.shutdownNow();
        super.onDestroy();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putInt(SCROLL_POSITION, restorePosition != 0 ? restorePosition : scroll.getScrollY());
    }

    private void restoreScroll() {
        if (restorePosition == 0) return;
        // The summary can change the height after the initial layout.
        scroll.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                scroll.getViewTreeObserver().removeOnPreDrawListener(this);
                int position = restorePosition;
                restorePosition = 0;
                if (position != 0) scroll.scrollTo(0, position);
                return true;
            }
        });
    }

    private void bind(SettingsSummary summary) {
        String providerName = summary.provider() == 0 ? null : getString(summary.provider());
        show(provider, providerName);
        show(model, summary.model());
        status.setText(summary.status());
        StringJoiner description = new StringJoiner(", ").add(getString(R.string.coach_settings_title));
        if (providerName != null) description.add(providerName);
        if (summary.model() != null) description.add(summary.model());
        connection.setContentDescription(description.add(status.getText()).toString());
    }

    private static void show(TextView view, String value) {
        view.setText(value);
        view.setVisibility(value == null ? View.GONE : View.VISIBLE);
    }

    private void bindTheme() {
        themeChoice.setText(AppTheme.selected(this).label);
        theme.setContentDescription(getString(R.string.my_menu_accessibility,
                getString(R.string.settings_theme), themeChoice.getText()));
    }

    private SettingRow row(int id, int title) {
        SettingRow row = new SettingRow(this);
        row.setId(id);
        Foundation.card(row);
        row.setMinimumHeight(Foundation.size(this, R.dimen.touch));
        row.setFocusable(true);
        row.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        TypedArray style = obtainStyledAttributes(new int[]{android.R.attr.selectableItemBackground});
        try {
            row.setForeground(style.getDrawable(0));
        } finally {
            style.recycle();
        }
        label(row, R.style.FitHeading, View.NO_ID).setText(title);
        return row;
    }

    private TextView label(LinearLayout row, int style, int id) {
        TextView view = Foundation.text(this, style, false);
        view.setId(id);
        view.setSaveEnabled(false);
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        row.addView(view);
        return view;
    }

    private static final class SettingRow extends LinearLayout {
        SettingRow(Context context) {
            super(context);
        }

        @Override public CharSequence getAccessibilityClassName() {
            return Button.class.getName();
        }
    }
}
