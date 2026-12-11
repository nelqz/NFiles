package com.n.files;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** Simple two-line list used by Library / Search / Analyzer screens. */
public class RowListAdapter extends BaseAdapter {

    public static class Entry {
        public String title;
        public String sub;
        public FileItem item;     // may be null (header / custom rows use tag)
        public Object tag;
        public Drawable icon;     // if set, used instead of the category glyph
        public boolean header;

        public Entry(String title, String sub, FileItem item) {
            this.title = title; this.sub = sub; this.item = item;
        }
        public static Entry header(String title) {
            Entry e = new Entry(title, "", null);
            e.header = true;
            return e;
        }
    }

    private static final int[][] COLORS = {
        {0xFF2B2B2B, 0xFFF2F2F2}, {0xFF1B2531, 0xFF7FA8D9}, {0xFF2A2030, 0xFFB79BD9},
        {0xFF2E1E26, 0xFFE08AA9}, {0xFF301D1D, 0xFFE07A63}, {0xFF1E2A36, 0xFF8FB4D9},
        {0xFF2B2118, 0xFFD9A05A}, {0xFF1A1A1A, 0xFFCFCFCF}, {0xFF1E2A30, 0xFF63B3C9},
        {0xFF212121, 0xFF9E9E9E},
    };

    private final LayoutInflater inflater;
    private List<Entry> entries = new ArrayList<Entry>();

    public RowListAdapter(Context ctx) {
        inflater = LayoutInflater.from(ctx);
    }

    public void setEntries(List<Entry> list) {
        entries = list == null ? new ArrayList<Entry>() : list;
        notifyDataSetChanged();
    }

    public Entry getEntry(int pos) { return entries.get(pos); }

    @Override public int getCount() { return entries.size(); }
    @Override public Entry getItem(int pos) { return entries.get(pos); }
    @Override public long getItemId(int pos) { return pos; }
    @Override public boolean isEnabled(int pos) { return !entries.get(pos).header; }

    private static class Holder {
        View tile;
        ImageView icon;
        TextView name;
        TextView meta;
    }

    @Override public View getView(int pos, View convertView, ViewGroup parent) {
        Entry e = entries.get(pos);
        Holder h;
        if (convertView == null) {
            convertView = inflater.inflate(R.layout.lib_row, parent, false);
            h = new Holder();
            h.tile = convertView.findViewById(R.id.libTile);
            h.icon = (ImageView) convertView.findViewById(R.id.libIcon);
            h.name = (TextView) convertView.findViewById(R.id.libName);
            h.meta = (TextView) convertView.findViewById(R.id.libMeta);
            convertView.setTag(h);
        } else {
            h = (Holder) convertView.getTag();
        }
        float density = parent.getResources().getDisplayMetrics().density;
        if (e.header) {
            h.tile.setVisibility(View.GONE);
            h.name.setText(e.title);
            h.name.setTextColor(Color.parseColor("#E8ECF1"));
            h.name.setTextSize(13);
            h.name.setTypeface(h.name.getTypeface(), android.graphics.Typeface.BOLD);
            h.meta.setText("");
            h.meta.setVisibility(View.GONE);
            return convertView;
        }
        h.tile.setVisibility(View.VISIBLE);
        h.meta.setVisibility(View.VISIBLE);
        h.name.setTextSize(15);
        h.name.setTypeface(h.name.getTypeface(), android.graphics.Typeface.NORMAL);
        h.name.setTextColor(Color.parseColor("#E8ECF1"));
        h.name.setText(e.title);
        h.meta.setText(e.sub == null ? "" : e.sub);

        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(0);
        h.tile.setBackgroundDrawable(bg);
        h.icon.setScaleType(android.widget.ImageView.ScaleType.CENTER_INSIDE);
        if (e.icon != null) {
            bg.setColor(0xFF212121);
            h.icon.setImageDrawable(e.icon);
            h.icon.clearColorFilter();
        } else {
            int cat = e.item != null ? FileOps.category(e.item.ext, e.item.dir) : 0;
            int[] col = COLORS[cat];
            bg.setColor(col[0]);
            h.icon.setImageResource(FileAdapter.iconForCategory(cat));
            h.icon.setColorFilter(col[1]);
        }
        return convertView;
    }
}
