package com.share.connect.ble;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;

public final class E01ProjectionWidget extends AppWidgetProvider {
    private static final String LAUNCHER = "com.miauto.e01.E01Bootstrap$Launcher";

    @Override public void onReceive(Context context, Intent intent) {
        super.onReceive(context, intent);
        if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(intent.getAction())) {
            AppWidgetManager manager = AppWidgetManager.getInstance(context);
            int[] ids = manager.getAppWidgetIds(new ComponentName(context, E01ProjectionWidget.class));
            if (ids.length > 0) onUpdate(context, manager, ids);
        }
    }

    @Override public void onUpdate(Context context, AppWidgetManager manager, int[] ids) {
        RemoteViews view = new RemoteViews(context.getPackageName(),
                E01CarLinkSettings.resource(context, "layout", "e01_projection_widget"));
        PendingIntent click = PendingIntent.getActivity(context, 0, launchIntent(context),
                PendingIntent.FLAG_IMMUTABLE);
        view.setOnClickPendingIntent(E01CarLinkSettings.resource(context, "id", "e01_widget_carlink"), click);
        manager.updateAppWidget(ids, view);
    }

    static Intent launchIntent(Context context) {
        return new Intent(Intent.ACTION_MAIN).setClassName(context, LAUNCHER)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }
}
