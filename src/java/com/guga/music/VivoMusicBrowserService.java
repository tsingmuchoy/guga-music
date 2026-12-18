package com.guga.music;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.MediaDescription;
import android.media.browse.MediaBrowser;
import android.media.session.MediaSession;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.service.media.MediaBrowserService;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * vivo 原子随身听（包名 com.vivo.musicwidgetmix）适配 —— 框架 MediaBrowserService（协作通道）。
 *
 * <p>为什么需要这个服务：原子随身听的小部件按「包名」挑控制器。命中它内置硬编码名单的
 * （QQ音乐/网易云/酷狗/喜马拉雅…）走各家的专属 SDK；名单外的应用，如果声明了
 * action=com.vivo.musicwidgetmix.support.service 的导出服务，会被它
 * {@code queryIntentServices(Intent(ACTION), GET_META_DATA)} 扫到并加入
 * {@code custom_insert_music_white_list}，从而路由到协作控制器 CooperateController（c0）——
 * 即深度协作通道，而不是通用兜底控制器。
 *
 * <p>准入（17.0.10.2 / Android 17 复核）：声明 service 只能让本应用被扫到加入 custom 名单，
 * 真正准入门槛是「在线音源白名单」或「用户开启在原子随身听显示（show_in_player）」二选一。
 * 后者由用户在手机界面操作：「原子随身听 → 全部应用 → Apollo → 在原子随身听显示」，
 * 由小部件自己的 AppDetailActivity 写入，无需 adb / shell 写任何 settings 字符串。
 *
 * <p>协作控制器实际用到的接口（按逆向结论实现，改动前请先看 docs/vivo-protocol.md）：
 * <ul>
 *   <li>连接：{@code onGetRoot} 必须返回非 null；会话 token 通过 {@link #setSessionToken} 下发——
 *       框架 MediaBrowser 由 Binder 回调 {@code onConnect(root, session, extras)} 取到，
 *       <b>不是</b>塞进 BrowserRoot extras，塞 extras 无效。</li>
 *   <li>浏览：它只认三个固定根 id —— {@code vivomusicmix_current_list}（正在播放）、
 *       {@code vivomusicmix_favorite_list}（收藏）、{@code vivomusicmix_local_list}（本地），
 *       通过 subscribe(parentId, options) 拉取，options 里带 {@code vivomusicmix_key_media_page}（页码）。
 *       注意 17.0.10.2 的 c0 每次翻页/刷新都会新增一个永不取消的订阅，且广播
 *       {@code notifyChildrenChanged} 会把所有历史页订阅按各自页码重放，所以广播刷新要极度克制
 *       （见 {@link #onQueueChanged()}）。</li>
 *   <li>条目：mediaId→歌单标识，title（MediaDescription.title）→曲名，subtitle→歌手；
 *       最后一条的 description extras 带上 {@code vivomusicmix_key_has_more} 与
 *       {@code vivomusicmix_key_media_page}（c0 当作 pageNext，即下一页页码，回 {@code page+1}）。</li>
 *   <li>点播：{@code playFromMediaId(mediaId, extras)}，extras 里 {@code vivomusicmix_key_list}
 *       指明来自哪个列表。</li>
 * </ul>
 *
 * <p>安全面：exported 服务，任何应用都能浏览歌单标题并控制播放，与一切标准媒体浏览器服务相同；
 * 不暴露文件、账号凭证、设置等任何非媒体能力。
 */
public class VivoMusicBrowserService extends MediaBrowserService {

    /** 小部件发现用 action，勿改。 */
    public static final String ACTION_SUPPORT = "com.vivo.musicwidgetmix.support.service";

    /** 小部件只认这三个根节点 id，勿改。 */
    public static final String LIST_CURRENT = "vivomusicmix_current_list";
    public static final String LIST_FAVORITE = "vivomusicmix_favorite_list";
    public static final String LIST_LOCAL = "vivomusicmix_local_list";

    /** 小部件传来的页码 / 我们回给它的分页信息。 */
    private static final String KEY_PAGE = "vivomusicmix_key_media_page";
    private static final String KEY_HAS_MORE = "vivomusicmix_key_has_more";
    /** 小部件点播时回传它取自哪个列表。 */
    private static final String KEY_LIST = "vivomusicmix_key_list";

    private static final String ROOT_ID = "guga_root";
    private static final int PAGE_SIZE = 50;

    /** 列表快照：点播时按 mediaId 里的序号取回同一份数据，避免列表刷新导致错位。 */
    private static volatile List<Track> favSnapshot = Collections.emptyList();
    private static volatile List<Track> localSnapshot = Collections.emptyList();
    private static volatile long favStamp = 0L;
    private static volatile long localStamp = 0L;

    private static volatile VivoMusicBrowserService inst;

    private final Handler main = new Handler(Looper.getMainLooper());
    private int tokenRetry = 0;
    private Runnable tokenRetryTask;
    private volatile boolean destroyed = false;
    private volatile boolean favLoading = false;
    private final Object favLock = new Object();   // 多个 Binder 线程可能同时订阅收藏列表

    /**
     * 分页订阅安全门（17.0.10.2 复核）：
     * 小部件 c0 每翻一页都会用新的回调 token 调一次 subscribe(parentId, options, callback)，
     * 平台 MediaBrowserService 的订阅表只增不减（c0 从不 unsubscribe），而且
     * notifyChildrenChanged 的 options 匹配只看标准 key（EXTRA_MEDIA_ID/START_TIME，都是空值），
     * 所以任何一次广播都会把**所有历史页订阅**各自按自己的页码回调一遍：
     * c0 对 page==0 的回调会 clear 缓存、page>0 的 addAll，顺序无保证，会把它的列表缓存
     * 拼乱/重复（随后按索引点歌就越界或播错歌），UI 侧还会把每页数据重复 addAll。
     * 因此只在“小部件刚连上、只订阅过一次、且还没下发过任何条目”时才允许广播重拉
     * （典型场景：小部件先于播放服务就绪，首屏拿到空列表）。之后一律不再广播，列表刷新
     * 交给小部件自己的下拉刷新（它会重新订阅第一页）。
     */
    private final AtomicInteger loadCalls = new AtomicInteger(0);
    private volatile boolean deliveredAny = false;
    private volatile boolean notifySent = false;

    @Override
    public void onCreate() {
        super.onCreate();
        inst = this;
        publishToken(null);
    }

    @Override
    public void onDestroy() {
        destroyed = true;
        inst = null;
        // 清掉未执行的重试任务：否则已销毁的 Service 仍被 Handler 引用，还会继续拉起播放服务
        if (tokenRetryTask != null) {
            main.removeCallbacks(tokenRetryTask);
            tokenRetryTask = null;
        }
        super.onDestroy();
    }

    // ------------------------------------------------------------------ 会话 token

    /**
     * 把 PlayerService 的会话 token 交给框架，框架会随 Binder 回调 {@code onConnect()} 下发给客户端。
     * 时序很关键：客户端连接那一刻框架就把当时的 token 一次性发过去，之后再改不会补发，
     * 所以 token 必须尽早就绪（PlayerService 会在会话建立时立刻调 {@link #onSessionReady}）。
     */
    private void publishToken(MediaSession.Token ready) {
        if (destroyed) return;
        MediaSession.Token t = ready;
        if (t == null) {
            PlayerService ps = PlayerService.get();
            if (ps != null) t = ps.getSessionToken();
        }
        if (t == null) {
            // 小部件先于播放服务连接时，尽量把 PlayerService 拉起来拿 token。
            // Android 17 起 ensureStarted 在后台只起普通 Service（不进前台、不贴通知、不出声），
            // 系统若拒绝会抛异常被吞掉，等用户打开 App 后 onSessionReady 再补发 token。
            // 同一时刻只保留一条重试链，避免每次 onGetRoot 都叠加 20 秒的定时重试。
            if (tokenRetry < 40 && tokenRetryTask == null) {
                tokenRetry++;
                try {
                    PlayerService.ensureStarted(this);
                } catch (Exception ignored) {
                }
                tokenRetryTask = new Runnable() {
                    @Override public void run() {
                        tokenRetryTask = null;
                        publishToken(null);
                    }
                };
                main.postDelayed(tokenRetryTask, 500);
            }
            return;
        }
        if (tokenRetryTask != null) {
            main.removeCallbacks(tokenRetryTask);
            tokenRetryTask = null;
        }
        try {
            // 平台的 setSessionToken 只能设一次，重复调会抛 IllegalStateException
            if (getSessionToken() == null) setSessionToken(t);
        } catch (Exception ignored) {}
    }

    /** PlayerService 会话建立后立刻调用：第一时间把 token 交给框架，避免客户端先连上拿到空 token。 */
    public static void onSessionReady(MediaSession.Token token) {
        VivoMusicBrowserService s = inst;
        if (s != null) {
            try {
                s.publishToken(token);
            } catch (Exception ignored) {}
        }
    }

    /** 播放队列内容变化（整份队列被替换、冷启动恢复存档）后，尝试让小部件重新拉一次列表。
     *  平台只在 subscribe 那一刻回调 onLoadChildren，不 notifyChildrenChanged 的话小部件首屏
     *  拿到的空列表会一直空着。但 c0 每翻一页都会新增一个永不取消的订阅，广播一次就会把
     *  所有历史页按各自页码全部重放 → c0 的列表缓存/UI 列表被重复拼装。
     *  所以这里加了安全门：只有“至今只收到过一次加载请求且从未下发过任何条目”的历史阶段
     *  才值得广播一次（见 {@link #loadCalls} / {@link #deliveredAny} 注释），之后一律静默，
     *  避免切歌/换队列时把用户已经翻出来的列表搞乱。 */
    public static void onQueueChanged() {
        final VivoMusicBrowserService s = inst;
        if (s == null) return;
        s.main.post(() -> {
            try {
                // 只在“唯一一次订阅、首屏拿到的是空列表、现在终于有内容可下发”的窗口广播一次。
                // 一旦成功下发过内容、或已经广播过、或订阅超过一次（翻页/多次刷新会累积订阅），
                // 就永不再广播，避免多页订阅被重放导致列表重复、点歌按索引越界。
                if (s.deliveredAny || s.notifySent || s.loadCalls.get() != 1) return;
                PlayerService ps = PlayerService.get();
                if (ps == null || ps.getQueue().isEmpty()) return;
                s.notifySent = true;
                s.notifyChildrenChanged(LIST_CURRENT);
            } catch (Exception ignored) {}
        });
    }

    // ------------------------------------------------------------------ 浏览树

    @Override
    public BrowserRoot onGetRoot(String clientPackageName, int clientUid, Bundle rootHints) {
        publishToken(null);
        // 面板刚连上的这一刻，它还没机会收到 onExtrasChanged。若此时歌已经在播（歌词也早就
        // 发布过），不补推的话面板要等到下一次换行才显示歌词，开头十几秒是空的。
        PlayerService ps = PlayerService.get();
        if (ps != null) ps.republishVivoLyrics();
        Bundle extras = new Bundle();
        extras.putString("guga_app", "com.guga.music");
        return new BrowserRoot(ROOT_ID, extras);
    }

    @Override
    public void onLoadChildren(String parentId, Result<List<MediaBrowser.MediaItem>> result) {
        onLoadChildren(parentId, result, null);
    }

    @Override
    public void onLoadChildren(String parentId, Result<List<MediaBrowser.MediaItem>> result, Bundle options) {
        int page = 0;
        if (options != null) page = Math.max(0, options.getInt(KEY_PAGE, 0));
        // options 来自任意可绑定本导出服务的客户端：先夹住上界，别让 page*PAGE_SIZE 溢出成负数
        page = Math.min(page, Integer.MAX_VALUE / PAGE_SIZE);
        if (LIST_CURRENT.equals(parentId)) {
            loadCalls.incrementAndGet();
            if (page > 0) deliveredAny = true;   // 已经存在多页订阅：从此不再广播刷新
            PlayerService ps = PlayerService.get();
            if (ps == null) {
                // 小部件经常先于播放服务连接（是它把本进程拉起来的，此时 PlayerService 还没创建）。
                // 先尝试拉起普通 Service；同时直接读 player_state 存档给出首屏列表——
                // 若只回空列表、指望之后 notifyChildrenChanged 补，小部件会一直空着，
                // 且多页订阅后也没法再安全广播。
                try { PlayerService.ensureStarted(this); } catch (Exception ignored) {}
                ps = PlayerService.get();
            }
            List<Track> q = ps == null ? loadSavedQueue() : ps.getQueue();
            List<MediaBrowser.MediaItem> out = pageItems(q, page, LIST_CURRENT);
            if (!out.isEmpty()) deliveredAny = true;
            result.sendResult(out);
        } else if (LIST_LOCAL.equals(parentId) || LIST_FAVORITE.equals(parentId)) {
            // 用户要求：原子随身听只保留「正在播放」列表，不要收藏 / 本地（下载）列表。
            // 小部件的列表 Tab 显隐与循环模式图标共用 support_event 的 512/1024 位，
            // 清位会让单曲/随机图标变灰，所以改在数据层返回空列表：Tab 仍在但内容为空。
            // 不拉起播放服务、不读数据库/网络，也省掉无谓的请求。
            result.sendResult(new ArrayList<MediaBrowser.MediaItem>());
        } else {
            result.sendResult(new ArrayList<MediaBrowser.MediaItem>());
        }
    }

    /** 播放服务尚未创建时的首屏数据源：直接读 PlayerService 的 player_state 存档
     *  （字段与 {@code PlayerService.persistState()} / {@code restoreState()} 完全一致）。
     *  进程被小部件拉起但 PlayerService 还没起来时，若只回空列表，小部件首屏会一直空着。 */
    private List<Track> loadSavedQueue() {
        try {
            SharedPreferences sp = getSharedPreferences("player_state", MODE_PRIVATE);
            String json = sp.getString("queue_json", null);
            if (json == null || json.isEmpty()) return Collections.emptyList();
            JSONArray arr = new JSONArray(json);
            List<Track> out = new ArrayList<>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                Track t = new Track();
                t.bvid = o.optString("bvid");
                t.cid = o.optLong("cid");
                t.title = o.optString("title");
                t.cover = o.optString("cover");
                t.author = o.optString("author");
                t.durationSec = o.optInt("duration");
                if (t.bvid != null && !t.bvid.isEmpty()) out.add(t);
            }
            return out;
        } catch (Throwable t) {
            return Collections.emptyList();
        }
    }

    /** 本地音乐：本地歌单里的全部歌曲。
     *  <p>⚠️ 当前不可达：{@link #onLoadChildren} 里 LIST_LOCAL 直接回空列表（用户要求只保留
     *  「正在播放」）。实现保留以便日后恢复该列表；注意它读数据库，恢复时须挪到后台线程，
     *  不要放回 Binder 回调里直接跑。 */
    private void loadLocal(final Result<List<MediaBrowser.MediaItem>> result, final int page) {
        // 与收藏列表同口径：60 秒后重读一次，避免导入/删除本地歌单后小部件一直显示旧列表。
        // 空快照也要重读（原先 isEmpty() 判断会让「删到空」永远停在空列表）。
        if (localSnapshot.isEmpty() || System.currentTimeMillis() - localStamp > 60_000L) {
            try {
                List<Track> all = new ArrayList<>();
                LocalDb db = new LocalDb(this);
                for (LocalDb.Playlist p : db.playlists()) {
                    List<Track> ts = db.tracks(p.id);
                    if (ts != null) all.addAll(ts);
                }
                localSnapshot = all;
                localStamp = System.currentTimeMillis();
            } catch (Exception ignored) {}
        }
        result.sendResult(pageItems(localSnapshot, page, LIST_LOCAL));
    }

    /** 收藏：B 站收藏夹里各收藏夹的歌曲（拉平）。未登录时按协议回 error_code=505。
     *  <p>⚠️ 当前不可达：{@link #onLoadChildren} 里 LIST_FAVORITE 直接回空列表。实现保留以便
     *  日后恢复；恢复时注意它是一次网络级联（folders → 逐个 favTracks），必须留在后台回调链里。 */
    private void loadFavorite(final Result<List<MediaBrowser.MediaItem>> result, final int page) {
        PlayerService ps = PlayerService.get();
        final BiliApi api = ps == null ? null : ps.getApi();
        if (api == null || !api.isLoggedIn()) {
            result.sendResult(new ArrayList<MediaBrowser.MediaItem>());
            reportNotLogin(ps);
            return;
        }
        long now = System.currentTimeMillis();
        if (!favSnapshot.isEmpty() && now - favStamp < 60_000L) {
            result.sendResult(pageItems(favSnapshot, page, LIST_FAVORITE));
            return;
        }
        synchronized (favLock) {
            if (favLoading) { // 正在拉取，先给缓存
                result.sendResult(pageItems(favSnapshot, page, LIST_FAVORITE));
                return;
            }
            favLoading = true;
        }
        result.detach();
        // 20 秒安全网：回调万一不回来，别让客户端永久挂起、也别把 favLoading 永久卡住
        main.postDelayed(() -> {
            synchronized (favLock) { if (!favLoading) return; favLoading = false; }
            try { result.sendResult(pageItems(favSnapshot, page, LIST_FAVORITE)); }
            catch (Exception ignored) {}
        }, 20_000L);
        api.favFolders(new BiliApi.Cb<List<BiliApi.FavFolder>>() {
            @Override public void onOk(List<BiliApi.FavFolder> folders) {
                final List<Track> all = new ArrayList<>();
                if (folders == null || folders.isEmpty()) {
                    finishFav(result, page, all);
                    return;
                }
                collectFolder(api, folders, 0, all, result, page);
            }

            @Override public void onErr(String msg) {
                finishFav(result, page, Collections.<Track>emptyList());
            }
        });
    }

    private void collectFolder(final BiliApi api, final List<BiliApi.FavFolder> folders, final int idx,
                               final List<Track> acc, final Result<List<MediaBrowser.MediaItem>> result, final int page) {
        if (idx >= folders.size()) {
            finishFav(result, page, acc);
            return;
        }
        final BiliApi.FavFolder f = folders.get(idx);
        api.favTracks(f.id, new BiliApi.Cb<List<Track>>() {
            @Override public void onOk(List<Track> tracks) {
                if (tracks != null) acc.addAll(tracks);
                collectFolder(api, folders, idx + 1, acc, result, page);
            }

            @Override public void onErr(String msg) {
                collectFolder(api, folders, idx + 1, acc, result, page);
            }
        });
    }

    private void finishFav(Result<List<MediaBrowser.MediaItem>> result, int page, List<Track> all) {
        // 只结算一次：超时安全网已发过结果时，迟到的真回调不再重复 sendResult（会抛 IllegalStateException）
        synchronized (favLock) {
            if (!favLoading) return;
            favLoading = false;
        }
        favSnapshot = all;
        favStamp = System.currentTimeMillis();
        try { result.sendResult(pageItems(favSnapshot, page, LIST_FAVORITE)); }
        catch (Exception ignored) {}
    }

    /**
     * 切一页并生成条目。mediaId 形如 {@code vivomusicmix_current_list:12~BV…}（列表 id + 序号），
     * 点播时按它回查同一份列表；小部件回传的 {@code vivomusicmix_key_list} 也是这个列表 id。
     * 最后一条的 extras 带上分页信息，小部件据此判断还有没有下一页。
     */
    private List<MediaBrowser.MediaItem> pageItems(List<Track> src, int page, String listId) {
        List<MediaBrowser.MediaItem> out = new ArrayList<>();
        if (src == null) return out;
        // 双保险：即使内部调用方传了超大页码，也不做乘法溢出、不返回负下标
        if (page < 0 || page > Integer.MAX_VALUE / PAGE_SIZE) return out;
        int from = Math.min(page * PAGE_SIZE, src.size());
        int to = Math.min(src.size(), from + PAGE_SIZE);
        // 分页标记要挂在"本页最后一个真正下发的条目"上：队列里可能有 null 占位，
        // 若直接判 i == to-1，最后一条恰好为 null 时这个 extras 就丢了，
        // 小部件拿不到 has_more 就提前停止加载。
        int lastValid = -1;
        for (int i = from; i < to; i++) if (src.get(i) != null) lastValid = i;
        for (int i = from; i < to; i++) {
            Track t = src.get(i);
            if (t == null) continue;
            Bundle extras = null;
            if (i == lastValid) {
                extras = new Bundle();
                extras.putBoolean(KEY_HAS_MORE, to < src.size());
                // 17.0.10.2 的 c0 把这个值记作 pageNext（musicList.setPageIndex(i10)，日志"pageNext"），
                // 语义是“下一页页码”而不是当前页；UI 自己用 mCurrentPage 自增，但协议上回 page+1 才自洽。
                extras.putInt(KEY_PAGE, page + 1);
            }
            out.add(item(LIST_CURRENT.equals(listId) ? currentMediaId(i, t) : listId + ":" + i, t, extras));
        }
        return out;
    }

    private MediaBrowser.MediaItem item(String mediaId, Track t, Bundle extras) {
        // 与播放页/通知栏同口径：匹配到歌词后用原歌名/歌手（服务本身即 Context）
        String name = Lyrics.displayName(this, t);
        String artist = Lyrics.displayArtist(this, t);
        MediaDescription.Builder d = new MediaDescription.Builder()
                .setMediaId(mediaId)
                .setTitle(name)
                .setSubtitle(artist)
                .setDescription(artist);
        if (extras != null) d.setExtras(extras);
        return new MediaBrowser.MediaItem(d.build(), MediaBrowser.MediaItem.FLAG_PLAYABLE);
    }

    // ------------------------------------------------------------------ 点播

    /**
     * 供 PlayerService 的 onPlayFromMediaId 调用：小部件点了某个条目。
     * mediaId 形如 {@code vivomusicmix_current_list:12~BV…}（真机逆向确认前缀就是完整列表 id）；
     * 列表 id 以 mediaId 前缀为准，extras 里的 {@code vivomusicmix_key_list} 作为交叉校验。
     */
    public static void playMediaId(Context ctx, String mediaId, String listId) {
        if (mediaId == null) return;
        int c = mediaId.lastIndexOf(':');
        if (c < 0) return;
        String kind = mediaId.substring(0, c);
        if (listId != null && !listId.isEmpty() && !listId.equals(kind)) return;
        // “正在播放”是唯一公开列表；一个裸位置不能识别旧列表里的歌曲。
        if (!LIST_CURRENT.equals(kind)) return;
        PlayerService ps = PlayerService.get();
        if (ps == null) {
            try { PlayerService.ensureStarted(ctx); } catch (Exception ignored) {}
            return;
        }
        ps.playFromVivo(mediaId);
    }

    static String currentMediaId(int index, Track track) {
        if (track == null || track.bvid == null || track.bvid.isEmpty()) return "";
        // Apollo 的公开队列以 BVID 标识曲目；cid 可能在播放时异步补齐，不能用于此 ID。
        return LIST_CURRENT + ":" + index + "~" + track.bvid;
    }

    static int resolveCurrentMediaId(String id, List<Track> queue) {
        if (id == null || !id.startsWith(LIST_CURRENT + ":")) return -1;
        int start = LIST_CURRENT.length() + 1;
        int sep = id.indexOf('~', start);
        if (sep <= start) return -1;  // 拒绝旧客户端缓存的裸序号
        try {
            int position = Integer.parseInt(id.substring(start, sep));
            return position >= 0 && position < queue.size()
                    && id.equals(currentMediaId(position, queue.get(position))) ? position : -1;
        } catch (NumberFormatException e) { return -1; }
    }

    /**
     * 未登录回执：平台 MediaBrowserService.Result 没有 sendError，
     * 改用协议里的会话事件回执（key_action=GET_LIST + error_code=505），小部件会转成「未登录」提示。
     */
    static void reportNotLogin(PlayerService ps) {
        if (ps == null) return;
        ps.sendVivoError("vivomusicmix.media.action.GET_LIST", 505);
    }
}
