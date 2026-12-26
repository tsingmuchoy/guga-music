package com.guga.music;

import android.animation.ObjectAnimator;
import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.LinearInterpolator;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

public class PlayerActivity extends Activity implements PlayerService.Listener {

    private ImageView ivCover;
    private ImageView backdropView;
    private TextView tvTitle, tvAuthor, tvPos, tvDur, btnMode, btnQuality;
    private android.widget.ImageView btnToggle;
    private SeekBar sb;
    private FlowTrackDrawable flowTrack;
    private ListView lvQueue;
    private LyricsView lyView;
    private android.widget.LinearLayout llQualityChips;
    private final TextView[] chipViews = new TextView[5];
    private BiliApi api;
    private boolean seeking;
    private Track seekTrack, pendingSeekTrack, boundTrack;
    private long seekHoldUntil;
    private int pendingSeekTarget;
    private int shownSecond = -1, shownDuration = -1;
    private int lyricOffsetMs;
    private int lyricRequest;
    private final Handler handler = new Handler();
    private ObjectAnimator discSpin;

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            PlayerService s = PlayerService.get();
            refreshProgress(s);
            handler.postDelayed(this, s != null && s.isPlaying() ? 250 : 500);
        }
    };

    private static String clock(int seconds) { return seconds == 0 ? "00:00" : Track.fmtDur(seconds); }

    private void showPosition(int ms, boolean jumpLyrics) {
        int seconds = ms / 1000;
        if (shownSecond != seconds) {
            shownSecond = seconds;
            tvPos.setText(clock(seconds));
        }
        lyView.setPosition(ms - (long) lyricOffsetMs, jumpLyrics);
    }

    private void showDuration(int ms) {
        int seconds = ms > 0 ? ms / 1000 : -1;
        if (shownDuration != seconds) {
            shownDuration = seconds;
            tvDur.setText(seconds < 0 ? "--:--" : clock(seconds));
        }
    }

    private void refreshProgress(PlayerService s) {
        int duration = s != null && s.isPrepared() ? s.getDuration() : 0;
        if (sb.isEnabled() != (duration > 0)) sb.setEnabled(duration > 0);
        if (seeking || duration <= 0) return;
        int position = s.getPosition();
        if (s.current() == pendingSeekTrack
                && android.os.SystemClock.uptimeMillis() < seekHoldUntil
                && Math.abs((long) position - pendingSeekTarget) > 500) {
            position = pendingSeekTarget;
        } else {
            pendingSeekTrack = null;
        }
        if (sb.getMax() != duration) sb.setMax(duration);
        if (sb.getProgress() != position) sb.setProgress(position);
        if (flowTrack != null && android.animation.ValueAnimator.areAnimatorsEnabled()) {
            flowTrack.setPosition(position);
        }
        showPosition(position, false);
        showDuration(duration);
    }

    private void commitSeek(Track track, int target) {
        PlayerService s = PlayerService.get();
        int duration = s != null && s.isPrepared() ? s.getDuration() : 0;
        if (track == null || s == null || s.current() != track || duration <= 0) {
            refreshProgress(s);
            return;
        }
        pendingSeekTrack = track;
        pendingSeekTarget = Math.max(0, Math.min(target, duration));
        seekHoldUntil = android.os.SystemClock.uptimeMillis() + 850;
        showPosition(pendingSeekTarget, true);
        s.seekTo(pendingSeekTarget);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ThemeUtil.apply(this);
        setContentView(R.layout.activity_player);
        EdgeToEdge.apply(this);
        GlassLinearLayout controls = findViewById(R.id.llPlaybackControls);
        controls.setCornerDp(32f);
        controls.setLensFrost(0.32f);
        GlassLinearLayout queueSheet = findViewById(R.id.llQueueSheet);
        queueSheet.setLensFrost(0.73f);
        GlassTheme.bindActivity(this);
        ivCover = findViewById(R.id.ivCover);
        ImageView ivBackdrop = findViewById(R.id.ivBackdrop);
        ThemeUtil.Material material = ThemeUtil.effective(this).material;
        // 纸面/墨色不以专辑图为底衬；封面依然显示在唱片上。
        if (material == ThemeUtil.Material.PAPER || material == ThemeUtil.Material.INK) {
            ivBackdrop.setVisibility(View.GONE);
        } else {
            EdgeToEdge.extendPlaybackBackdrop(this, ivBackdrop,
                    findViewById(R.id.playerBackdropDim), findViewById(R.id.playerStatusShade));
            if (android.os.Build.VERSION.SDK_INT >= 31) {
                ivBackdrop.setRenderEffect(android.graphics.RenderEffect.createBlurEffect(
                        45f, 45f, android.graphics.Shader.TileMode.CLAMP));
            }
            ivBackdrop.setAlpha(material == ThemeUtil.Material.DECK ? 0.18f : 0.85f);
            backdropView = ivBackdrop;
        }
        findViewById(R.id.btnTools).setOnClickListener(v -> ListeningTools.menu(this));
        tvTitle = findViewById(R.id.tvTitle);
        tvAuthor = findViewById(R.id.tvAuthor);
        tvPos = findViewById(R.id.tvPos);
        tvDur = findViewById(R.id.tvDur);
        btnToggle = findViewById(R.id.btnToggle);
        IconUtil.inline(findViewById(R.id.btnAddList), R.drawable.ic_plus, 18);
        btnMode = findViewById(R.id.btnMode);
        btnQuality = findViewById(R.id.btnQuality);
        llQualityChips = findViewById(R.id.llQualityChips);
        buildQualityChips();
        sb = findViewById(R.id.sbProgress);
        sb.setEnabled(false);
        lvQueue = findViewById(R.id.lvQueue);
        tvQueueTitle = findViewById(R.id.tvQueueTitle);
        tvQueueEmpty = findViewById(R.id.tvQueueEmpty);
        lyView = findViewById(R.id.lyView);
        api = new BiliApi(getApplicationContext());
        lyView.setOnClickListener(v -> {
            Haptics.tick(this);
            PlayerService s = PlayerService.get();
            if (s != null && s.current() != null) {
                startActivity(new android.content.Intent(this, LyricsActivity.class));
            }
        });
        lvQueue.setAdapter(queueAdapter);
        Haptics.attachRatchet(lvQueue);
        setupQueueSheet();
        lvQueue.setOnItemClickListener((p, v, pos, id) -> {
            Haptics.tick(this);
            PlayerService s = PlayerService.get();
            if (s != null) s.playAt(pos);
        });

        btnToggle.setOnClickListener(v -> {
            Haptics.press(this);
            MotionFeedback.pulse(v);
            PlayerService s = PlayerService.get();
            if (s != null) s.toggle();
        });
        findViewById(R.id.btnNext).setOnClickListener(v -> {
            Haptics.tick(this);
            MotionFeedback.pulse(v);
            PlayerService s = PlayerService.get();
            if (s != null) s.next(true);
        });
        findViewById(R.id.btnPrev).setOnClickListener(v -> {
            Haptics.tick(this);
            MotionFeedback.pulse(v);
            PlayerService s = PlayerService.get();
            if (s != null) s.prev();
        });
        btnQuality.setOnClickListener(v -> { Haptics.tick(this); toggleQualityChips(); });
        findViewById(R.id.btnAddList).setOnClickListener(v -> {
            Haptics.tick(this);
            PlayerService svc = PlayerService.get();
            if (svc != null && svc.current() != null) PlaylistPicker.show(this, svc.current());
        });
        btnMode.setOnClickListener(v -> {
            Haptics.tick(this);
            MotionFeedback.pulse(v);
            PlayerService s = PlayerService.get();
            if (s != null) {
                s.cycleMode();
                refreshMode();
                Toast.makeText(this, "播放模式：" + modeName(s.getMode()), Toast.LENGTH_SHORT).show();
            }
        });
        setupGradientChrome();
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar b, int prog, boolean fromUser) {
                if (!fromUser) return;
                PlayerService s = PlayerService.get();
                if (!seeking) {
                    // 键盘或无障碍滚动没有开始/结束拖动回调，也必须提交。
                    commitSeek(s == null ? null : s.current(), prog);
                } else if (seekTrack != null && s != null && s.current() == seekTrack) {
                    showPosition(prog, true);
                }
            }
            @Override public void onStartTrackingTouch(SeekBar b) {
                PlayerService s = PlayerService.get();
                seeking = true;
                seekTrack = s == null ? null : s.current();
                pendingSeekTrack = null;
            }
            @Override public void onStopTrackingTouch(SeekBar b) {
                seeking = false;
                Track selected = seekTrack;
                seekTrack = null;
                commitSeek(selected, b.getProgress());
            }
        });
        // 唱片旋转动画：18 秒一圈，匀速
        discSpin = ObjectAnimator.ofFloat(ivCover, "rotation", 0f, 360f);
        discSpin.setDuration(18000);
        discSpin.setRepeatCount(ObjectAnimator.INFINITE);
        discSpin.setInterpolator(new LinearInterpolator());
        discSpin.start();
        discSpin.pause();
        refreshMode();
        // 预测性返回：播放页要常驻接管，原因见 handleBack()。放在 onCreate 末尾，
        // 保证 llQueueSheet 与 sheetMinH 都已初始化，返回时可以先判面板状态。
        // 用 registerAnimated：API 34+ 手势滑动过程中就能把队列面板按进度收起来（真「预测性」），
        // API 33 退化为只拦截不跟手，27–32 走 onBackPressed 转发。
        backToken = BackCompat.registerAnimated(this, new BackCompat.AnimatedHandler() {
            @Override public void onBack() { handleBack(); }

            @Override public void onBackProgress(float p) {
                // 手势接管面板高度：先停掉进行中的收/展动画，否则它会和手指的逐帧高度打架
                if (sheetAnim != null) sheetAnim.cancel();
                if (!sheetExpanded || llQueueSheet == null) return;
                setSheetHeight((int) (sheetMaxH - (sheetMaxH - sheetMinH) * p));
            }

            @Override public void onBackCancelled() {
                // 用户滑到一半收回手指：面板弹回展开态，不能停在半截高度
                if (sheetExpanded && llQueueSheet != null) animateSheetTo(sheetMaxH);
            }
        });
    }

    private void loadLyrics(final Track t) {
        final int request = ++lyricRequest;
        lyricOffsetMs = Lyrics.offsetOf(this, t.bvid);
        lyView.setPlaceholder("歌词加载中…");
        Lyrics.fetchFor(this, t, api, r -> {
            PlayerService s = PlayerService.get();
            if (isFinishing() || isDestroyed() || request != lyricRequest
                    || s == null || s.current() != t) return;
            if (r.has()) {
                lyView.setLines(r.lines, r.source);
                lyView.setPosition(s.getPosition() - (long) lyricOffsetMs, true);
            } else lyView.setPlaceholder("暂无歌词（点我手动匹配）");
            // 歌词回来了：标题/歌手跟歌词走同一首（手动锁定优先，其次自动匹配，否则视频标题）
            tvTitle.setText(Lyrics.displayName(this, t));
            tvAuthor.setText(Lyrics.displayArtist(this, t));
        });
    }

    private static final String[] QUALITY_SHORT = {"64K", "132K", "192K", "Hi-Res", "杜比"};

    private void refreshQuality() {
        PlayerService s = PlayerService.get();
        if (s == null) return;
        // 显示实际在播的档位；实际档位未知（加载中）时先显示生效的请求档位
        int disp = s.getActualTier() >= 0 ? s.getActualTier() : s.getEffectiveTier();
        if (btnQuality != null) { btnQuality.setText(QUALITY_SHORT[disp]); ThemeUtil.gradientText(btnQuality); }
        styleQualityChips(disp);
    }

    /** 主题渐变落地（v1.24.2 瘦身：播放键只字形渐变不要大圆底；进度条压回 4dp 细线 + 12dp 小圆钮） */
    private TextView tvQueueTitle, tvQueueEmpty;

    private void refreshQueueMeta() {
        PlayerService s = PlayerService.get();
        int n = s == null ? 0 : s.getQueue().size();
        if (tvQueueTitle != null) tvQueueTitle.setText("播放队列" + (n > 0 ? " · " + n + " 首" : ""));
        if (tvQueueEmpty != null) tvQueueEmpty.setVisibility(n == 0 ? View.VISIBLE : View.GONE);
        if (lvQueue != null) lvQueue.setVisibility(n == 0 ? View.GONE : View.VISIBLE);
    }

    private void scrollQueueToCurrent() {
        PlayerService s = PlayerService.get();
        if (s == null || lvQueue == null) return;
        final int idx = s.getIndex();
        if (idx >= 0 && idx < s.getQueue().size()) lvQueue.post(() -> lvQueue.setSelection(idx));
    }

    // ---------------- 播放队列上滑面板 ----------------
    private View llQueueSheet, llSheetHead;
    private GlassEdgeFlow queueEdgeFlow;
    private android.graphics.Bitmap sheetBlurBmp;
    private boolean sheetTouchActive;
    private final Runnable blurTask = new Runnable() {
        @Override public void run() {
            if (sheetTouchActive) { scheduleSheetBlur(250); return; }
            refreshSheetBlur();
        }
    };

    /** 毛玻璃刷新合并：同一时间只排一个，触摸拖动中先避让，落位后再抓图 */
    private void scheduleSheetBlur(long delayMs) {
        if (llQueueSheet == null) return;
        llQueueSheet.removeCallbacks(blurTask);
        llQueueSheet.postDelayed(blurTask, delayMs);
    }
    private int sheetMinH, sheetMaxH;
    private boolean sheetExpanded;
    private android.animation.ValueAnimator sheetAnim; // 进行中的面板收/展动画（手势接管时先停掉）
    private float dragStartY;
    private int dragStartH;
    private boolean sheetDragMoved;

    private void setupQueueSheet() {
        llQueueSheet = findViewById(R.id.llQueueSheet);
        llSheetHead = findViewById(R.id.llSheetHead);
        final float den = getResources().getDisplayMetrics().density;
        sheetMaxH = (int) (getResources().getDisplayMetrics().heightPixels * 0.82f);
        llQueueSheet.post(() -> {
            sheetMinH = llSheetHead.getHeight() + (int) (78 * den);
            if (!sheetExpanded) setSheetHeight(sheetMinH);
            scheduleSheetBlur(0);
        });
        llSheetHead.setOnTouchListener((v, e) -> {
            switch (e.getAction()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    sheetTouchActive = true;
                    dragStartY = e.getRawY();
                    dragStartH = llQueueSheet.getHeight();
                    sheetDragMoved = false;
                    return true;
                case android.view.MotionEvent.ACTION_MOVE: {
                    float dy = dragStartY - e.getRawY();
                    if (Math.abs(dy) > 6 * den) sheetDragMoved = true;
                    setSheetHeight(clampSheet(dragStartH + (int) dy));
                    return true;
                }
                case android.view.MotionEvent.ACTION_UP:
                case android.view.MotionEvent.ACTION_CANCEL: {
                    sheetTouchActive = false;
                    if (!sheetDragMoved) {
                        animateSheetTo(sheetExpanded ? sheetMinH : sheetMaxH);
                    } else {
                        animateSheetTo(llQueueSheet.getHeight() > (sheetMinH + sheetMaxH) / 2 ? sheetMaxH : sheetMinH);
                    }
                    return true;
                }
            }
            return false;
        });
        if (GlassTheme.isLensActive(this)) queueEdgeFlow = new GlassEdgeFlow(lvQueue);
        lvQueue.setOnTouchListener((v, e) -> sheetListTouch(e));
    }

    /** 列表区的拖拽接管：收起时上滑展开；展开且列表已到顶时下滑收起；其余情况还给列表自己滚 */
    private boolean sheetListTouch(android.view.MotionEvent e) {
        final float den = getResources().getDisplayMetrics().density;
        switch (e.getAction()) {
            case android.view.MotionEvent.ACTION_DOWN:
                sheetTouchActive = true;
                dragStartY = e.getRawY();
                dragStartH = llQueueSheet.getHeight();
                sheetDragMoved = false;
                return false;
            case android.view.MotionEvent.ACTION_MOVE: {
                float dy = dragStartY - e.getRawY();
                if (sheetDragMoved) {
                    setSheetHeight(clampSheet(dragStartH + (int) dy));
                    return true;
                }
                if (!sheetExpanded && dy > 24 * den) {
                    sheetDragMoved = true;
                    setSheetHeight(clampSheet(dragStartH + (int) dy));
                    return true;
                }
                if (sheetExpanded && dy < -24 * den && listAtTop()) {
                    sheetDragMoved = true;
                    setSheetHeight(clampSheet(dragStartH + (int) dy));
                    return true;
                }
                return false;
            }
            case android.view.MotionEvent.ACTION_UP:
            case android.view.MotionEvent.ACTION_CANCEL:
                sheetTouchActive = false;
                if (sheetDragMoved) {
                    animateSheetTo(llQueueSheet.getHeight() > (sheetMinH + sheetMaxH) / 2 ? sheetMaxH : sheetMinH);
                    sheetDragMoved = false;
                    return true;
                }
                return false;
        }
        return false;
    }

    private boolean listAtTop() {
        return lvQueue.getFirstVisiblePosition() == 0
                && (lvQueue.getChildCount() == 0 || lvQueue.getChildAt(0).getTop() >= 0);
    }

    private int clampSheet(int h) {
        return Math.max(sheetMinH, Math.min(sheetMaxH, h));
    }

    private void setSheetHeight(int h) {
        android.view.ViewGroup.LayoutParams lp = llQueueSheet.getLayoutParams();
        if (lp.height != h) {
            lp.height = h;
            llQueueSheet.setLayoutParams(lp);
        }
        if (queueEdgeFlow != null) {
            // 只在展开后折曲内部滚动列表；拉伸期间不为每个中间高度重建第二层效果。
            queueEdgeFlow.setEnabled(sheetExpanded && h == sheetMaxH && ((GlassLensHost) llQueueSheet).isLensOn());
        }
        // 队列面板高度在变（拖拽/动画）：透镜需重录底衬
        llQueueSheet.invalidate();
    }

    private void animateSheetTo(int target) {
        boolean willExpand = target == sheetMaxH;
        if (willExpand != sheetExpanded) Haptics.tick(this);
        sheetExpanded = willExpand;
        if (sheetAnim != null) sheetAnim.cancel();
        if (!android.animation.ValueAnimator.areAnimatorsEnabled()) {
            setSheetHeight(target);
            scheduleSheetBlur(0);
            return;
        }
        android.animation.ValueAnimator va = android.animation.ValueAnimator.ofInt(llQueueSheet.getHeight(), target);
        va.setDuration(220);
        va.setInterpolator(new android.view.animation.DecelerateInterpolator());
        va.addUpdateListener(a -> setSheetHeight((Integer) a.getAnimatedValue()));
        va.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator a) { sheetAnim = null; scheduleSheetBlur(0); }
        });
        sheetAnim = va;
        va.start();
    }


    /** 毛玻璃面板底：把面板背后的画面抓下来降采样重模糊当底，再压一层主题底色保住文字可读性。
     *  纯透明会透出歌词糊成一团、纯实色又没玻璃味（用户两次反馈的折中点）；抓图只在面板落位/切歌时做，成本可忽略 */
    private void refreshSheetBlur() {
        if (llQueueSheet instanceof GlassLensHost && ((GlassLensHost) llQueueSheet).isLensOn()) return;
        ThemeUtil.Material material = ThemeUtil.effective(this).material;
        if (material == ThemeUtil.Material.PAPER || material == ThemeUtil.Material.DECK
                || material == ThemeUtil.Material.INK) return; // 保留实体队列面板的主题形状
        try {
            if (llQueueSheet == null || !llQueueSheet.isAttachedToWindow()) return;
            android.view.View root = (android.view.View) llQueueSheet.getParent();
            int sw = llQueueSheet.getWidth(), sh = llQueueSheet.getHeight();
            if (root == null || sw <= 0 || sh <= 0 || root.getWidth() <= 0 || root.getHeight() <= 0) return;
            final int scale = 8;
            int bw = Math.max(1, root.getWidth() / scale), bh = Math.max(1, root.getHeight() / scale);
            android.graphics.Bitmap full = android.graphics.Bitmap.createBitmap(
                    bw, bh, android.graphics.Bitmap.Config.ARGB_8888);
            android.graphics.Canvas c = new android.graphics.Canvas(full);
            c.scale(1f / scale, 1f / scale);
            // 逐个子 View 画（跳过面板本身）：不能靠隐藏面板抓图，那会让面板每刷新一次就闪没一帧
            android.view.ViewGroup vg = (android.view.ViewGroup) root;
            if (root.getBackground() != null) {
                root.getBackground().setBounds(0, 0, root.getWidth(), root.getHeight());
                root.getBackground().draw(c);
            }
            BackdropCapture.withoutLenses(() -> {
                for (int i = 0; i < vg.getChildCount(); i++) {
                    android.view.View ch = vg.getChildAt(i);
                    if (ch == llQueueSheet || ch.getVisibility() != android.view.View.VISIBLE) continue;
                    int save = c.save();
                    try {
                        c.translate(ch.getLeft(), ch.getTop());
                        ch.draw(c);
                    } finally {
                        c.restoreToCount(save);
                    }
                }
            });
            int[] rl = new int[2], sl = new int[2];
            root.getLocationOnScreen(rl);
            llQueueSheet.getLocationOnScreen(sl);
            int x = Math.max(0, (sl[0] - rl[0]) / scale), y = Math.max(0, (sl[1] - rl[1]) / scale);
            int cw = Math.min(bw - x, Math.max(1, sw / scale));
            int ch = Math.min(bh - y, Math.max(1, sh / scale));
            if (cw <= 0 || ch <= 0) { full.recycle(); return; }
            android.graphics.Bitmap crop = android.graphics.Bitmap.createBitmap(full, x, y, cw, ch);
            full.recycle();
            boxBlur(crop, Math.max(6, cw / 9));
            int bg = ThemeUtil.color(this, R.attr.gBg);
            android.graphics.Canvas c2 = new android.graphics.Canvas(crop);
            c2.drawColor(android.graphics.Color.argb(105, android.graphics.Color.red(bg),
                    android.graphics.Color.green(bg), android.graphics.Color.blue(bg)));
            float rad = 24 * getResources().getDisplayMetrics().density / scale;
            android.graphics.Bitmap round = android.graphics.Bitmap.createBitmap(
                    cw, ch, android.graphics.Bitmap.Config.ARGB_8888);
            android.graphics.Canvas c3 = new android.graphics.Canvas(round);
            android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            paint.setShader(new android.graphics.BitmapShader(crop,
                    android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP));
            c3.drawRoundRect(new android.graphics.RectF(0, 0, cw, ch), rad, rad, paint);
            crop.recycle();
            android.graphics.drawable.BitmapDrawable bd =
                    new android.graphics.drawable.BitmapDrawable(getResources(), round);
            bd.setFilterBitmap(true);
            android.graphics.drawable.Drawable[] layers;
            if (android.graphics.Color.alpha(ThemeUtil.color(this, R.attr.gGlassHi)) < 250) {
                layers = new android.graphics.drawable.Drawable[]{bd, getDrawable(R.drawable.bg_card)};
            } else {
                layers = new android.graphics.drawable.Drawable[]{bd};
            }
            llQueueSheet.setBackground(new android.graphics.drawable.LayerDrawable(layers));
            if (sheetBlurBmp != null && !sheetBlurBmp.isRecycled()) sheetBlurBmp.recycle();
            sheetBlurBmp = round;
        } catch (Exception ignored) {}
    }

    /** 盒式模糊：横竖滑动窗口各一遍、迭代 3 次近似高斯，就地处理降采样小图 */
    private static void boxBlur(android.graphics.Bitmap bmp, int radius) {
        int w = bmp.getWidth(), h = bmp.getHeight();
        if (w <= 1 || h <= 1 || radius < 1) return;
        int[] px = new int[w * h];
        bmp.getPixels(px, 0, w, 0, 0, w, h);
        int[] tmp = new int[w * h];
        int n = 2 * radius + 1;
        for (int it = 0; it < 3; it++) {
            for (int y = 0; y < h; y++) {
                int row = y * w;
                long sr = 0, sg = 0, sb = 0, sa = 0;
                for (int i = -radius; i <= radius; i++) {
                    int p = px[row + Math.max(0, Math.min(w - 1, i))];
                    sa += android.graphics.Color.alpha(p); sr += android.graphics.Color.red(p);
                    sg += android.graphics.Color.green(p); sb += android.graphics.Color.blue(p);
                }
                for (int x = 0; x < w; x++) {
                    tmp[row + x] = android.graphics.Color.argb(
                            (int) (sa / n), (int) (sr / n), (int) (sg / n), (int) (sb / n));
                    int po = px[row + Math.max(0, x - radius)];
                    int pi = px[row + Math.min(w - 1, x + radius + 1)];
                    sa += android.graphics.Color.alpha(pi) - android.graphics.Color.alpha(po);
                    sr += android.graphics.Color.red(pi) - android.graphics.Color.red(po);
                    sg += android.graphics.Color.green(pi) - android.graphics.Color.green(po);
                    sb += android.graphics.Color.blue(pi) - android.graphics.Color.blue(po);
                }
            }
            for (int x = 0; x < w; x++) {
                long sr = 0, sg = 0, sb = 0, sa = 0;
                for (int i = -radius; i <= radius; i++) {
                    int p = tmp[Math.max(0, Math.min(h - 1, i)) * w + x];
                    sa += android.graphics.Color.alpha(p); sr += android.graphics.Color.red(p);
                    sg += android.graphics.Color.green(p); sb += android.graphics.Color.blue(p);
                }
                for (int y = 0; y < h; y++) {
                    px[y * w + x] = android.graphics.Color.argb(
                            (int) (sa / n), (int) (sr / n), (int) (sg / n), (int) (sb / n));
                    int po = tmp[Math.max(0, y - radius) * w + x];
                    int pi = tmp[Math.min(h - 1, y + radius + 1) * w + x];
                    sa += android.graphics.Color.alpha(pi) - android.graphics.Color.alpha(po);
                    sr += android.graphics.Color.red(pi) - android.graphics.Color.red(po);
                    sg += android.graphics.Color.green(pi) - android.graphics.Color.green(po);
                    sb += android.graphics.Color.blue(pi) - android.graphics.Color.blue(po);
                }
            }
        }
        bmp.setPixels(px, 0, w, 0, 0, w, h);
    }

    private static final int PRIMARY_PLAY_ICON_DP = 38;

    private void setupGradientChrome() {
        float den = getResources().getDisplayMetrics().density;
        btnToggle.setImageTintList(null);
        btnToggle.setImageDrawable(ThemeUtil.gradientIcon(this, R.drawable.ic_play, PRIMARY_PLAY_ICON_DP));
        sb.setProgressTintList(null);
        sb.setThumbTintList(null);
        int barH = (int) (4 * den);
        android.graphics.drawable.GradientDrawable track = new android.graphics.drawable.GradientDrawable();
        track.setColor(ThemeUtil.color(this, R.attr.gTrack));
        track.setCornerRadius(2 * den);
        track.setSize(-1, barH);
        int[] colors = ThemeUtil.gradColors(this);
        android.graphics.drawable.Drawable fill;
        if (ThemeUtil.effective(this).usesRefraction()) {
            flowTrack = new FlowTrackDrawable(colors);
            fill = flowTrack;
        } else {
            android.graphics.drawable.GradientDrawable gradient = new android.graphics.drawable.GradientDrawable(
                    android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT, colors);
            gradient.setCornerRadius(2 * den);
            gradient.setSize(-1, barH);
            fill = gradient;
        }
        android.graphics.drawable.ClipDrawable clip = new android.graphics.drawable.ClipDrawable(
                fill, android.view.Gravity.LEFT, android.graphics.drawable.ClipDrawable.HORIZONTAL);
        android.graphics.drawable.LayerDrawable ld = new android.graphics.drawable.LayerDrawable(
                new android.graphics.drawable.Drawable[]{track, clip});
        ld.setId(0, android.R.id.background);
        ld.setId(1, android.R.id.progress);
        ld.setLayerHeight(0, barH);
        ld.setLayerHeight(1, barH);
        ld.setLayerGravity(0, android.view.Gravity.CENTER_VERTICAL);
        ld.setLayerGravity(1, android.view.Gravity.CENTER_VERTICAL);
        sb.setProgressDrawable(ld);
        android.graphics.drawable.GradientDrawable thumb = ThemeUtil.accentGradient(this, 999);
        thumb.setSize((int) (12 * den), (int) (12 * den));
        sb.setThumb(thumb);
        ThemeUtil.gradientText((TextView) findViewById(R.id.btnAddList));
    }

    private void buildQualityChips() {
        PlayerService s = PlayerService.get();
        int cur = s == null ? 2 : s.getEffectiveTier();
        for (int i = 0; i < 5; i++) {
            final int tier = i;
            GlassTextView chip = new GlassTextView(this);
            android.widget.LinearLayout.LayoutParams lp = new android.widget.LinearLayout.LayoutParams(
                    0, (int) (38 * getResources().getDisplayMetrics().density), 1);
            lp.setMargins(3, 0, 3, 0);
            chip.setLayoutParams(lp);
            chip.setGravity(android.view.Gravity.CENTER);
            chip.setText(QUALITY_SHORT[i]);
            chip.setTextSize(13);
            chip.setSingleLine(true);
            chip.setOnClickListener(v -> {
                Haptics.press(PlayerActivity.this);
                PlayerService svc = PlayerService.get();
                if (svc != null) {
                    svc.setSessionTier(tier); // 播放页切档 = 临时请求，不改设置里的默认档位（军师建议）
                    svc.applyQualityChange();
                    Toast.makeText(this, "已临时切到「" + PlayerService.QUALITY_NAMES[tier] + "」🎵（默认设置未改动）", Toast.LENGTH_SHORT).show();
                }
                refreshQuality();
                llQualityChips.postDelayed(() -> llQualityChips.setVisibility(View.GONE), 350);
            });
            chipViews[i] = chip;
            llQualityChips.addView(chip);
        }
        styleQualityChips(cur);
        // 音质芯片是后建的：绑定透镜后再刷一次样式，选中态走透镜染色
        GlassTheme.bindActivity(this);
        styleQualityChips(cur);
    }

    private void styleQualityChips(int cur) {
        PlayerService svc2 = PlayerService.get();
        boolean[] avail = svc2 == null ? null : svc2.getAvailTiers();
        for (int i = 0; i < 5; i++) {
            if (chipViews[i] == null) continue;
            boolean on = i == cur;
            if (chipViews[i] instanceof GlassTextView && ((GlassTextView) chipViews[i]).isLensOn()) {
                ((GlassTextView) chipViews[i]).setLensTint(on ? GlassTheme.selectedTint(this) : 0);
            } else {
                chipViews[i].setBackgroundResource(on ? R.drawable.bg_chip_selected : R.drawable.bg_chip_pill);
                if (on) chipViews[i].setBackground(ThemeUtil.accentGradient(this, 19));
            }
            chipViews[i].setTextColor(ThemeUtil.color(this, on ? R.attr.gOnAccent : R.attr.gTextPri));
            chipViews[i].setTypeface(null, on ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
            chipViews[i].setAlpha(avail != null && !avail[i] ? 0.35f : 1f); // 本首没有的档位压暗
        }
    }

    private void toggleQualityChips() {
        if (llQualityChips.getVisibility() == View.VISIBLE) {
            llQualityChips.setVisibility(View.GONE);
        } else {
            PlayerService s = PlayerService.get();
            if (s != null) styleQualityChips(s.getActualTier() >= 0 ? s.getActualTier() : s.getEffectiveTier());
            llQualityChips.setVisibility(View.VISIBLE);
            llQualityChips.setAlpha(0f);
            llQualityChips.animate().alpha(1f).setDuration(160).start();
        }
    }


    private String modeName(int m) {
        return m == PlayerService.MODE_LOOP ? "单曲循环" : m == PlayerService.MODE_SHUFFLE ? "随机播放" : "顺序播放";
    }

    private void refreshMode() {
        PlayerService s = PlayerService.get();
        int mode = s == null ? PlayerService.MODE_SEQ : s.getMode();
        btnMode.setContentDescription("播放模式：" + modeName(mode));
        int icon = mode == PlayerService.MODE_LOOP ? R.drawable.ic_repeat_one
                : mode == PlayerService.MODE_SHUFFLE ? R.drawable.ic_shuffle : R.drawable.ic_sequence;
        // Put icon and label together on the transport axis, not at opposite
        // ends of the view as a compound top drawable and a centered label.
        String label = mode == PlayerService.MODE_LOOP ? "单曲"
                : mode == PlayerService.MODE_SHUFFLE ? "随机" : "顺序";
        IconUtil.inline(btnMode, label, icon, 19, false);
        ThemeUtil.gradientText(btnMode);
    }

    /** 预测性返回回调句柄（见 onCreate 注册、onDestroy 注销） */
    private Object backToken;

    /**
     * 播放页的返回分两级：
     * 1) 队列面板展开着 → 先收起面板。用户刚上滑拉开的抽屉，返回手势第一下应该关它，
     *    这与系统「返回上一层」的心智一致；直接退回主界面会显得跳级。
     * 2) 面板已收起 → 回主界面（不是退到桌面）。播放页通常是用户从主界面点进来的，
     *    但队列被替换过、或从通知/小部件直达时，上一页并不是主界面，所以这里显式
     *    REORDER_TO_FRONT 回主界面，而不是靠 finish() 碰运气。
     *
     * 为什么必须常驻注册、不能像主界面那样「需要时才注册」：本页的返回目标不是上一页，
     * 系统无法预测要回到哪里，交回系统只会退出到桌面。代价是本页没有系统预测动画，
     * 由 animateSheetTo / Activity 切换动画承担视觉过渡。
     */
    private void handleBack() {
        if (sheetExpanded && llQueueSheet != null) {
            animateSheetTo(sheetMinH);
            return;
        }
        goHome();
    }

    private void goHome() {
        android.content.Intent it = new android.content.Intent(this, MainActivity.class);
        it.addFlags(android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        startActivity(it);
        finish();
    }

    @Override
    public void onBackPressed() {
        // API 33+ 由 OnBackInvokedCallback 接管，不会进这里；27–32 靠这条转发路径
        if (BackCompat.dispatch(this)) return;
        super.onBackPressed();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (ThemeUtil.consumeDirty(this)) { recreate(); return; }
        PlayerService s = PlayerService.get();
        if (s != null) {
            s.addListener(this);
            Track t = s.current();
            if (t != null) {
                boolean alreadyBound = boundTrack == t;
                onTrackChanged(t);
                // 回来时歌词设置可能改过；读取新偏移和歌词版本，但不重置进度。
                if (alreadyBound) loadLyrics(t);
            }
            refreshQuality();
            onStateChanged(s.isPlaying());
            queueAdapter.notifyDataSetChanged();
            refreshQueueMeta();
            scrollQueueToCurrent();
        }
        handler.post(ticker);
    }

    @Override
    protected void onPause() {
        PlayerService s = PlayerService.get();
        if (s != null) s.removeListener(this);
        handler.removeCallbacks(ticker);
        if (discSpin != null) discSpin.pause(); // 页面不可见：唱片别在后台空转（回前台 onStateChanged 会按播放状态恢复）
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        // 无限旋转动画与 ivCover 互持引用，仅 pause 会在退出页面后仍挂住 Activity；销毁时取消
        if (discSpin != null) { discSpin.cancel(); discSpin = null; }
        // 注销返回回调：虽然回调随 Window 销毁也会失效，显式注销避免重复进入本页时叠加多个
        if (backToken != null) { BackCompat.unregister(this, backToken); backToken = null; }
        super.onDestroy();
    }

    @Override
    public void onTrackChanged(Track t) {
        boolean changed = boundTrack != t;
        boundTrack = t;
        if (changed) loadLyrics(t);
        scheduleSheetBlur(900);
        tvTitle.setText(Lyrics.displayName(this, t));
        tvAuthor.setText(Lyrics.displayArtist(this, t));
        if (backdropView != null && getSharedPreferences("player",0).getBoolean("tint",false)
                && t.cover != null) ImgLoader.loadBitmap(t.cover, bmp -> {
            if (bmp==null || boundTrack!=t || isDestroyed() || bmp.isRecycled()) return;
            try {
                int color=bmp.getPixel(bmp.getWidth()/2,bmp.getHeight()/2);
                View dim=findViewById(R.id.playerBackdropDim);
                dim.setBackground(new android.graphics.drawable.GradientDrawable(
                    android.graphics.drawable.GradientDrawable.Orientation.TL_BR,new int[]{color,ThemeUtil.color(this,R.attr.gBg)}));
                dim.setAlpha(0.42f);
            } catch (RuntimeException ignored) {}
        });
        ImgLoader.loadDisc(ivCover, t.cover);
        if (backdropView != null) ImgLoader.load(backdropView, t.cover);
        Lyrics.fetchCover(this, t, url -> {
            if (url == null) return;
            PlayerService svc = PlayerService.get();
            Track cur = svc == null ? null : svc.current();
            if (isFinishing() || isDestroyed() || cur != t) return;
            ImgLoader.loadDisc(ivCover, url);
            if (backdropView != null) ImgLoader.load(backdropView, url);
        });
        if (changed) {
            seekTrack = null;
            pendingSeekTrack = null;
            sb.setProgress(0);
            sb.setEnabled(false);
            showPosition(0, true);
        }
        showDuration(t.durationSec > 0 ? t.durationSec * 1000 : 0);
        refreshProgress(PlayerService.get());
        queueAdapter.notifyDataSetChanged();
        refreshQueueMeta();
        scrollQueueToCurrent();
    }

    @Override
    public void onStateChanged(boolean playing) {
        btnToggle.setContentDescription(playing ? "暂停" : "播放");
        btnToggle.setImageDrawable(ThemeUtil.gradientIcon(this, playing ? R.drawable.ic_pause : R.drawable.ic_play, PRIMARY_PLAY_ICON_DP));
        refreshQuality(); // 流一就绪就把音质显示刷新成实际档位
        if (discSpin != null) {
            if (playing) discSpin.resume();
            else discSpin.pause();
        }
    }

    @Override
    public void onModeChanged(int mode) {
        refreshMode(); // 原子随身听切换模式后即时刷新按钮，无需切走再切回
    }

    @Override
    public void onError(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    /** 队列列表 ViewHolder：缓存封面/标题/副标题三控件，避免长歌单快速滚动反复 findViewById 掉帧 */
    private static class QueueVH {
        ImageView cover;
        TextView title;
        TextView sub;
    }

    private final BaseAdapter queueAdapter = new BaseAdapter() {
        // 三处（getCount/getItem/getView）共用同一份快照：各调一次 getQueue() 会拿到
        // 三份独立快照，队列在两次调用之间缩水就 IndexOutOfBoundsException。
        // getCount 每轮布局必先调，以它为准刷新快照；其余两处只读快照并做越界防护。
        private java.util.List<Track> queueSnapshot = new java.util.ArrayList<>();
        @Override public int getCount() {
            PlayerService s = PlayerService.get();
            queueSnapshot = s == null ? new java.util.ArrayList<Track>() : s.getQueue();
            return queueSnapshot.size();
        }
        @Override public Object getItem(int p) {
            return (p < 0 || p >= queueSnapshot.size()) ? null : queueSnapshot.get(p);
        }
        @Override public long getItemId(int p) { return p; }
        @Override public View getView(int p, View cv, ViewGroup parent) {
            QueueVH h;
            if (cv == null) {
                cv = LayoutInflater.from(PlayerActivity.this).inflate(R.layout.item_track, parent, false);
                h = new QueueVH();
                h.cover = cv.findViewById(R.id.ivCover);
                h.title = cv.findViewById(R.id.tvTitle);
                h.sub = cv.findViewById(R.id.tvSub);
                cv.setTag(h);
            } else {
                h = (QueueVH) cv.getTag();
            }
            if (p < 0 || p >= queueSnapshot.size()) return cv;
            Track t = queueSnapshot.get(p);
            if (t == null) {
                // 队列允许 null 元素：占位行只清内容，不崩
                h.cover.setImageDrawable(null);
                h.title.setText("");
                h.sub.setText("");
                cv.setBackgroundResource(0);
                return cv;
            }
            PlayerService s = PlayerService.get();
            if (s == null) return cv;
            ImgLoader.load(h.cover, t.cover);
            h.title.setText(ListeningTools.title(PlayerActivity.this,t));
            if (p == s.getIndex()) ThemeUtil.gradientText(h.title);
            else ThemeUtil.plainText(h.title, ThemeUtil.color(PlayerActivity.this, R.attr.gTextPri));
            h.sub.setText((t.author == null ? "" : t.author) + " · " + Track.fmtDur(t.durationSec));
            cv.setBackgroundResource(p == s.getIndex() ? R.drawable.bg_row_current : 0);
            return cv;
        }
    };
    @Override protected void onActivityResult(int req,int result,android.content.Intent data) {
        super.onActivityResult(req,result,data);
        if (result==RESULT_OK && data!=null && data.getData()!=null) ApolloBackup.run(this,req,data.getData());
    }
}
