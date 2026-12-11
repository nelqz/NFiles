package com.n.files;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;

import java.io.File;
import java.util.ArrayList;

/** Home-screen widget listing the first favorites; tapping one opens it in NFiles. */
public class FavoritesWidgetProvider extends AppWidgetProvider {

    private static final int[] ROW_IDS = {R.id.fv1, R.id.fv2, R.id.fv3};

    @Override public void onUpdate(Context context, AppWidgetManager manager, int[] appWidgetIds) {
        for (int id : appWidgetIds) {
            manager.updateAppWidget(id, buildViews(context));
        }
    }

    public static void updateAll(Context context) {
        try {
            AppWidgetManager manager = AppWidgetManager.getInstance(context);
            int[] ids = manager.getAppWidgetIds(new ComponentName(context, FavoritesWidgetProvider.class));
            for (int id : ids) {
                manager.updateAppWidget(id, buildViews(context));
            }
        } catch (Exception ignored) {}
    }

    private static RemoteViews buildViews(Context context) {
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget_favorites);
        ArrayList<String> favs = LibraryStore.getFavorites(context);
        views.setOnClickPendingIntent(R.id.widgetRoot, activityIntent(context, null, 100));
        for (int i = 0; i < ROW_IDS.length; i++) {
            String path = i < favs.size() ? favs.get(i) : null;
            if (path != null && new File(path).exists()) {
                views.setTextViewText(ROW_IDS[i], new File(path).getName());
                views.setOnClickPendingIntent(ROW_IDS[i], activityIntent(context, path, 101 + i));
            } else {
                views.setTextViewText(ROW_IDS[i], "—");
                views.setOnClickPendingIntent(ROW_IDS[i], activityIntent(context, null, 101 + i));
            }
        }
        return views;
    }

    private static PendingIntent activityIntent(Context context, String path, int requestCode) {
        Intent i = new Intent(context, MainActivity.class);
        i.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        if (path != null) i.putExtra("open_path", path);
        return PendingIntent.getActivity(context, requestCode, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }
}
