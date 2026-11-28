package cn.ihoop.lighttv;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;

import com.bumptech.glide.Glide;
import com.bumptech.glide.RequestManager;

import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class ChannelMenu extends LinearLayout {
    interface Selection {
        void play(Playlist.Channel channel);
    }

    private static final int SECONDARY = 0xFFC3CFDB;
    private static final int LIVE = 0xFF78E2CD;

    private final Map<String, List<Playlist.Channel>> grouped = new LinkedHashMap<>();
    private final ListView channels;
    private final ListView schedule;
    private final ChannelRows channelRows;
    private final ProgrammeRows programmeRows;
    private final RequestManager logos;
    private final Button groups;
    private final Button pairing;
    private final TextView scheduleTitle;
    private final TextView scheduleEmpty;
    private final java.text.DateFormat clock;
    private final Runnable tick = this::refreshClock;
    private Epg epg = Epg.EMPTY;
    private String shownGroup;
    private Playlist.Channel playing;
    private Playlist.Channel highlighted;
    private long now;

    ChannelMenu(Context context, Selection selection, Runnable openPairing) {
        super(context);
        logos = Glide.with(context);
        clock = DateFormat.getTimeFormat(context);
        setBackgroundColor(0x20101923);
        setClickable(true);

        LinearLayout channelPane = pane(0xF014202C, 43);
        groups = new Button(context);
        groups.setAllCaps(false);
        groups.setOnClickListener(view -> chooseGroup());
        channelPane.addView(groups, new LayoutParams(LayoutParams.MATCH_PARENT, dp(50)));
        channelRows = new ChannelRows();
        channels = list(channelRows);
        channelPane.addView(channels, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout schedulePane = pane(0xDD101923, 57);
        LinearLayout header = new LinearLayout(context);
        header.setGravity(Gravity.CENTER_VERTICAL);
        scheduleTitle = text(context.getString(R.string.guide_title), 20, Color.WHITE);
        header.addView(scheduleTitle, new LayoutParams(0, LayoutParams.MATCH_PARENT, 1f));
        pairing = new Button(context);
        pairing.setText(R.string.pair_action);
        pairing.setAllCaps(false);
        pairing.setOnClickListener(view -> openPairing.run());
        header.addView(pairing, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT));
        schedulePane.addView(header, new LayoutParams(LayoutParams.MATCH_PARENT, dp(50)));
        scheduleEmpty = text("", 16, SECONDARY);
        schedulePane.addView(scheduleEmpty, new LayoutParams(LayoutParams.MATCH_PARENT, dp(46)));
        programmeRows = new ProgrammeRows();
        schedule = list(programmeRows);
        schedulePane.addView(schedule, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));

        channels.setRecyclerListener(view -> logos.clear(((ChannelRow) view).logo));
        channels.setOnItemClickListener((parent, view, position, id) -> {
            Playlist.Channel channel = channelRows.getItem(position);
            if (channel != null) selection.play(channel);
        });
        channels.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                Playlist.Channel channel = channelRows.getItem(position);
                if (channel != null && channel != highlighted) showSchedule(channel);
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {}
        });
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
    }

    void setEpg(Epg epg) {
        this.epg = epg;
        if (getVisibility() == VISIBLE) {
            channelRows.notifyDataSetChanged();
            showSchedule(highlighted);
        }
    }

    void open(Playlist.Channel current) {
        playing = current;
        now = System.currentTimeMillis();
        setVisibility(VISIBLE);
        if (current != null) {
            showGroup(current.group, current);
        } else {
            shownGroup = null;
            groups.setText(R.string.no_channels);
            groups.setEnabled(false);
            channelRows.clear();
            showSchedule(null);
            pairing.requestFocus();
        }
        removeCallbacks(tick);
        postDelayed(tick, 30000);
    }

    void close() {
        removeCallbacks(tick);
        setVisibility(GONE);
    }

    private void refreshClock() {
        now = System.currentTimeMillis();
        channelRows.notifyDataSetChanged();
        programmeRows.notifyDataSetChanged();
        postDelayed(tick, 30000);
    }

    void moveHorizontal(boolean right) {
        if (right) {
            if (groups.hasFocus()) channels.requestFocus();
            else if (channels.hasFocus() && programmeRows.getCount() > 0) schedule.requestFocus();
            else pairing.requestFocus();
        } else {
            if (pairing.hasFocus() && programmeRows.getCount() > 0) schedule.requestFocus();
            else if (schedule.hasFocus() || pairing.hasFocus()) {
                if (channelRows.getCount() > 0) channels.requestFocus();
            } else if (groups.isEnabled()) groups.requestFocus();
        }
    }

    private void chooseGroup() {
        String[] names = grouped.keySet().toArray(new String[0]);
        int current = new ArrayList<>(grouped.keySet()).indexOf(shownGroup);
        new AlertDialog.Builder(getContext()).setTitle(R.string.categories)
                .setSingleChoiceItems(names, current, (dialog, index) -> {
                    dialog.dismiss();
                    showGroup(names[index], playing);
                }).show();
    }

    private void showGroup(String name, Playlist.Channel current) {
        shownGroup = name;
        groups.setEnabled(true);
        groups.setText(getContext().getString(R.string.group_label, name));
        List<Playlist.Channel> entries = grouped.get(name);
        channelRows.setNotifyOnChange(false);
        channelRows.clear();
        channelRows.addAll(entries);
        channelRows.notifyDataSetChanged();
        int index = Math.max(0, entries.indexOf(current));
        channels.requestFocus();
        channels.setSelection(index);
        showSchedule(entries.get(index));
    }

    private void showSchedule(Playlist.Channel channel) {
        highlighted = channel;
        scheduleTitle.setText(channel == null
                ? getContext().getString(R.string.guide_title)
                : getContext().getString(R.string.guide_channel, channel.name));
        List<Epg.Programme> entries = channel == null
                ? java.util.Collections.emptyList() : epg.forChannel(channel);
        programmeRows.setNotifyOnChange(false);
        programmeRows.clear();
        programmeRows.addAll(entries);
        programmeRows.notifyDataSetChanged();
        scheduleEmpty.setText(R.string.no_guide);
        scheduleEmpty.setVisibility(entries.isEmpty() ? VISIBLE : GONE);
        if (entries.isEmpty() && schedule.hasFocus()) pairing.requestFocus();
        int position = 0;
        while (position < entries.size() && entries.get(position).end <= now) position++;
        schedule.setSelection(Math.min(position, Math.max(0, entries.size() - 1)));
    }

    private LinearLayout pane(int color, int weight) {
        LinearLayout pane = new LinearLayout(getContext());
        pane.setOrientation(VERTICAL);
        pane.setPadding(dp(14), dp(16), dp(14), dp(12));
        pane.setBackgroundColor(color);
        addView(pane, new LayoutParams(0, LayoutParams.MATCH_PARENT, weight));
        return pane;
    }

    private ListView list(ArrayAdapter<?> rows) {
        ListView list = new ListView(getContext());
        list.setAdapter(rows);
        list.setDivider(null);
        GradientDrawable focus = new GradientDrawable();
        focus.setColor(0xFF234944);
        focus.setStroke(dp(2), LIVE);
        focus.setCornerRadius(dp(9));
        list.setSelector(focus);
        return list;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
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

    private final class ChannelRows extends ArrayAdapter<Playlist.Channel> {
        ChannelRows() {
            super(ChannelMenu.this.getContext(), android.R.layout.simple_list_item_1);
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            ChannelRow row = convertView == null ? new ChannelRow() : (ChannelRow) convertView;
            Playlist.Channel channel = getItem(position);
            row.label.setText(channel == playing ? "▶ " + channel.name : channel.name);
            Epg.Programme active = null;
            for (Epg.Programme programme : epg.forChannel(channel)) {
                if (programme.isOnAir(now)) {
                    active = programme;
                    break;
                }
            }
            row.programme.setVisibility(active == null ? GONE : VISIBLE);
            row.progress.setVisibility(active == null ? GONE : VISIBLE);
            if (active != null) {
                row.programme.setText(active.title);
                row.progress.setProgress((int) ((now - active.start) * 100 / (active.end - active.start)));
            }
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
        final TextView programme;
        final ProgressBar progress;

        ChannelRow() {
            super(ChannelMenu.this.getContext());
            setGravity(Gravity.CENTER_VERTICAL);
            setLayoutParams(new ListView.LayoutParams(LayoutParams.MATCH_PARENT, dp(62)));
            setPadding(dp(8), 0, dp(12), 0);
            logo = new ImageView(getContext());
            logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
            logo.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            LayoutParams logoParams = new LayoutParams(dp(46), dp(32));
            logoParams.setMarginEnd(dp(10));
            addView(logo, logoParams);

            LinearLayout details = new LinearLayout(getContext());
            details.setOrientation(VERTICAL);
            addView(details, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
            label = text("", 17, Color.WHITE);
            details.addView(label);
            programme = text("", 13, LIVE);
            details.addView(programme);
            progress = new ProgressBar(getContext(), null, android.R.attr.progressBarStyleHorizontal);
            progress.setProgressTintList(android.content.res.ColorStateList.valueOf(LIVE));
            progress.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            details.addView(progress, new LayoutParams(LayoutParams.MATCH_PARENT, dp(4)));
        }
    }

    private final class ProgrammeRows extends ArrayAdapter<Epg.Programme> {
        ProgrammeRows() {
            super(ChannelMenu.this.getContext(), android.R.layout.simple_list_item_1);
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            TextView row = (TextView) convertView;
            if (row == null) {
                row = text("", 16, Color.WHITE);
                row.setPadding(dp(10), 0, dp(10), 0);
                row.setLayoutParams(new ListView.LayoutParams(LayoutParams.MATCH_PARENT, dp(42)));
            }
            Epg.Programme programme = getItem(position);
            row.setText(clock.format(new Date(programme.start)) + "   " + programme.title);
            row.setTextColor(programme.isOnAir(now) ? LIVE : SECONDARY);
            return row;
        }
    }
}
