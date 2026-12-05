package com.guga.music;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/** 二级设置：播放（音质五档 / 专辑封面 / 状态栏歌词入口 / 悬浮岛，从主设置页拆出） */
public class PlaybackSettingsActivity extends Activity {

    private TextView btnAlbumCover;
    private TextView btnLyricTrans;
    private TextView btnLyricRoma;
    private TextView btnLyricWords;
    private TextView btnLyricSimWords;
    private TextView btnFloatIsland;
    private TextView btnSbLyricsEntry;
    private TextView btnMetered;
    private TextView btnCacheCap;
    private TextView btnCacheInfo;
    private TextView btnTraffic;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeUtil.apply(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_playback_settings);
        EdgeToEdge.apply(this);
        Haptics.ratchetPage(this);
        GlassTheme.bindActivity(this);
        findViewById(R.id.btnBack).setOnClickListener(v -> finish());

        btnAlbumCover = findViewById(R.id.btnAlbumCover);
        btnLyricTrans = findViewById(R.id.btnLyricTrans);
        btnLyricRoma = findViewById(R.id.btnLyricRoma);
        btnLyricWords = findViewById(R.id.btnLyricWords);
        btnLyricSimWords = findViewById(R.id.btnLyricSimWords);
        refreshAlbumCover();
        refreshLyricTrans();
        refreshLyricRoma();
        refreshLyricWords();
        refreshLyricSimWords();
        findViewById(R.id.rowAlbumCover).setOnClickListener(v -> { Haptics.press(this); Lyrics.setCoverArt(this, !Lyrics.isCoverArt(this)); refreshAlbumCover(); });
        findViewById(R.id.rowLyricTrans).setOnClickListener(v -> { Haptics.press(this); Lyrics.setShowTrans(this, !Lyrics.isShowTrans(this)); refreshLyricTrans(); });
        findViewById(R.id.rowLyricRoma).setOnClickListener(v -> { Haptics.press(this); Lyrics.setShowRoma(this, !Lyrics.isShowRoma(this)); refreshLyricRoma(); });
        findViewById(R.id.rowLyricWords).setOnClickListener(v -> { Haptics.press(this); Lyrics.setShowWords(this, !Lyrics.isShowWords(this)); refreshLyricWords(); });
        findViewById(R.id.rowLyricSimWords).setOnClickListener(v -> { Haptics.press(this); Lyrics.setSimWords(this, !Lyrics.isSimWords(this)); refreshLyricSimWords(); });
        btnFloatIsland = findViewById(R.id.btnFloatIsland);
        refreshFloatIsland();
        findViewById(R.id.rowFloatIsland).setOnClickListener(v -> { Haptics.tick(this); onFloatIslandClicked(); });
        btnSbLyricsEntry = findViewById(R.id.btnSbLyricsEntry);
        refreshSbEntry();
        findViewById(R.id.rowSbLyricsEntry).setOnClickListener(v ->
                startActivity(new Intent(this, SbLyricsSettingsActivity.class)));

        buildQualityRows();

        btnMetered = findViewById(R.id.btnMetered);
        btnCacheCap = findViewById(R.id.btnCacheCap);
        btnCacheInfo = findViewById(R.id.btnCacheInfo);
        btnTraffic = findViewById(R.id.btnTraffic);
        refreshDataRows();
        findViewById(R.id.rowMetered).setOnClickListener(v -> {
            Haptics.press(this);
            android.content.SharedPreferences pf = getSharedPreferences("player", MODE_PRIVATE);
            boolean on = pf.getBoolean("metered_cap_on", true);
            int cap = pf.getInt("metered_cap_tier", 1);
            // 循环：关 -> 开·64K -> 开·132K -> 开·192K -> 关
            if (!on) {
                pf.edit().putBoolean("metered_cap_on", true).putInt("metered_cap_tier", 0).apply();
            } else if (cap < 2) {
                pf.edit().putInt("metered_cap_tier", cap + 1).apply();
            } else {
                pf.edit().putBoolean("metered_cap_on", false).apply();
            }
            refreshDataRows();
        });
        findViewById(R.id.rowCacheCap).setOnClickListener(v -> {
            Haptics.tick(this);
            showCacheCapDialog();
        });
        findViewById(R.id.rowCacheInfo).setOnClickListener(v -> {
            Haptics.tick(this);
            UiDialog.confirm(this, "清空音频缓存？",
                    "已下载的音频缓存都会删掉，之后再听要重新下载（会多用流量）。",
                    "清空", () -> UiDialog.confirm(this, "最后确认一次",
                            "确定要清空全部音频缓存吗？", "确认清空", () -> {
                                StreamCache.clearAll(this);
                                Toast.makeText(this, "音频缓存已清空", Toast.LENGTH_SHORT).show();
                                refreshDataRows();
                            }));
        });
        findViewById(R.id.rowTraffic).setOnClickListener(v -> {
            Haptics.tick(this);
            UiDialog.confirm(this, "流量统计清零？",
                    "本月流量估算会归零，只影响显示的统计数字，不影响播放。",
                    "清零", () -> UiDialog.confirm(this, "最后确认一次",
                            "确定要把流量统计清零吗？", "确认清零", () -> {
                                PlayerService svc = PlayerService.get();
                                if (svc != null) svc.resetTrafficMonth();
                                Toast.makeText(this, "流量统计已清零", Toast.LENGTH_SHORT).show();
                                refreshDataRows();
                            }));
        });
    }

    private String fmtBytes(long b) {
        if (b < 1024 * 1024) return Math.max(1, b / 1024) + " KB";
        return String.format(java.util.Locale.CHINA, "%.1f MB", b / 1048576.0);
    }

    private void refreshDataRows() {
        android.content.SharedPreferences pf = getSharedPreferences("player", MODE_PRIVATE);
        boolean on = pf.getBoolean("metered_cap_on", true);
        int cap = pf.getInt("metered_cap_tier", 1);
        if (btnMetered != null) {
            btnMetered.setText(on
                    ? "流量下自动降档：开（上限 " + PlayerService.QUALITY_NAMES[cap] + "）"
                    : "流量下自动降档：关");
            IconUtil.leading(btnMetered, R.drawable.ic_signal, R.attr.gAccent);
        }
        if (btnCacheCap != null) {
            btnCacheCap.setText("音频缓存上限：" + pf.getInt("cache_cap_mb", 48) + " MB（拖动自定义）");
            IconUtil.leading(btnCacheCap, R.drawable.ic_sliders, R.attr.gAccent);
        }
        if (btnCacheInfo != null) {
            btnCacheInfo.setText("音频缓存：已用 " + fmtBytes(StreamCache.usedBytes(this)));
            IconUtil.leading(btnCacheInfo, R.drawable.ic_disk, R.attr.gAccent);
        }
        if (btnTraffic != null) {
            PlayerService svc = PlayerService.get();
            btnTraffic.setText(svc == null
                    ? "流量估算：播放服务未运行"
                    : "流量估算：本次约 " + fmtBytes(svc.trafficSessionBytes())
                            + " · 本月约 " + fmtBytes(svc.trafficMonthBytes()));
            IconUtil.leading(btnTraffic, R.drawable.ic_chart, R.attr.gAccent);
        }
    }

    // 音频缓存上限：16–256 MB、步进 8 MB 的滑杆自定义（v1.43.3 起替代旧的 16/32/48/96 四档轮换；
    // 上限原为 1024 MB，v1.43.5 按用户意见收紧到 256——轻量化口径，大了看着难受，拖动也更准）
    private static final int CAP_MIN_MB = 16;
    private static final int CAP_MAX_MB = 256;
    private static final int CAP_STEP_MB = 8;
    private static final int CAP_DEFAULT_MB = 48;

    private void applyCacheCap(int mb) {
        getSharedPreferences("player", MODE_PRIVATE).edit().putInt("cache_cap_mb", mb).apply();
        StreamCache.trim(this);
        refreshDataRows();
    }

    private String cacheUsedLine() {
        return "当前已用 " + fmtBytes(StreamCache.usedBytes(this)) + " · 松手即生效，调小立刻删最旧的缓存";
    }

    private void showCacheCapDialog() {
        float dp = getResources().getDisplayMetrics().density;
        int accent = ThemeUtil.color(this, R.attr.gAccent);
        int cur = getSharedPreferences("player", MODE_PRIVATE).getInt("cache_cap_mb", CAP_DEFAULT_MB);
        cur = Math.max(CAP_MIN_MB, Math.min(CAP_MAX_MB, cur));
        cur = CAP_MIN_MB + (cur - CAP_MIN_MB) / CAP_STEP_MB * CAP_STEP_MB;

        GlassLinearLayout root = new GlassLinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundResource(R.drawable.bg_dialog);
        root.setPadding((int) (22 * dp), (int) (20 * dp), (int) (22 * dp), (int) (16 * dp));

        TextView title = new TextView(this);
        title.setText("音频缓存上限");
        title.setTextColor(ThemeUtil.color(this, R.attr.gTextPri));
        title.setTextSize(16.5f);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        root.addView(title);

        final TextView val = new TextView(this);
        val.setText(cur + " MB");
        val.setTextColor(accent);
        val.setTextSize(22);
        val.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(-1, -2);
        vlp.topMargin = (int) (14 * dp);
        root.addView(val, vlp);

        final TextView used = new TextView(this);
        used.setText(cacheUsedLine());
        used.setTextColor(ThemeUtil.color(this, R.attr.gTextSec));
        used.setTextSize(12);
        used.setGravity(Gravity.CENTER);
        root.addView(used);

        final android.widget.SeekBar sb = new android.widget.SeekBar(this);
        sb.setMax((CAP_MAX_MB - CAP_MIN_MB) / CAP_STEP_MB);
        sb.setProgress((cur - CAP_MIN_MB) / CAP_STEP_MB);
        sb.setProgressTintList(android.content.res.ColorStateList.valueOf(accent));
        sb.setThumbTintList(android.content.res.ColorStateList.valueOf(accent));
        sb.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(ThemeUtil.color(this, R.attr.gTrack)));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
        slp.topMargin = (int) (10 * dp);
        root.addView(sb, slp);

        LinearLayout ends = new LinearLayout(this);
        ends.setOrientation(LinearLayout.HORIZONTAL);
        TextView lo = new TextView(this);
        lo.setText(CAP_MIN_MB + " MB");
        lo.setTextColor(ThemeUtil.color(this, R.attr.gTextFaint));
        lo.setTextSize(11);
        lo.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        ends.addView(lo);
        TextView hi = new TextView(this);
        hi.setText(CAP_MAX_MB + " MB");
        hi.setTextColor(ThemeUtil.color(this, R.attr.gTextFaint));
        hi.setTextSize(11);
        hi.setGravity(Gravity.END);
        ends.addView(hi);
        root.addView(ends);

        sb.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(android.widget.SeekBar s, int prog, boolean fromUser) {
                if (!fromUser) return;
                val.setText((CAP_MIN_MB + prog * CAP_STEP_MB) + " MB");
            }
            @Override public void onStartTrackingTouch(android.widget.SeekBar s) {}
            @Override public void onStopTrackingTouch(android.widget.SeekBar s) {
                Haptics.tick(PlaybackSettingsActivity.this);
                applyCacheCap(CAP_MIN_MB + s.getProgress() * CAP_STEP_MB);
                used.setText(cacheUsedLine());
            }
        });

        LinearLayout brow = new LinearLayout(this);
        brow.setOrientation(LinearLayout.HORIZONTAL);
        brow.setGravity(Gravity.END);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-1, -2);
        blp.topMargin = (int) (12 * dp);
        root.addView(brow, blp);
        final android.app.AlertDialog[] holder = new android.app.AlertDialog[1];
        TextView reset = new TextView(this);
        reset.setText("恢复默认 " + CAP_DEFAULT_MB);
        reset.setTextColor(ThemeUtil.color(this, R.attr.gTextSec));
        reset.setTextSize(15);
        reset.setPadding((int) (6 * dp), (int) (6 * dp), (int) (6 * dp), (int) (6 * dp));
        reset.setOnClickListener(v -> {
            sb.setProgress((CAP_DEFAULT_MB - CAP_MIN_MB) / CAP_STEP_MB);
            val.setText(CAP_DEFAULT_MB + " MB");
            applyCacheCap(CAP_DEFAULT_MB);
            used.setText(cacheUsedLine());
        });
        brow.addView(reset);
        TextView done = new TextView(this);
        done.setText("完成");
        done.setTextColor(accent);
        done.setTextSize(15);
        done.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        done.setPadding((int) (6 * dp), (int) (6 * dp), (int) (6 * dp), (int) (6 * dp));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-2, -2);
        dlp.leftMargin = (int) (26 * dp);
        done.setOnClickListener(v -> { if (holder[0] != null) holder[0].dismiss(); });
        brow.addView(done, dlp);

        android.app.AlertDialog dlg = new android.app.AlertDialog.Builder(this).setView(root).create();
        holder[0] = dlg;
        dlg.show();
        if (dlg.getWindow() != null)
            dlg.getWindow().setBackgroundDrawable(
                    new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));
        GlassTheme.bindWithBackdrop(root, GlassTheme.activityBackdrop(this));
    }

    private boolean islandPref() {
        return getSharedPreferences("player", MODE_PRIVATE).getBoolean("float_island", false);
    }

    private void refreshFloatIsland() {
        if (btnFloatIsland == null) return;
        boolean on = islandPref();
        boolean perm = android.provider.Settings.canDrawOverlays(this);
        btnFloatIsland.setText(!on ? "悬浮岛（仿原子岛）：关"
                : perm ? "悬浮岛（仿原子岛）：开（在别的 App 上方显示播控胶囊）"
                : "悬浮岛（仿原子岛）：已开启，但缺悬浮窗权限（去授权）");
        IconUtil.leading(btnFloatIsland, R.drawable.ic_island, R.attr.gAccent);
    }

    private void onFloatIslandClicked() {
        if (islandPref() && android.provider.Settings.canDrawOverlays(this)) {
            getSharedPreferences("player", MODE_PRIVATE).edit().putBoolean("float_island", false).apply();
            PlayerService svc = PlayerService.get();
            if (svc != null) svc.refreshIsland();
            refreshFloatIsland();
            return;
        }
        getSharedPreferences("player", MODE_PRIVATE).edit().putBoolean("float_island", true).apply();
        if (!android.provider.Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "悬浮岛需要「显示在其他应用上层」权限，带你去开", Toast.LENGTH_LONG).show();
            try {
                startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        android.net.Uri.parse("package:" + getPackageName())));
            } catch (Exception e) {
                Toast.makeText(this, "打不开权限页，请在系统设置里手动给 Apollo 开悬浮窗权限", Toast.LENGTH_LONG).show();
            }
        } else {
            PlayerService svc = PlayerService.get();
            if (svc != null) svc.refreshIsland();
            Toast.makeText(this, "悬浮岛已开启，放首歌切到别的 App 看看", Toast.LENGTH_SHORT).show();
        }
        refreshFloatIsland();
    }

    private boolean sbPref() {
        return getSharedPreferences("player", MODE_PRIVATE).getBoolean("status_lyrics", false);
    }

    private void refreshSbEntry() {
        if (btnSbLyricsEntry == null) return;
        btnSbLyricsEntry.setText("状态栏歌词：" + (sbPref() ? "开" : "关") + "（位置/大小/颜色）");
        IconUtil.leading(btnSbLyricsEntry, R.drawable.ic_mic, R.attr.gAccent);
    }

    private void refreshAlbumCover() {
        btnAlbumCover.setText("专辑封面：" + (Lyrics.isCoverArt(this) ? "开（歌曲自动换专辑原图）" : "关（用视频封面）"));
        IconUtil.leading(btnAlbumCover, R.drawable.ic_image, R.attr.gAccent);
    }

    private void refreshLyricTrans() {
        btnLyricTrans.setText("歌词中文翻译：" + (Lyrics.isShowTrans(this) ? "开（日/韩歌曲有译文时显示）" : "关"));
        IconUtil.leading(btnLyricTrans, R.drawable.ic_globe, R.attr.gAccent);
    }

    private void refreshLyricRoma() {
        btnLyricRoma.setText("歌词罗马音：" + (Lyrics.isShowRoma(this) ? "开（日/韩歌曲有罗马音时显示）" : "关"));
        IconUtil.leading(btnLyricRoma, R.drawable.ic_mic, R.attr.gAccent);
    }

    private void refreshLyricWords() {
        btnLyricWords.setText("逐字歌词：" + (Lyrics.isShowWords(this) ? "开（全屏歌词页逐字扫光，有逐字数据的歌曲）" : "关"));
        IconUtil.leading(btnLyricWords, R.drawable.ic_mic, R.attr.gAccent);
    }

    private void refreshLyricSimWords() {
        btnLyricSimWords.setText("模拟扫字（无逐字数据时）：" + (Lyrics.isSimWords(this) ? "开（按行时长匀速扫字，只是模拟效果）" : "关"));
        IconUtil.leading(btnLyricSimWords, R.drawable.ic_mic, R.attr.gAccent);
    }

    /** 音质五档选择行，档位存 player 偏好 quality_tier */
    private void buildQualityRows() {
        LinearLayout box = findViewById(R.id.llQuality);
        box.removeAllViews();
        PlayerService svc = PlayerService.get();
        int cur = svc != null ? svc.getQualityTier()
                : getSharedPreferences("player", MODE_PRIVATE).getBoolean("lowq", false) ? 0 : 2;
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        for (int tier = 0; tier < PlayerService.QUALITY_NAMES.length; tier++) {
            final int t = tier;
            // 与下方卡片同款真液态玻璃：GlassLinearLayout（24dp 圆角，与 bg_card 一致），
            // 透镜由 GlassTheme.bindActivity 统一开启；选中态只靠「✓ 使用中」亮字表示，不给药丸染色。
            GlassLinearLayout row = new GlassLinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(pad, pad, pad, pad);
            row.setBackgroundResource(R.drawable.bg_card);
            android.util.TypedValue tv = new android.util.TypedValue();
            getTheme().resolveAttribute(android.R.attr.selectableItemBackground, tv, true);
            row.setForeground(getDrawable(tv.resourceId));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.topMargin = (int) (10 * getResources().getDisplayMetrics().density);
            row.setLayoutParams(lp);

            TextView name = new TextView(this);
            name.setText(PlayerService.QUALITY_NAMES[t]);
            name.setTextSize(15);
            name.setTextColor(ThemeUtil.color(this, R.attr.gTextPri));
            name.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
            row.addView(name);

            if (t == cur) {
                TextView check = new TextView(this);
                check.setText("使用中");
                IconUtil.leading(check, R.drawable.ic_check, R.attr.gAccent, 4);
                check.setTextSize(13);
                check.setTextColor(ThemeUtil.color(this, R.attr.gAccent));
                row.addView(check);
            }

            row.setOnClickListener(v -> {
                PlayerService s2 = PlayerService.get();
                boolean hasTrack = s2 != null && s2.current() != null;
                if (s2 != null) {
                    s2.setQualityTier(t);
                    s2.applyQualityChange();
                } else {
                    getSharedPreferences("player", MODE_PRIVATE).edit().putInt("quality_tier", t).apply();
                }
                Toast.makeText(this, "音质已切到「" + PlayerService.QUALITY_NAMES[t] + "」"
                                + (hasTrack ? "，当前歌曲已原地切换 🎵" : ""),
                        Toast.LENGTH_SHORT).show();
                buildQualityRows();
            });
            box.addView(row);
        }
        // 行是动态生成的：onCreate 里 bindActivity 跑在本方法之前、点选后又会重建，
        // 必须在这里补绑一次透镜；已绑过的卡片幂等跳过，非玻璃主题 / API 33 以下直接 no-op。
        GlassTheme.bindActivity(this);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshFloatIsland();
        refreshSbEntry();
        refreshDataRows();
        PlayerService svc = PlayerService.get();
        if (svc != null) { svc.refreshIsland(); svc.refreshSbLyrics(); }
    }
}
