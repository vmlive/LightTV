package cn.ihoop.lighttv;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import com.bumptech.glide.Glide;
import com.bumptech.glide.RequestManager;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class ChannelMenu extends LinearLayout {
    interface Selection {
        void play(Playlist.Channel channel);
    }

    private final Map<String, List<Playlist.Channel>> grouped = new LinkedHashMap<>();
    private final List<String> groupNames = new ArrayList<>();
    private final ListView groups;
    private final ListView channels;
    private final Rows groupRows;
    private final ChannelRows channelRows;
    private final RequestManager logos;
    private final TextView groupTitle;
    private String shownGroup;
    private Playlist.Channel playing;

    ChannelMenu(Context context, Selection selection) {
        super(context);
        logos = Glide.with(context);
        setOrientation(VERTICAL);
        setPadding(dp(24), dp(22), dp(24), dp(14));
        setBackgroundColor(0xF5101923);
        setClickable(true);

        TextView heading = text(context.getString(R.string.channel_menu), 25, Color.WHITE);
        addView(heading, new LayoutParams(LayoutParams.MATCH_PARENT, dp(42)));

        LinearLayout columns = new LinearLayout(context);
        addView(columns, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));
        groupRows = new Rows();
        channelRows = new ChannelRows();
        groups = list(groupRows);
        channels = list(channelRows);
        groupTitle = text("", 15, 0xFFACC0D1);
        LinearLayout categories = column(text(context.getString(R.string.categories), 15, 0xFFACC0D1), groups);
        LinearLayout stations = column(groupTitle, channels);
        LayoutParams categoriesParams = new LayoutParams(0, LayoutParams.MATCH_PARENT, 2f);
        categoriesParams.setMarginEnd(dp(12));
        columns.addView(categories, categoriesParams);
        columns.addView(stations, new LayoutParams(0, LayoutParams.MATCH_PARENT, 3f));

        TextView hint = text(context.getString(R.string.menu_hint), 13, 0xFFACC0D1);
        addView(hint, new LayoutParams(LayoutParams.MATCH_PARENT, dp(32)));

        groups.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view,
                                       int position, long id) {
                showGroup(groupNames.get(position));
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {}
        });
        groups.setOnItemClickListener((parent, view, position, id) -> {
            showGroup(groupNames.get(position));
            focusChannels();
        });
        channels.setOnItemClickListener((parent, view, position, id) ->
                selection.play(channelRows.getItem(position)));
    }

    void setChannels(List<Playlist.Channel> playlist) {
        grouped.clear();
        for (Playlist.Channel channel : playlist) {
            List<Playlist.Channel> group = grouped.get(channel.group);
            if (group == null) {
                group = new ArrayList<>();
                grouped.put(channel.group, group);
            }
            group.add(channel);
        }
        groupNames.clear();
        groupNames.addAll(grouped.keySet());
        groupRows.clear();
        groupRows.addAll(groupNames);
        shownGroup = null;
    }

    void open(Playlist.Channel current) {
        playing = current;
        shownGroup = null;
        showGroup(current.group);
        setVisibility(VISIBLE);
        focusChannels();
        groups.setSelection(groupNames.indexOf(shownGroup));
    }

    void focusGroups() {
        groups.requestFocus();
        groups.setSelection(groupNames.indexOf(shownGroup));
    }

    void focusChannels() {
        if (channels.hasFocus()) return;
        channels.requestFocus();
        int current = grouped.get(shownGroup).indexOf(playing);
        channels.setSelection(Math.max(0, current));
    }

    private void showGroup(String name) {
        if (name.equals(shownGroup)) return;
        shownGroup = name;
        groupTitle.setText(name);
        channelRows.clear();
        channelRows.addAll(grouped.get(name));
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private LinearLayout column(TextView heading, ListView list) {
        LinearLayout column = new LinearLayout(getContext());
        column.setOrientation(VERTICAL);
        column.addView(heading, new LayoutParams(LayoutParams.MATCH_PARENT, dp(30)));
        column.addView(list, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));
        return column;
    }

    private ListView list(ArrayAdapter<?> rows) {
        ListView list = new ListView(getContext());
        list.setAdapter(rows);
        list.setDivider(null);
        list.setVerticalScrollBarEnabled(false);
        GradientDrawable focus = new GradientDrawable();
        focus.setColor(0xFF234944);
        focus.setStroke(dp(2), 0xFF70E2CF);
        focus.setCornerRadius(dp(7));
        list.setSelector(focus);
        return list;
    }

    private TextView text(CharSequence label, int size, int color) {
        TextView view = new TextView(getContext());
        view.setText(label);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setGravity(Gravity.CENTER_VERTICAL);
        view.setSingleLine();
        view.setEllipsize(TextUtils.TruncateAt.END);
        return view;
    }

    private final class Rows extends ArrayAdapter<String> {
        Rows() {
            super(ChannelMenu.this.getContext(), android.R.layout.simple_list_item_1);
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            TextView row = (TextView) convertView;
            if (row == null) {
                row = text("", 17, Color.WHITE);
                row.setLayoutParams(new ListView.LayoutParams(LayoutParams.MATCH_PARENT, dp(40)));
                row.setPadding(dp(10), 0, dp(10), 0);
            }
            row.setText(getItem(position));
            return row;
        }
    }

    private final class ChannelRows extends ArrayAdapter<Playlist.Channel> {
        ChannelRows() {
            super(ChannelMenu.this.getContext(), android.R.layout.simple_list_item_1);
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            ChannelRow row = convertView == null ? new ChannelRow() : (ChannelRow) convertView;
            Playlist.Channel channel = getItem(position);
            row.label.setText(channel == playing ? "▶  " + channel.name : channel.name);
            logos.asBitmap()
                    .load(channel.logo == null ? null : channel.logo.toASCIIString())
                    .placeholder(R.drawable.channel_placeholder)
                    .fallback(R.drawable.channel_placeholder)
                    .error(R.drawable.channel_placeholder)
                    .fitCenter()
                    .into(row.logo);
            return row;
        }
    }

    private final class ChannelRow extends LinearLayout {
        final ImageView logo;
        final TextView label;

        ChannelRow() {
            super(ChannelMenu.this.getContext());
            setGravity(Gravity.CENTER_VERTICAL);
            setLayoutParams(new ListView.LayoutParams(LayoutParams.MATCH_PARENT, dp(44)));
            setPadding(dp(8), 0, dp(8), 0);

            logo = new ImageView(getContext());
            logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
            logo.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            LayoutParams logoParams = new LayoutParams(dp(50), dp(28));
            logoParams.setMarginEnd(dp(10));
            addView(logo, logoParams);

            label = text("", 17, Color.WHITE);
            addView(label, new LayoutParams(0, LayoutParams.MATCH_PARENT, 1f));
        }
    }
}
