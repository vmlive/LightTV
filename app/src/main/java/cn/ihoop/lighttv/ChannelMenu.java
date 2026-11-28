package cn.ihoop.lighttv;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;

import com.bumptech.glide.Glide;
import com.bumptech.glide.RequestManager;

import java.util.Collections;
import java.util.Date;
import java.util.List;

final class ChannelMenu extends LinearLayout {
    interface Selection {
        void play(Playlist.Channel channel);
    }

    private static final int PRIMARY = 0xFFF7FAFF;
    private static final int SECONDARY = 0xFFDBE9FF;
    private static final int LIVE = 0xFFB8DCFF;

    private final java.text.DateFormat clock;
    private final java.text.DateFormat date;
    private final RequestManager logos;
    private final ListView channels;
    private final ListView schedule;
    private final ChannelRows channelRows;
    private final ProgrammeRows programmeRows;
    private final TextView programmeTitle;
    private final TextView programmeSubtitle;
    private final TextView notice;
    private final Runnable tick = this::refreshClock;

    private Epg epg = Epg.EMPTY;
    private long guideAnchor;
    private long now;
    private int guideStatus;
    private String guideSample = "";
    private Playlist.Channel playing;
    private Playlist.Channel highlighted;

    ChannelMenu(Context context, Selection selection) {
        super(context);
        clock = DateFormat.getTimeFormat(context);
        date = DateFormat.getMediumDateFormat(context);
        logos = Glide.with(context);
        setPadding(dp(18), dp(15), dp(18), dp(15));
        setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0x49081A35, 0x240D264B, 0x000D264B}));
        setClickable(true);

        LinearLayout channelPane = pane(0x8E122D55);
        TextView channelTitle = text(context.getString(R.string.channel_list_title), 20, PRIMARY);
        channelTitle.setTypeface(null, Typeface.BOLD);
        channelTitle.setPadding(dp(12), 0, 0, 0);
        channelPane.addView(channelTitle, new LayoutParams(LayoutParams.MATCH_PARENT, dp(46)));
        channelRows = new ChannelRows();
        channels = list(channelRows);
        channelPane.addView(channels, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout epgPane = pane(0x780D2345);
        programmeTitle = text(context.getString(R.string.guide_title), 22, PRIMARY);
        programmeTitle.setTypeface(null, Typeface.BOLD);
        programmeTitle.setPadding(dp(10), 0, dp(8), 0);
        epgPane.addView(programmeTitle, new LayoutParams(LayoutParams.MATCH_PARENT, dp(33)));
        programmeSubtitle = text("", 15, SECONDARY);
        programmeSubtitle.setPadding(dp(10), 0, dp(8), 0);
        epgPane.addView(programmeSubtitle, new LayoutParams(LayoutParams.MATCH_PARENT, dp(26)));
        notice = text("", 14, SECONDARY);
        notice.setSingleLine(false);
        notice.setMaxLines(2);
        notice.setPadding(dp(10), dp(5), dp(8), dp(5));
        epgPane.addView(notice, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        programmeRows = new ProgrammeRows();
        schedule = list(programmeRows);
        epgPane.addView(schedule, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));
        if (getResources().getDisplayMetrics().widthPixels
                / getResources().getDisplayMetrics().density >= 760) {
            addView(new View(context), new LayoutParams(0, LayoutParams.MATCH_PARENT, 22f));
        }

        channels.setRecyclerListener(view -> logos.clear(((ChannelRow) view).logo));
        channels.setOnItemClickListener((parent, view, position, id) -> selection.play(channelRows.getItem(position)));
        channels.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View row, int position, long id) {
                Playlist.Channel channel = channelRows.getItem(position);
                if (channel != highlighted) populateSchedule(channel);
            }
            @Override
            public void onNothingSelected(AdapterView<?> parent) {}
        });
        schedule.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View row, int position, long id) {
                updateSubtitle(programmeRows.getItem(position));
            }
            @Override
            public void onNothingSelected(AdapterView<?> parent) {}
        });
        schedule.setOnItemClickListener((parent, row, position, id) -> {
            if (highlighted != null) selection.play(highlighted);
        });
    }

    void setChannels(List<Playlist.Channel> playlist) {
        channelRows.setNotifyOnChange(false);
        channelRows.clear();
        channelRows.addAll(playlist);
        channelRows.notifyDataSetChanged();
    }

    void replaceChannels(List<Playlist.Channel> playlist, Playlist.Channel current) {
        String focused = highlighted == null ? null : highlighted.key;
        playing = current;
        setChannels(playlist);
        if (getVisibility() != VISIBLE || playlist.isEmpty()) return;
        int selected = Math.max(0, playlist.indexOf(current));
        for (int index = 0; index < playlist.size(); index++) {
            if (playlist.get(index).key.equals(focused)) {
                selected = index;
                break;
            }
        }
        channels.setSelection(selected);
        populateSchedule(playlist.get(selected));
    }

    void setEpg(Epg guide, long anchor, int status) {
        epg = guide;
        guideAnchor = anchor;
        guideStatus = status;
        guideSample = "";
        if (getVisibility() == VISIBLE) {
            populateSchedule(highlighted);
            channelRows.notifyDataSetChanged();
        }
    }

    void setGuideStatus(int status, String sample) {
        guideStatus = status;
        guideSample = sample;
        updateNotice();
    }

    void open(Playlist.Channel current) {
        playing = current;
        now = System.currentTimeMillis();
        setVisibility(VISIBLE);
        channels.requestFocus();
        if (current != null) {
            int position = Math.max(0, channelRows.getPosition(current));
            int visibleRows = Math.max(1, channels.getHeight() / dp(62));
            channels.setSelectionFromTop(position, dp(62) * (visibleRows / 2));
        }
        populateSchedule(current);
        removeCallbacks(tick);
        postDelayed(tick, 30000);
    }

    void close() {
        removeCallbacks(tick);
        setVisibility(GONE);
    }

    void moveHorizontal(boolean right) {
        if (right && programmeRows.getCount() > 0) schedule.requestFocus();
        else if (!right) channels.requestFocus();
    }

    private void refreshClock() {
        now = System.currentTimeMillis();
        channelRows.notifyDataSetChanged();
        programmeRows.notifyDataSetChanged();
        postDelayed(tick, 30000);
    }

    private void populateSchedule(Playlist.Channel channel) {
        highlighted = channel;
        programmeTitle.setText(channel == null ? getContext().getString(R.string.guide_title) : channel.name);
        List<Epg.Programme> programmes = channel == null ? Collections.emptyList() : epg.forChannel(channel);
        programmeRows.setNotifyOnChange(false);
        programmeRows.clear();
        programmeRows.addAll(programmes);
        programmeRows.notifyDataSetChanged();
        updateNotice();

        long reference = guideAnchor == 0 ? now : guideAnchor;
        int index = 0;
        while (index + 1 < programmes.size() && programmes.get(index).end <= reference) index++;
        schedule.setSelectionFromTop(index, 0);
        updateSubtitle(programmes.isEmpty() ? null : programmes.get(index));
        if (programmes.isEmpty() && schedule.hasFocus()) channels.requestFocus();
    }

    private void updateSubtitle(Epg.Programme programme) {
        if (programme == null) {
            programmeSubtitle.setText(date.format(new Date(guideAnchor == 0 ? now : guideAnchor)));
            return;
        }
        programmeSubtitle.setText(getContext().getString(R.string.schedule_date_range,
                date.format(new Date(programme.start)), clock.format(new Date(programme.start)),
                clock.format(new Date(programme.end))));
    }

    private void updateNotice() {
        boolean empty = programmeRows.getCount() == 0;
        boolean note = guideStatus == R.string.guide_other_date || (guideStatus != 0 && empty);
        notice.setVisibility(note ? VISIBLE : GONE);
        if (!note) return;
        if (guideStatus == R.string.guide_no_match && !guideSample.isEmpty()) {
            notice.setText(getContext().getString(R.string.guide_no_match_sample, guideSample));
        } else {
            notice.setText(guideStatus);
        }
    }

    private LinearLayout pane(int color) {
        LinearLayout pane = new LinearLayout(getContext());
        pane.setOrientation(VERTICAL);
        pane.setPadding(dp(8), dp(8), dp(8), dp(8));
        GradientDrawable panel = new GradientDrawable();
        panel.setColor(color);
        panel.setCornerRadius(dp(14));
        panel.setStroke(dp(1), 0x6483BAF4);
        pane.setBackground(panel);
        LayoutParams params = new LayoutParams(0, LayoutParams.MATCH_PARENT, getChildCount() == 0 ? 34f : 44f);
        params.setMarginEnd(dp(10));
        addView(pane, params);
        return pane;
    }

    private ListView list(ArrayAdapter<?> adapter) {
        ListView list = new ListView(getContext());
        list.setAdapter(adapter);
        list.setDivider(null);
        list.setVerticalScrollBarEnabled(false);
        GradientDrawable selection = new GradientDrawable();
        selection.setColor(0xEB2165AD);
        selection.setStroke(dp(2), PRIMARY);
        selection.setCornerRadius(dp(10));
        ColorDrawable noSelection = new ColorDrawable(Color.TRANSPARENT);
        list.setSelector(noSelection);
        list.setOnFocusChangeListener((view, focused) -> {
            list.setSelector(focused ? selection : noSelection);
            list.invalidate();
        });
        return list;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private TextView text(String label, int size, int color) {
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
        public View getView(int position, View recycled, ViewGroup parent) {
            ChannelRow row = recycled == null ? new ChannelRow() : (ChannelRow) recycled;
            Playlist.Channel channel = getItem(position);
            row.name.setText(channel.name);
            row.name.setTextColor(channel == playing ? LIVE : PRIMARY);
            Epg.Programme current = null;
            for (Epg.Programme programme : epg.forChannel(channel)) {
                if (programme.isOnAir(now)) {
                    current = programme;
                    break;
                }
            }
            row.current.setVisibility(current == null ? GONE : VISIBLE);
            row.progress.setVisibility(current == null ? GONE : VISIBLE);
            if (current != null) {
                row.current.setText(current.title);
                row.progress.setProgress((int) ((now - current.start) * 100 / (current.end - current.start)));
            }
            logos.asBitmap().load(channel.logo == null ? null : channel.logo.toASCIIString())
                    .placeholder(R.drawable.channel_placeholder).fallback(R.drawable.channel_placeholder)
                    .error(R.drawable.channel_placeholder).fitCenter().into(row.logo);
            return row;
        }
    }

    private final class ChannelRow extends LinearLayout {
        final ImageView logo;
        final TextView name;
        final TextView current;
        final ProgressBar progress;

        ChannelRow() {
            super(ChannelMenu.this.getContext());
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(dp(9), 0, dp(11), 0);
            setLayoutParams(new ListView.LayoutParams(LayoutParams.MATCH_PARENT, dp(62)));
            logo = new ImageView(getContext());
            logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
            logo.setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View view, Outline outline) {
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(9));
                }
            });
            logo.setClipToOutline(true);
            logo.setBackgroundColor(0x332F5B8E);
            logo.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(logo, new LayoutParams(dp(48), dp(36)));
            LinearLayout labels = new LinearLayout(getContext());
            labels.setOrientation(VERTICAL);
            labels.setPadding(dp(9), 0, 0, 0);
            addView(labels, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
            name = text("", 17, PRIMARY);
            name.setTypeface(null, Typeface.BOLD);
            labels.addView(name);
            current = text("", 14, SECONDARY);
            labels.addView(current);
            progress = new ProgressBar(getContext(), null, android.R.attr.progressBarStyleHorizontal);
            progress.setProgressTintList(ColorStateList.valueOf(LIVE));
            progress.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            labels.addView(progress, new LayoutParams(LayoutParams.MATCH_PARENT, dp(4)));
        }
    }

    private final class ProgrammeRows extends ArrayAdapter<Epg.Programme> {
        ProgrammeRows() {
            super(ChannelMenu.this.getContext(), android.R.layout.simple_list_item_1);
        }

        @Override
        public View getView(int position, View recycled, ViewGroup parent) {
            TextView row = (TextView) recycled;
            if (row == null) {
                row = text("", 17, SECONDARY);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setLayoutParams(new ListView.LayoutParams(LayoutParams.MATCH_PARENT, dp(40)));
                row.setPadding(dp(10), 0, dp(8), 0);
            }
            Epg.Programme programme = getItem(position);
            row.setText(getContext().getString(R.string.schedule_row,
                    clock.format(new Date(programme.start)), programme.title));
            boolean onAir = programme.isOnAir(now);
            row.setTextColor(onAir ? Color.WHITE : 0xFFBBCFEB);
            row.setTypeface(Typeface.DEFAULT, onAir ? Typeface.BOLD : Typeface.NORMAL);
            return row;
        }
    }
}
