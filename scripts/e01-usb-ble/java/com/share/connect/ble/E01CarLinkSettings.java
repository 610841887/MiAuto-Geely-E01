package com.share.connect.ble;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.Switch;
import android.widget.Toast;

public final class E01CarLinkSettings extends Activity {
    private static final String VIDEO_PREFS = "mi_auto_lowend";
    private static final String MTK_LOW_LATENCY = "e01-mtk-avc-low-latency";

    public static boolean mtkLowLatencyEnabled(Context context) {
        return context != null && context.getSharedPreferences(VIDEO_PREFS, MODE_PRIVATE)
                .getBoolean(MTK_LOW_LATENCY, true);
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        E01ProjectionBoot.migrateHotspotBandPreference(this);
        setContentView(resource(this, "layout", "e01_launcher_settings"));

        Button back = findViewById(id("e01_launcher_settings_back"));
        styleButton(back, "da_button_surface");
        back.setOnClickListener(view -> finish());

        Button bluetooth = findViewById(id("e01_launcher_bluetooth_name"));
        styleButton(bluetooth, "da_button_surface");
        bluetooth.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        showBluetoothName(bluetooth);
        bluetooth.setOnClickListener(view -> editBluetoothName(bluetooth));

        Switch prefer5Ghz = findViewById(id("e01_launcher_request_5_ghz"));
        prefer5Ghz.setChecked(E01ProjectionBoot.requests5Ghz(this));
        prefer5Ghz.setOnCheckedChangeListener((button, checked) -> {
            if (E01ProjectionBoot.setRequest5Ghz(this, checked)) return;
            button.setChecked(E01ProjectionBoot.requests5Ghz(this));
            Toast.makeText(this, string("e01_request_5_ghz_save_error"), Toast.LENGTH_SHORT).show();
        });

        Switch lowLatency = findViewById(id("e01_carlink_low_latency"));
        lowLatency.setChecked(mtkLowLatencyEnabled(this));
        lowLatency.setOnCheckedChangeListener((button, enabled) ->
                getSharedPreferences(VIDEO_PREFS, MODE_PRIVATE).edit().putBoolean(MTK_LOW_LATENCY, enabled).apply());

        Switch instrument = findViewById(id("e01_carlink_instrument"));
        instrument.setChecked(E01CarLinkInstrument.enabled(this));
        instrument.setOnCheckedChangeListener((button, enabled) -> E01CarLinkInstrument.setEnabled(this, enabled));

        Button diagnostics = findViewById(id("e01_carlink_diagnostics"));
        styleButton(diagnostics, "da_button_surface");
        diagnostics.setOnClickListener(view -> startActivity(new Intent(this, E01UsbBle.Diagnostics.class)));
    }

    public static void bindSetting(Activity activity, View page) {
        View entry = page.findViewById(resource(activity, "id", "e01_carlink_settings"));
        if (entry != null) entry.setOnClickListener(view ->
                activity.startActivity(new Intent(activity, E01CarLinkSettings.class)));
    }

    private void showBluetoothName(Button button) {
        button.setText(getString(string("e01_bluetooth_name_row"), E01UsbBle.bluetoothName(this)));
    }

    private void editBluetoothName(Button bluetooth) {
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(string("e01_bluetooth_name"))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(string("e01_bluetooth_save"), null)
                .create();
        EditText name = new EditText(dialog.getContext());
        name.setHint(string("e01_bluetooth_name"));
        name.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        name.setSingleLine(true);
        name.setText(E01UsbBle.bluetoothName(this));
        name.setSelection(name.length());
        int inset = dp(this, 24);
        dialog.setView(name, inset, dp(this, 8), inset, 0);
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            if (E01UsbBle.radio(this).renameBluetooth(name.getText().toString())) {
                showBluetoothName(bluetooth);
                dialog.dismiss();
            } else {
                name.setError(getString(string("e01_bluetooth_name_error")));
                name.requestFocus();
            }
        });
    }

    private int id(String name) {
        return resource(this, "id", name);
    }

    private int string(String name) {
        return resource(this, "string", name);
    }
    static void styleButton(Button button, String fill) {
        Context context = button.getContext();
        int surface = color(context, fill);
        int border = color(context, "da_border");
        int accent = color(context, "da_accent");
        StateListDrawable background = new StateListDrawable();
        background.addState(new int[] { -android.R.attr.state_enabled },
                rounded(context, color(context, "da_button_surface"), border, 1));
        background.addState(new int[] { android.R.attr.state_focused }, rounded(context, surface, accent, 3));
        background.addState(new int[0], rounded(context, surface, border, 1));
        button.setBackgroundTintList(null);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(color(context, "e01_diplay_ripple")),
                background, rounded(context, Color.WHITE, Color.WHITE, 1)));
        button.setStateListAnimator(null);
        button.setElevation(0f);
        button.setAllCaps(false);
        button.setTextSize(18);
        button.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        button.setTextColor(new ColorStateList(new int[][] { { -android.R.attr.state_enabled }, {} },
                new int[] { color(context, "da_muted"), color(context, "da_text") }));
        int height = dimension(context, "e01_diplay_action_height");
        button.setMinHeight(height);
        button.setMinimumHeight(height);
        int inset = dp(context, 16);
        button.setPaddingRelative(inset, 0, inset, 0);
    }

    private static GradientDrawable rounded(Context context, int fill, int border, int strokeDp) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fill);
        shape.setCornerRadius(dp(context, 20));
        shape.setStroke(dp(context, strokeDp), border);
        return shape;
    }

    static int resource(Context context, String type, String name) {
        return context.getResources().getIdentifier(name, type, context.getPackageName());
    }

    static int dimension(Context context, String name) {
        return context.getResources().getDimensionPixelSize(resource(context, "dimen", name));
    }

    @SuppressWarnings("deprecation")
    static int color(Context context, String name) {
        return context.getResources().getColor(resource(context, "color", name));
    }

    static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}
