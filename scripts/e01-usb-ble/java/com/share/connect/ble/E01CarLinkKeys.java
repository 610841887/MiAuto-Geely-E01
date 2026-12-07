package com.share.connect.ble;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.text.InputType;
import android.text.TextUtils;
import android.util.SparseIntArray;
import android.view.KeyEvent;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class E01CarLinkKeys {
    private static final int PREVIOUS = KeyEvent.KEYCODE_MEDIA_PREVIOUS;
    private static final int NEXT = KeyEvent.KEYCODE_MEDIA_NEXT;
    private static final String KEY = "e01-carlink-wheel-keys";

    private E01CarLinkKeys() {}

    private static SharedPreferences settings(Context context) {
        return context.getSharedPreferences("settings", Context.MODE_PRIVATE);
    }

    private static SparseIntArray defaults() {
        SparseIntArray bindings = new SparseIntArray(3);
        bindings.put(NEXT, NEXT);
        bindings.put(PREVIOUS, PREVIOUS);
        bindings.put(KeyEvent.KEYCODE_MEDIA_REWIND, PREVIOUS);
        return bindings;
    }

    static SparseIntArray load(Context context) {
        SharedPreferences prefs = settings(context);
        Set<String> saved = prefs.getStringSet(KEY, null);
        SparseIntArray bindings = new SparseIntArray();
        if (saved == null) {
            bindings = defaults();
            saved = prefs.getStringSet("key-codes", Collections.emptySet());
        }
        for (String rule : saved) {
            // The original settings store each mapping as command-physicalCode.
            String[] parts = rule.split("-", 2);
            if (parts.length != 2) continue;
            try {
                int command = Integer.parseInt(parts[0]);
                int code = Integer.parseInt(parts[1]);
                if ((command == PREVIOUS || command == NEXT) && bindable(code)) bindings.put(code, command);
            } catch (NumberFormatException ignored) {
                // An invalid stored entry must leave that key with the head unit.
            }
        }
        return bindings;
    }

    static boolean bindable(int code) {
        return code >= 1 && code <= 1000 && code != KeyEvent.KEYCODE_ASSIST
                && code != KeyEvent.KEYCODE_VOICE_ASSIST && code != KeyEvent.KEYCODE_HEADSETHOOK
                && code != 304 && code != 312;
    }

    private static void parse(String input, int command, SparseIntArray bindings) {
        if (input.trim().isEmpty()) return;
        for (String token : input.trim().split("[,，\\s]+")) {
            int code = Integer.parseInt(token);
            int existing = bindings.get(code);
            if (!bindable(code) || (existing != 0 && existing != command)) throw new IllegalArgumentException();
            bindings.put(code, command);
        }
    }

    public static void bindSetting(Activity activity, View settings) {
        View row = settings.findViewById(E01CarLinkSettings.resource(activity, "id", "e01_carlink_wheel_setting"));
        row.setOnClickListener(view -> edit(activity));
    }

    private static void edit(Activity activity) {
        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle(string(activity, "e01_carlink_wheel_title"))
                .setMessage(string(activity, "e01_carlink_wheel_help"))
                .setNegativeButton(android.R.string.cancel, null)
                .setNeutralButton(string(activity, "e01_carlink_wheel_reset"), null)
                .setPositiveButton(android.R.string.ok, null)
                .create();
        LinearLayout fields = new LinearLayout(dialog.getContext());
        fields.setOrientation(LinearLayout.VERTICAL);
        SparseIntArray saved = load(activity);
        EditText previous = field(fields, "e01_carlink_wheel_previous", codesFor(saved, PREVIOUS));
        EditText next = field(fields, "e01_carlink_wheel_next", codesFor(saved, NEXT));
        ScrollView scroll = new ScrollView(dialog.getContext());
        scroll.addView(fields);
        int inset = Math.round(24 * activity.getResources().getDisplayMetrics().density);
        dialog.setView(scroll, inset, 0, inset, 0);
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(view -> {
            previous.setText(codesFor(defaults(), PREVIOUS));
            next.setText(codesFor(defaults(), NEXT));
        });
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            SparseIntArray updated = new SparseIntArray();
            if (!readField(previous, PREVIOUS, updated) || !readField(next, NEXT, updated)) return;
            Set<String> rules = new HashSet<>();
            for (int i = 0; i < updated.size(); i++) rules.add(updated.valueAt(i) + "-" + updated.keyAt(i));
            settings(activity).edit().putStringSet(KEY, rules).apply();
            E01CarLinkMedia.reloadWheelKeys();
            dialog.dismiss();
        });
    }

    private static boolean readField(EditText field, int command, SparseIntArray bindings) {
        try {
            parse(field.getText().toString(), command, bindings);
            return true;
        } catch (IllegalArgumentException invalid) {
            field.setError(field.getContext().getString(string(field.getContext(), "e01_carlink_wheel_error")));
            field.requestFocus();
            return false;
        }
    }

    private static EditText field(LinearLayout parent, String title, String value) {
        Context context = parent.getContext();
        TextView label = new TextView(context);
        label.setText(string(context, title));
        EditText input = new EditText(context);
        input.setId(View.generateViewId());
        label.setLabelFor(input.getId());
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setText(value);
        parent.addView(label);
        parent.addView(input);
        return input;
    }

    private static String codesFor(SparseIntArray bindings, int command) {
        List<Integer> codes = new ArrayList<>();
        for (int i = 0; i < bindings.size(); i++) {
            if (bindings.valueAt(i) == command) codes.add(bindings.keyAt(i));
        }
        return TextUtils.join(", ", codes);
    }

    private static int string(Context context, String name) {
        return E01CarLinkSettings.resource(context, "string", name);
    }
}
