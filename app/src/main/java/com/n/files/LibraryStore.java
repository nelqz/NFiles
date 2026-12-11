package com.n.files;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;

/** Favorites and recents persistence (plain prefs). Deletes are permanent. */
public class LibraryStore {

    private static final String PREFS = "library_v1";
    private static final String KEY_FAVS = "favs";
    private static final String KEY_RECENTS = "recents";
    private static final int MAX_RECENTS = 200;
    private static final String SEP = "\n";

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static ArrayList<String> loadList(Context ctx, String key) {
        ArrayList<String> out = new ArrayList<String>();
        String raw = prefs(ctx).getString(key, "");
        if (raw == null || raw.length() == 0) return out;
        for (String p : raw.split(SEP)) if (p.length() > 0) out.add(p);
        return out;
    }

    private static void saveList(Context ctx, String key, List<String> list) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append(SEP);
            sb.append(list.get(i));
        }
        prefs(ctx).edit().putString(key, sb.toString()).apply();
    }

    // favorites ----------------------------------------------------------

    public static ArrayList<String> getFavorites(Context ctx) {
        return loadList(ctx, KEY_FAVS);
    }

    public static boolean isFavorite(Context ctx, String path) {
        return loadList(ctx, KEY_FAVS).contains(path);
    }

    /** @return true if now a favorite */
    public static boolean toggleFavorite(Context ctx, String path) {
        ArrayList<String> favs = loadList(ctx, KEY_FAVS);
        boolean now;
        if (favs.remove(path)) now = false;
        else { favs.add(0, path); now = true; }
        saveList(ctx, KEY_FAVS, favs);
        return now;
    }

    public static void removeFavorite(Context ctx, String path) {
        ArrayList<String> favs = loadList(ctx, KEY_FAVS);
        if (favs.remove(path)) saveList(ctx, KEY_FAVS, favs);
    }

    // recents ------------------------------------------------------------

    public static ArrayList<String> getRecents(Context ctx) {
        return loadList(ctx, KEY_RECENTS);
    }

    public static void recordRecent(Context ctx, String path) {
        if (path == null) return;
        ArrayList<String> rec = loadList(ctx, KEY_RECENTS);
        rec.remove(path);
        rec.add(0, path);
        while (rec.size() > MAX_RECENTS) rec.remove(rec.size() - 1);
        saveList(ctx, KEY_RECENTS, rec);
    }

    public static void removeRecent(Context ctx, String path) {
        ArrayList<String> rec = loadList(ctx, KEY_RECENTS);
        if (rec.remove(path)) saveList(ctx, KEY_RECENTS, rec);
    }

    public static void clearRecents(Context ctx) {
        prefs(ctx).edit().remove(KEY_RECENTS).apply();
    }
}
