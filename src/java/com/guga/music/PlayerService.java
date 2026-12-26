package com.guga.music;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.database.ContentObserver;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.MediaPlayer;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.os.PowerManager;
import android.provider.Settings;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;

public class PlayerService extends Service {

    public interface Listener {
        void onTrackChanged(Track t);
        void onStateChanged(boolean playing);
        void onError(String msg);
        /** 播放模式变化（含原子随身听通过 onCustomAction 下发的切换）：
         *  默认空实现，只有播放页需要即时刷新模式按钮。 */
        default void onModeChanged(int mode) {}
    }

    public static final int MODE_SEQ = 0, MODE_LOOP = 1, MODE_SHUFFLE = 2;
    private static final String CH = "player";
    /** “通知中心原子随身听已接管”时的静默占位渠道：IMPORTANCE_MIN（无状态栏图标/无声/折叠） */
    private static final String CH_HIDDEN = "player_silent";
    private static final int NID = 42;
    // vivo 通知中心“显示原子随身听”的开关与音源（OriginOS 6 / Android 17 实测键名）
    private static final String KEY_VIVO_NOTI_CENTER = "vivo_widget_music_notification_center_switch";
    private static final String KEY_VIVO_MUSIC_SOURCE = "MusicWidgetMix_MusicSource";
    private static final String KEY_VIVO_PLAY_PKG = "music_widget_mix_play_pkg_key";

    private static PlayerService inst;
    public static PlayerService get() { return inst; }

    private MediaPlayer mp;
    final SessionEffects effects = new SessionEffects(this);
    int audioSession() {
        try { return flacActive && flac!=null ? flac.sessionId() : mp.getAudioSessionId(); }
        catch (RuntimeException e) { return 0; }
    }
    private long bufferingSince = 0;
    private int lastBufPct = -1;
    private BiliApi api;
    private HistoryDb history;
    private StatsDb statsDb;
    /** 统计写入串行执行器：频繁切歌时不再每个写操作都起一个短命线程，避免线程扎堆 */
    private static final java.util.concurrent.ExecutorService STAT_EXEC =
            java.util.concurrent.Executors.newSingleThreadExecutor();
    private Track statTrack;
    private int statPendingSec;
    private final List<Track> queue = new ArrayList<>();
    private int index = -1;
    // 与 queue 同锁读写（persistState/playQueue 内）；BiliApi 回调线程也会置位，
    // volatile 保证该线程的写对 persistState 可见
    private volatile boolean queueDirty = true;
    private volatile int queueEpoch;
    private static final java.util.concurrent.ExecutorService QUEUE_IO =
            java.util.concurrent.Executors.newSingleThreadExecutor();
    private boolean playing = false;
    private boolean prepared = false;
    private boolean preparing = false;
    private String backupUrl = null;
    private boolean backupTried = false;
    private boolean refetchTried = false;
    private Track refetchTrack = null;
    private int activeTier = 2;              // 本首歌实际请求的音质档位（降档重试会改它）
    private String curStreamKind = "aac";    // 本次取到的实际流类型：aac / flac / dolby
    private int sessionTier = -1;            // 播放页临时请求的档位（只存内存，重启即失，不写设置）
    private int actualTier = -1;             // 本首歌实际在播的档位（-1=尚未取到流）
    private boolean[] availTiers = null;     // 本首歌可用的档位集合（null=未知）
    private boolean downgradeTried = false;  // 高音质流报错后降到 192K 的重试是否已用
    private boolean handlingError = false;   // 正在处理一条报错时，吞掉播放器连环补发的旧报错
    // 流世代隔离（防陈旧报错串扰）：每次 setDataSource 新流 streamGen 递增；
    // preparedGen/preparedAtMs/preparedPosMs 记最近一次成功 prepare 的世代与健康证据
    private int streamGen = 0;
    private int preparedGen = -1;
    private long preparedAtMs = 0;
    private int preparedPosMs = 0;
    private int staleSwallowedGen = -1;      // 已吞过旧世代报错的世代（每代最多吞一次）
    private boolean restartPaused = false;   // 音质原地重载后保持暂停（原本是暂停状态时）
    private final java.util.Set<String> flacBad = new java.util.HashSet<>(); // 本次运行内已知 FLAC 损坏的歌（bvid）
    // FLAC 软解（v1.43.0）：flac 流改走 FlacEngine 纯 Java 解码 + AudioTrack 直出，
    // MediaPlayer 保持空闲；flacSoftBad 记「软解也失败过」的歌（flacBad 的语义顺延至此）
    private FlacEngine flac;
    private boolean flacActive = false;
    private boolean flacHandlingError = false;
    private final java.util.Set<String> flacSoftBad = new java.util.HashSet<>();
    // 降档护盾（v1.43.2）：软解失败降到 192K 后的首轮 MediaPlayer 尝试，在就绪前若遭
    // -38（播放器状态类迟发错误），允许用同一地址干净直连重试一次，不让一条状态类
    // 报错在 1 秒内连穿主址/备用/取址三级恢复链直接跳歌（v1.43.1 真机实锤此坑）
    private String lastPlayUrl = null;              // 最近一次取到的主播放地址
    private boolean downgradeShield = false;
    private long downgradeShieldAtMs = 0;
    private int downgradeShieldToken = -1;
    private long prepareStartAt = 0;
    private int fetchSeq = 0;
    private int playToken = 0;
    private final android.os.Handler watchdog = new android.os.Handler(android.os.Looper.getMainLooper());
    private Runnable watchdogTask = null;
    private int failStreak = 0;
    private final QueueManager shuffle = new QueueManager(new Random());
    private NextTrack warm;
    private boolean stopAfter;
    private long sleepAt;
    private final Runnable sleepAction = () -> {
        sleepAt = 0;
        if (this.preparing) {
            ++playToken;
            preparing = false;
            cancelWatchdog();
            killTee();
            killFlac();
            try { mp.reset(); } catch (Exception ignored) {}
        }
        pauseByUser();
    };

    void sleep(int minutes) {
        watchdog.removeCallbacks(sleepAction);
        stopAfter = minutes < 0;
        sleepAt = minutes > 0 ? android.os.SystemClock.elapsedRealtime() + minutes * 60000L : 0;
        if (minutes > 0) watchdog.postDelayed(sleepAction, minutes * 60000L);
        if (minutes != 0) cancelWarm();
    }

    String timerLabel() {
        if (stopAfter) return "本曲结束后暂停";
        if (sleepAt == 0) return "定时关闭";
        return "剩余 " + Math.max(1,(sleepAt - android.os.SystemClock.elapsedRealtime()+59999)/60000) + " 分钟";
    }

    void enqueueNext(Track t) {
        if (t == null) return;
        if (current() == null) { playQueue(java.util.Collections.singletonList(t),0); return; }
        synchronized (queue) {
            shuffle.insertNext(queue.size(),index);
            queue.add(index+1,t);
            queueDirty = true;
        }
        cancelWarm();
        persistState();
        VivoMusicBrowserService.onQueueChanged();
    }

    boolean allowWarmup() {
        int option = getSharedPreferences("player",0).getInt("warm",1);
        return option == 2 || (option == 1 && !isMeteredNet());
    }

    boolean canTransition(NextTrack n) {
        return n!=null && n==warm && !n.cancelled && !flacActive && playing && prepared &&
            focusHeld && !ducked && !stopAfter && !isMeteredNet() && allowWarmup()
            && n.tier==resolveActiveTier() && getMode()!=MODE_LOOP;
    }

    boolean prepareTransition(NextTrack n) {
        int mode=getSharedPreferences("player",0).getInt("transition",-1);
        if(mode<0 || !canTransition(n) || n.urls.length<3 || !"aac".equals(n.urls[2])
                || !"aac".equals(curStreamKind)) return false;
        transition.prepare(mp,n,streamHeaders(),mode);
        return true;
    }

    void cancelWarm() {
        transition.cancel();
        if (warm != null) warm.cancelled = true;
        warm = null;
    }

    private void warmNext() {
        if (!playing || !prepared || stopAfter || getMode() == MODE_LOOP) return;
        int left = getDuration() - getPosition();
        if (left <= 0 || left > 18000 || !allowWarmup()) return;
        if (sleepAt > 0 && sleepAt <= android.os.SystemClock.elapsedRealtime()+left) return;
        Track t;
        synchronized (queue) {
            if (index < 0 || queue.size() < 2) return;
            int next = getMode()==MODE_SHUFFLE ? shuffle.peek(queue.size(),index) : index+1;
            if (next >= queue.size()) return;
            t = queue.get(next);
        }
        int tier = resolveActiveTier();
        if (warm != null && warm.valid(t,tier)) return;
        cancelWarm();
        warm = new NextTrack(t,tier);
        warm.preload(this,!isMeteredNet(),streamHeaders());
    }

    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private AudioManager audioMgr;
    private MediaSession session;
    private android.view.WindowManager islandWm;
    private android.view.View islandView;
    private android.widget.ImageView islandCover;
    private android.widget.ImageView islandToggle;
    private android.widget.ImageView islandNext;
    private android.widget.ImageView islandMini;
    private android.widget.TextView islandTitle;
    private boolean islandShown = false;
    private boolean islandExpanded = false;
    private boolean islandYield = false;
    private android.animation.ValueAnimator discAnim;
    private android.animation.ValueAnimator eqAnim;
    private android.view.View islandEq;
    private android.view.View[] islandBars;
    private android.graphics.Bitmap artForBars;
    private int lastCoverColor = 0xFFFF8A00;
    public int getLastCoverColor() { return lastCoverColor; }
    private android.view.WindowManager sbWm;
    private android.widget.TextView sbView;
    private boolean sbShown = false;
    private java.util.List<Lyrics.Line> sbLines;
    private String sbBvid;
    private String sbLoadingBvid;
    private int sbIdx = -1;
    private final Runnable sbTicker = new Runnable() {
        @Override public void run() {
            tickSbLyrics();
            if (sbShown) watchdog.postDelayed(this, 500);
        }
    };
    private android.animation.ValueAnimator islandAnim;
    private final Runnable islandCollapseTask = () -> setIslandExpanded(false, true);
    // 前台计数在 GugaApp（Application）里维护：startedCount==0 表示本 App 在后台
    private android.graphics.Bitmap sessionArt;
    private String sessionArtBvid;
    private boolean sessionArtAlbum = false;
    private String sessionArtFetching;
    private final AudioFocusManager focusManager=new AudioFocusManager();
    private final PlaybackEngine transition=new PlaybackEngine(this);
    private boolean focusHeld = false;
    /** 是否正以 mediaPlayback 前台服务运行。Android 17 起不再常驻前台：
     *  只有真正要播放（或加载待播）时才进入前台，暂停/结束/永久失焦时退出。 */
    private boolean fgActive = false;
    /** 当前前台通知是否以“静默占位”样式贴出（通知中心原子随身听已接管时） */
    private boolean fgHidden = false;
    /** 静默占位下用户把通知划掉过：本轮前台阶段不再回贴，直到下次进入前台 */
    private boolean hiddenDismissed = false;
    private ContentObserver notiCenterObserver;
    /** 临时失焦（AUDIOFOCUS_LOSS_TRANSIENT）后，GAIN 回来时是否自动续播 */
    private boolean resumeOnFocusGain = false;
    /** 是否处于 CAN_DUCK 临时压低音量状态 */
    private boolean ducked = false;

    /**
     * 把播放服务拉起来（仅启动，不占前台）。
     * <p>Android 17（API 37）后台音频强化：FGS 必须带 while-in-use 能力才能播放，而后台无可见界面时
     * 既拿不到 WIU、{@code startForeground} 也可能抛 {@code ForegroundServiceStartNotAllowedException}。
     * 因此这里不无条件 {@code startForegroundService}：
     * <ul>
     *   <li>应用可见（有 started Activity）：普通 {@code startService}，真正开播时再 {@link #enterForeground()}；</li>
     *   <li>Android 16 及以前的后台：沿用旧行为拉起前台服务；</li>
     *   <li>Android 17+ 的后台：只尝试 {@code startService}（普通 Service，不 startForeground、不贴通知、不出声）。
     *       小部件先于播放服务连接时会走这里，把 PlayerService 拉起来取得会话 token/队列；
     *       系统若因后台限制拒绝，异常被吞掉，等用户打开 App 或系统媒体回调（带 FGS 宽限）再继续。</li>
     * </ul>
     */
    public static void ensureStarted(Context ctx) {
        if (ctx == null) return;
        Intent it = new Intent(ctx, PlayerService.class);
        if (GugaApp.startedCount > 0) {
            try { ctx.startService(it); return; } catch (Exception ignored) {}
        }
        if (Build.VERSION.SDK_INT < 37) {
            // 旧系统：保留原逻辑（onStartCommand 里 5 秒内补 startForeground）
            try { ctx.startForegroundService(it); } catch (Exception e) { Diag.log(ctx, "启动播放服务失败：" + e); }
        } else {
            // Android 17 后台：普通 startService；不会触发前台服务限制（onStartCommand 里也刻意不进前台）
            try { ctx.startService(it); } catch (Exception e) { Diag.log(ctx, "后台启动播放服务被拒（等应用可见）：" + e); }
        }
    }

    private void bindPlayer() {
        mp.setOnPreparedListener(m -> {
            if(m!=mp) return;
            prepared = true;
            handlingError = false;
            Diag.log(this, "✔ 已就绪开播");
            preparing = false;
            cancelWatchdog();
            // 若是被系统杀掉后恢复的同一首，回到上次进度
            try {
                android.content.SharedPreferences ps = getSharedPreferences("player_state", MODE_PRIVATE);
                Track cur = current();
                if (cur != null && cur.bvid != null && cur.bvid.equals(ps.getString("pos_bvid", ""))) {
                    int pos = ps.getInt("pos", 0);
                    if (pos > 3000 && pos < m.getDuration()) m.seekTo(pos);
                }
                ps.edit().remove("pos").remove("pos_bvid").apply();
            } catch (Exception ignored) {}
            failStreak = 0;
            downgradeShield = false;   // 任何一次成功就绪都解除降档护盾（v1.43.2）
            if (restartPaused) {
                restartPaused = false;
                setPlaying(false);
                // 音质重载时原本就是暂停态：切换完不占前台、也不自动续播
                resumeOnFocusGain = false;
                abandonFocus();
                leaveForeground(false);
            } else if (resumeOnFocusGain && !focusHeld) {
                // 准备期间发生临时失焦：保持就绪暂停，等 GAIN 回来由 focusListener 自动续播
                Diag.log(this, "⏸ 已就绪，等待音频焦点恢复后自动续播");
                setPlaying(false);
            } else if (!focusHeld && !requestFocus()) {
                // 就绪但拿不到焦点（多为 Android 17 后台无 WIU 被拒）：保持就绪暂停，不占前台，
                // 等焦点恢复（GAIN）后再决定是否续播
                Diag.log(this, "⏸ 已就绪但未获得音频焦点，保持暂停");
                resumeOnFocusGain = true;
                setPlaying(false);
                leaveForeground(false);
            } else {
                resumeOnFocusGain = false;
                try {
                    m.start();
                    setPlaying(true);
                } catch (Exception e) {
                    // 异常状态下强行 start 会抛 IllegalStateException：不能让异常逃出回调导致进程崩溃
                    Diag.log(this, "✖ 就绪后启动失败：" + e);
                    prepared = false;
                    preparing = false;
                    setPlaying(false);
                }
            }
            // 世代健康取证：记下本世代 prepare 成功时刻与（续播 seek 后的）进度基线，
            // 供 OnError 判别紧随其后的 -38 是不是上一世代的延迟报错
            preparedGen = streamGen;
            preparedAtMs = System.currentTimeMillis();
            try { preparedPosMs = m.getCurrentPosition(); } catch (Exception ignored) { preparedPosMs = 0; }
            updateNotification();
        });
        mp.setOnCompletionListener(m -> { if(m==mp) onComplete(); });
        // 缓冲取证：播放中途网络跟不上时 MediaPlayer 会发 BUFFERING_START/END，原先没人记录、
        // 卡顿无据可查。现在写进播放诊断（开始位置、停顿时长、结束时缓冲百分比）
        mp.setOnInfoListener((m, what, extra) -> {
            if (what == MediaPlayer.MEDIA_INFO_BUFFERING_START) {
                bufferingSince = System.currentTimeMillis();
                int p = 0;
                try { p = m.getCurrentPosition() / 1000; } catch (Exception ignored) {}
                Diag.log(this, "🐌 开始缓冲（播放停顿）@ " + p + "s"
                        + (curFromCache ? "（本地缓存）" : "（在线流）"));
            } else if (what == MediaPlayer.MEDIA_INFO_BUFFERING_END) {
                long dur = bufferingSince > 0 ? System.currentTimeMillis() - bufferingSince : 0;
                bufferingSince = 0;
                Diag.log(this, "🐌 缓冲结束，停顿约 " + String.format(java.util.Locale.CHINA, "%.1f", dur / 1000.0)
                        + "s，缓冲进度 " + lastBufPct + "%");
            }
            return false;
        });
        mp.setOnBufferingUpdateListener((m, percent) -> lastBufPct = percent);
        mp.setOnErrorListener((m, what, extra) -> {
            if(m!=mp) return true;
            cancelWarm();
            // FLAC 软解播放中 MediaPlayer 是空闲的：它若迟发报错（多为上一首残留），
            // 与当前发声引擎无关，直接吞掉，绝不能让它触发恢复链误杀软解播放
            if (flacActive) {
                Diag.log(this, "（软解播放中，忽略系统播放器报错 what=" + what + " extra=" + extra + "）");
                return true;
            }
            // 播放器常在一次失败后连环补发好几条旧报错（典型 -38 连发），
            // 若不拦，后到的旧报错会把正在进行的恢复（降档/换址）误判成新失败甚至跳歌
            if (handlingError) {
                Diag.log(this, "（连环报错已忽略 what=" + what + " extra=" + extra + "）");
                return true;
            }
            // 陈旧报错串扰隔离：上一世代的流被 reset 后，框架可能迟发一条 -38，
            // 恰好落在新世代已成功 prepare、进度正在推进之后——那不是新流的错误。
            // 判据见 isStaleError：仅 -38、仅 prepare 成功后 3 秒内、每世代最多吞一次，
            // 其余报错一律走下面的恢复链，拿不准绝不吞。
            if (isStaleError(m, what)) {
                Diag.log(this, "（旧世代报错已忽略 what=" + what + " extra=" + extra
                        + "，当前世代已就绪且进度在推进）");
                return true;
            }
            // 降档护盾（v1.43.2）：软解刚降到 192K 的首轮 MP 尝试还没就绪就遭 -38——
            // isStaleError 只护「已就绪后」的迟发报错，这里补上就绪前的防线：同址
            // 干净直连重试一次（reset 后重拉同一 URL），不消耗备用/取址两级恢复链。
            // 触发面严格收窄：仅护盾布防中、仅 -38、仅布防 10 秒内、仅同一 playToken、
            // 仅播放器未在播；命中一次即解除，之后仍败走正常恢复链。
            if (downgradeShield && what == -38 && downgradeShieldToken == playToken
                    && System.currentTimeMillis() - downgradeShieldAtMs < 10000
                    && lastPlayUrl != null) {
                boolean mpPlaying = false;
                try { mpPlaying = m.isPlaying(); } catch (Exception ignored) {}
                if (!mpPlaying) {
                    downgradeShield = false;
                    Diag.log(this, "⛑ 降档护盾：首试遭 -38，同址干净重试一次");
                    if (tryStream(lastPlayUrl)) return true;
                    Diag.log(this, "⛑ 降档护盾：干净重试拉起失败，继续恢复链");
                }
            }
            handlingError = true;
            // 恢复链各分支都会 reset 重拉流、默认从头播：趁播放器还没 reset，先把当前
            // 进度按既有「重载续播」口径记进 player_state（pos/pos_bvid，与切音质原地
            // 重载同一通道），重拉 prepare 成功后 OnPrepared 命中同 bvid 会自动 seek
            // 回原进度续播（v1.42.4；此前恢复开播一律从头，用户听感是整首重来）。
            try {
                Track curTk = current();
                int p = m.getCurrentPosition();
                if (curTk != null && prepared && p > 3000) {
                    getSharedPreferences("player_state", MODE_PRIVATE).edit()
                            .putInt("pos", p).putString("pos_bvid", curTk.bvid).apply();
                    Diag.log(this, "⛑ 恢复链：已记进度 " + (p / 1000) + "s，重拉开播后从该处续播");
                }
            } catch (Exception ignored) {}
            if (curTee != null) { noTee = true; killTee(); }
            if (curFromCache && curCacheKey != null) {
                StreamCache.deleteKey(this, curCacheKey);
                curFromCache = false;
            }
            cancelWatchdog();
            Diag.log(this, "✖ 播放器报错 what=" + what + " extra=" + extra);
            // 高音质流（FLAC/杜比）报错：多半是设备解码不支持，先降到 192K AAC 重取一次，别直接跳歌
            if (("flac".equals(curStreamKind) || "dolby".equals(curStreamKind))
                    && !downgradeTried && refetchTrack != null) {
                if ("flac".equals(curStreamKind)) flacBad.add(refetchTrack.bvid);
                downgradeTried = true;
                activeTier = BiliApi.TIER_192K;
                Diag.log(this, "⛑ 恢复链：高音质流（" + curStreamKind + "）降到 192K 重试");
                fetchAndPlay(refetchTrack, playToken);
                return true;
            }
            // 主地址失败 -> 用备用 CDN 地址重试
            if (backupUrl != null && !backupTried) {
                backupTried = true;
                Diag.log(this, "⛑ 恢复链：走备用地址");
                if (tryStream(backupUrl)) return true;
                Diag.log(this, "⛑ 恢复链：备用地址拉起失败，继续下一环");
            }
            // 备用也不行 -> 重新取一次地址（换节点/刷新签名）再试
            if (!refetchTried && refetchTrack != null) {
                refetchTried = true;
                Diag.log(this, "⛑ 恢复链：重新取址（换节点/刷新签名）");
                api.invalidateMixin();
                fetchAndPlay(refetchTrack, playToken);
                return true;
            }
            Diag.log(this, "⛑ 恢复链走完仍失败");
            preparing = false;
            onPlayError("播放失败（错误码 " + what + "/" + extra + "），已自动跳下一首");
            return true;
        });
    }

    private boolean advancePrepared() {
        NextTrack n=warm;
        if(!canTransition(n)) return false;
        int mode=getMode();
        synchronized(queue) {
            int next=mode==MODE_SHUFFLE?shuffle.peek(queue.size(),index):index+1;
            if(next<0 || next>=queue.size() || queue.get(next)!=n.source) return false;
            MediaPlayer successor=transition.take(n);
            if(successor==null) return false;
            flushTraffic();
            flushStats();
            index=mode==MODE_SHUFFLE?shuffle.next(queue.size(),index):next;
            MediaPlayer old=mp;
            mp=successor;
            bindPlayer();
            old.release();
        }
        ++playToken;
        ++fetchSeq;
        killTee();
        cancelWarm();
        cancelWatchdog();
        Track t=n.source;
        t.cid=n.resolved.cid;
        t.durationSec=n.resolved.durationSec;
        queueDirty=true;
        activeTier=n.tier;
        actualTier=-1;
        if(n.urls.length>3) try { actualTier=Integer.parseInt(n.urls[3]); } catch(Exception ignored) {}
        availTiers=null;
        curStreamKind="aac";
        curCacheKey=null;
        lastPlayUrl=n.urls[0];
        backupUrl=n.urls.length>1?n.urls[1]:null;
        refetchTrack=t;
        backupTried=refetchTried=curFromCache=handlingError=downgradeTried=downgradeShield=false;
        noTee=true;
        failStreak=0;
        preparedGen=++streamGen;
        preparedAtMs=System.currentTimeMillis();
        preparedPosMs=getPosition();
        history.add(t);
        statPlay(t);
        fireTrack(t);
        setPlaying(true);
        persistState();
        updateNotification();
        return true;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        inst = this;
        Diag.log(this, "服务创建");
        api = new BiliApi(getApplicationContext());
        history = new HistoryDb(getApplicationContext());
        statsDb = new StatsDb(getApplicationContext());
        audioMgr = (AudioManager) getSystemService(AUDIO_SERVICE);
        mp = new MediaPlayer();
        mp.setWakeMode(getApplicationContext(), PowerManager.PARTIAL_WAKE_LOCK);
        mp.setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build());
        bindPlayer();
        watchdog.postDelayed(trafficTicker, 1000);
        initSession();
        // 歌词匹配到原歌名/歌手后（含手动锁定/换一版/解锁）：通知栏、媒体会话与悬浮岛即时跟着换
        Lyrics.setSongInfoListener(bvid -> refreshSongInfo(bvid));
        Lyrics.setEditListener(this::refreshVivoLyrics);

        createChannel();
        registerNotiCenterObserver();
        // 注意：这里不再无条件 startForeground（旧版常驻「点一首歌开始听吧」通知）。
        // Android 17 后台音频强化要求播放结束即退出前台、仅用户发起播放时进入前台；
        // 真正开播由 startTrack()/toggle() 走 enterForeground()（见下方）。
        restoreState();
        if (current() != null) {
            updateNotification();
            // 冷启动从存档恢复队列时不会走 fireTrack，歌词要在这里单独拉一次，
            // 否则面板有歌名没歌词，直到用户手动切歌
            loadVivoLyrics(current());
        }
        // 冷启动时存档队列是在这里恢复的（不走 fireTrack），补一次通知，
        // 否则小部件此时订阅拿到的仍是空列表
        try { VivoMusicBrowserService.onQueueChanged(); } catch (Exception ignored) {}
    }

    // ---------------- 对外控制 ----------------
    public void addListener(Listener l) { listeners.add(l); }
    public void removeListener(Listener l) { listeners.remove(l); }

    /**
     * 队列快照。必须返回拷贝：调用方之一是 vivo 小部件的 Binder 线程
     * （{@code VivoMusicBrowserService.onLoadChildren} 遍历它分页），而播放器会在主线程
     * {@link #playQueue} 里 clear+addAll 重建队列。直接返回内部 ArrayList 会让遍历方
     * 撞上 ConcurrentModificationException 或下标越界。
     */
    public List<Track> getQueue() {
        synchronized (queue) {
            return new ArrayList<>(queue);
        }
    }

    /** 当前是否处于 mediaPlayback 前台服务态（诊断/测试用） */
    public boolean isForegroundActive() { return fgActive; }

    /** 媒体会话 token：供 vivo 原子随身听协作通道（VivoMusicBrowserService）取用。
     *  框架 MediaBrowser 是在 Binder 回调 onConnect(root, session, extras) 里拿到它的，
     *  所以这里必须保证会话已建立；拿不到时协作通道连不上。 */
    public MediaSession.Token getSessionToken() { return session == null ? null : session.getSessionToken(); }

    /** BiliApi 实例：协作通道的收藏列表要用登录态。 */
    public BiliApi getApi() { return api; }
    public int getIndex() { return index; }
    public Track current() {
        // check-then-act 必须同锁：队列在重建之间缩水时，先判 size 再 get 会 IndexOutOfBoundsException
        synchronized (queue) {
            return index >= 0 && index < queue.size() ? queue.get(index) : null;
        }
    }
    public boolean isPlaying() { return playing; }
    /** 陈旧报错判据（MediaPlayer 不给错误标注世代，只能用健康证据等效隔离）：
     *  仅当四条同时成立才认定为上一世代的延迟报错——
     *  ①错误是 -38（框架状态类迟发报错的典型签名；IO 类 what=1 等真实数据错误不在此列）；
     *  ②当前世代已经成功 prepare（preparedGen==streamGen 且 prepared）；
     *  ③距 prepare 成功 ≤3 秒（迟发报错紧贴新流就绪到达，拖得越久越像新流自己的问题）；
     *  ④健康证据：播放器正在播放，或进度已越过 prepare 基线 150ms 以上。
     *  另加每世代最多吞一次的闸门：同世代第二条报错无论如何都走恢复链。 */
    private boolean isStaleError(MediaPlayer m, int what) {
        if (what != -38) return false;
        if (!prepared || preparedGen != streamGen) return false;
        if (staleSwallowedGen == streamGen) return false;
        if (System.currentTimeMillis() - preparedAtMs > 3000) return false;
        boolean playingNow = false;
        int pos = -1;
        try {
            playingNow = m.isPlaying();
            pos = m.getCurrentPosition();
        } catch (Exception ignored) {}
        if (!playingNow && pos < preparedPosMs + 150) return false;
        staleSwallowedGen = streamGen;
        return true;
    }

    public boolean isPrepared() { return prepared; }
    public int getMode() { return getSharedPreferences("player", MODE_PRIVATE).getInt("mode", MODE_SEQ); }
    public void cycleMode() {
        setMode((getMode() + 1) % 3);
    }
    // ---- v1.23.0 省流量：旋转缓存 + 流量统计 ----
    private TeeDataSource curTee;
    private String curCacheKey;
    private boolean curFromCache;
    private boolean noTee;
    private long trafficSession = 0;
    private long trafficDirty = 0;
    private static final int[] TRAFFIC_KBPS = {64, 132, 192, 1000, 640};
    private boolean playbackCbRegistered = false;
    private android.media.AudioManager.AudioPlaybackCallback playbackCb;

    /** 系统「当前活跃播放」列表非空 = 有应用正在出声（暂停的播放器不在活跃列表里）。
     *  顺带注册一次播放变化回调：对方停播的那一刻事件驱动地恢复，比轮询更及时。
     *  查不到一律保守认为有，宁可不恢复也不误恢复。 */
    private boolean otherAudioActive() {
        try {
            if (audioMgr == null) return true;
            if (!playbackCbRegistered) {
                playbackCb = new AudioManager.AudioPlaybackCallback() {
                    @Override
                    public void onPlaybackConfigChanged(
                            java.util.List<android.media.AudioPlaybackConfiguration> configs) {
                        if (islandYield && !playing && (configs == null || configs.isEmpty())) {
                            islandYield = false;
                            Diag.log(PlayerService.this, "🫧 对方已停播（未归还焦点），悬浮岛自动恢复");
                            refreshIsland();
                            refreshSbLyrics();
                        }
                    }
                };
                audioMgr.registerAudioPlaybackCallback(playbackCb, watchdog);
                playbackCbRegistered = true;
            }
            java.util.List<android.media.AudioPlaybackConfiguration> cs =
                    audioMgr.getActivePlaybackConfigurations();
            if (cs == null) return true;
            return !cs.isEmpty();
        } catch (Exception e) {
            return true;
        }
    }

    private final Runnable trafficTicker = new Runnable() {
        @Override public void run() {
            try {
                warmNext();
                if (islandYield && !playing && !otherAudioActive()) {
                    islandYield = false;
                    Diag.log(PlayerService.this, "🫧 对方已停播（未归还焦点），悬浮岛自动恢复");
                    refreshIsland();
                    refreshSbLyrics();
                }
                if (playing && prepared && !curFromCache) {
                    int t = actualTier >= 0 ? actualTier : activeTier;
                    long add = TRAFFIC_KBPS[Math.max(0, Math.min(4, t))] * 1000L / 8;
                    trafficSession += add;
                    trafficDirty += add;
                }
                if (playing && prepared) {
                    statPendingSec++;
                    if (statPendingSec >= 15) flushStats();
                    // 面板歌词跟随：每秒算一次当前行，只有换行时才真的下发
                    tickVivoLyrics();
                }
            } catch (Exception ignored) {}
            watchdog.postDelayed(this, 1000);
        }
    };

    public static final String[] QUALITY_NAMES = {
            "64K 省流", "132K 标准", "192K 高清", "Hi-Res 无损（需大会员）", "杜比全景声（需大会员）"};

    /** 音质档位 0-4，默认 192K(2)；旧版 lowq=true 的用户映射到 64K(0) */
    public int getQualityTier() {
        android.content.SharedPreferences pf = getSharedPreferences("player", MODE_PRIVATE);
        if (pf.contains("quality_tier")) return Math.max(0, Math.min(4, pf.getInt("quality_tier", 2)));
        return pf.getBoolean("lowq", false) ? 0 : 2;
    }

    public void setQualityTier(int tier) {
        getSharedPreferences("player", MODE_PRIVATE).edit()
                .putInt("quality_tier", Math.max(0, Math.min(4, tier))).apply();
        sessionTier = -1; // 改默认设置时，清掉播放页的临时档位
    }

    /** 本次生效的请求档位：播放页临时档位优先于设置里的默认档位 */
    public int getEffectiveTier() {
        return sessionTier >= 0 ? sessionTier : getQualityTier();
    }

    /** 播放页切档：只记在内存里的临时请求，不写设置；重启 App 后回到默认档位 */
    public void setSessionTier(int tier) {
        sessionTier = Math.max(0, Math.min(4, tier));
    }

    public boolean hasSessionTier() { return sessionTier >= 0; }

    /** 本首歌实际在播的档位（-1=还没取到流） */
    public int getActualTier() { return actualTier; }

    /** 本首歌可用的档位集合（null=未知） */
    public boolean[] getAvailTiers() { return availTiers; }

    /** 设置里切换音质后调用：当前歌曲原地以新档位重载，进度与播放/暂停状态都保持 */
    public void applyQualityChange() {
        Track t = current();
        if (t == null) return;
        if (!prepared && !playing && !preparing) return; // 还没播过：新档位下次播放自然生效
        int pos = 0;
        try { pos = prepared ? getPosition() : 0; } catch (Exception ignored) {}
        if (pos > 3000) {
            getSharedPreferences("player_state", MODE_PRIVATE).edit()
                    .putInt("pos", pos).putString("pos_bvid", t.bvid).apply();
        }
        restartPaused = !playing;
        Diag.log(this, "🔀 音质切换为「" + QUALITY_NAMES[getEffectiveTier()] + "」，当前歌曲原地重载（进度 " + (pos / 1000) + "s）");
        startTrack();
    }

    public int getPosition() {
        if (flacActive && flac != null) return flac.getPositionMs();
        try { return prepared ? mp.getCurrentPosition() : 0; } catch (Exception e) { return 0; }
    }
    public int getDuration() {
        if (flacActive && flac != null) {
            int d = flac.getDurationMs();
            if (d > 0) return d;
            Track t = current();
            return t != null ? t.durationSec * 1000 : 0;
        }
        try { return prepared ? mp.getDuration() : 0; } catch (Exception e) { return 0; }
    }
    public void seekTo(int ms) {
        cancelWarm();
        if (ms < 0) ms = 0;
        // seekTo 可能异步完成：用目标位置立即更新面板，而不是读到跳转前的进度。
        if (flacActive && flac != null) {
            flac.seekTo(ms); publishState();
            publishVivoLyrics(ms);
            return;
        }
        if (prepared) {
            mp.seekTo(ms); publishState();
            publishVivoLyrics(ms);
        }
    }

    public void playQueue(List<Track> tracks, int start) {
        // 防御 null：下面会先 clear 再 addAll，若 tracks 为 null 则队列被清空后立刻 NPE，
        // 播放状态和存档一起坏掉（target 的计算已在防 null，这里漏了）。
        if (tracks == null) return;
        Track target = start >= 0 && start < tracks.size() ? tracks.get(start) : null;
        Track cur = current();
        if (target != null && cur != null && target.bvid != null && target.bvid.equals(cur.bvid)
                && preparing && sameQueue(tracks)) {
            Diag.log(this, "（重复点播已合并：这首正在加载中）");
            return;
        }
        // 与 getQueue() 共用 queue 作为锁：小部件 Binder 线程正在拷贝队列做分页时，
        // 不能让它看到 clear() 之后、addAll() 之前的半空状态
        synchronized (queue) {
            shuffle.reset();
            queue.clear();
            for (Track t : tracks) if (t != null) queue.add(t);
            queueDirty = true;
            // 起始下标也在锁内算：锁外读 size 时队列可能正被另一路 playQueue 重建
            index = queue.isEmpty() ? -1 : Math.max(0, Math.min(start, queue.size() - 1));
        }
        startTrack();
        // 整份队列被替换（不只是切歌），显式通知一次；fireTrack 也会通知，两处都留着更保险
        try { VivoMusicBrowserService.onQueueChanged(); } catch (Exception ignored) {}
    }

    private boolean sameQueue(List<Track> tracks) {
        // 无锁遍历会在队列重建（clear+addAll）中途撞上缩水：size 对上后 get 越界
        synchronized (queue) {
            if (tracks.size() != queue.size()) return false;
            for (int i = 0; i < tracks.size(); i++) {
                // 队列元素可能为 null（分页侧 pageItems 已按 null 跳过），这里同样要防，
                // 否则比较"是否同一队列"时会先崩在 .bvid 上
                Track ta = tracks.get(i), tb = queue.get(i);
                String a = ta == null ? null : ta.bvid, b = tb == null ? null : tb.bvid;
                if (a == null ? b != null : !a.equals(b)) return false;
            }
            return true;
        }
    }

    public void playAt(int i) {
        synchronized (queue) {
            if (i < 0 || i >= queue.size()) return;
            shuffle.reset();
            index = i;
        }
        startTrack();
    }

    void playFromVivo(String mediaId) {
        synchronized (queue) {
            int target = VivoMusicBrowserService.resolveCurrentMediaId(mediaId, queue);
            if (target < 0) {
                sendVivoError("vivomusicmix.media.action.GET_LIST", 201);
                return;
            }
            shuffle.reset();
            index = target;
        }
        startTrack();
    }

    public void toggle() {
        if (current() == null) {
            // 服务可能被系统杀掉重建过：先尝试从存档恢复队列
            restoreState();
            if (current() == null) {
                fireError("播放队列已失效，重新点一首歌吧");
                return;
            }
        }
        if (preparing) {
            if (System.currentTimeMillis() - prepareStartAt > 12000) {
                Diag.log(this, "⚠️ 加载卡死自检触发，强制重建");
                playToken++;
                preparing = false;
                prepared = false;
                startTrack();
            } else {
                Diag.log(this, "（点播放被忽略：正在加载中）");
            }
            return;
        }
        if (!prepared) { startTrack(); return; }
        if (playing) {
            // 用户暂停：暂停输出、归还焦点、退出前台（detach 保留通知，锁屏/通知仍可继续控制）
            pauseByUser();
            return;
        }
        // 恢复播放：Android 17 起需要先能进入前台服务（WIU）并拿到音频焦点，两者失败都不假装在播
        if (!enterForeground()) {
            Diag.log(this, "▶ 恢复播放失败：无法进入前台播放服务（Android 17 后台限制）");
            fireError("无法在后台恢复播放，请打开 Apollo 后再点播放");
            return;
        }
        if (!requestFocus()) {
            Diag.log(this, "▶ 恢复播放失败：未获得音频焦点（Android 17 后台限制）");
            fireError("无法获取音频焦点，请打开 Apollo 后再点播放");
            leaveForeground(false);
            return;
        }
        resumeOnFocusGain = false;
        if (flacActive && flac != null) {
            try { flac.play(); setPlaying(true); } catch (Exception ignored) {}
            updateNotification();
            return;
        }
        try {
            mp.start();
            setPlaying(true);
        } catch (IllegalStateException e) {
            // 播放器状态异常（常见于系统冻结/恢复后）：整首重建
            prepared = false;
            startTrack();
            return;
        }
        updateNotification();
    }

    /** 用户主动暂停：暂停引擎、归还焦点、退出前台（保留通知以维持媒体控制面）。 */
    private void pauseByUser() {
        pauseEngine();
        abandonFocus();
        leaveForeground(false);
    }

    /** 暂停当前播放引擎并同步状态（不处理焦点/前台；由调用方决定是否退出前台）。 */
    private void pauseEngine() {
        cancelWarm();
        try {
            if (flacActive && flac != null) flac.pause();
            else if (prepared) mp.pause();
        } catch (Exception ignored) {}
        setPlaying(false);
        persistPos();
        updateNotification();
    }

    public void next(boolean manual) {
        final int mode = getMode();
        boolean finish = false;
        synchronized (queue) {
            int size = queue.size();
            if (size == 0) return;
            if (mode == MODE_SHUFFLE && size > 1) {
                index = shuffle.next(size,index);
            } else {
                index++;
                if (index >= size) {
                    if (manual) {
                        index = 0;
                    } else {
                        // 顺序播到最后一首结束：真正播完了，结束会话并退出前台（Android 17 要求）
                        index = size - 1;
                        finish = true;
                    }
                }
            }
        }
        if (finish) { finishPlayback(); return; }
        startTrack();
    }

    public void prev() {
        if (getMode() != MODE_SHUFFLE && getPosition() > 3000) { seekTo(0); return; }
        synchronized (queue) {
            if (queue.isEmpty()) return;
            if (index < 0 || index >= queue.size()) index = 0;
            else if (getMode()==MODE_SHUFFLE) index = shuffle.previous(queue.size(), index);
            else index = (index - 1 + queue.size()) % queue.size();
        }
        startTrack();
    }

    // ---------------- 内部 ----------------
    private void startTrack() {
        transition.cancel();
        final Track t = current();
        if (t == null) return;
        // 开播前置门槛（Android 17 后台音频强化）：先进入 mediaPlayback 前台服务、再拿音频焦点。
        // 任一失败都不启动加载/解码，避免无 WIU 时 AudioTrack 被静音却显示「正在播放」的假状态。
        if (!enterForeground()) {
            Diag.log(this, "▶ 无法进入前台播放服务，取消播放（需应用可见或用户操作触发）");
            fireError("无法在后台开始播放，请打开 Apollo 后再试");
            setPlaying(false);
            return;
        }
        if (!requestFocus()) {
            Diag.log(this, "▶ 未获得音频焦点，取消播放（Android 17 后台播放限制）");
            fireError("无法获取音频焦点，请打开 Apollo 后再试");
            setPlaying(false);
            leaveForeground(false);
            return;
        }
        final int token = ++playToken;
        prepared = false;
        preparing = true;
        prepareStartAt = System.currentTimeMillis();
        Diag.log(this, "▶ 开始加载：" + t.title);
        backupUrl = null;
        backupTried = false;
        refetchTried = false;
        refetchTrack = t;
        killTee();
        killFlac();
        curFromCache = false;
        noTee = false;
        activeTier = resolveActiveTier();
        if (warm != null) {
            if (!warm.valid(t,activeTier) || warm.urls == null || !allowWarmup()) cancelWarm();
            else if (t.cid == 0) {
                t.cid = warm.resolved.cid;
                t.durationSec = warm.resolved.durationSec;
                queueDirty = true;
            }
        }
        ImgLoader.meteredSmall = isMeteredNet();
        curStreamKind = "aac";
        actualTier = -1;
        availTiers = null;
        downgradeTried = false;
        cancelWatchdog();
        try { mp.reset(); } catch (Exception ignored) {}
        setPlaying(false);
        fireTrack(t);
        updateNotification();
        persistState();
        armStall();
        resolveAndPlay(t, token, false);
    }

    /** 取 cid（缺时）后取播放地址；失败时刷新签名重试一次 */
    private void resolveAndPlay(final Track t, final int token, final boolean retried) {
        if (t.cid == 0) {
            api.view(t.bvid, new BiliApi.Cb<Track>() {
                @Override public void onOk(Track full) {
                    if (token != playToken) return;
                    t.cid = full.cid;
                    t.title = full.title;
                    t.cover = full.cover;
                    t.author = full.author;
                    t.durationSec = full.durationSec;
                    synchronized (queue) { queueDirty = true; }
                    fireTrack(t);
                    history.add(t);
                    statPlay(t);
                    fetchAndPlay(t, token);
                }
                @Override public void onErr(String msg) {
                    if (token != playToken) return;
                    if (!retried) {
                        api.invalidateMixin();
                        resolveAndPlay(t, token, true);
                    } else {
                        preparing = false;
                        onPlayError(msg);
                    }
                }
            });
        } else {
            history.add(t);
            statPlay(t);
            fetchAndPlay(t, token);
        }
    }

    private void fetchAndPlay(final Track t, final int token) {
        prepareStartAt = System.currentTimeMillis();
        final long fetchStart = System.currentTimeMillis();
        final int seq = ++fetchSeq;
        final NextTrack cached = warm != null && warm.valid(t,activeTier) && warm.urls != null ? warm : null;
        cancelWarm();
        BiliApi.Cb<String[]> callback = new BiliApi.Cb<String[]>() {
            @Override public void onOk(String[] urls) {
                if (token != playToken || seq != fetchSeq) return;
                if (urls == null || urls.length == 0 || urls[0] == null || urls[0].isEmpty()) {
                    // 取址返回结构异常（如缺播放直链）：走正常失败链，别在 TeeDataSource/Uri.parse 处 NPE
                    preparing = false;
                    onPlayError("没拿到有效的播放地址");
                    return;
                }
                Diag.log(PlayerService.this, "🔗 取址完成（" + ((System.currentTimeMillis() - fetchStart) + 500) / 1000 + " 秒）");
                backupUrl = urls.length > 1 ? urls[1] : null;
                lastPlayUrl = urls[0];
                curStreamKind = urls.length > 2 && urls[2] != null ? urls[2] : "aac";
                if (urls.length > 3 && urls[3] != null) {
                    try { actualTier = Integer.parseInt(urls[3]); } catch (Exception ignored) {}
                }
                if (urls.length > 4 && urls[4] != null && !urls[4].isEmpty()) {
                    boolean[] av2 = new boolean[5];
                    for (String part : urls[4].split(",")) {
                        try { int rr = Integer.parseInt(part.trim()); if (rr >= 0 && rr <= 4) av2[rr] = true; }
                        catch (Exception ignored) {}
                    }
                    availTiers = av2;
                }
                // FLAC 改走应用内软解（v1.43.0）：不再经过系统 MediaPlayer，也就不再受
                // 「已知放不动」（系统解码器拒播）的历史结论影响——flacBad 语义顺延：
                // 只有软解也失败过的歌（flacSoftBad）才跳过软解、直落 192K。
                if ("flac".equals(curStreamKind) && flacSoftBad.contains(t.bvid) && !downgradeTried) {
                    downgradeTried = true;
                    activeTier = BiliApi.TIER_192K;
                    Diag.log(PlayerService.this, "⏭ 这首歌的 FLAC 软解已知失败，直接用 192K");
                    fetchAndPlay(t, token);
                    return;
                }
                final boolean flacKind = "flac".equals(curStreamKind);
                final int tierKey = actualTier >= 0 ? actualTier : activeTier;
                // 捕获成本次的局部常量：下载完成回调发生在切歌之后时，字段 curCacheKey 已经
                // 指向新歌，绝不能拿它去转正旧歌的缓存文件（会把新歌未下完的 .part 提前转正）
                final String cacheKey = StreamCache.key(t.bvid, tierKey);
                curCacheKey = cacheKey;
                java.io.File hit = noTee && !flacKind ? null : StreamCache.hitFile(PlayerService.this, cacheKey);
                if (hit != null) {
                    curFromCache = true;
                    Diag.log(PlayerService.this, "💾 本地缓存播放（0 流量）");
                    if (flacKind) { startFlac(t, token, null, hit); return; }
                    if (!tryStreamFile(hit)) {
                        preparing = false;
                        onPlayError("播放器异常");
                    }
                    return;
                }
                curFromCache = false;
                if (!noTee || flacKind) {
                    curTee = new TeeDataSource(PlayerService.this, urls[0], streamHeaders(),
                            StreamCache.partFile(PlayerService.this, cacheKey),
                            new TeeDataSource.Done() {
                                @Override public void onComplete(java.io.File f) {
                                    StreamCache.finish(PlayerService.this, cacheKey);
                                    Diag.log(PlayerService.this, "💾 已缓存（再播/循环 0 流量）：" + t.title);
                                }
                                @Override public void onFail() {}
                            }, cached);
                    if (flacKind) { startFlac(t, token, curTee, null); return; }
                    if (tryStreamTee(curTee)) return;
                    killTee();
                }
                if (!tryStream(urls[0])) {
                    preparing = false;
                    onPlayError("播放器异常");
                }
            }
            @Override public void onErr(String msg) {
                if (token != playToken || seq != fetchSeq) return;
                Diag.log(PlayerService.this, "✖ 取地址失败：" + msg);
                // 取址失败（常见于风控抖动）：刷新签名后重试一次
                if (!refetchTried) {
                    refetchTried = true;
                    api.invalidateMixin();
                    fetchAndPlay(t, token);
                    return;
                }
                preparing = false;
                onPlayError(msg);
            }
        };
        if (cached != null) callback.onOk(cached.urls);
        else api.playUrl(t,activeTier,callback);
    }

    private Map<String, String> streamHeaders() {
        Map<String, String> headers = new HashMap<>();
        headers.put("Referer", "https://www.bilibili.com");
        headers.put("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36");
        return headers;
    }

    private void killTee() {
        if (curTee != null) {
            curTee.abort();
            curTee = null;
        }
    }

    private void killFlac() {
        FlacEngine e = flac;
        flac = null;
        flacActive = false;
        if (e != null) e.stop();
    }

    /** FLAC 软解起播（v1.43.0）：tee 在线流或本地缓存文件二选一喂 FlacEngine，
     *  MediaPlayer 全程空闲；引擎的就绪/结束/失败回调都切回主线程走既有状态机，
     *  与 MediaPlayer 路径共用同一套 prepared/playing/世代/恢复语义，杜绝双引擎出声。 */
    private void startFlac(final Track t, final int token, final TeeDataSource tee, final java.io.File file) {
        killFlac();
        flacActive = true;
        flacHandlingError = false;
        streamGen++;
        handlingError = false;
        prepareStartAt = System.currentTimeMillis();
        Diag.log(this, "🎧 FLAC 改走应用内软解（" + (file != null ? "本地缓存文件" : "在线流") + "）");
        final FlacEngine[] engBox = new FlacEngine[1];
        FlacEngine eng = new FlacEngine(getApplicationContext(), new FlacEngine.Callback() {
            @Override public void onReady(final int durationMs, int rate, int ch, int depth) {
                watchdog.post(() -> {
                    if (token != playToken || flac != engBox[0]) return;
                    prepared = true;
                    preparing = false;
                    cancelWatchdog();
                    Diag.log(PlayerService.this, "✔ 已就绪开播");
                    // 与 MediaPlayer 就绪同一口径：恢复/重载续播回到上次进度
                    try {
                        android.content.SharedPreferences ps = getSharedPreferences("player_state", MODE_PRIVATE);
                        Track cur = current();
                        if (cur != null && cur.bvid != null && cur.bvid.equals(ps.getString("pos_bvid", ""))) {
                            int pos = ps.getInt("pos", 0);
                            if (pos > 3000 && (durationMs <= 0 || pos < durationMs)) engBox[0].seekTo(pos);
                        }
                        ps.edit().remove("pos").remove("pos_bvid").apply();
                    } catch (Exception ignored) {}
                    failStreak = 0;
                    preparedGen = streamGen;
                    preparedAtMs = System.currentTimeMillis();
                    preparedPosMs = 0;
                    if (restartPaused) {
                        restartPaused = false;
                        setPlaying(false);
                        resumeOnFocusGain = false;
                        abandonFocus();
                        leaveForeground(false);
                    } else if (resumeOnFocusGain && !focusHeld) {
                        Diag.log(PlayerService.this, "⏸ 软解已就绪，等待音频焦点恢复后自动续播");
                        setPlaying(false);
                    } else if (!focusHeld && !requestFocus()) {
                        Diag.log(PlayerService.this, "⏸ 软解已就绪但未获得音频焦点，保持暂停");
                        resumeOnFocusGain = true;
                        setPlaying(false);
                        leaveForeground(false);
                    } else {
                        resumeOnFocusGain = false;
                        engBox[0].play();
                        setPlaying(true);
                    }
                    updateNotification();
                });
            }
            @Override public void onEnded() {
                watchdog.post(() -> { if (flac == engBox[0] && flacActive) onComplete(); });
            }
            @Override public void onError(final String why) {
                watchdog.post(() -> { if (flac == engBox[0]) handleFlacError(why); });
            }
        });
        engBox[0] = eng;
        flac = eng;
        armStall();
        eng.start(tee, file);
    }

    /** FLAC 软解失败处理（主线程）：记仇（软解+系统两本账都记）、删坏缓存、记进度，
     *  未降过档就降 192K 走 MediaPlayer 老链重拉；已降过档则按播放失败跳歌。 */
    private void handleFlacError(String why) {
        if (!flacActive || flacHandlingError) return;
        flacHandlingError = true;
        Track t = current();
        int pos = 0;
        try { pos = getPosition(); } catch (Exception ignored) {}
        Diag.log(this, "🎧 FLAC 软解失败：" + why);
        if (curFromCache && curCacheKey != null) {
            StreamCache.deleteKey(this, curCacheKey);
            curFromCache = false;
        }
        killFlac();
        noTee = true;   // 与 MediaPlayer 报错链同口径：tee 已不可信，降档重拉走直连
        killTee();
        cancelWatchdog();
        if (t != null && !downgradeTried) {
            flacSoftBad.add(t.bvid);
            flacBad.add(t.bvid);
            downgradeTried = true;
            activeTier = BiliApi.TIER_192K;
            if (prepared && pos > 3000) {
                getSharedPreferences("player_state", MODE_PRIVATE).edit()
                        .putInt("pos", pos).putString("pos_bvid", t.bvid).apply();
                Diag.log(this, "⛑ 恢复链：已记进度 " + (pos / 1000) + "s，降档重拉后从该处续播");
            }
            Diag.log(this, "⛑ 恢复链：FLAC 软解失败，降到 192K 重试");
            // 降档现场卫生（v1.43.2）：AudioTrack 已由 killFlac 同步 release；这里再
            // 清掉软解时代的 prepared（否则看门狗会误以为新尝试已就绪而失联），
            // 并布防降档护盾，保住首轮 MP 尝试不被一条状态类 -38 直接连穿跳歌
            prepared = false;
            downgradeShield = true;
            downgradeShieldAtMs = System.currentTimeMillis();
            downgradeShieldToken = playToken;
            Diag.log(this, "⛑ 降档护盾已布防（首轮 MP 尝试若遭 -38，可同址干净重试一次）");
            preparing = true;
            prepareStartAt = System.currentTimeMillis();
            fetchAndPlay(t, playToken);
        } else {
            preparing = false;
            onPlayError("播放失败（FLAC 软解失败），已自动跳下一首");
        }
    }

    private boolean tryStreamFile(java.io.File f) {
        try {
            killTee();
            mp.reset();
            mp.setDataSource(f.getAbsolutePath());
            mp.prepareAsync();
            streamGen++;
            handlingError = false;
            prepareStartAt = System.currentTimeMillis();
            armStall();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private boolean tryStreamTee(TeeDataSource ds) {
        try {
            mp.reset();
            mp.setDataSource(ds);
            mp.prepareAsync();
            streamGen++;
            handlingError = false;
            prepareStartAt = System.currentTimeMillis();
            armStall();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** 当前是否计费网络（流量） */
    public boolean isMeteredNet() {
        try {
            android.net.ConnectivityManager cm =
                    (android.net.ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            return cm == null || cm.isActiveNetworkMetered();
        } catch (Exception e) {
            return true;
        }
    }

    /** 省流量总闸开着且在流量网络：降档/跳封面等策略的总条件 */
    public boolean meteredSaveOn() {
        return getSharedPreferences("player", MODE_PRIVATE).getBoolean("metered_cap_on", true)
                && isMeteredNet();
    }

    /** 本次请求档位：流量网络下按设置上限自动降档 */
    private int resolveActiveTier() {
        int req = getEffectiveTier();
        android.content.SharedPreferences pf = getSharedPreferences("player", MODE_PRIVATE);
        if (pf.getBoolean("metered_cap_on", true) && isMeteredNet()) {
            int cap = pf.getInt("metered_cap_tier", 1);
            int eff = Math.min(req, cap);
            if (eff < req) {
                Diag.log(this, "📶 流量网络：音质自动降为「" + QUALITY_NAMES[eff] + "」（省流量上限）");
            }
            return eff;
        }
        return req;
    }

    // ---- 流量估算统计（按实际档位×时长，缓存命中记 0） ----
    private String trafficMonthKey() {
        return "m_" + new java.text.SimpleDateFormat("yyyyMM", java.util.Locale.CHINA)
                .format(new java.util.Date());
    }

    /** 播放统计：新一首开始时记 +1 次，并把上一首累计的秒数结清 */
    private void statPlay(final Track t) {
        flushStats();
        statTrack = t;
        statPendingSec = 0;
        STAT_EXEC.execute(() -> { try { statsDb.recordPlay(t); } catch (Exception ignored) {} });
    }

    private void flushStats() {
        final Track t = statTrack;
        final int sec = statPendingSec;
        statPendingSec = 0;
        if (statsDb == null || t == null || sec <= 0) return;
        STAT_EXEC.execute(() -> { try { statsDb.addSeconds(t, sec); } catch (Exception ignored) {} });
    }

    private void flushTraffic() {
        if (trafficDirty <= 0) return;
        android.content.SharedPreferences tp = getSharedPreferences("traffic", MODE_PRIVATE);
        String k = trafficMonthKey();
        tp.edit().putLong(k, tp.getLong(k, 0) + trafficDirty).apply();
        trafficDirty = 0;
    }

    public long trafficSessionBytes() { return trafficSession; }

    public long trafficMonthBytes() {
        flushTraffic();
        return getSharedPreferences("traffic", MODE_PRIVATE).getLong(trafficMonthKey(), 0);
    }

    public void resetTrafficMonth() {
        trafficDirty = 0;
        trafficSession = 0;
        getSharedPreferences("traffic", MODE_PRIVATE).edit()
                .putLong(trafficMonthKey(), 0).apply();
    }

    private boolean tryStream(String url) {
        try {
            killTee();
            mp.reset();
            mp.setDataSource(getApplicationContext(), android.net.Uri.parse(url), streamHeaders());
            mp.prepareAsync();
            streamGen++;
            handlingError = false;
            prepareStartAt = System.currentTimeMillis();
            armStall();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** 加载看门狗：从 startTrack 起全程巡检（取 cid -> 取址 -> prepare）。
     *  流阶段主节点 6 秒没就绪就提前切备用节点；12 秒无进展走完整回收链
     *  （备用地址 -> 重新解析取址 -> 报错跳歌）。 */
    private void armStall() {
        cancelWatchdog();
        final int token = playToken;
        watchdogTask = () -> {
            if (token != playToken || prepared || !preparing) return;
            long idle = System.currentTimeMillis() - prepareStartAt;
            if (flacActive) {
                // FLAC 软解起播巡检：软解失败有自己的回调，这里只兜「迟迟不就绪」，
                // 绝不走下面 MediaPlayer 的切备节点/重取址分支（会与软解双引擎出声）
                if (idle >= 15000) {
                    Diag.log(this, "⏱ FLAC 软解 15 秒未就绪，走软解失败处理");
                    handleFlacError("起播超时");
                } else {
                    watchdog.postDelayed(watchdogTask, 3000);
                }
                return;
            }
            if (backupUrl != null && !backupTried && idle >= 6000) {
                Diag.log(this, "⏩ 主节点 6 秒没动静，提前切备用节点");
                backupTried = true;
                prepareStartAt = System.currentTimeMillis();
                if (tryStream(backupUrl)) return;
            }
            if (idle < 12000) {
                watchdog.postDelayed(watchdogTask, 3000);
                return;
            }
            Diag.log(this, "⏱ 卡死回收触发（已 " + (idle / 1000) + " 秒无进展）");
            prepareStartAt = System.currentTimeMillis();
            if (backupUrl != null && !backupTried) {
                backupTried = true;
                if (tryStream(backupUrl)) return;
            }
            if (!refetchTried && refetchTrack != null) {
                refetchTried = true;
                api.invalidateMixin();
                resolveAndPlay(refetchTrack, token, true);
                return;
            }
            preparing = false;
            onPlayError("加载超时，已自动跳下一首");
        };
        watchdog.postDelayed(watchdogTask, 3000);
    }

    private void cancelWatchdog() {
        if (watchdogTask != null) {
            watchdog.removeCallbacks(watchdogTask);
            watchdogTask = null;
        }
    }

    public String debugState() {
        Track t = current();
        return "队列 " + queue.size() + " 首 · 第 " + (index + 1) + " 首\n"
                + "当前：" + (t == null ? "无" : t.title) + "\n"
                + "prepared=" + prepared + " preparing=" + preparing
                + " playing=" + playing + " 连败=" + failStreak
                + "\n音质档位=" + QUALITY_NAMES[getEffectiveTier()] + " 实际流=" + curStreamKind + (actualTier >= 0 ? "（实际" + QUALITY_NAMES[actualTier] + "）" : "");
    }

    // ---------------- 状态持久化（防系统杀服务后队列丢失） ----------------
    private void persistState() {
        android.content.SharedPreferences prefs = getSharedPreferences("player_state", MODE_PRIVATE);
        // 脏位、序号与快照一次取完：锁外 new ArrayList<>(queue) 会在重建中途拷到半空队列，
        // 也可能撞上 ConcurrentModificationException
        final int selected;
        final List<Track> snapshot;
        final int epoch;
        synchronized (queue) {
            selected = index;
            if (!queueDirty) {
                snapshot = null;
                epoch = queueEpoch;
            } else {
                queueDirty = false;
                epoch = ++queueEpoch;
                snapshot = new ArrayList<>(queue);
            }
        }
        if (snapshot == null) {
            // 通过同一队列落盘，避免新的索引与旧收藏夹的 JSON 暂时配错。
            QUEUE_IO.execute(() -> {
                if (epoch == queueEpoch) prefs.edit().putInt("index", selected).apply();
            });
            return;
        }
        QUEUE_IO.execute(() -> {
            try {
                if (epoch != queueEpoch) return;
                JSONArray arr = new JSONArray();
                for (Track t : snapshot) {
                    JSONObject o = new JSONObject();
                    o.put("bvid", t.bvid);
                    o.put("cid", t.cid);
                    o.put("title", t.title);
                    o.put("cover", t.cover);
                    o.put("author", t.author);
                    o.put("duration", t.durationSec);
                    arr.put(o);
                }
                if (epoch == queueEpoch) prefs.edit()
                        .putString("queue_json", arr.toString())
                        .putInt("index", selected)
                        .apply();
            } catch (Exception ignored) {}
        });
    }

    private void persistPos() {
        try {
            Track t = current();
            if (t == null) return;
            getSharedPreferences("player_state", MODE_PRIVATE).edit()
                    .putInt("pos", getPosition())
                    .putString("pos_bvid", t.bvid)
                    .apply();
        } catch (Exception ignored) {}
    }

    private void restoreState() {
        if (!queue.isEmpty()) return;
        try {
            android.content.SharedPreferences ps = getSharedPreferences("player_state", MODE_PRIVATE);
            String json = ps.getString("queue_json", null);
            if (json == null) return;
            JSONArray arr = new JSONArray(json);
            List<Track> restored = new ArrayList<>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                Track t = new Track();
                t.bvid = o.optString("bvid");
                t.cid = o.optLong("cid");
                t.title = o.optString("title");
                t.cover = o.optString("cover");
                t.author = o.optString("author");
                t.durationSec = o.optInt("duration");
                if (!t.bvid.isEmpty()) restored.add(t);
            }
            if (!restored.isEmpty()) {
                // 与 getQueue() 共用 queue 锁，避免 Binder 线程拷贝到"只加了一半"的队列；
                // 为空判断与下标计算也在锁内，防止两路恢复同时通过入口检查后重复追加
                synchronized (queue) {
                    if (queue.isEmpty()) {
                        queue.addAll(restored);
                        index = Math.max(0, Math.min(ps.getInt("index", 0), queue.size() - 1));
                        prepared = false;
                    }
                }
            }
        } catch (Exception ignored) {}
    }

    private void onComplete() {
        if(advancePrepared()) return;
        transition.cancel();
        setPlaying(false);
        if (stopAfter) { sleep(0); prepared=false; finishPlayback(); return; }
        if (getMode() == MODE_LOOP) {
            startTrack();
        } else {
            next(false);
        }
    }

    private void onPlayError(String msg) {
        preparing = false;
        handlingError = false;
        fireError(msg);
        Diag.log(this, "✖ 播放失败：" + msg);
        failStreak++;
        boolean skip = false;
        synchronized (queue) {
            int size = queue.size();
            if (failStreak < size && size > 1) {
                index = getMode()==MODE_SHUFFLE ? shuffle.next(size,index) : (index+1)%size;
                skip = true;
            }
        }
        if (skip) {
            startTrack();
        } else {
            // 不可恢复：结束这次播放会话（退出前台、归还焦点、移除通知）
            failStreak = 0;
            finishPlayback();
        }
    }

    private void setPlaying(boolean p) {
        playing = p;
        if (p) try { effects.attach(audioSession()); } catch (RuntimeException ignored) {}
        if (p && islandYield) {
            islandYield = false;
            refreshIsland();
            refreshSbLyrics();
        }
        if (!p) { flushTraffic(); flushStats(); }
        for (Listener l : listeners) l.onStateChanged(p);
        publishState();
    }

    private void fireTrack(Track t) {
        for (Listener l : listeners) l.onTrackChanged(t);
        publishMetadata();
        refreshSessionArt(t);
        // 给原子随身听换词：内部会先清空旧词再异步取新词，避免新歌开头显示上一首的尾句
        loadVivoLyrics(t);
        // 注意：切歌只改“当前项”，播放列表内容没变，不再广播 onQueueChanged。
        // c0 每翻一页都会新增一个永不取消的订阅，广播一次会把所有历史页按各自页码重放，
        // 打乱它自己的列表缓存（详见 VivoMusicBrowserService.onQueueChanged 注释）。
    }

    private void fireError(String msg) {
        for (Listener l : listeners) l.onError(msg);
    }

    /** 焦点监听全局只用一个：失焦只暂停、绝不走 toggle（防状态翻转）。
     *  Android 17 后台音频强化下按类型区分处理：
     *  <ul>
     *    <li>{@code LOSS_TRANSIENT}：短暂被占（通知音/通话/导航播报等）——保持前台服务，暂停并记下
     *        {@link #resumeOnFocusGain}，GAIN 回来自动续播；</li>
     *    <li>{@code LOSS_TRANSIENT_CAN_DUCK}：允许压低音量继续播；</li>
     *    <li>{@code LOSS}：永久失焦——结束播放并退出前台（官方建议此时停止 FGS 并结束会话）。</li>
     *  </ul> */
    private final AudioManager.OnAudioFocusChangeListener focusListener = f -> {
        if (f == AudioManager.AUDIOFOCUS_GAIN) {
            focusHeld = true;
            if (ducked) { ducked = false; try { mp.setVolume(1f, 1f); } catch (Exception ignored) {} }
            if (islandYield) Diag.log(this, "🫧 焦点回来了，悬浮岛恢复显示");
            islandYield = false;
            refreshIsland();
            refreshSbLyrics();
            if (resumeOnFocusGain && prepared && !playing) {
                // 临时失焦后恢复：先确保仍能处于前台播放服务（Android 17 无 WIU 不允许出声）
                if (!enterForeground()) {
                    Diag.log(this, "焦点恢复但无法进入前台播放服务，保持暂停");
                    resumeOnFocusGain = false;
                    return;
                }
                resumeOnFocusGain = false;
                Diag.log(this, "焦点恢复，自动继续播放");
                try {
                    if (flacActive && flac != null) flac.play(); else mp.start();
                    setPlaying(true);
                    updateNotification();
                } catch (Exception ignored) {}
            }
        } else if (f == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
            focusHeld = false;
            if (!islandYield) Diag.log(this, "🫧 焦点短暂被占，悬浮岛让行隐藏（保持前台，等恢复自动续播）");
            islandYield = true;
            refreshIsland();
            refreshSbLyrics();
            if (playing) {
                pauseEngine();
                resumeOnFocusGain = true;
            } else if (preparing) {
                resumeOnFocusGain = true;   // 准备期间临时失焦：就绪后先不自动播，等 GAIN
            }
        } else if (f == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
            cancelWarm();
            try { mp.setVolume(0.2f, 0.2f); ducked = true; } catch (Exception ignored) {}
        } else if (f == AudioManager.AUDIOFOCUS_LOSS) {
            focusHeld = false;
            resumeOnFocusGain = false;
            if (!islandYield) Diag.log(this, "🫧 焦点被其他应用占用，悬浮岛让行隐藏");
            islandYield = true;
            refreshIsland();
            refreshSbLyrics();
            if (playing) {
                Diag.log(this, "焦点被别的应用永久抢走，自动暂停并退出前台");
                pauseEngine();
            }
            try { if (session != null) session.setActive(false); } catch (Exception ignored) {}
            leaveForeground(false);
        }
    };

    /** 只用同一个焦点请求对象、且持有焦点时绝不重复申请
     *  （旧版每次播放都新建请求，vivo 会把旧请求当成"别的App"通知失焦，
     *   导致程序自己暂停自己——日志里的连环"焦点被抢"就是这么来的）。
     *  Android 17 后台音频强化下，无 WIU 时 {@code requestAudioFocus} 返回
     *  {@code AUDIOFOCUS_REQUEST_FAILED}：这里如实返回 false 并记诊断，不再静默当成功。 */
    private boolean requestFocus() {
        if (audioMgr == null) return false;
        if (focusHeld) return true;
        try {
            if (focusManager.acquire(audioMgr,focusListener)) {
                focusHeld = true;
                if (islandYield) {
                    islandYield = false;
                    refreshIsland();
                    refreshSbLyrics();
                }
                return true;
            }
            Diag.log(this, "🎧 音频焦点申请被拒——后台播放受限（Android 17 需前台/用户操作触发）");
        } catch (Exception e) {
            Diag.log(this, "🎧 音频焦点申请异常：" + e);
        }
        return false;
    }

    /** 归还音频焦点并清除自动续播意图。 */
    private void abandonFocus() {
        resumeOnFocusGain = false;
        try {
            focusManager.abandon(audioMgr);
        } catch (Exception ignored) {}
        focusHeld = false;
    }

    // ---- vivo 原子随身听（com.vivo.musicwidgetmix）协作通道协议 ----
    // 常量取自小部件内部实现，改动前请先看 docs/vivo-protocol.md一节。
    private static final String VIVO_ACTION_PLAY_MODE = "vivomusicmix.media.action.PLAY_MODE";
    private static final String VIVO_EVENT_ERROR = "vivomusicmix.session.event.error";
    private static final String VIVO_KEY_ACTION = "key_action";
    private static final String VIVO_KEY_ERROR_CODE = "error_code";
    private static final String VIVO_KEY_LOOP_MODE = "vivomusicmix.media.metadata.LOOP_MODE";
    private static final String VIVO_KEY_SUPPORT_EVENT = "vivomusicmix.media.metadata.support_event";
    private static final String VIVO_KEY_CAST_STATE = "vivomusicmix.media.metadata.cast_state";
    /** vivo 能力位（support_event）。按 VivoMusicWidgetMix 17.0.10.2（Android 17）反编译的
     *  {@code MusicData.EventType} 与消费点核对：
     *  <ul>
     *    <li>1 PLAY_CONTROL / 2 MUSIC_INFO / 4 MUSIC_IMAGE：基础传输、歌名歌手、封面；</li>
     *    <li>8 MUSIC_LRC：面板歌词行（{@code h1.f(pkg)} 控制 {@code mLrcTv} 显隐）；</li>
     *    <li>16 SEEK_POSITION：拖动进度；</li>
     *    <li>32 MUSIC_TAG：音质/标签（未提供）；</li>
     *    <li>64 FAVORITE：喜欢按钮（{@code MusicControlPanelView.isFavoriteEnable()} 与
     *        {@code MusicController} 下发的 setRating）。本项目无收藏能力，且 API 36+ 的
     *        {@code onSetRating} 参数类型从 RatingCompat 变为 android.media.Rating、未覆写，
     *        所以<b>不声明这一位</b>（否则点喜欢无反应）；</li>
     *    <li>128 LOOP_MODE：循环模式按钮（顺序/单曲/随机）；</li>
     *    <li>256 / 512 / 1024：列表图标与 Tab（正在播放/收藏/下载）；</li>
     *    <li>2048 PLAY_INDEX：当前播放序号。</li>
     *  </ul>
     *  取 2463（0x99F = 1|2|4|8|16|128|256|2048）：循环按钮、歌词行、当前列表可用；
     *  不含 64 → 喜欢按钮置灰不假装可收藏；不含 512/1024 → 隐藏收藏/下载 Tab。
     *  旧值 2527 是照抄网易云高版本硬编码（含 64）；按 17.0.10.2 校准后改为 2463。
     *  对不在硬编码名单里的包名（本应用），{@code h1.a(包名)} 走 default 分支返回我们发布的值。
     */
    private static final long VIVO_SUPPORT_EVENT = 2463L;

    // ---- 原子随身听：歌词下发 ----
    // 为什么走 MediaSession.setExtras：外部媒体面板与小部件通信只有两条路——MediaBrowserService
    // 的浏览树（只有歌单/条目，没有歌词字段）和 MediaSession 的 metadata/extras。歌词是纯文本
    // 附加信息，只能塞 extras；对端通过 MediaController.Callback.onExtrasChanged(Bundle) 收。
    // 下面几个 key 与本文件其它 vivo 私有 key 同一来源（小部件内部字符串常量）。本项目写这份
    // 代码时设备处于离线、没有 APK 副本可重新核对，故集中定义在这里：若真机日志显示面板不认，
    // 只改这几行即可，不影响其它协议（未知 key 会被忽略，不会报错）。
    private static final String VIVO_KEY_LRC_ACTION = "vivomusicmix.meida.extra.key.action";
    private static final String VIVO_LRC_ACTION_CHANGE = "vivomusicmix.extra.lrc_change";
    private static final String VIVO_KEY_LRC_TEXT = "vivomusicmix.extra.key.lyric";
    private static final String VIVO_KEY_LRC_CURRENT = "vivomusicmix.extra.key.current_lyric";
    private static final String VIVO_KEY_LRC_INDEX = "vivomusicmix.extra.key.current_index";
    private static final String VIVO_KEY_LRC_ID = "vivomusicmix.extra.key.meidia_id";
    private static final String VIVO_KEY_LRC_SEQ = "vivomusicmix.extra.key.seq";

    /** 当前曲目的歌词行。与「状态栏歌词」的 sbLines 刻意分开：sbLines 受 status_lyrics 开关
     *  与悬浮窗权限约束（用户没开就根本不加载），而媒体面板的歌词只在真正播放时才需要，
     *  不该被那个开关掣肘。 */
    private volatile java.util.List<Lyrics.Line> vivoLrcLines;
    /** 上述歌词对应的 bvid，用于「切歌了但新歌词还没到」时丢弃过期结果 */
    private String vivoLrcBvid;
    /** 正在取词的 bvid，防同一首重复发请求（fetchFor 内部虽合并，这里省掉无谓调度） */
    private String vivoLrcLoadingBvid;
    /** 已发布出去的整份 LRC 文本（时间戳已按用户偏移平移），会话重建后可直接补推 */
    private String vivoLrcText = "";
    /** 上次发布的当前行下标；-2 表示「还没发布过 / 需要强制重发」 */
    private int vivoLrcIdx = -2;
    private int vivoLrcTextOffset;
    private long vivoLrcLoadSequence;
    /** 帧序号：MediaSessionRecord.setExtras 只在 Bundle 内容有差异时才回调客户端，
     *  同一行重复下发必须靠这个字段制造差异，否则第二次起会被框架吞掉 */
    private long vivoLrcSeq;

    // ---------------- 媒体会话（系统媒体面：锁屏 / 蓝牙 / 原子随身听等） ----------------
    private void initSession() {
        try {
            session = new MediaSession(this, "GugaMusic");
            session.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS
                    | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
            Intent open = new Intent(this, PlayerActivity.class);
            open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
            int fl = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
            session.setSessionActivity(PendingIntent.getActivity(this, 9, open, fl));
            session.setCallback(new MediaSession.Callback() {
                @Override public void onPlay() {
                    if (playing) return;
                    if (preparing) {
                        // 加载中又被点“播放”：清掉之前记下的“就绪后保持暂停”，就绪即自动开播
                        restartPaused = false;
                        return;
                    }
                    toggle();
                }
                @Override public void onPause() {
                    if (playing) { toggle(); return; }
                    // 加载中（BUFFERING）用户点了暂停：记下来，就绪后停在暂停态而不是自动开播
                    if (preparing) restartPaused = true;
                }
                @Override public void onSkipToNext() { next(true); }
                @Override public void onSkipToPrevious() { prev(); }
                @Override public void onSeekTo(long pos) {
                    // 先按 long 范围夹紧再转 int，避免超大位置强转溢出成负数
                    seekTo((int) Math.min(Integer.MAX_VALUE, Math.max(0L, pos)));
                }
                @Override public void onStop() { if (playing) toggle(); }
                // 原子随身听在它的浏览列表里点歌：mediaId 形如 vivomusicmix_current_list:12~BV…，
                // extras 里 vivomusicmix_key_list 也是这个列表 id（真机逆向确认）。
                @Override public void onPlayFromMediaId(String mediaId, Bundle extras) {
                    try {
                        VivoMusicBrowserService.playMediaId(PlayerService.this, mediaId,
                                extras == null ? null : extras.getString("vivomusicmix_key_list"));
                    } catch (Exception ignored) {}
                }
                // 本项目没有本地收藏能力：能力位里也没声明收藏，所以小部件不会发收藏动作；
                // 万一发过来（老版本小部件），平台默认实现什么都不做，不会假装收藏成功。
                // 注意：onSetRating 的参数类型在 API 36+ 从 RatingCompat 换成了 android.media.Rating，
                // 这里刻意不覆写它，避免编译目标不同就签名不匹配。
                // 循环模式：小部件用 sendCustomAction 下发目标模式
                // （vivomusicmix.media.action.PLAY_MODE，bundle 里 LOOP_MODE = 1 顺序 2 单曲 3 随机），
                // 平台 MediaSession.Callback 没有 onSessionEvent，自定义动作走 onCustomAction。
                @Override public void onCustomAction(String action, Bundle args) {
                    if (!VIVO_ACTION_PLAY_MODE.equals(action)) return;
                    try {
                        int mode = args == null ? 0 : args.getInt(VIVO_KEY_LOOP_MODE, 0);
                        // setMode 内部已重发 metadata/state，这里不重复发布
                        setMode(mode - 1);
                        Diag.log(PlayerService.this, "🔁 原子随身听：切换循环模式 → " + mode);
                    } catch (Exception ignored) {}
                }
            });
            session.setActive(true);
            // 会话一建好就把状态发出去：没有 PlaybackState 的会话在系统「活跃会话」列表里
            // 可能不可见，小部件就找不到本应用（表现为协作服务从不被绑定）。
            publishState();
            // 紧接着发能力帧：小部件连接后读 metadata 里的 support_event / LOOP_MODE 决定
            // 循环按钮与播放列表入口是否可点。等到切歌时才发（fireTrack）已经太晚，
            // 那时 UI 已按 support_event=0 渲染成置灰且不会再重读。
            publishMetadata();
            // 会话一建好就把 token 交给原子随身听的协作服务：客户端连接那一刻框架只发一次，
            // 之后再改不会补发，晚一步小部件就拿不到控制器。
            try { VivoMusicBrowserService.onSessionReady(session.getSessionToken()); } catch (Exception ignored) {}
            Diag.log(this, "🎛 媒体会话已建立（锁屏/蓝牙/系统媒体面）");
        } catch (Exception ignored) {}
    }

    private void publishMetadata() {
        if (session == null) return;
        try {
            MediaMetadata.Builder mb = new MediaMetadata.Builder();
            Track t = current();
            if (t != null) {
                // 与播放页同一口径：匹配到歌词后用原歌名/歌手，否则回落视频标题/UP主（锁屏、蓝牙、车机共用这套元数据）
                String title = Lyrics.displayName(this, t);
                String artist = Lyrics.displayArtist(this, t);
                mb.putString(MediaMetadata.METADATA_KEY_TITLE, title)
                        .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, title)
                        // 原子随身听列表高亮：小部件把列表项的 MediaItem.mediaId 当作 song.musicId
                        // （c0: song.setMusicId(mediaItem.mediaId)），再与"当前播放 musicId"比对——
                        // 后者取自 metadata 的 MEDIA_ID（c3.f9183d）。本项目列表 mediaId 形如
                        // vivomusicmix_current_list:N~BVID，故这里必须填同口径的值，否则当前曲目在
                        // 播放列表里永远不高亮。
                        .putString(MediaMetadata.METADATA_KEY_MEDIA_ID,
                                VivoMusicBrowserService.currentMediaId(index, t))
                        .putString(MediaMetadata.METADATA_KEY_ARTIST, artist)
                        .putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, artist)
                        .putString(MediaMetadata.METADATA_KEY_DISPLAY_DESCRIPTION, artist)
                        .putString(MediaMetadata.METADATA_KEY_ALBUM, "哔哩哔哩");
                if (t.durationSec > 0) mb.putLong(MediaMetadata.METADATA_KEY_DURATION, t.durationSec * 1000L);
                if (sessionArt != null && t.bvid != null && t.bvid.equals(sessionArtBvid)) {
                    mb.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, sessionArt);
                    mb.putBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON, sessionArt);
                }
            }
            // 原子随身听私有字段必须无条件发布，与「有没有正在播放的曲目」无关。
            // 小部件 MediaMetadataCompat.getLong() 读这三个 key 判定按钮可用：会话刚建立、
            // 队列还没恢复时若因 current()==null 直接 return，小部件 getMetadata() 拿到 null，
            // 它的 c3.a（supportEvents）保持默认 0 → 循环按钮 / 播放列表入口全部置灰。
            // 平台 MediaMetadata 允许自定义 key（只对系统已知 key 做类型校验）。
            mb.putLong(VIVO_KEY_LOOP_MODE, (long) vivoLoopMode())
                    .putLong(VIVO_KEY_SUPPORT_EVENT, VIVO_SUPPORT_EVENT)
                    .putLong(VIVO_KEY_CAST_STATE, 0L);
            session.setMetadata(mb.build());
        } catch (Exception ignored) {}
    }

    private void publishState() {
        if (session == null) return;
        try {
            int st = playing ? PlaybackState.STATE_PLAYING
                    : preparing ? PlaybackState.STATE_BUFFERING : PlaybackState.STATE_PAUSED;
            long acts = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE
                    | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_SKIP_TO_NEXT
                    | PlaybackState.ACTION_SKIP_TO_PREVIOUS | PlaybackState.ACTION_SEEK_TO;
            session.setPlaybackState(new PlaybackState.Builder()
                    .setState(st, getPosition(), playing ? 1.0f : 0.0f)
                    .setActions(acts).build());
        } catch (Exception ignored) {}
    }

    // ---------------- vivo 原子随身听：会话协议辅助 ----------------

    /** 循环模式换算：小部件枚举 1=顺序 2=单曲 3=随机，本项目内部 0/1/2。 */
    private int vivoLoopMode() { return getMode() + 1; }   // 小部件枚举 1=顺序 2=单曲 3=随机，内部 0/1/2 故 +1

    /** 设置播放模式（0=顺序 1=单曲 2=随机）。
     *  原子随身听从 metadata 的 LOOP_MODE 读当前模式，所以不管模式是从小部件下发
     *  （onCustomAction）还是从 App 播放页点按钮（cycleMode）改的，都必须重发会话元数据，
     *  否则小部件一直停在旧模式、按钮看着像「点了没反应」。 */
    public void setMode(int m) {
        cancelWarm();
        synchronized (queue) { shuffle.reset(); }
        m = ((m % 3) + 3) % 3;
        getSharedPreferences("player", MODE_PRIVATE).edit().putInt("mode", m).apply();
        publishMetadata();
        publishState();
        // 通知 UI 即时刷新模式按钮：原子随身听下发时 Activity 在前台，
        // 此前只更新会话元数据不通知 Listener，播放页要切走再切回才刷新。
        for (Listener l : listeners) {
            try { l.onModeChanged(m); } catch (Exception ignored) {}
        }
    }

    /** 按协议回执错误：key_action + error_code，小部件据此弹「未登录」等提示。 */
    public void sendVivoError(String action, int errorCode) {
        if (session == null) return;
        try {
            Bundle b = new Bundle();
            b.putString(VIVO_KEY_ACTION, action);
            b.putInt(VIVO_KEY_ERROR_CODE, errorCode);
            session.sendSessionEvent(VIVO_EVENT_ERROR, b);
        } catch (Exception ignored) {}
    }

    // ---------------- vivo 原子随身听：歌词下发 ----------------

    /** 切歌后取词并下发。取词直接复用播放页/状态栏那条 Lyrics.fetchFor 链路（六源级联、
     *  本地缓存、同曲在途合并），不新增任何网络请求；这里只负责「拿到之后塞进会话 extras」。
     *  刻意不读 status_lyrics 开关：那个开关管的是悬浮在状态栏上的自绘歌词，而媒体面板的
     *  歌词只要在播放就该有，不该被它连带关掉。 */
    private void loadVivoLyrics(final Track t) {
        final String bv = t == null ? null : t.bvid;
        if (bv != null && bv.equals(vivoLrcBvid)) { publishVivoLyrics(); return; }
        if (bv != null && bv.equals(vivoLrcLoadingBvid)) return;
        // 先清空并下发一次空歌词：否则新歌开头会显示上一首的尾句。
        final long sequence = ++vivoLrcLoadSequence;
        vivoLrcLoadingBvid = bv;
        setVivoLyrics(null, null);
        if (bv == null) return;
        // fetchFor 的回调已在主线程；世代检查也拦下同曲手动换词前的旧回调。
        Lyrics.fetchFor(this, t, api, r -> {
            if (sequence != vivoLrcLoadSequence) return;
            vivoLrcLoadingBvid = null;
            Track cur = current();
            if (cur == null || !bv.equals(cur.bvid)) return;
            setVivoLyrics(bv, r);
            Diag.log(this, vivoLrcLines == null
                    ? "🎤 面板歌词：本曲没匹配到歌词"
                    : "🎤 面板歌词：已下发 " + vivoLrcLines.size() + " 行（" + r.source + "）");
        });
    }

    private void refreshVivoLyrics(String bvid, Lyrics.Result replacement) {
        Track t = current();
        if (t == null || bvid == null || !bvid.equals(t.bvid)) return;
        ++vivoLrcLoadSequence;
        vivoLrcLoadingBvid = null;
        if (replacement != null) {
            setVivoLyrics(bvid, replacement);
        } else {
            vivoLrcBvid = null;
            loadVivoLyrics(t);
        }
    }

    private void setVivoLyrics(String bvid, Lyrics.Result r) {
        vivoLrcBvid = bvid;
        vivoLrcLines = r != null && r.has() ? r.lines : null;
        vivoLrcTextOffset = Lyrics.offsetOf(this, bvid);
        vivoLrcText = Lyrics.toLrc(vivoLrcLines, vivoLrcTextOffset);
        publishVivoLyrics();
    }

    private java.util.List<Lyrics.Line> currentVivoLrcLines() {
        Track t = current();
        return t != null && t.bvid != null && t.bvid.equals(vivoLrcBvid) ? vivoLrcLines : null;
    }

    /** 把歌词打进会话 extras。整份 LRC 给能自己滚动的面板，当前行与下标给只认单行的实现，
     *  同一帧里都给到，对方挑能用的那个。 */
    private void publishVivoLyrics() { publishVivoLyrics(getPosition()); }

    private void publishVivoLyrics(long position) {
        if (session == null) return;
        try {
            java.util.List<Lyrics.Line> lines = currentVivoLrcLines();
            if (lines == null) {
                vivoLrcIdx = -1;
            } else {
                int offset = Lyrics.offsetOf(this, vivoLrcBvid);
                if (offset != vivoLrcTextOffset) {
                    vivoLrcTextOffset = offset;
                    vivoLrcText = Lyrics.toLrc(lines, offset);
                }
                // 允许负位置：零秒歌词设置正偏移后，不能在开头提前显示。
                vivoLrcIdx = Lyrics.indexAt(lines, Math.max(0L, position) - offset);
            }
            Bundle b = new Bundle();
            b.putString(VIVO_KEY_LRC_ACTION, VIVO_LRC_ACTION_CHANGE);
            b.putString(VIVO_KEY_LRC_TEXT, lines == null ? "" : vivoLrcText);
            boolean validIdx = lines != null && vivoLrcIdx >= 0 && vivoLrcIdx < lines.size();
            b.putString(VIVO_KEY_LRC_CURRENT, validIdx ? lines.get(vivoLrcIdx).text : "");
            Track widgetTrack=current();
            LyricWidget.show(this,widgetTrack==null?"Apollo":Lyrics.displayName(this,widgetTrack),
                validIdx?lines.get(vivoLrcIdx).text:"点此打开播放器");
            b.putInt(VIVO_KEY_LRC_INDEX, validIdx ? vivoLrcIdx : -1);
            // 与 metadata 的 MEDIA_ID 同口径：面板靠它确认"这份歌词属于当前这首歌"
            b.putString(VIVO_KEY_LRC_ID, VivoMusicBrowserService.currentMediaId(index, current()));
            // 帧序号必须每次变：框架只在 Bundle 内容有差异时才回调 onExtrasChanged
            b.putLong(VIVO_KEY_LRC_SEQ, ++vivoLrcSeq);
            session.setExtras(b);
        } catch (Exception ignored) {}
    }

    /** 每秒跟随播放进度；行或偏移未变，不发送重复的 Binder 消息。 */
    private void tickVivoLyrics() {
        java.util.List<Lyrics.Line> lines = currentVivoLrcLines();
        if (lines == null || session == null) return;
        int offset = Lyrics.offsetOf(this, vivoLrcBvid);
        int position = getPosition();
        if (offset == vivoLrcTextOffset && Lyrics.indexAt(lines, Math.max(0L, position) - offset) == vivoLrcIdx) return;
        publishVivoLyrics(position);
    }

    /** 会话重建/面板刚连上时补推一次：对端连接时不一定会主动 getExtras()，
     *  只靠 onExtrasChanged 会漏掉"连上之前就已发布"的那份歌词。 */
    public void republishVivoLyrics() {
        vivoLrcIdx = -2;
        publishVivoLyrics();
    }

    /** 会话封面：先上视频封面，专辑原图匹配到后替换（与播放页同口径，同样受封面开关控制）。
     *  位图压到 480px 内：会话元数据走 Binder，大图有超限风险。 */
    private void refreshSessionArt(final Track t) {
        sessionArt = null;
        sessionArtBvid = null;
        sessionArtAlbum = false;
        if (t == null || t.bvid == null) return;
        final String bv = t.bvid;
        sessionArtFetching = bv;
        if (t.cover != null && !t.cover.isEmpty()) {
            ImgLoader.loadBitmap(t.cover, b -> {
                Track cur = current();
                boolean stale = b == null || cur == null || !bv.equals(cur.bvid);
                if (stale) {
                    // 加载失败/已切歌：释放“正在抓取”标记，否则 ensureSessionArt 会永远跳过重试
                    if (bv.equals(sessionArtFetching)) sessionArtFetching = null;
                    return;
                }
                if (sessionArtAlbum) return;
                sessionArt = scaleArt(b);
                sessionArtBvid = bv;
                if (bv.equals(sessionArtFetching)) sessionArtFetching = null;
                publishMetadata();
                updateNotification();
            });
        }
        // v1.52.6：当首歌的专辑匹配不再受流量门限制——播放页本来就在流量下抓同一张专辑图
        //（PlayerActivity.onTrackChanged 不设门），会话/通知复用同一张图不新增流量；只统一当首封面，
        // 列表小图与后台匹配的省流量策略不动。
        Lyrics.fetchCover(this, t, url -> {
            if (url == null) {
                if (bv.equals(sessionArtFetching)) sessionArtFetching = null;
                return;
            }
            ImgLoader.loadBitmap(url, b -> {
                Track cur = current();
                if (b == null || cur == null || !bv.equals(cur.bvid)) {
                    if (bv.equals(sessionArtFetching)) sessionArtFetching = null;
                    return;
                }
                sessionArt = scaleArt(b);
                sessionArtBvid = bv;
                sessionArtAlbum = true;
                if (bv.equals(sessionArtFetching)) sessionArtFetching = null;
                publishMetadata();
                updateNotification();
            });
        });
    }

    /** 前台回到 App 时补刷会话封面：切歌后封面没跟上、或服务起来时封面还是空的，
     * 通知栏会一直贴着旧图；封面已对上当前歌、或正在抓时不重复触发。 */
    public void ensureSessionArt() {
        Track t = current();
        if (t == null || t.bvid == null) return;
        if (sessionArt != null && t.bvid.equals(sessionArtBvid)) return;
        if (t.bvid.equals(sessionArtFetching)) return;
        refreshSessionArt(t);
    }

    private android.graphics.Bitmap scaleArt(android.graphics.Bitmap b) {
        if (b == null) return null;
        int w = b.getWidth(), h = b.getHeight();
        int max = Math.max(w, h);
        if (max <= 480) return b;
        float s = 480f / max;
        return android.graphics.Bitmap.createScaledBitmap(b, Math.round(w * s), Math.round(h * s), true);
    }

    // ---------------- 悬浮岛（仿原子岛，实验功能） ----------------
    /** 开关在设置「🧪 实验功能」，另需悬浮窗权限；只在 App 退到后台且有当前歌曲时，
     *  固定显示在屏幕顶部中央（原子岛的位置）。平时是小胶囊（封面+状态+歌名），
     *  点一下展开成大胶囊（暂停/下一首按钮淡入），3.5 秒无操作自动收回；
     *  展开时点胶囊本体打开播放页。展开/收回用 ValueAnimator 驱动窗口宽度 + 按钮淡入淡出。
     *  跟系统原子岛无关，是自家悬浮窗仿制品。 */
    public void refreshIsland() {
        try {
            boolean want = overlays.visible("float_island",current(),false,islandYield);
            if (!want) {
                if (islandShown && islandView != null && islandWm != null) {
                    try { islandWm.removeView(islandView); } catch (Exception ignored) {}
                }
                islandShown = false;
                islandExpanded = false;
                watchdog.removeCallbacks(islandCollapseTask);
                if (islandAnim != null) islandAnim.cancel();
                stopIslandAnims();
                return;
            }
            if (islandView == null) buildIslandView();
            Track t = current();
            islandTitle.setText(Lyrics.displayName(this, t));
            islandToggle.setImageResource(playing ? R.drawable.ic_pause : R.drawable.ic_play);
            islandMini.setImageResource(playing ? R.drawable.ic_pause : R.drawable.ic_play);
            if (sessionArt != null && t.bvid != null && t.bvid.equals(sessionArtBvid)) {
                islandCover.setImageBitmap(sessionArt);
                islandCover.setVisibility(android.view.View.VISIBLE);
                if (islandBars != null && artForBars != sessionArt) {
                    artForBars = sessionArt;
                    int col = extractBarColor(sessionArt);
                    lastCoverColor = col;
                    for (android.view.View bar : islandBars) {
                        if (bar != null) bar.setBackgroundColor(col);
                    }
                }
            } else {
                islandCover.setVisibility(android.view.View.GONE);
                if (islandBars != null && artForBars != null) {
                    artForBars = null;
                    lastCoverColor = 0xFFFF8A00;
                    for (android.view.View bar : islandBars) {
                        if (bar != null) bar.setBackgroundColor(0xFFFF8A00);
                    }
                }
            }
            if (!islandShown) {
                islandExpanded = false;
                islandToggle.setVisibility(android.view.View.GONE);
                islandNext.setVisibility(android.view.View.GONE);
                islandWm.addView(islandView, islandLp());
                islandShown = true;
                Diag.log(this, "🫧 悬浮岛显示");
            }
            syncIslandAnim();
        } catch (Exception ignored) {}
    }

    private void armCollapse() {
        watchdog.removeCallbacks(islandCollapseTask);
        watchdog.postDelayed(islandCollapseTask, 3500);
    }

    private void setIslandExpanded(final boolean exp, boolean anim) {
        if (islandView == null || islandWm == null || !islandShown) return;
        islandExpanded = exp;
        watchdog.removeCallbacks(islandCollapseTask);
        if (exp) armCollapse();
        float d = getResources().getDisplayMetrics().density;
        android.view.WindowManager.LayoutParams lp =
                (android.view.WindowManager.LayoutParams) islandView.getLayoutParams();
        final int from = lp.width;
        final int to = (int) ((exp ? 260 : 134) * d);
        if (exp) {
            if (islandEq != null) islandEq.setVisibility(android.view.View.GONE);
            islandToggle.setVisibility(android.view.View.VISIBLE);
            islandNext.setVisibility(android.view.View.VISIBLE);
            islandToggle.setAlpha(anim ? 0f : 1f);
            islandNext.setAlpha(anim ? 0f : 1f);
        }
        if (islandAnim != null) islandAnim.cancel();
        if (!anim || from == to) {
            lp.width = to;
            try { islandWm.updateViewLayout(islandView, lp); } catch (Exception ignored) {}
            if (!exp) {
                islandToggle.setVisibility(android.view.View.GONE);
                islandNext.setVisibility(android.view.View.GONE);
            } else {
                islandToggle.setAlpha(1f);
                islandNext.setAlpha(1f);
            }
            syncIslandAnim();
            return;
        }
        islandAnim = android.animation.ValueAnimator.ofInt(from, to);
        islandAnim.setDuration(300);
        islandAnim.setInterpolator(new android.view.animation.PathInterpolator(0.4f, 0f, 0.2f, 1f));
        islandAnim.addUpdateListener(a -> {
            try {
                android.view.WindowManager.LayoutParams l2 =
                        (android.view.WindowManager.LayoutParams) islandView.getLayoutParams();
                l2.width = (int) a.getAnimatedValue();
                if (islandShown) islandWm.updateViewLayout(islandView, l2);
                float f = a.getAnimatedFraction();
                float al = exp ? f : 1f - f;
                islandToggle.setAlpha(al);
                islandNext.setAlpha(al);
            } catch (Exception ignored) {}
        });
        islandAnim.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator a) {
                if (!islandExpanded) {
                    islandToggle.setVisibility(android.view.View.GONE);
                    islandNext.setVisibility(android.view.View.GONE);
                    syncIslandAnim();
                }
            }
        });
        islandAnim.start();
    }

    private void buildIslandView() {
        islandWm = (android.view.WindowManager) getSystemService(WINDOW_SERVICE);
        float d = getResources().getDisplayMetrics().density;
        android.widget.LinearLayout root = new android.widget.LinearLayout(this);
        root.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        root.setGravity(android.view.Gravity.CENTER_VERTICAL);
        root.setPadding((int) (9 * d), (int) (5 * d), (int) (5 * d), (int) (5 * d));
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(0xFF000000);
        bg.setCornerRadius(999 * d);
        root.setBackground(bg);
        islandCover = new android.widget.ImageView(this);
        int cs = (int) (24 * d);
        android.widget.LinearLayout.LayoutParams clp = new android.widget.LinearLayout.LayoutParams(cs, cs);
        islandCover.setLayoutParams(clp);
        islandCover.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
        islandCover.setClipToOutline(true);
        islandCover.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override public void getOutline(android.view.View v, android.graphics.Outline o) {
                o.setOval(0, 0, v.getWidth(), v.getHeight());
            }
        });
        root.addView(islandCover);
        islandMini = new android.widget.ImageView(this);
        int ms = (int) (26 * d), mp = (int) (6 * d);
        islandMini.setLayoutParams(new android.widget.LinearLayout.LayoutParams(ms, ms));
        islandMini.setPadding(mp, mp, mp, mp);
        islandMini.setImageResource(R.drawable.ic_pause);
        islandMini.setColorFilter(0xFFFFFFFF);
        root.addView(islandMini);
        islandTitle = new android.widget.TextView(this);
        islandTitle.setTextColor(0xFFFFFFFF);
        islandTitle.setTextSize(12.5f);
        islandTitle.setSingleLine(true);
        islandTitle.setEllipsize(android.text.TextUtils.TruncateAt.MARQUEE);
        islandTitle.setMarqueeRepeatLimit(-1);
        islandTitle.setSelected(true);
        android.widget.LinearLayout.LayoutParams tlp = new android.widget.LinearLayout.LayoutParams(
                0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = (int) (1 * d);
        tlp.rightMargin = (int) (2 * d);
        islandTitle.setLayoutParams(tlp);
        root.addView(islandTitle);
        islandEq = buildEqBars();
        root.addView(islandEq);
        islandToggle = islandBtn(R.drawable.ic_pause);
        islandToggle.setVisibility(android.view.View.GONE);
        islandToggle.setOnClickListener(v -> { toggle(); armCollapse(); });
        root.addView(islandToggle);
        islandNext = islandBtn(R.drawable.ic_next);
        islandNext.setVisibility(android.view.View.GONE);
        islandNext.setOnClickListener(v -> { next(true); armCollapse(); });
        root.addView(islandNext);
        root.setOnClickListener(v -> {
            if (!islandExpanded) {
                setIslandExpanded(true, true);
            } else {
                Intent open = new Intent(this, PlayerActivity.class);
                open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                try { startActivity(open); } catch (Exception ignored) {}
            }
        });
        islandView = root;
    }

    private android.widget.ImageView islandBtn(int res) {
        float d = getResources().getDisplayMetrics().density;
        android.widget.ImageView iv = new android.widget.ImageView(this);
        int s = (int) (34 * d), p = (int) (7 * d);
        iv.setLayoutParams(new android.widget.LinearLayout.LayoutParams(s, s));
        iv.setPadding(p, p, p, p);
        iv.setImageResource(res);
        iv.setColorFilter(0xFFFFFFFF);
        return iv;
    }

    /** 律动条颜色跟着封面走：把封面缩到 12x12，按饱和度加权平均取主色，
     *  再把明度/饱和拉到黑底上够亮的档位；取不到鲜艳色就回退原子岛橙 */
    private int extractBarColor(android.graphics.Bitmap bmp) {
        try {
            android.graphics.Bitmap small = android.graphics.Bitmap.createScaledBitmap(bmp, 12, 12, true);
            double rS = 0, gS = 0, bS = 0, wS = 0;
            float[] hsv = new float[3];
            for (int y = 0; y < 12; y++) {
                for (int x = 0; x < 12; x++) {
                    int c = small.getPixel(x, y);
                    android.graphics.Color.colorToHSV(c, hsv);
                    if (hsv[1] < 0.25f || hsv[2] < 0.15f || hsv[2] > 0.98f) continue;
                    double w = hsv[1] * (0.4 + hsv[2]);
                    rS += android.graphics.Color.red(c) * w;
                    gS += android.graphics.Color.green(c) * w;
                    bS += android.graphics.Color.blue(c) * w;
                    wS += w;
                }
            }
            if (small != bmp) small.recycle();
            if (wS <= 0) return 0xFFFF8A00;
            android.graphics.Color.RGBToHSV((int) (rS / wS), (int) (gS / wS), (int) (bS / wS), hsv);
            hsv[1] = Math.max(hsv[1], 0.55f);
            hsv[2] = Math.max(hsv[2], 0.78f);
            return android.graphics.Color.HSVToColor(hsv);
        } catch (Exception e) {
            return 0xFFFF8A00;
        }
    }

    /** 4 根小竖条按不同相位/速度正弦起伏，冒充节拍律动（样式动画，非真节拍检测） */
    private android.view.View buildEqBars() {
        float d = getResources().getDisplayMetrics().density;
        android.widget.LinearLayout box = new android.widget.LinearLayout(this);
        box.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        box.setGravity(android.view.Gravity.BOTTOM);
        android.widget.LinearLayout.LayoutParams blp = new android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT, (int) (14 * d));
        blp.leftMargin = (int) (2 * d);
        blp.rightMargin = (int) (5 * d);
        box.setLayoutParams(blp);
        islandBars = new android.view.View[4];
        int[] hs = {9, 13, 10, 14};
        for (int i = 0; i < 4; i++) {
            android.view.View bar = new android.view.View(this);
            android.widget.LinearLayout.LayoutParams bp = new android.widget.LinearLayout.LayoutParams(
                    (int) (3 * d), (int) (hs[i] * d));
            if (i > 0) bp.leftMargin = (int) (2 * d);
            bar.setLayoutParams(bp);
            bar.setBackgroundColor(0xFFFF8A00);
            box.addView(bar);
            islandBars[i] = bar;
        }
        box.setVisibility(android.view.View.GONE);
        return box;
    }

    /** 播放中：封面唱片匀速自转 + 律动条起伏；暂停：动画冻结、律动条让位给状态图标 */
    private void syncIslandAnim() {
        try {
            if (!islandShown || islandView == null) return;
            if (playing) {
                if (islandEq != null) islandEq.setVisibility(islandExpanded ? android.view.View.GONE : android.view.View.VISIBLE);
                if (islandMini != null) islandMini.setVisibility(android.view.View.GONE);
                if (discAnim == null) {
                    discAnim = android.animation.ValueAnimator.ofFloat(0f, 360f);
                    discAnim.setDuration(12000);
                    discAnim.setRepeatCount(android.animation.ValueAnimator.INFINITE);
                    discAnim.setInterpolator(new android.view.animation.LinearInterpolator());
                    discAnim.addUpdateListener(a -> { if (islandCover != null) islandCover.setRotation((Float) a.getAnimatedValue()); });
                    discAnim.start();
                } else if (discAnim.isPaused()) {
                    discAnim.resume();
                }
                if (eqAnim == null) {
                    eqAnim = android.animation.ValueAnimator.ofFloat(0f, 1f);
                    eqAnim.setDuration(880);
                    eqAnim.setRepeatCount(android.animation.ValueAnimator.INFINITE);
                    eqAnim.setInterpolator(new android.view.animation.LinearInterpolator());
                    final double[] ph = {0.0, 0.23, 0.47, 0.71};
                    final double[] sp = {1.0, 1.31, 0.83, 1.13};
                    eqAnim.addUpdateListener(a -> {
                        if (islandBars == null) return;
                        float fr = (Float) a.getAnimatedValue();
                        for (int i = 0; i < islandBars.length; i++) {
                            if (islandBars[i] == null) continue;
                            double v = Math.abs(Math.sin(2 * Math.PI * (fr * sp[i] + ph[i])));
                            islandBars[i].setScaleY((float) (0.25 + 0.75 * v));
                        }
                    });
                    eqAnim.start();
                } else if (eqAnim.isPaused()) {
                    eqAnim.resume();
                }
            } else {
                if (islandEq != null) islandEq.setVisibility(android.view.View.GONE);
                if (islandMini != null) islandMini.setVisibility(android.view.View.VISIBLE);
                if (discAnim != null && discAnim.isRunning()) discAnim.pause();
                if (eqAnim != null && eqAnim.isRunning()) eqAnim.pause();
            }
        } catch (Exception ignored) {}
    }

    private void stopIslandAnims() {
        try {
            if (discAnim != null && discAnim.isRunning()) discAnim.pause();
            if (eqAnim != null && eqAnim.isRunning()) eqAnim.pause();
        } catch (Exception ignored) {}
    }

    private android.view.WindowManager.LayoutParams islandLp() {
        float d = getResources().getDisplayMetrics().density;
        // minSdk 27：TYPE_PHONE 从 API 26 起就不允许普通应用用了，恒走 OVERLAY
        int type = android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
        android.view.WindowManager.LayoutParams lp = new android.view.WindowManager.LayoutParams(
                (int) (134 * d),
                android.view.WindowManager.LayoutParams.WRAP_CONTENT,
                type,
                android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | android.view.WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                android.graphics.PixelFormat.TRANSLUCENT);
        lp.gravity = android.view.Gravity.TOP | android.view.Gravity.CENTER_HORIZONTAL;
        // 胶囊顶到状态栏下沿：状态栏那条带是 SystemUI 的地盘，悬浮窗伸进去会被
        // 系统图标盖住且点不动（实测）；贴着下沿是「位置最高且可点」的极限
        int sb = 0;
        try {
            int resId = getResources().getIdentifier("status_bar_height", "dimen", "android");
            if (resId > 0) sb = getResources().getDimensionPixelSize(resId);
        } catch (Exception ignored) {}
        if (sb <= 0) sb = (int) (28 * d);
        lp.y = sb + (int) (2 * d);
        if (Build.VERSION.SDK_INT >= 30) {
            lp.layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        }
        return lp;
    }

    // ---------------- 状态栏歌词 ----------------
    private final OverlayController overlays=new OverlayController(this);
    private boolean sbPreview;
    /** 状态栏歌词设置页打开时置真：App 在前台也显示歌词条，供实时预览 */
    public void setSbPreview(boolean on) { sbPreview = on; refreshSbLyrics(); }
    /** 开关在设置「🧪 实验功能」；切出 App 后在屏幕顶部（状态栏下沿）逐行显示当前歌词，
     *  绿色粗字带阴影。数据走歌词引擎 v4 按 bvid 取一次，500ms 对一次播放进度。
     *  悬浮岛在时自动下移一颗胶囊的高度错层；真岛忙（焦点被抢）时同样让行。 */
    public void refreshSbLyrics() {
        try {
            Track t = current();
            boolean want = overlays.visible("status_lyrics",t,sbPreview,islandYield);
            if (!want) { hideSb(); return; }
            if (t.bvid != null && !t.bvid.equals(sbBvid) && !t.bvid.equals(sbLoadingBvid)) {
                hideSb();
                sbLoadingBvid = t.bvid;
                final String bv = t.bvid;
                Lyrics.fetchFor(this, t, api, r -> watchdog.post(() -> {
                    if (bv.equals(sbLoadingBvid)) sbLoadingBvid = null;
                    Track cur = current();
                    if (cur == null || !bv.equals(cur.bvid)) return;
                    sbBvid = bv;
                    if (r != null && r.has()) {
                        sbLines = r.lines;
                        sbIdx = -1;
                        Diag.log(this, "🎤 状态栏歌词：取到 " + r.lines.size() + " 行（" + r.source + "）");
                        showSb();
                        tickSbLyrics();
                    } else {
                        sbLines = null;
                        Diag.log(this, "🎤 状态栏歌词：本曲没匹配到歌词，不显示");
                        if (sbPreview) {
                            showSb();
                            if (sbView != null) sbView.setText("🎤 状态栏歌词预览 · 播放时在此处展示歌词");
                        } else {
                            hideSb();
                        }
                    }
                }));
            }
            if (sbLines != null && t.bvid != null && t.bvid.equals(sbBvid)) showSb();
            if (sbPreview && sbLines == null) {
                showSb();
                if (sbView != null) sbView.setText("🎤 状态栏歌词预览 · 播放时在此处展示歌词");
            }
            if (sbShown) {
                applySbStyle();
                try { sbWm.updateViewLayout(sbView, sbLp()); } catch (Exception ignored) {}
            }
        } catch (Exception ignored) {}
    }

    private int sbBaseY() {
        int sb = 0;
        try {
            int resId = getResources().getIdentifier("status_bar_height", "dimen", "android");
            if (resId > 0) sb = getResources().getDimensionPixelSize(resId);
        } catch (Exception ignored) {}
        if (sb <= 0) sb = (int) (28 * getResources().getDisplayMetrics().density);
        return sb + (int) (1 * getResources().getDisplayMetrics().density);
    }

    private void showSb() {
        try {
            if (sbView == null) buildSbView();
            if (!sbShown) {
                sbWm.addView(sbView, sbLp());
                sbShown = true;
                watchdog.removeCallbacks(sbTicker);
                watchdog.post(sbTicker);
            }
        } catch (Exception ignored) {}
    }

    private void hideSb() {
        try {
            if (sbShown && sbView != null && sbWm != null) sbWm.removeView(sbView);
        } catch (Exception ignored) {}
        sbShown = false;
        watchdog.removeCallbacks(sbTicker);
    }

    private void tickSbLyrics() {
        try {
            if (!sbShown || sbView == null || sbLines == null) return;
            android.view.WindowManager.LayoutParams lp =
                    (android.view.WindowManager.LayoutParams) sbView.getLayoutParams();
            int wantY = sbWantY();
            if (lp.y != wantY) {
                lp.y = wantY;
                try { sbWm.updateViewLayout(sbView, lp); } catch (Exception ignored) {}
            }
            Track curT = current();
            // sbLines 属于 sbBvid：切歌后新歌词未到前不要拿旧歌词配新歌进度算下标
            if (curT == null || curT.bvid == null || !curT.bvid.equals(sbBvid)) return;
            int idx = Lyrics.indexAt(sbLines, getPosition() - Lyrics.offsetOf(this, curT.bvid));
            if (idx != sbIdx) {
                sbIdx = idx;
                sbView.setText(idx >= 0 ? sbLines.get(idx).text : "");
            }
        } catch (Exception ignored) {}
    }

    /** 按二级设置刷新歌词条样式：字号、字体颜色（跟随封面或预设）、背景透明度 */
    private void applySbStyle() { overlays.style(sbView,lastCoverColor); }

    private int sbWantY() {
        float d = getResources().getDisplayMetrics().density;
        int yOffDp = Math.max(-200, Math.min(200,
                getSharedPreferences("player", MODE_PRIVATE).getInt("sb_y_off", 0)));
        int yOff = (int) (yOffDp * d);
        return sbBaseY() + (islandShown ? (int) (40 * d) : 0) + yOff;
    }

    private void buildSbView() {
        sbWm = (android.view.WindowManager) getSystemService(WINDOW_SERVICE);
        float d = getResources().getDisplayMetrics().density;
        sbView = new android.widget.TextView(this);
        sbView.setTextColor(0xFF00E676);
        sbView.setTextSize(13);
        sbView.setTypeface(sbView.getTypeface(), android.graphics.Typeface.BOLD);
        sbView.setGravity(android.view.Gravity.CENTER);
        sbView.setSingleLine(true);
        sbView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        sbView.setShadowLayer(3f, 0f, 1f, 0xCC000000);
        sbView.setPadding((int) (16 * d), (int) (1 * d), (int) (16 * d), (int) (1 * d));
        applySbStyle();
    }

    private android.view.WindowManager.LayoutParams sbLp() {
        // minSdk 27：TYPE_PHONE 从 API 26 起就不允许普通应用用了，恒走 OVERLAY
        int type = android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
        android.content.SharedPreferences sp3 = getSharedPreferences("player", MODE_PRIVATE);
        int widthPct = Math.max(20, Math.min(100, sp3.getInt("sb_width", 100)));
        int xOffDp = Math.max(-200, Math.min(200, sp3.getInt("sb_x_off", 0)));
        int sbW = (int) (getResources().getDisplayMetrics().widthPixels * widthPct / 100.0);
        android.view.WindowManager.LayoutParams lp = new android.view.WindowManager.LayoutParams(
                sbW,
                android.view.WindowManager.LayoutParams.WRAP_CONTENT,
                type,
                android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        | android.view.WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                android.graphics.PixelFormat.TRANSLUCENT);
        lp.gravity = android.view.Gravity.TOP | android.view.Gravity.CENTER_HORIZONTAL;
        lp.y = sbWantY();
        lp.x = (int) (xOffDp * getResources().getDisplayMetrics().density);
        if (Build.VERSION.SDK_INT >= 30) {
            lp.layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        }
        return lp;
    }

    // ---------------- 通知 ----------------
    private void createChannel() {
        // minSdk 27：通知渠道是 API 26 起的必备项，无条件创建
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel(CH, "播放控制", NotificationManager.IMPORTANCE_LOW));
        // 通知中心原子随身听接管时的静默占位渠道：最低重要级——不出声、不震动、不进状态栏、
        // 无角标，通知栏里只折叠成一条极矮的静默行。
        NotificationChannel silent = new NotificationChannel(CH_HIDDEN, "后台播放（静默占位）",
                NotificationManager.IMPORTANCE_MIN);
        silent.setShowBadge(false);
        silent.enableVibration(false);
        silent.setSound(null, null);
        silent.setLockscreenVisibility(Notification.VISIBILITY_SECRET);
        nm.createNotificationChannel(silent);
    }

    /**
     * 检测 vivo 通知中心是否已接管本应用的正在播放（OriginOS 6 / Android 17 实测）：
     * <ul>
     *   <li>全局开关：{@code Settings.Secure["vivo_widget_music_notification_center_switch"] == 1}
     *       （设置里“通知中心显示原子随身听”）；</li>
     *   <li>音源指向本应用：{@code Settings.Secure["MusicWidgetMix_MusicSource"]} 或
     *       {@code Settings.System["music_widget_mix_play_pkg_key"]} 等于本包名。</li>
     * </ul>
     * vivo 的通知中心对白名单应用会用 {@code MediaCoordinator} 的过滤器自动隐藏媒体通知，但那份名单
     * 硬编码在 VivoMusicMixCard 的 {@code WhitelistManager} 里（不含第三方自定义音源），且 App 无法
     * 把自己加进去，所以只能自己隐藏（见 {@link #buildHiddenNotification()}）。
     */
    private boolean hideNotificationForNotiCenter() {
        try {
            ContentResolver cr = getContentResolver();
            if (Settings.Secure.getInt(cr, KEY_VIVO_NOTI_CENTER, 0) != 1) return false;
            String pkg = getPackageName();
            String src = Settings.Secure.getString(cr, KEY_VIVO_MUSIC_SOURCE);
            String last = Settings.System.getString(cr, KEY_VIVO_PLAY_PKG);
            return pkg.equals(src) || pkg.equals(last);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 监听“通知中心显示原子随身听”开关与音源切换：播放中即时在媒体通知 ↔ 静默占位间切换。 */
    private void registerNotiCenterObserver() {
        try {
            notiCenterObserver = new ContentObserver(new android.os.Handler(android.os.Looper.getMainLooper())) {
                @Override public void onChange(boolean self) {
                    try { updateNotification(); } catch (Exception ignored) {}
                }
            };
            ContentResolver cr = getContentResolver();
            cr.registerContentObserver(Settings.Secure.getUriFor(KEY_VIVO_NOTI_CENTER), false, notiCenterObserver);
            cr.registerContentObserver(Settings.Secure.getUriFor(KEY_VIVO_MUSIC_SOURCE), false, notiCenterObserver);
            cr.registerContentObserver(Settings.System.getUriFor(KEY_VIVO_PLAY_PKG), false, notiCenterObserver);
        } catch (Throwable ignored) {}
    }

    /** “通知中心已有原子随身听卡片”时的 FGS 占位通知。
     *  Android 14+ 前台服务通知不能被 App 取消（设备 NMS 的取消校验带
     *  {@code FLAG_FOREGROUND_SERVICE} 过滤，vivo 只对 SystemUI 放行），所以只能把通知降到最低存在感：
     *  走 IMPORTANCE_MIN 静默渠道、不带 MediaStyle / 歌名 / 操作按钮 / 大图，只留必需的小图标。
     *  这样系统仍满足“FGS 必须有通知”，而通知栏里不再出现与原子随身听重复的媒体卡片。 */
    private Notification buildHiddenNotification() {
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        PendingIntent content = PendingIntent.getActivity(this, 0, open, flags);
        return new Notification.Builder(this, CH_HIDDEN)
                .setSmallIcon(R.drawable.ic_stat_apollo)
                .setContentIntent(content)
                .setDeleteIntent(act("repost", 4))
                .setOngoing(true)
                .setShowWhen(false)
                .build();
    }

    private PendingIntent act(String action, int code) {
        Intent it = new Intent(this, PlayerService.class).setAction(action);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getService(this, code, it, flags);
    }

    private Notification buildNotification(String title, String text) {
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        PendingIntent content = PendingIntent.getActivity(this, 0, open, flags);
        Notification.Builder b = new Notification.Builder(this, CH);   // minSdk 27：带渠道的构造从 API 26 起
        b.setContentTitle(title)
                .setContentText(text)
                .setSmallIcon(R.drawable.ic_stat_apollo)
                .setContentIntent(content)
                .setDeleteIntent(act("repost", 4))
                .setOngoing(true)
                .addAction(R.drawable.ic_prev, "上一首", act("prev", 1))
                .addAction(playing ? R.drawable.ic_pause : R.drawable.ic_play,
                        playing ? "暂停" : "播放", act("toggle", 2))
                .addAction(R.drawable.ic_next, "下一首", act("next", 3));
        if (session != null) {
            try {
                b.setStyle(new Notification.MediaStyle()
                        .setMediaSession(session.getSessionToken())
                        .setShowActionsInCompactView(0, 1, 2));
                b.setVisibility(Notification.VISIBILITY_PUBLIC);
                Track ct = current();
                if (sessionArt != null && ct != null && ct.bvid != null && ct.bvid.equals(sessionArtBvid)) {
                    b.setLargeIcon(sessionArt);
                }
            } catch (Exception ignored) {}
        }
        return b.build();
    }

    /** 当前曲目对应的控制通知（未播放时用引导文案）。
     *  通知栏标题/副标题跟播放页同一口径：匹配到歌词显示原歌名/歌手，未命中或字幕兜底显示视频标题/UP主 */
    private Notification currentNotification() {
        Track t = current();
        return t == null ? buildNotification("Apollo", "点一首歌开始听吧")
                : buildNotification(Lyrics.displayName(this, t), Lyrics.displayArtist(this, t));
    }

    private void postNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        boolean hide = hideNotificationForNotiCenter();
        // 不在前台播放服务态就不主动贴通知：避免 App 刚打开、或已结束播放后残留一条
        // 无法被系统当作媒体通知管理的常驻通知（Android 17 起前台服务只在播放期间存在）。
        // 暂停后 detach 保留的普通通知（非 FGS）在“通知中心已接管”时顺手取消，避免双份。
        if (!fgActive) {
            if (hide) { try { nm.cancel(NID); } catch (Exception ignored) {} }
            return;
        }
        try {
            if (hide) {
                // 用户已经把静默占位划掉：本轮前台阶段不再回贴（重新播放/重新进入前台时重置）
                if (hiddenDismissed) return;
                Notification n = buildHiddenNotification();
                if (!fgHidden) {
                    fgHidden = true;
                    startForegroundCompat(n);
                } else {
                    nm.notify(NID, n);
                }
            } else {
                Notification n = currentNotification();
                if (fgHidden) {
                    fgHidden = false;
                    startForegroundCompat(n);   // 从静默占位切回正常媒体通知
                } else {
                    nm.notify(NID, n);
                }
            }
        } catch (Exception ignored) {}
    }

    private void updateNotification() {
        postNotification();
        refreshIsland();
        refreshSbLyrics();
    }

    /** 歌词匹配完成/手动锁定改了歌名歌手：只重发通知与会话元数据，并同步悬浮岛标题。
     *  不碰状态栏歌词的抓取流程，避免歌词回调里又触发一次匹配。 */
    private void refreshSongInfo(String bvid) {
        Track t = current();
        if (t == null || t.bvid == null || !t.bvid.equals(bvid)) return;
        publishMetadata();
        postNotification();
        if (islandShown && islandTitle != null) islandTitle.setText(Lyrics.displayName(this, t));
    }

    private void startForegroundCompat(Notification n) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        } else {
            startForeground(NID, n);
        }
    }

    /** 进入 mediaPlayback 前台服务。仅应在应用可见或用户操作触发的路径上调用
     *  （Android 17 起后台无 WIU 时 {@code startForeground} 可能抛异常）。
     *  @return false 表示当前不允许进入前台（调用方应放弃本次播放并提示，不可静默继续） */
    private boolean enterForeground() {
        try { if (session != null) session.setActive(true); } catch (Exception ignored) {}
        if (fgActive) return true;
        boolean hide = hideNotificationForNotiCenter();
        try {
            hiddenDismissed = false;
            fgHidden = hide;
            startForegroundCompat(hide ? buildHiddenNotification() : currentNotification());
            fgActive = true;
            Diag.log(this, hide ? "⏫ 进入前台播放服务（mediaPlayback；通知中心原子随身听已接管→静默占位）"
                    : "⏫ 进入前台播放服务（mediaPlayback）");
            return true;
        } catch (Exception e) {
            fgHidden = false;
            Diag.log(this, "⏫ 进入前台播放服务失败：" + e);
            return false;
        }
    }

    /** 退出前台服务。removeNotification=true 时移除通知（播放真正结束）；
     *  false 时 detach 保留通知（用户暂停/短暂失焦后仍可从通知或锁屏继续控制）。
     *  但“通知中心原子随身听已接管”时一律移除：控制面已有系统卡片，不需要再留一条重复通知。 */
    private void leaveForeground(boolean removeNotification) {
        if (!fgActive) return;
        boolean remove = removeNotification || hideNotificationForNotiCenter();
        try {
            stopForeground(remove ? STOP_FOREGROUND_REMOVE : STOP_FOREGROUND_DETACH);
        } catch (Exception ignored) {}
        fgActive = false;
        fgHidden = false;
        Diag.log(this, remove ? "⏬ 退出前台播放服务并移除通知（通知中心已接管或播放结束）"
                : "⏬ 退出前台播放服务（保留通知）");
    }

    /** 播放真正结束（顺序播完最后一首 / 不可恢复错误）：结束会话、归还焦点、退出前台并移除通知。
     *  Android 17 官方建议：播放结束后停止 FGS 并结束媒体会话，等用户明确恢复时再重新启动。
     *  这里不主动 stopSelf：前台界面（迷你播放条/播放页）仍持有本服务引用，保留普通后台服务
     *  让用户能再点播放；应用退到后台后系统会按后台服务策略回收，期间无前台服务、无通知、无声。 */
    private void finishPlayback() {
        transition.cancel();
        failStreak = 0;
        setPlaying(false);
        abandonFocus();
        try { if (session != null) session.setActive(false); } catch (Exception ignored) {}
        leaveForeground(true);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        // Android 16 及以前：后台可能通过 startForegroundService 拉起，系统要求 5 秒内进前台
        // （Android 17+ 的 ensureStarted 在后台不再走 FGS 启动，这条不会命中）
        if (!fgActive && Build.VERSION.SDK_INT < 37 && GugaApp.startedCount == 0) {
            enterForeground();
        }
        if (intent != null && intent.getAction() != null) {
            switch (intent.getAction()) {
                case "repost":
                    // 安卓 14+ 允许用户划掉前台服务通知；媒体面（通知中心/锁屏）靠这条通知挂载，
                    // 划掉后若不回贴，音乐还在放但控制面消失——只要队列还在就立刻重新贴出。
                    // 但通知中心原子随身听已接管时，占位通知被划掉就让它保持隐藏（不再回贴）。
                    if (current() != null) {
                        if (hideNotificationForNotiCenter()) {
                            hiddenDismissed = true;
                            Diag.log(this, "（静默占位被划掉，通知中心已接管控制面，不再回贴）");
                        } else {
                            Diag.log(this, "（通知被划掉，已重新贴出）");
                            updateNotification();
                        }
                    }
                    break;
                case "toggle": toggle(); break;
                case "next": next(true); break;
                case "prev": prev(); break;
            }
        }
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public void onDestroy() {
        sleep(0);
        cancelWarm();
        Diag.log(this, "⚠️ 服务被销毁（多半是系统杀后台）");
        // 服务没了就把自循环任务全停掉：trafficTicker / sbTicker / 看门狗都是每秒或每 3 秒
        // 自己重新投递的，不清会永久持有已销毁的 Service，还会继续虚增流量与播放统计
        playing = false;
        prepared = false;
        preparing = false;
        // 销毁前把最后一段未落盘的播放时长与流量刷进数据库，避免正在播放时被杀后台导致统计/流量少记
        try { flushStats(); } catch (Exception ignored) {}
        try { flushTraffic(); } catch (Exception ignored) {}
        watchdog.removeCallbacks(trafficTicker);
        watchdog.removeCallbacks(sbTicker);
        watchdog.removeCallbacks(islandCollapseTask);
        cancelWatchdog();
        listeners.clear();
        Lyrics.setSongInfoListener(null);
        Lyrics.setEditListener(null);
        ++vivoLrcLoadSequence;
        // 面板歌词缓存跟着服务走：不清会留着一份已销毁服务的歌词行，下次重建时先显示旧词
        vivoLrcLines = null;
        vivoLrcBvid = null;
        vivoLrcLoadingBvid = null;
        vivoLrcText = "";
        vivoLrcIdx = -2;
        // 归还音频焦点：进程还活着时系统不会自动回收，别的音乐 App 会一直拿不到焦点
        try { abandonFocus(); } catch (Exception ignored) {}
        fgActive = false;
        fgHidden = false;
        // 注销通知中心设置观察者（ContentObserver 持有本 Service，不注销会泄漏）
        try {
            if (notiCenterObserver != null) {
                getContentResolver().unregisterContentObserver(notiCenterObserver);
                notiCenterObserver = null;
            }
        } catch (Exception ignored) {}
        // 系统活跃播放回调里持有本 Service，销毁时必须注销
        try {
            if (playbackCb != null && audioMgr != null) {
                audioMgr.unregisterAudioPlaybackCallback(playbackCb);
                playbackCb = null;
            }
        } catch (Exception ignored) {}
        
        try { if (islandShown && islandView != null && islandWm != null) islandWm.removeView(islandView); } catch (Exception ignored) {}
        islandShown = false;
        hideSb();
        try { if (session != null) { session.setActive(false); session.release(); } } catch (Exception ignored) {}
        killFlac();
        effects.release();
        try { mp.release(); } catch (Exception ignored) {}
        inst = null;
        LyricWidget.show(this,"Apollo","点此打开播放器");
        super.onDestroy();
    }
}
