package cn.ihoop.lighttv;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.TextUtils;
import android.text.format.DateFormat;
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

import java.util.Date;
import java.util.List;

final class ChannelMenu extends LinearLayout {
    interface Selection {
        void play(Playlist.Channel channel);
    }

    private static final int SECONDARY = 0xFFCBD7E4;
    private static final int LIVE = 0xFFA7EFDF;

    private final ListView channels;
    private final ChannelRows channelRows;
    private final RequestManager logos;
    private final TextView scheduleTitle;
    private final TextView scheduleSubtitle;
    private final TextView channelHeading;
    private final TextView guideState;
    private final LinearLayout clockRow;
    private final java.text.DateFormat clock;
    private final Runnable tick = this::refreshClock;
    private static final long HALF_HOUR = 30 * 60 * 1000L;
    private static final int SLOT_COUNT = 4;
    private final int channelWidth;
    private final java.text.DateFormat date;

    private Epg epg = Epg.EMPTY;
    private int guideStatus;
    private String guideSample = "";
    private long guideAnchor;
    private int slotOffset;
    private long windowStart;
    private Playlist.Channel playing;
    private Playlist.Channel highlighted;
    private long now;

    ChannelMenu(Context context, Selection selection) {
        super(context);
        logos = Glide.with(context);
        clock = DateFormat.getTimeFormat(context);
        date = DateFormat.getMediumDateFormat(context);
        int widthDp = Math.round(getResources().getDisplayMetrics().widthPixels
                / getResources().getDisplayMetrics().density);
        channelWidth = Math.max(165, Math.min(256, widthDp / 4));
        setOrientation(VERTICAL);
        setPadding(dp(22), dp(16), dp(22), dp(10));
        setBackgroundColor(0xF209131F);
        setClickable(true);

        LinearLayout header = new LinearLayout(context);
        header.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout titles = new LinearLayout(context);
        titles.setOrientation(VERTICAL);
        titles.setGravity(Gravity.CENTER_VERTICAL);
        titles.setPadding(dp(16), 0, dp(12), 0);
        scheduleTitle = text(context.getString(R.string.guide_title), 22, Color.WHITE);
        scheduleTitle.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        titles.addView(scheduleTitle);
        scheduleSubtitle = text("", 15, SECONDARY);
        titles.addView(scheduleSubtitle);
        header.addView(titles, new LayoutParams(0, LayoutParams.MATCH_PARENT, 1f));
        addView(header, new LayoutParams(LayoutParams.MATCH_PARENT, dp(64)));

        LinearLayout ruler = new LinearLayout(context);
        ruler.setBackgroundColor(0xFF18293C);
        channelHeading = text("", 16, SECONDARY);
        channelHeading.setPadding(dp(12), 0, 0, 0);
        ruler.addView(channelHeading, new LayoutParams(dp(channelWidth), LayoutParams.MATCH_PARENT));
        clockRow = new LinearLayout(context);
        ruler.addView(clockRow, new LayoutParams(0, LayoutParams.MATCH_PARENT, 1f));
        for (int index = 0; index < SLOT_COUNT; index++) {
            TextView time = text("", 16, SECONDARY);
            time.setPadding(dp(10), 0, 0, 0);
            clockRow.addView(time, new LayoutParams(0, LayoutParams.MATCH_PARENT, 1f));
        }
        addView(ruler, new LayoutParams(LayoutParams.MATCH_PARENT, dp(36)));

        channelRows = new ChannelRows();
        channels = list(channelRows);
        addView(channels, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));
        guideState = text("", 14, SECONDARY);
        addView(guideState, new LayoutParams(LayoutParams.MATCH_PARENT, dp(28)));
        TextView hints = text(context.getString(R.string.guide_keys), 13, SECONDARY);
        addView(hints, new LayoutParams(LayoutParams.MATCH_PARENT, dp(22)));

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
        channelRows.setNotifyOnChange(false);
        channelRows.clear();
        channelRows.addAll(playlist);
        channelRows.notifyDataSetChanged();
    }

    void setEpg(Epg epg, long anchor, int status) {
        this.epg = epg;
        if (guideAnchor != anchor) slotOffset = 0;
        guideAnchor = anchor;
        guideStatus = status;
        guideSample = "";
        if (getVisibility() == VISIBLE) updateWindow();
    }

    void setGuideStatus(int status, String sample) {
        guideStatus = status;
        guideSample = sample;
        updateDetail();
    }

    void open(Playlist.Channel current) {
        playing = current;
        now = System.currentTimeMillis();
        slotOffset = 0;
        setVisibility(VISIBLE);
        int index = Math.max(0, channelRows.getPosition(current));
        channels.requestFocus();
        if (channelRows.getCount() > 0) channels.setSelection(index);
        showSchedule(current);
        removeCallbacks(tick);
        refreshClock();
    }

    void close() {
        removeCallbacks(tick);
        setVisibility(GONE);
    }

    private void refreshClock() {
        now = System.currentTimeMillis();
        updateWindow();
        postDelayed(tick, 30000);
    }

    private void updateWindow() {
        long reference = guideAnchor == 0 ? now : guideAnchor;
        windowStart = reference - reference % HALF_HOUR + slotOffset * HALF_HOUR;
        channelHeading.setText(date.format(new Date(windowStart)));
        for (int index = 0; index < SLOT_COUNT; index++) {
            TextView time = (TextView) clockRow.getChildAt(index);
            time.setText(clock.format(new Date(windowStart + index * HALF_HOUR)));
        }
        channelRows.notifyDataSetChanged();
        updateDetail();
    }

    void moveHorizontal(boolean right) {
        int earliestSlot = guideAnchor == 0 ? 0 : -48;
        slotOffset = Math.max(earliestSlot, Math.min(68, slotOffset + (right ? 1 : -1)));
        updateWindow();
    }

    private void showSchedule(Playlist.Channel channel) {
        highlighted = channel;
        updateDetail();
    }

    private void updateDetail() {
        Epg.Programme selected = null;
        if (highlighted != null) {
            long target = slotOffset == 0 && guideAnchor == 0 ? now : windowStart;
            for (Epg.Programme entry : epg.forChannel(highlighted)) {
                if (entry.end > target && entry.start < windowStart + SLOT_COUNT * HALF_HOUR) {
                    selected = entry;
                    break;
                }
            }
        }
        scheduleTitle.setText(selected != null ? selected.title : highlighted == null
                ? getContext().getString(R.string.guide_title) : highlighted.name);
        scheduleSubtitle.setVisibility(selected == null ? GONE : VISIBLE);
        if (selected != null) {
            scheduleSubtitle.setText(getContext().getString(R.string.programme_details,
                    highlighted.name, clock.format(new Date(selected.start)),
                    clock.format(new Date(selected.end))));
        }
        if (!guideSample.isEmpty() && guideStatus == R.string.guide_no_match) {
            guideState.setText(getContext().getString(R.string.guide_no_match_sample, guideSample));
        } else if (guideStatus != 0) {
            guideState.setText(guideStatus);
        }
        guideState.setVisibility(guideStatus == 0 ? GONE : VISIBLE);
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
            row.label.setText(channel.name);
            row.label.setTextColor(channel == playing ? LIVE : Color.WHITE);
            row.blockCount = 0;
            long end = windowStart + SLOT_COUNT * HALF_HOUR;
            long cursor = windowStart;
            for (Epg.Programme programme : epg.forChannel(channel)) {
                if (programme.end <= cursor) continue;
                if (programme.start >= end) break;
                long start = Math.max(cursor, programme.start);
                if (start > cursor) row.addBlock("", start - cursor, false);
                cursor = Math.min(end, programme.end);
                row.addBlock(programme.title, cursor - start, programme.isOnAir(now));
            }
            if (cursor < end) row.addBlock("", end - cursor, false);
            for (int index = row.blockCount; index < row.programmes.getChildCount(); index++) {
                row.programmes.getChildAt(index).setVisibility(GONE);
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
        final LinearLayout programmes;
        int blockCount;

        ChannelRow() {
            super(ChannelMenu.this.getContext());
            setGravity(Gravity.CENTER_VERTICAL);
            setLayoutParams(new ListView.LayoutParams(LayoutParams.MATCH_PARENT, dp(56)));
            LinearLayout identity = new LinearLayout(getContext());
            identity.setGravity(Gravity.CENTER_VERTICAL);
            identity.setPadding(dp(8), 0, dp(8), 0);
            addView(identity, new LayoutParams(dp(channelWidth), LayoutParams.MATCH_PARENT));
            logo = new ImageView(getContext());
            logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
            logo.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            identity.addView(logo, new LayoutParams(dp(54), dp(36)));
            label = text("", 18, Color.WHITE);
            label.setPadding(dp(10), 0, 0, 0);
            identity.addView(label, new LayoutParams(0, LayoutParams.MATCH_PARENT, 1f));
            programmes = new LinearLayout(getContext());
            addView(programmes, new LayoutParams(0, LayoutParams.MATCH_PARENT, 1f));
        }

        void addBlock(String title, long duration, boolean live) {
            if (duration <= 0) return;
            TextView cell = (TextView) programmes.getChildAt(blockCount++);
            if (cell == null) {
                cell = text("", 16, SECONDARY);
                StateListDrawable panels = new StateListDrawable();
                panels.addState(new int[]{android.R.attr.state_activated}, programmePanel(0xA042726D));
                panels.addState(new int[0], programmePanel(0x4C30445A));
                cell.setBackground(panels);
                cell.setPadding(dp(10), 0, dp(4), 0);
                programmes.addView(cell, new LayoutParams(0, LayoutParams.MATCH_PARENT));
            }
            cell.setVisibility(VISIBLE);
            cell.setText(title);
            cell.setTextColor(live ? LIVE : SECONDARY);
            cell.setActivated(live);
            LayoutParams params = (LayoutParams) cell.getLayoutParams();
            if (params.weight != (float) duration) {
                params.weight = (float) duration;
                cell.setLayoutParams(params);
            }
        }

        private InsetDrawable programmePanel(int color) {
            GradientDrawable panel = new GradientDrawable();
            panel.setCornerRadius(dp(5));
            panel.setColor(color);
            return new InsetDrawable(panel, 0, dp(3), dp(3), dp(3));
        }
    }
}
