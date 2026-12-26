package com.guga.music;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** 全屏歌词页：自动滚动跟随播放，点任意一行跳到那句 */
public class LyricsActivity extends Activity {
    String cardText, cardTitle, cardCover;

    private TextView tvSong, tvSource, tvEmpty, btnFix, btnManual, btnOffset, btnFollow;
    private Track curTrack;
    private int lyricSeq = 0; // 取词请求序号：避免退出页面后迟到回调操作已销毁 View、或换一版与在途结果交错覆盖
    private int curOffsetMs = 0;
    private ListView lv;
    private Lyrics.Result shown;
    private List<Lyrics.Line> lines = new ArrayList<>();
    private int curIdx = -2;
    private boolean follow = true;
    private boolean wordTickerRunning;
    private Track manualTrack;
    private android.app.AlertDialog offsetDialog;
    private boolean lyrUserDriven;
    private int lyrIdx = -1;
    private long lyrAt;
    private final Handler handler = new Handler();

    // 定位到当前可见行即可；无扫光、暂停或滚出当前行时不跑高频刷新。
    private SyllableView activeWords() {
        int child = curIdx - lv.getFirstVisiblePosition();
        if (curIdx < 0 || child < 0 || child >= lv.getChildCount()) return null;
        Object tag = lv.getChildAt(child).getTag();
        if (!(tag instanceof Holder)) return null;
        Holder h = (Holder) tag;
        return h.row == curIdx && h.sv != null && h.sv.isShown() ? h.sv : null;
    }

    private final Runnable wordTicker = new Runnable() {
        @Override public void run() {
            PlayerService s = PlayerService.get();
            SyllableView words = activeWords();
            if (s == null || s.current() != curTrack || !s.isPlaying() || words == null) {
                wordTickerRunning = false;
                return;
            }
            words.setPosition(s.getPosition() - curOffsetMs);
            handler.postDelayed(this, 40);
        }
    };

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            PlayerService s = PlayerService.get();
            bindTrack(s == null ? null : s.current());
            if (s != null && !lines.isEmpty()) {
                long pos = s.getPosition() - curOffsetMs;
                updateCurrentLine(pos, false);
                SyllableView words = activeWords();
                if (words != null) {
                    words.setPosition(pos);
                    if (s.isPlaying() && !wordTickerRunning) {
                        wordTickerRunning = true;
                        handler.postDelayed(wordTicker, 40);
                    }
                }
            }
            handler.postDelayed(this, s != null && s.isPlaying() ? 150 : 350);
        }
    };

    private void centerCurrentLine(boolean jump) {
        if (curIdx < 0) return;
        int top = lv.getHeight() / 3;
        // 用屏幕中心附近的行判断距离，避免小步更新被当成远距离跳转。
        int near = lv.getFirstVisiblePosition() + lv.getChildCount() / 3;
        if (!jump && Math.abs(curIdx - near) <= 5)
            lv.smoothScrollToPositionFromTop(curIdx, top, 320);
        else
            lv.setSelectionFromTop(curIdx, top);
    }

    private void updateCurrentLine(long pos, boolean jump) {
        int idx = Lyrics.indexAt(lines, pos);
        if (idx != curIdx) {
            curIdx = idx;
            adapter.notifyDataSetChanged();
            if (follow) centerCurrentLine(jump);
        } else if (jump && follow) centerCurrentLine(true);
    }

    private void setFollow(boolean enabled) {
        follow = enabled;
        btnFollow.setVisibility(!enabled && !lines.isEmpty() ? View.VISIBLE : View.GONE);
    }

    private void bindTrack(Track t) {
        if (t == curTrack && lyricSeq > 0) return;
        ++lyricSeq;
        curTrack = t;
        if (offsetDialog != null) offsetDialog.dismiss();
        handler.removeCallbacks(wordTicker);
        wordTickerRunning = false;
        lv.smoothScrollBy(0, 0);
        lyrUserDriven = false;
        lyrIdx = -1;
        lines = java.util.Collections.emptyList();
        curIdx = -2;
        setFollow(true);
        adapter.notifyDataSetChanged();
        tvEmpty.setText(t == null ? "现在没有在播的歌" : "歌词加载中…");
        tvEmpty.setVisibility(View.VISIBLE);
        tvSong.setText(t == null ? "" : Lyrics.displayName(this, t));
        tvSource.setText("");
        btnFix.setVisibility(View.GONE);
        btnManual.setVisibility(t == null ? View.GONE : View.VISIBLE);
        btnOffset.setVisibility(t == null ? View.GONE : View.VISIBLE);
        if (t != null) {
            curOffsetMs = Lyrics.offsetOf(this, t.bvid);
            refreshOffsetBtn();
            loadLyrics(t, false);
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ThemeUtil.apply(this);
        setContentView(R.layout.activity_lyrics);
        GlassTheme.bindActivity(this);
        EdgeToEdge.apply(this);
        tvSong = findViewById(R.id.tvSongTitle);
        tvSource = findViewById(R.id.tvSource);
        tvEmpty = findViewById(R.id.tvEmpty);
        btnFix = findViewById(R.id.btnFixLyrics);
        btnManual = findViewById(R.id.btnManualLyrics);
        btnOffset = findViewById(R.id.btnOffsetLyrics);
        IconUtil.inline(btnManual, R.drawable.ic_target, 18);
        IconUtil.inline(btnFix, R.drawable.ic_reset, 18);
        refreshOffsetBtn();
        lv = findViewById(R.id.lvLyrics);
        btnFollow = findViewById(R.id.btnFollowLyrics);
        // 用户定：歌词滚动不显示右侧滚动条——切行跟随与手动滑动都不出白边（布局 scrollbars=none + 代码双保险）
        lv.setVerticalScrollBarEnabled(false);
        lv.setAdapter(adapter);
        findViewById(R.id.btnBack).setOnClickListener(v -> finish());
        lv.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(AbsListView v, int state) {

                // 棘轮触感只认手指驱动：触摸滚动置真、静止复位；自动跟随是平滑 glide、不经触摸态
                if (state == SCROLL_STATE_TOUCH_SCROLL) {
                    lyrUserDriven = true;
                    if (!lines.isEmpty()) setFollow(false);
                }
                else if (state == SCROLL_STATE_IDLE) lyrUserDriven = false;
            }
            @Override public void onScroll(AbsListView v, int f, int c, int t) {
                if (lyrUserDriven && lyrIdx >= 0 && f != lyrIdx) {
                    long now = android.os.SystemClock.uptimeMillis();
                    if (now - lyrAt >= 45) { lyrAt = now; Haptics.tick(LyricsActivity.this); }
                }
                lyrIdx = f;
            }
        });
        lv.setOnItemLongClickListener((parent,view,pos,id)->{
            Track captured=curTrack;
            LyricVersions.actions(this,captured,shown,pos,()->{
                if(captured==curTrack && !isDestroyed()) {
                    curOffsetMs=Lyrics.offsetOf(this,captured.bvid);
                    loadLyrics(captured,false);
                }
            });
            return true;
        });
        lv.setOnItemClickListener((p, v, pos, id) -> {
            PlayerService s = PlayerService.get();
            if (s == null || s.current() != curTrack || !s.isPrepared() || pos >= lines.size()) return;
            Lyrics.Line line = lines.get(pos);
            long changed = line.timeMs + (long) curOffsetMs;
            s.seekTo((int) Math.max(0, Math.min(changed, (long) s.getDuration())));
            setFollow(true);
            updateCurrentLine(line.timeMs, true);
        });
        btnFollow.setOnClickListener(v -> {
            PlayerService s = PlayerService.get();
            if (s == null || s.current() != curTrack) return;
            setFollow(true);
            updateCurrentLine(s.getPosition() - (long) curOffsetMs, true);
        });
        btnOffset.setOnClickListener(v -> {
            PlayerService s = PlayerService.get();
            if (s != null && s.current() == curTrack) showOffsetDialog();
        });
        btnManual.setOnClickListener(v -> {
            PlayerService s = PlayerService.get();
            Track t = curTrack;
            if (t == null || s == null || s.current() != t) return;
            manualTrack = t;
            Intent it = new Intent(this, LyricsSearchActivity.class);
            it.putExtra("bvid", t.bvid);
            it.putExtra("title", t.title);
            it.putExtra("dur", t.durationSec);
            startActivityForResult(it, 7201);
        });
        btnFix.setOnClickListener(v -> {
            PlayerService s = PlayerService.get();
            if (s == null || curTrack == null || s.current() != curTrack) return;
            btnFix.setVisibility(View.GONE);
            tvSource.setText("正在换一版歌词…");
            loadLyrics(curTrack, true);
        });
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if(req==LyricCard.SAVE && res==RESULT_OK && data!=null && data.getData()!=null) { LyricCard.save(this,data.getData()); return; }
        // 手动搜索页里锁定/解锁了歌词：回来立刻按新结果重载
        if (req != 7201) return;
        PlayerService s = PlayerService.get();
        Track before = curTrack;
        bindTrack(s == null ? null : s.current());
        if (res == RESULT_OK && curTrack != null && curTrack == before && curTrack == manualTrack)
            loadLyrics(curTrack, false);
        manualTrack = null;
    }

    private void refreshOffsetBtn() {
        if (btnOffset == null) return;
        String offset = curOffsetMs == 0 ? "" : (curOffsetMs > 0 ? "+" : "")
                + String.format(java.util.Locale.CHINA, "%.1f s", curOffsetMs / 1000.0);
        IconUtil.inline(btnOffset, offset.isEmpty() ? "歌词偏移" : "歌词偏移\n" + offset,
                R.drawable.ic_timer, 18, false);
        btnOffset.setContentDescription(offset.isEmpty() ? "歌词偏移" : "歌词偏移 " + offset);
    }

    private String fmtOff(int ms) {
        if (ms == 0) return "0 ms（无偏移）";
        return (ms > 0 ? "+" : "") + String.format(java.util.Locale.CHINA, "%.1f", ms / 1000.0) + " s";
    }

    private void applyOffset(int ms) {
        curOffsetMs = ms;
        if (curTrack != null) Lyrics.setOffset(this, curTrack.bvid, ms);
        refreshOffsetBtn();
        curIdx = -2; // 强制歌词 ticker 按新偏移重绑当前行
    }

    /** 歌词偏移调整：滑杆 ±10s（步进 0.1s）+ 微调键，改动即时生效并按视频绑定保存 */
    private void showOffsetDialog() {
        if (curTrack == null) return;
        float dp = getResources().getDisplayMetrics().density;
        GlassLinearLayout root = new GlassLinearLayout(this);
        root.setOrientation(android.widget.LinearLayout.VERTICAL);
        root.setBackgroundResource(R.drawable.bg_dialog);
        root.setPadding((int) (22 * dp), (int) (20 * dp), (int) (22 * dp), (int) (16 * dp));
        TextView title = new TextView(this);
        title.setText("调整歌词行为");
        title.setTextColor(ThemeUtil.color(this, R.attr.gTextPri));
        title.setTextSize(16.5f);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        root.addView(title);
        // 显示歌词翻译开关（与参考面板同款布局；与设置页的同一开关互通）
        android.widget.LinearLayout trow = new android.widget.LinearLayout(this);
        trow.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        trow.setGravity(android.view.Gravity.CENTER_VERTICAL);
        android.widget.LinearLayout.LayoutParams tlp = new android.widget.LinearLayout.LayoutParams(-1, -2);
        tlp.topMargin = (int) (14 * dp);
        root.addView(trow, tlp);
        TextView tlab = new TextView(this);
        tlab.setText("显示歌词翻译");
        tlab.setTextColor(ThemeUtil.color(this, R.attr.gTextPri));
        tlab.setTextSize(15);
        tlab.setLayoutParams(new android.widget.LinearLayout.LayoutParams(0, -2, 1));
        trow.addView(tlab);
        android.widget.Switch swTrans = new android.widget.Switch(this);
        swTrans.setChecked(Lyrics.isShowTrans(this));
        swTrans.setOnCheckedChangeListener((v, on) -> {
            Lyrics.setShowTrans(this, on);
            adapter.notifyDataSetChanged();
        });
        trow.addView(swTrans);
        TextView sec = new TextView(this);
        sec.setText("歌词偏移（绑定这支视频）");
        sec.setTextColor(ThemeUtil.color(this, R.attr.gTextPri));
        sec.setTextSize(15);
        sec.setGravity(android.view.Gravity.CENTER);
        android.widget.LinearLayout.LayoutParams selp = new android.widget.LinearLayout.LayoutParams(-1, -2);
        selp.topMargin = (int) (18 * dp);
        root.addView(sec, selp);
        final TextView val = new TextView(this);
        val.setText(fmtOff(curOffsetMs));
        val.setTextColor(ThemeUtil.color(this, R.attr.gAccent));
        val.setTextSize(20);
        val.setGravity(android.view.Gravity.CENTER);
        android.widget.LinearLayout.LayoutParams vlp = new android.widget.LinearLayout.LayoutParams(-1, -2);
        vlp.topMargin = (int) (14 * dp);
        vlp.bottomMargin = (int) (2 * dp);
        root.addView(val, vlp);
        TextView hint = new TextView(this);
        hint.setText("向右滑动歌词快进 · 向左滑动歌词延后；拖动即时生效");
        hint.setTextColor(ThemeUtil.color(this, R.attr.gTextSec));
        hint.setTextSize(12);
        hint.setGravity(android.view.Gravity.CENTER);
        root.addView(hint);
        final android.widget.SeekBar sb = new android.widget.SeekBar(this);
        sb.setMax(200);
        sb.setProgress(100 - curOffsetMs / 100);
        android.widget.LinearLayout.LayoutParams slp = new android.widget.LinearLayout.LayoutParams(-1, -2);
        slp.topMargin = (int) (10 * dp);
        root.addView(sb, slp);
        sb.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(android.widget.SeekBar s, int prog, boolean fromUser) {
                if (!fromUser) return;
                applyOffset((100 - prog) * 100); // 与参考面板一致：右=快进（提前）、左=延后
                val.setText(fmtOff(curOffsetMs));
            }
            @Override public void onStartTrackingTouch(android.widget.SeekBar s) {}
            @Override public void onStopTrackingTouch(android.widget.SeekBar s) {}
        });
        android.widget.LinearLayout qrow = new android.widget.LinearLayout(this);
        qrow.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        qrow.setGravity(android.view.Gravity.CENTER);
        String[] qs = {"-0.5s", "-0.1s", "+0.1s", "+0.5s"};
        int[] qv = {-500, -100, 100, 500};
        for (int i = 0; i < qs.length; i++) {
            final int dv = qv[i];
            TextView b = new TextView(this);
            b.setText(qs[i]);
            b.setTextColor(ThemeUtil.color(this, R.attr.gTextPri));
            b.setTextSize(14);
            b.setPadding((int) (12 * dp), (int) (8 * dp), (int) (12 * dp), (int) (8 * dp));
            b.setOnClickListener(v -> {
                int ms = Math.max(-10000, Math.min(10000, curOffsetMs + dv));
                applyOffset(ms);
                sb.setProgress(100 - ms / 100);
                val.setText(fmtOff(curOffsetMs));
            });
            qrow.addView(b);
        }
        root.addView(qrow);
        android.widget.LinearLayout brow = new android.widget.LinearLayout(this);
        brow.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        brow.setGravity(android.view.Gravity.END);
        android.widget.LinearLayout.LayoutParams blp = new android.widget.LinearLayout.LayoutParams(-1, -2);
        blp.topMargin = (int) (12 * dp);
        root.addView(brow, blp);
        final android.app.AlertDialog[] holder = new android.app.AlertDialog[1];
        TextView reset = new TextView(this);
        reset.setText("重置");
        reset.setTextColor(ThemeUtil.color(this, R.attr.gTextSec));
        reset.setTextSize(15);
        reset.setPadding((int) (6 * dp), (int) (6 * dp), (int) (6 * dp), (int) (6 * dp));
        reset.setOnClickListener(v -> {
            applyOffset(0);
            sb.setProgress(100);
            val.setText(fmtOff(0));
        });
        brow.addView(reset);
        TextView done = new TextView(this);
        done.setText("完成");
        done.setTextColor(ThemeUtil.color(this, R.attr.gAccent));
        done.setTextSize(15);
        done.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        done.setPadding((int) (6 * dp), (int) (6 * dp), (int) (6 * dp), (int) (6 * dp));
        android.widget.LinearLayout.LayoutParams dlp = new android.widget.LinearLayout.LayoutParams(-2, -2);
        dlp.leftMargin = (int) (26 * dp);
        done.setOnClickListener(v -> { if (holder[0] != null) holder[0].dismiss(); });
        brow.addView(done, dlp);
        android.app.AlertDialog dlg = new android.app.AlertDialog.Builder(this).setView(root).create();
        holder[0] = dlg;
        offsetDialog = dlg;
        dlg.setOnDismissListener(ignored -> { if (offsetDialog == dlg) offsetDialog = null; });
        dlg.show();
        // 底部半屏面板 + 不压暗背景：拖滑杆时上面的歌词实时滚动/扫光都看得见，摸得准
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawable(
                    new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));
            dlg.getWindow().setGravity(android.view.Gravity.BOTTOM);
            dlg.getWindow().setLayout(android.view.WindowManager.LayoutParams.MATCH_PARENT,
                    android.view.WindowManager.LayoutParams.WRAP_CONTENT);
            dlg.getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        }
        GlassTheme.bindWithBackdrop(root, GlassTheme.activityBackdrop(this));
    }

    private void loadLyrics(final Track t, boolean next) {
        final int mySeq = ++lyricSeq;
        BiliApi api = new BiliApi(getApplicationContext());
        Lyrics.Cb cb = r -> {
            // 页面已销毁或已有更新的请求发出时，丢弃这次迟到/过期的回调
            PlayerService s = PlayerService.get();
            if (isFinishing() || isDestroyed() || mySeq != lyricSeq
                    || s == null || s.current() != t || curTrack != t) return;
            if (r.has()) {
                shown=r;
                lines = r.lines;
                tvEmpty.setVisibility(View.GONE);
                tvSource.setText("来源：" + r.source + " · 点按跳转，长按编辑与分享");
                btnFix.setVisibility(View.VISIBLE);
                curIdx = -2;
                updateCurrentLine(s.getPosition() - (long) curOffsetMs, true);
                if (next) android.widget.Toast.makeText(this, "已换一版歌词 🎵", android.widget.Toast.LENGTH_SHORT).show();
            } else {
                btnFix.setVisibility(View.GONE);
                if (next && !lines.isEmpty()) {
                    tvSource.setText("没有其他版本，继续显示当前歌词");
                } else {
                    tvSource.setText("");
                    lines = java.util.Collections.emptyList();
                    curIdx = -2;
                    adapter.notifyDataSetChanged();
                    setFollow(true);
                    tvEmpty.setText("暂时没找到这首歌的歌词\n可以试试手动匹配");
                    tvEmpty.setVisibility(View.VISIBLE);
                }
            }
            // 歌词结果回来了：标题跟歌词走同一首（与播放页同口径）
            tvSong.setText(Lyrics.displayName(this, t));
        };
        if (next) Lyrics.refetchNext(this, t, api, cb);
        else Lyrics.fetchFor(this, t, api, cb);
    }

    @Override protected void onResume() {
        super.onResume();
        if (ThemeUtil.consumeDirty(this)) { recreate(); return; }
        handler.post(ticker);

    }
    @Override protected void onPause() {
        handler.removeCallbacks(ticker);
        handler.removeCallbacks(wordTicker);
        wordTickerRunning = false;
        super.onPause();
    }

    /** 歌词行 ViewHolder：缓存主行/罗马音/译文三个 TextView 与（按需创建的）逐字视图，避免快速滚动时反复 findViewById */
    private static class Holder {
        int row = -1;
        TextView tv, tvr, tvt;
        SyllableView sv;
    }

    private final BaseAdapter adapter = new BaseAdapter() {
        @Override public int getCount() { return lines.size(); }
        @Override public Object getItem(int p) { return lines.get(p); }
        @Override public long getItemId(int p) { return p; }
        @Override public View getView(int p, View cv, ViewGroup parent) {
            Holder h;
            if (cv == null) {
                cv = LayoutInflater.from(LyricsActivity.this).inflate(R.layout.row_lyric, parent, false);
                h = new Holder();
                h.tv = cv.findViewById(R.id.tvLyricMain);
                h.tvr = cv.findViewById(R.id.tvLyricRoma);
                h.tvt = cv.findViewById(R.id.tvLyricTrans);
                cv.setTag(h);
            } else {
                h = (Holder) cv.getTag();
            }
            h.row = p;
            Lyrics.Line line = lines.get(p);
            TextView tv = h.tv;
            boolean cur = p == curIdx;
            // 逐字模式：当前行且这行有逐字轴时，用 SyllableView 逐字扫光替代普通文本；
            // 没真逐字且用户开了「模拟扫字」时，按行时长现算一份模拟轴兜底（真数据永远优先）
            List<Lyrics.Word> wlist = null;
            if (cur && Lyrics.isShowWords(LyricsActivity.this)) {
                long nextMs = p + 1 < lines.size() ? lines.get(p + 1).timeMs : line.timeMs + 6000;
                wlist = Lyrics.usableWords(line, nextMs);
                if (wlist == null && Lyrics.isSimWords(LyricsActivity.this))
                    wlist = Lyrics.simWords(line, nextMs);
            }
            boolean useWords = wlist != null && wlist.size() >= 2;
            SyllableView sv = h.sv;
            if (useWords) {
                if (sv == null) {
                    sv = new SyllableView(LyricsActivity.this);
                    sv.setLayoutParams(new ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                    ((ViewGroup) cv).addView(sv, 0);
                    h.sv = sv;
                }
                sv.setVisibility(View.VISIBLE);
                sv.setWords(wlist, 17, ThemeUtil.color(LyricsActivity.this, R.attr.gTextSec),
                        ThemeUtil.gradColors(LyricsActivity.this));
                PlayerService ps = PlayerService.get();
                if (ps != null) sv.setPosition(ps.getPosition() - curOffsetMs);
                tv.setVisibility(View.GONE);
            } else {
                if (sv != null) sv.setVisibility(View.GONE);
                tv.setVisibility(View.VISIBLE);
                tv.setText(line.text);
                if (cur) ThemeUtil.gradientText(tv);
                else ThemeUtil.plainText(tv, ThemeUtil.color(LyricsActivity.this, R.attr.gTextSec));
                tv.setTextSize(cur ? 17 : 15);
                tv.setTypeface(null, cur ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
            }
            // 副行：罗马音（小、淡）与中文翻译（略大、次级色），开关关了或这行没数据就不占位
            TextView tvr = h.tvr;
            boolean sr = Lyrics.isShowRoma(LyricsActivity.this) && line.roma != null && !line.roma.isEmpty();
            tvr.setVisibility(sr ? View.VISIBLE : View.GONE);
            if (sr) {
                tvr.setText(line.roma);
                // 当前行：原词/罗马音/译文一起亮（副行提亮+略放大），非当前行恢复原淡色
                tvr.setTextColor(ThemeUtil.color(LyricsActivity.this, cur ? R.attr.gTextSec : R.attr.gTextFaint));
                tvr.setTextSize(cur ? 12.5f : 11.5f);
            }
            TextView tvt = h.tvt;
            boolean st = Lyrics.isShowTrans(LyricsActivity.this) && line.trans != null && !line.trans.isEmpty();
            tvt.setVisibility(st ? View.VISIBLE : View.GONE);
            if (st) {
                tvt.setText(line.trans);
                tvt.setTextColor(ThemeUtil.color(LyricsActivity.this, cur ? R.attr.gTextPri : R.attr.gTextSec));
                tvt.setTextSize(cur ? 13.5f : 12.5f);
            }
            return cv;
        }
    };
}
