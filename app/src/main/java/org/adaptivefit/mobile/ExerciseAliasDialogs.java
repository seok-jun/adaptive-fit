package org.adaptivefit.mobile;

import android.app.Activity;
import android.app.AlertDialog;
import android.text.InputType;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

import static org.adaptivefit.mobile.ExerciseAliasRules.Link;

final class ExerciseAliasDialogs {
    private final Activity screen;

    ExerciseAliasDialogs(Activity screen) {
        this.screen = screen;
    }

    private AlertDialog.Builder dialog(int title) {
        return new AlertDialog.Builder(screen).setTitle(title).setNegativeButton(android.R.string.cancel, null);
    }

    private AlertDialog show(AlertDialog.Builder builder) {
        AlertDialog dialog = builder.show();
        int ink = screen.getColor(R.color.ink);
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setTextColor(ink);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(ink);
        return dialog;
    }

    private void choices(String title, String[] items, java.util.function.IntConsumer choose) {
        ScrollView scroll = new ScrollView(screen);
        LinearLayout list = new LinearLayout(screen);
        list.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(list);
        AlertDialog dialog = show(new AlertDialog.Builder(screen).setTitle(title).setView(scroll)
                .setNegativeButton(android.R.string.cancel, null));
        for (int i = 0; i < items.length; i++) {
            int index = i;
            Button button = new Button(screen);
            button.setAllCaps(false);
            button.setText(items[i]);
            button.setOnClickListener(v -> {
                dialog.dismiss();
                choose.accept(index);
            });
            list.addView(button);
        }
    }

    void remember(String name) {
        EditText input = new EditText(screen);
        input.setSingleLine();
        input.setHint(R.string.alias_hint);
        input.setSaveEnabled(false);
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        AlertDialog dialog = show(dialog(R.string.alias_remember)
                .setMessage(screen.getString(R.string.alias_prompt, name))
                .setView(input).setPositiveButton(R.string.alias_save, null));
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
            String label = ExerciseCatalog.displayName(input.getText().toString());
            if (!ExerciseAliasRules.valid(label, ExerciseCatalog::comparisonName)) {
                input.setError(screen.getString(R.string.alias_invalid));
                return;
            }
            try (ExerciseAliasStore aliases = new ExerciseAliasStore(screen)) {
                Link existing = aliases.read().get(ExerciseAliasRules.key(label, ExerciseCatalog::comparisonName));
                if (existing != null) {
                    input.setError(screen.getString(R.string.alias_existing, existing.exercise()));
                } else if (!aliases.change(label, null, name)) {
                    input.setError(screen.getString(R.string.alias_stale));
                } else {
                    dialog.dismiss();
                    toast(R.string.alias_done);
                }
            } catch (RuntimeException failure) {
                input.setError(screen.getString(R.string.catalog_save_failed));
            }
        });
    }

    void manage() {
        try (ExerciseAliasStore aliases = new ExerciseAliasStore(screen)) {
            List<Link> links = new ArrayList<>(aliases.read().values());
            if (links.isEmpty()) {
                show(dialog(R.string.alias_manage).setMessage(R.string.alias_empty));
                return;
            }
            String[] names = links.stream().map(this::pair).toArray(String[]::new);
            choices(screen.getString(R.string.alias_manage), names, i -> actions(links.get(i)));
        } catch (RuntimeException failure) {
            retry(R.string.alias_read_error, this::manage);
        }
    }

    private String pair(Link link) {
        return screen.getString(R.string.alias_pair, link.label(), link.exercise());
    }

    private void actions(Link link) {
        String[] actions = {screen.getString(R.string.alias_change), screen.getString(R.string.alias_remove)};
        choices(pair(link), actions, index -> {
            if (index == 0) choose(link);
            else confirm(link, null);
        });
    }

    private void choose(Link link) {
        try (WorkoutStore store = new WorkoutStore(screen)) {
            String[] names = ExerciseCatalog.visibleNames(store.catalogForScreen());
            choices(screen.getString(R.string.alias_change), names, i -> confirm(link, names[i]));
        } catch (RuntimeException failure) {
            retry(R.string.alias_read_error, () -> choose(link));
        }
    }

    private void confirm(Link link, String target) {
        int action = target == null ? R.string.alias_remove : R.string.alias_change;
        String message = target == null ? screen.getString(R.string.alias_forget, pair(link))
                : screen.getString(R.string.alias_replace, link.label(), link.exercise(), target);
        show(dialog(action).setMessage(message).setPositiveButton(action, (d, which) -> apply(link, target)));
    }

    private void apply(Link link, String target) {
        try (ExerciseAliasStore aliases = new ExerciseAliasStore(screen)) {
            if (!aliases.change(link.label(), link, target)) {
                retry(R.string.alias_stale, this::manage);
                return;
            }
            toast(target == null ? R.string.alias_removed : R.string.alias_done);
        } catch (RuntimeException failure) {
            retry(R.string.catalog_save_failed, () -> apply(link, target));
        }
    }

    private void retry(int message, Runnable action) {
        show(dialog(R.string.alias_manage).setMessage(message)
                .setPositiveButton(R.string.feedback_retry, (d, which) -> action.run()));
    }

    private void toast(int message) {
        Toast.makeText(screen, message, Toast.LENGTH_LONG).show();
    }
}
