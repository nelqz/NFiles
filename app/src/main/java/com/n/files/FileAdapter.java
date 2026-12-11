package com.n.files;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class FileAdapter extends BaseAdapter {

    public interface Listener {
        void onOpen(FileItem item);      // tap
        void onActions(FileItem item);   // long-press
        void onMenu(FileItem item);      // overflow (⋮) button
    }

    // category -> {tileBg, iconTint, badgeText} — sharp monochrome dark palette, no green
    private static final int[][] COLORS = {
        {0xFF2B2B2B, 0xFFF2F2F2, 0xFFF2F2F2}, // folder: white on charcoal
        {0xFF1B2531, 0xFF7FA8D9, 0xFF7FA8D9}, // image: steel blue
        {0xFF2A2030, 0xFFB79BD9, 0xFFB79BD9}, // video: muted violet
        {0xFF2E1E26, 0xFFE08AA9, 0xFFE08AA9}, // audio: rose
        {0xFF301D1D, 0xFFE07A63, 0xFFE07A63}, // pdf: terracotta
        {0xFF1E2A36, 0xFF8FB4D9, 0xFF8FB4D9}, // doc: slate blue
        {0xFF2B2118, 0xFFD9A05A, 0xFFD9A05A}, // archive: bronze
        {0xFF1A1A1A, 0xFFCFCFCF, 0xFFCFCFCF}, // code: light gray on black
        {0xFF1E2A30, 0xFF63B3C9, 0xFF63B3C9}, // apk: cyan
        {0xFF212121, 0xFF9E9E9E, 0xFF9E9E9E}, // other: neutral gray
    };

    static int iconForCategory(int cat) {
        switch (cat) {
            case 0: return R.drawable.ic_folder;
            case 1: return R.drawable.ic_cat_image;
            case 2: return R.drawable.ic_cat_video;
            case 3: return R.drawable.ic_cat_audio;
            case 4: return R.drawable.ic_cat_pdf;
            case 5: return R.drawable.ic_cat_doc;
            case 6: return R.drawable.ic_cat_archive;
            case 7: return R.drawable.ic_cat_code;
            case 8: return R.drawable.ic_cat_apk;
            default: return R.drawable.ic_file;
        }
    }

    private final LayoutInflater inflater;
    private final boolean grid;
    private final Listener listener;
    private final ThumbCache thumbs;
    private List<FileItem> items = new ArrayList<FileItem>();
    private final HashSet<String> selected = new HashSet<String>();

    public FileAdapter(Context ctx, boolean grid, Listener listener, Handler handler) {
        this.inflater = LayoutInflater.from(ctx);
        this.grid = grid;
        this.listener = listener;
        this.thumbs = new ThumbCache(handler);
    }

    public void setItems(List<FileItem> list) {
        items = list == null ? new ArrayList<FileItem>() : list;
        // prune selection to items that still exist in this listing
        HashSet<String> alive = new HashSet<String>();
        for (FileItem it : items) alive.add(it.path);
        selected.retainAll(alive);
        notifyDataSetChanged();
    }

    public boolean isSelected(FileItem item) { return selected.contains(item.path); }
    public int selectedCount() { return selected.size(); }

    public HashSet<String> getSelectedPaths() { return new HashSet<String>(selected); }

    public void setSelectedPaths(Set<String> paths) {
        selected.clear();
        if (paths != null) {
            // Intersect with the current listing only: keeping phantom
            // paths for an empty listing left a stale selection count.
            for (FileItem it : items) if (paths.contains(it.path)) selected.add(it.path);
        }
        notifyDataSetChanged();
    }

    public void selectOnly(FileItem item) {
        selected.clear();
        selected.add(item.path);
        notifyDataSetChanged();
    }

    public void toggle(FileItem item) {
        if (selected.contains(item.path)) selected.remove(item.path);
        else selected.add(item.path);
        notifyDataSetChanged();
    }

    public void selectAll(List<FileItem> list) {
        for (FileItem it : list) selected.add(it.path);
        notifyDataSetChanged();
    }

    public void clearSelection() {
        selected.clear();
        notifyDataSetChanged();
    }

    @Override public int getCount() { return items.size(); }
    @Override public FileItem getItem(int pos) { return items.get(pos); }
    @Override public long getItemId(int pos) { return items.get(pos).path.hashCode(); }

    private static class Holder {
        View tile;
        ImageView icon;
        ImageView thumb;
        TextView badge;
        TextView name;
        TextView meta;
        ImageButton overflow;
    }

    @Override public View getView(int pos, View convertView, ViewGroup parent) {
        final FileItem item = items.get(pos);
        Holder h;
        if (convertView == null) {
            convertView = inflater.inflate(grid ? R.layout.row_file_grid : R.layout.row_file, parent, false);
            h = new Holder();
            h.tile = convertView.findViewById(R.id.tile);
            h.icon = (ImageView) convertView.findViewById(R.id.tileIcon);
            h.thumb = (ImageView) convertView.findViewById(R.id.thumb);
            h.badge = (TextView) convertView.findViewById(R.id.extBadge);
            h.name = (TextView) convertView.findViewById(R.id.name);
            h.meta = (TextView) convertView.findViewById(R.id.meta);
            h.overflow = (ImageButton) convertView.findViewById(R.id.overflow);
            convertView.setTag(h);
        } else {
            h = (Holder) convertView.getTag();
        }

        int cat = FileOps.category(item.ext, item.dir);
        int[] col = COLORS[cat];
        boolean sel = isSelected(item);

        // selected row highlight
        convertView.setBackgroundColor(sel ? Color.parseColor("#1C1C1C") : Color.TRANSPARENT);

        // tile background (rounded, tinted; accent stroke when selected)
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(col[0]);
        bg.setCornerRadius(0);
        if (sel) bg.setStroke((int) (dp(parent, 2) + 0.5f), Color.parseColor("#E8ECF1"));
        h.tile.setBackgroundDrawable(bg);

        h.name.setText(item.name);
        h.name.setTextColor(Color.parseColor(sel ? "#E8ECF1" : "#E8ECF1"));

        if (item.dir) {
            String count = item.childCount >= 0
                    ? item.childCount + (item.childCount == 1 ? " item" : " items")
                    : "Folder";
            h.meta.setText(count + "  ·  " + FileOps.formatDate(item.modified));
        } else {
            h.meta.setText((item.size > 0 ? FileOps.formatSize(item.size) : "—") + "  ·  " + FileOps.formatDate(item.modified));
        }

        // thumbnail vs icon: reset recycled view first, then optionally show thumb
        h.thumb.setTag(item.path);
        h.thumb.setVisibility(View.GONE);
        h.thumb.setImageBitmap(null);
        h.icon.setVisibility(View.VISIBLE);
        h.icon.setImageResource(iconForCategory(cat));
        h.icon.setColorFilter(col[1]);
        boolean shownThumb = false;
        if (!item.dir && cat == 1) {
            Bitmap cached = thumbs.get(item.path);
            if (cached != null) {
                h.thumb.setImageBitmap(cached);
                h.thumb.setVisibility(View.VISIBLE);
                h.icon.setVisibility(View.GONE);
                shownThumb = true;
            } else {
                final ImageView thumbView = h.thumb;
                final ImageView iconView = h.icon;
                final TextView badgeView = h.badge;
                thumbs.load(item.path, new ThumbCache.Callback() {
                    @Override public void onReady(String path, Bitmap bmp) {
                        if (path.equals(thumbView.getTag())) {
                            thumbView.setImageBitmap(bmp);
                            thumbView.setVisibility(View.VISIBLE);
                            iconView.setVisibility(View.GONE);
                            badgeView.setVisibility(View.GONE);
                        }
                    }
                });
            }
        }

        // extension badge (files only)
        if (!item.dir && item.ext.length() > 0 && item.ext.length() <= 4) {
            h.badge.setVisibility(shownThumb ? View.GONE : View.VISIBLE);
            h.badge.setText(item.ext.toUpperCase(java.util.Locale.US));
            h.badge.setTextColor(col[2]);
            h.badge.setBackgroundColor(Color.TRANSPARENT);
        } else if (!item.dir && item.ext.length() > 4) {
            h.badge.setVisibility(View.GONE);
        } else {
            h.badge.setVisibility(View.GONE);
        }

        convertView.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { if (listener != null) listener.onOpen(item); }
        });
        convertView.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) {
                if (listener != null) listener.onActions(item);
                return true;
            }
        });
        if (h.overflow != null) {
            h.overflow.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { if (listener != null) listener.onMenu(item); }
            });
            if (sel) {
                h.overflow.setImageResource(R.drawable.ic_check);
                h.overflow.setColorFilter(Color.parseColor("#E8ECF1"));
            } else {
                h.overflow.setImageResource(R.drawable.ic_dots);
                h.overflow.setColorFilter(0xFF8B96A5);
            }
        }
        return convertView;
    }

    private static float dp(View v, int d) {
        return d * v.getContext().getResources().getDisplayMetrics().density;
    }
}
