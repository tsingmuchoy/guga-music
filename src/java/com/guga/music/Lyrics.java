package com.guga.music;

import android.content.Context;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 歌词引擎 v4：QQ音乐 / 网易云 / 酷狗 / AMLL TTML / LRCLIB 按用户设置顺序级联（默认 QQ->网易云->酷狗->AMLL->LRCLIB），B 站字幕兜底；本地缓存 lyrics_v5 目录 */
public class Lyrics {

public static class Line {
public final long timeMs;
public final String text;
public String trans; // 中文翻译（有数据时按时间戳对齐进来）
public String roma;  // 罗马音（同上）
public List<Word> words; // 逐字时间轴（网易云 YRC / AMLL TTML，有数据时才有）
public Line(long t, String s) { timeMs = t; text = s; }
}

/** 逐字时间轴的一个字/词 */
public static class Word {
public long startMs; public long durMs; public String text;
public Word(long s, long d, String t) { startMs = s; durMs = d; text = t; }
}

public static class Result {
public final List<Line> lines;
public final String source;
/** 歌词所属歌曲的原歌名/歌手（缓存头或本次匹配回填；为空时显示层走线索/视频标题兜底） */
public String song = ""; public String singer = "";
public Result(List<Line> l, String s) { lines = l; source = s; }
public boolean has() { return lines != null && !lines.isEmpty(); }
}

public interface Cb { void onResult(Result r); }

private static final ExecutorService POOL = Executors.newCachedThreadPool();
/** 同一 bvid 在途取词合并：首播 fireTrack 双发、播放页/全屏/状态栏三入口并发时，
 *  共享同一个 Future，避免六源级联请求翻倍与并发写同一缓存文件（读到半写内容）。首个完成后移除。 */
private static final ConcurrentHashMap<String, Future<Result>> INFLIGHT = new ConcurrentHashMap<>();
private static final Pattern STAMP = Pattern.compile("\\[(\\d{1,2}):(\\d{1,2})(?:\\.(\\d{1,3}))?\\]");

// ---------------- LRC 解析 ----------------
public static List<Line> parseLrc(String lrc) {
List<Line> out = new ArrayList<>();
if (lrc == null) return out;
for (String raw : lrc.split("\n")) {
Matcher m = STAMP.matcher(raw);
List<Long> times = new ArrayList<>();
int lastEnd = 0;
while (m.find()) {
long ms = Long.parseLong(m.group(1)) * 60000 + Long.parseLong(m.group(2)) * 1000;
String frac = m.group(3);
if (frac != null) {
long f = Long.parseLong(frac);
ms += frac.length() == 1 ? f * 100 : frac.length() == 2 ? f * 10 : f;
}
times.add(ms);
lastEnd = m.end();
}
if (times.isEmpty()) continue;
String text = raw.substring(lastEnd).trim();
if (text.isEmpty()) continue;
for (long t : times) out.add(new Line(t, text));
}
Collections.sort(out, (a, b) -> Long.compare(a.timeMs, b.timeMs));
return out;
}

public static int indexAt(List<Line> lines, long pos) {
int lo = 0, hi = lines.size() - 1, ans = -1;
while (lo <= hi) {
int mid = (lo + hi) / 2;
if (lines.get(mid).timeMs <= pos) { ans = mid; lo = mid + 1; }
else hi = mid - 1;
}
return ans;
}

/** 把已解析的歌词行序列化回标准 LRC（{@code [mm:ss.xx]文本}），供外部媒体面板
 *  （原子随身听）自己按播放进度滚动。行内不做翻译/罗马音拼接——那是本 App 歌词页的
 *  富文本展示，面板只有一行位置，拼进去会挤成一团。
 *
 *  offsetMs 会整体平移到时间戳上：用户调过「歌词偏移」说明这份歌词与音频有系统性偏差，
 *  面板若按原始时间轴走会一直显示错行，所以这里把偏差直接烙进文本。负值夹到 0，
 *  避免出现 {@code [-1:59.90]} 这种面板解析不了的负时间戳。 */
public static String toLrc(List<Line> lines, int offsetMs) {
if (lines == null || lines.isEmpty()) return "";
StringBuilder sb = new StringBuilder(lines.size() * 32);
for (Line l : lines) {
if (l == null) continue;
long ms = Math.max(0L, l.timeMs + offsetMs);
long m = ms / 60000, s = (ms % 60000) / 1000, cs = (ms % 1000) / 10;
sb.append('[');
if (m < 10) sb.append('0');
sb.append(m).append(':');
if (s < 10) sb.append('0');
sb.append(s).append('.');
if (cs < 10) sb.append('0');
sb.append(cs).append(']').append(l.text == null ? "" : l.text).append('\n');
}
return sb.toString();
}

// ---------------- 标题清洗与线索提取 ----------------
static String cleanTitle(String raw) {
if (raw == null) return "";
String s = raw;
s = s.replaceAll("【[^】]*】", " ").replaceAll("\\[[^\\]]*\\]", " ")
.replaceAll("「[^」]*」", " ").replaceAll("\\([^)]*\\)", " ")
.replaceAll("（[^）]*）", " ");
s = s.replaceAll("(?i)官方|正式版|完整版|高清|超清|修复", " ");
s = s.replaceAll("\\s+", " ").trim();
return s;
}

static final class Hints {
String name = "";
String artist = "";
final List<String> nameCands = new ArrayList<>();
final List<String> queries = new ArrayList<>();
}

static Hints hintsOf(Track t) {
Hints h = new Hints();
String raw = t.title == null ? "" : t.title;
Matcher bm = Pattern.compile("《([^》]+)》").matcher(raw);
if (bm.find()) {
h.name = bm.group(1).trim();
String before = cleanTitle(raw.substring(0, bm.start()));
String[] seg = before.split("[-—|/]");
h.artist = seg.length==0 ? "" : seg[seg.length - 1].trim();
}
String cleaned = cleanTitle(raw);
if (h.name.isEmpty() && !cleaned.isEmpty()) {
String[] parts = cleaned.split("\\s+-\\s+|\\s+—\\s+");
if (parts.length == 2) {
h.name = parts[1].trim();
h.artist = parts[0].trim();
h.nameCands.add(parts[0].trim());
h.nameCands.add(parts[1].trim());
} else {
h.name = cleaned;
}
}
if (!h.name.isEmpty() && !h.nameCands.contains(h.name)) h.nameCands.add(0, h.name);
if (!cleaned.isEmpty() && !h.nameCands.contains(cleaned)) h.nameCands.add(cleaned);
Set<String> qs = new LinkedHashSet<>();
if (!h.artist.isEmpty() && !h.name.isEmpty()) qs.add(h.artist + " " + h.name);
if (!h.artist.isEmpty() && !h.name.isEmpty()) qs.add(h.artist + " - " + h.name);
if (!h.name.isEmpty()) qs.add(h.name);
if (!cleaned.isEmpty()) qs.add(cleaned);
if (!raw.trim().isEmpty()) qs.add(raw.trim());
h.queries.addAll(qs);
return h;
}

private static String normName(String s) {
if (s == null) return "";
return s.toLowerCase().replaceAll("[\\s\\(\\)（）\\[\\]【】\\-·•、,，。!！?？:：;；'\"“”‘’]", "");
}

/** 100 同名 / 80 互含 / 50 高重叠 / 0 无关 */
private static int nameScore(String candName, List<String> hints) {
String c = normName(candName);
if (c.isEmpty()) return 0;
int best = 0;
for (String hint : hints) {
String n = normName(hint);
if (n.isEmpty()) continue;
if (c.equals(n)) best = Math.max(best, 100);
else if (c.contains(n) || n.contains(c)) best = Math.max(best, 80);
else {
Set<Character> set = new HashSet<>();
for (char ch : n.toCharArray()) set.add(ch);
int hit = 0;
for (char ch : c.toCharArray()) if (set.contains(ch)) hit++;
if (c.length() > 0 && (double) hit / c.length() >= 0.6) best = Math.max(best, 50);
}
}
return best;
}

// ---------------- 主流程 ----------------
public static void fetchFor(final Context ctx, final Track track, final BiliApi api, final Cb cb) {
final String key = track == null || track.bvid == null ? "" : track.bvid;
if (key.isEmpty()) {
// 没有 bvid 无法去重，照旧各自跑
POOL.execute(() -> {
Result r = fetchSync(ctx.getApplicationContext(), track, api);
new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> cb.onResult(r));
});
return;
}
// 同 bvid 并发取词合并：首播 fireTrack 两次 / 多入口同时取词时只跑一次 fetchSync
Future<Result> f = INFLIGHT.get(key);
if (f == null) {
FutureTask<Result> ft = new FutureTask<>(() -> fetchSync(ctx.getApplicationContext(), track, api));
f = INFLIGHT.putIfAbsent(key, ft);
if (f == null) {
f = ft;
POOL.execute(ft);
}
}
final Future<Result> ff = f;
POOL.execute(() -> {
Result r;
try {
r = ff.get();
} catch (Exception e) {
r = null;
}
INFLIGHT.remove(key, ff);
// 审校补丁：fetchSync 极端异常时 ff.get() 抛错，回调绝不能收到 null（播放页/歌词页直接 r.has() 会 NPE），
// 转空结果，与“未命中”同口径，界面显示暂无歌词。
final Result fr = r != null ? r : new Result(new ArrayList<>(), "");
new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> cb.onResult(fr));
});
}

// ---------------- 专辑封面（轻量化设计·三源） ----------------
// 网易云 + QQ + 酷我三源汇池统一排序：歌手命中组绝对优先（防同名翻唱抢位，v1.17.0 教训），
// 组内按歌名分、时长差排；无歌手命中时仅接受「歌名完全一致且时长差≤3秒」。
// 结果只存内存（进程级 Map），图片走 ImgLoader 原有内存缓存；不写任何磁盘文件。
public interface CoverCb { void onCover(String url); }
// 并发容器：get 在调用线程（播放页/通知栏）、put 在 POOL 后台线程、remove 在手动锁定流程，
// 三者不同线程。HashMap 并发扩容会丢数据、极端情况下读线程死循环，故用 ConcurrentHashMap
// （value 用 "" 表示"查过但没有"，不用 null，符合其不允许 null 的约束；与下方 AUTO_SONG 同口径）
private static final java.util.Map<String, String> COVER_MEM = new java.util.concurrent.ConcurrentHashMap<>();
/** 自动匹配到的歌曲信息（按 bvid 记 [歌名, 歌手]，仅内存）：播放页/通知栏显示用；手动锁定优先，字幕兜底/未命中时清除 */
private static final java.util.Map<String, String[]> AUTO_SONG = new java.util.concurrent.ConcurrentHashMap<>();
/** 歌曲信息变化订阅者（目前只有 PlayerService）：歌词匹配到/手动锁定后，通知栏与媒体会话要即时跟着换 */
public interface SongInfoListener { void onSongInfoChanged(String bvid); }
private static volatile SongInfoListener songInfoListener;
public static void setSongInfoListener(SongInfoListener l) { songInfoListener = l; }
/** 匹配发生在线程池，回调一律切主线程（通知/会话刷新走主线程） */
static void fireSongInfo(String bvid) {
if (bvid == null || songInfoListener == null) return;
new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
SongInfoListener l = songInfoListener;
if (l == null) return;
try { l.onSongInfoChanged(bvid); } catch (Exception ignored) {}
});
}
/** 用户显式换词，与自动匹配的歌名更新分开，避免外部面板反复触发取词。 */
interface EditListener { void onLyricsEdited(String bvid, Result result); }
private static volatile EditListener editListener;
static void setEditListener(EditListener l) { editListener = l; }
static void fireLyricsEdit(String bvid, Result result) {
EditListener l = editListener;
if (l == null || bvid == null) return;
new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
if (editListener == l) l.onLyricsEdited(bvid, result);
});
}

private static boolean sameStr(String a, String b) { return a == null ? b == null : a.equals(b); }
/** 记录自动匹配的歌曲信息（歌名空时清除，显示层回落到视频标题）；值真变了才通知外部刷新 */
private static void recordAutoSong(String bvid, String name, String artist) {
if (bvid == null) return;
String[] nw = (name != null && !name.isEmpty()) ? new String[]{name, artist == null ? "" : artist} : null;
String[] old = AUTO_SONG.get(bvid);
boolean changed = nw == null ? old != null
        : old == null || !sameStr(old[0], nw[0]) || !sameStr(old[1], nw[1]);
if (nw != null) AUTO_SONG.put(bvid, nw); else AUTO_SONG.remove(bvid);
if (changed) fireSongInfo(bvid);
}

public static boolean isCoverArt(Context ctx) {
return ctx.getSharedPreferences("lyrics_cfg", Context.MODE_PRIVATE).getBoolean("cover_art", true);
}
public static void setCoverArt(Context ctx, boolean on) {
ctx.getSharedPreferences("lyrics_cfg", Context.MODE_PRIVATE).edit().putBoolean("cover_art", on).apply();
}

// 日/韩歌曲的中文翻译与罗马音开关（用户自选，存 lyrics_cfg，默认开）
public static boolean isShowTrans(Context ctx) {
return ctx.getSharedPreferences("lyrics_cfg", Context.MODE_PRIVATE).getBoolean("show_trans", true);
}
public static void setShowTrans(Context ctx, boolean on) {
ctx.getSharedPreferences("lyrics_cfg", Context.MODE_PRIVATE).edit().putBoolean("show_trans", on).apply();
}
public static boolean isShowRoma(Context ctx) {
return ctx.getSharedPreferences("lyrics_cfg", Context.MODE_PRIVATE).getBoolean("show_roma", true);
}
public static void setShowRoma(Context ctx, boolean on) {
ctx.getSharedPreferences("lyrics_cfg", Context.MODE_PRIVATE).edit().putBoolean("show_roma", on).apply();
}
public static boolean isShowWords(Context ctx) {
return ctx.getSharedPreferences("lyrics_cfg", Context.MODE_PRIVATE).getBoolean("show_words", true);
}
public static void setShowWords(Context ctx, boolean on) {
ctx.getSharedPreferences("lyrics_cfg", Context.MODE_PRIVATE).edit().putBoolean("show_words", on).apply();
}
public static boolean isSimWords(Context ctx) {
return ctx.getSharedPreferences("lyrics_cfg", Context.MODE_PRIVATE).getBoolean("sim_words", false);
}
public static void setSimWords(Context ctx, boolean on) {
ctx.getSharedPreferences("lyrics_cfg", Context.MODE_PRIVATE).edit().putBoolean("sim_words", on).apply();
}

/** 歌词偏移（按视频绑定保存）：用户手动校准某支视频与歌词的时间差，毫秒；正数=歌词延后出现 */
public static int offsetOf(Context ctx, String bvid) {
if (bvid == null) return 0;
return ctx.getSharedPreferences("lyric_offset", Context.MODE_PRIVATE).getInt("off_" + bvid, 0);
}
public static void setOffset(Context ctx, String bvid, int ms) {
if (bvid == null) return;
android.content.SharedPreferences.Editor e =
ctx.getSharedPreferences("lyric_offset", Context.MODE_PRIVATE).edit();
if (ms == 0) e.remove("off_" + bvid); else e.putInt("off_" + bvid, ms);
e.apply();
}

/** 模拟扫字（兜底）：一行没有真逐字数据时，按行时间窗把每个字匀速排开——只是显示效果，
 *  不是真数据；只在用户手动开启「模拟扫字」时由歌词页调用。制作信息行不模拟。 */
public static List<Word> simWords(Line l, long nextMs) {
if (l == null || l.text == null) return null;
String t = l.text.trim();
if (t.length() < 2) return null;
if (t.startsWith("词") || t.startsWith("曲") || t.startsWith("作词") || t.startsWith("作曲")
|| t.startsWith("编曲") || t.startsWith("制作") || t.startsWith("歌名")) return null;
long win = nextMs - l.timeMs;
if (win <= 0) win = 4000;
if (win > 12000) win = 12000;
List<String> chars = new ArrayList<>();
for (int i = 0; i < t.length(); i++) {
char c = t.charAt(i);
if (c == ' ' || c == '　') {
if (!chars.isEmpty()) chars.set(chars.size() - 1, chars.get(chars.size() - 1) + c);
continue;
}
chars.add(String.valueOf(c));
}
if (chars.size() < 2) return null;
long per = Math.max(60, win / chars.size());
List<Word> out = new ArrayList<>();
for (int i = 0; i < chars.size(); i++) out.add(new Word(l.timeMs + per * i, per, chars.get(i)));
return out;
}

public static void fetchCover(final Context ctx, final Track track, final CoverCb cb) {
if (track == null || track.bvid == null || !isCoverArt(ctx)) { cb.onCover(null); return; }
// 用户手动匹配的封面（手动匹配歌曲时锁定）优先于一切自动匹配
LyricsDb.Bind mbd = LyricsDb.get(ctx, track.bvid);
if (mbd != null && mbd.cover != null && !mbd.cover.isEmpty()) { cb.onCover(mbd.cover); return; }
String memo = COVER_MEM.get(track.bvid);
if (memo != null) { cb.onCover(memo.isEmpty() ? null : memo); return; }
POOL.execute(() -> {
CoverCand w = null;
try { w = pickCoverArt(track, hintsOf(track)); } catch (Exception ignored) {}
COVER_MEM.put(track.bvid, w == null ? "" : w.url);
if (w != null) Diag.log(ctx, "\uD83D\uDDBC 专辑封面已替换（" + w.src + "专辑图）");
final String f = w == null ? null : w.url;
new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> cb.onCover(f));
});
}

private static class CoverCand {
String url; String src; int score; boolean artistHit; long diff;
CoverCand(String u, String s, int sc, boolean ah, long d) { url = u; src = s; score = sc; artistHit = ah; diff = d; }
}

/** 同一张封面图被多个候选共用时只保留记录最好的一条（防差候选覆盖好记录） */
private static void putCover(java.util.Map<String, CoverCand> byUrl, CoverCand c) {
CoverCand o = byUrl.get(c.url);
if (o == null || c.score > o.score || (c.score == o.score && c.artistHit && !o.artistHit)
|| (c.score == o.score && c.artistHit == o.artistHit && c.diff < o.diff)) byUrl.put(c.url, c);
}

/** 封面专用歌名候选：在歌词候选基础上再去掉结尾年份（如「初恋 1990」→「初恋」），
 *  并剔除纯歌手名（否则「feat. 某歌手」的歌会因标题含歌手名被误判歌名对版） */
private static java.util.List<String> coverCandsOf(Hints hints) {
java.util.List<String> out = new java.util.ArrayList<>();
for (String c : hints.nameCands) {
if (!hints.artist.isEmpty() && normName(c).equals(normName(hints.artist))) continue;
out.add(c);
}
for (String c : hints.nameCands) {
String v = c.replaceAll("\\s*(19|20)\\d{2}\\s*$", "").trim();
if (v.isEmpty() || out.contains(v)) continue;
if (!hints.artist.isEmpty() && normName(v).equals(normName(hints.artist))) continue;
out.add(v);
}
return out;
}

private static CoverCand pickCoverArt(Track track, Hints hints) {
java.util.List<String> cands = coverCandsOf(hints);
java.util.Map<String, CoverCand> byUrl = new java.util.LinkedHashMap<>();
try { collectNetEaseCovers(track, hints, cands, byUrl); } catch (Exception ignored) {}
try { collectQqCovers(track, hints, cands, byUrl); } catch (Exception ignored) {}
try { collectKuwoCovers(track, hints, cands, byUrl); } catch (Exception ignored) {}
CoverCand bestHit = null, bestLoose = null;
for (CoverCand c : byUrl.values()) {
if (c.artistHit && (c.score >= 100 || (c.score >= 80 && c.diff <= 3000))) {
if (bestHit == null || c.score > bestHit.score || (c.score == bestHit.score && c.diff < bestHit.diff)) bestHit = c;
} else if (c.score == 100 && c.diff <= 3000) {
if (bestLoose == null || c.diff < bestLoose.diff) bestLoose = c;
}
}
return bestHit != null ? bestHit : bestLoose;
}

private static void collectNetEaseCovers(Track track, Hints hints, java.util.List<String> cands,
java.util.Map<String, CoverCand> byUrl) throws Exception {
long wantDur = track.durationSec > 0 ? track.durationSec * 1000L : -1;
int used = 0;
for (String q : hints.queries) {
if (used++ >= 3) break;
JSONObject r = new JSONObject(httpGet("https://music.163.com/api/cloudsearch/pc?type=1&limit=10&offset=0&s="
+ URLEncoder.encode(q, "UTF-8"), "https://music.163.com"));
JSONArray songs = r.optJSONObject("result") == null ? null : r.getJSONObject("result").optJSONArray("songs");
if (songs == null) continue;
for (int i = 0; i < songs.length(); i++) {
JSONObject sj = songs.getJSONObject(i);
int score = nameScore(sj.optString("name"), cands);
if (score < 80) continue;
JSONObject al = sj.optJSONObject("al");
String pic = al == null ? "" : al.optString("picUrl");
if (pic.isEmpty()) continue;
long dt = sj.optLong("dt");
long diff = wantDur > 0 ? Math.abs(dt - wantDur) : Long.MAX_VALUE / 2;
boolean artistHit = false;
JSONArray ars = sj.optJSONArray("ar");
if (ars != null) {
for (int a = 0; a < ars.length(); a++) {
String an = ars.getJSONObject(a).optString("name");
if (!an.isEmpty() && ((track.title != null && track.title.contains(an))
|| (!hints.artist.isEmpty() && (hints.artist.contains(an) || an.contains(hints.artist))))) { artistHit = true; break; }
}
}
String url = pic.contains("?") ? pic : pic + "?param=400y400";
putCover(byUrl, new CoverCand(url, "网易云", score, artistHit, diff));
}
}
}

private static void collectQqCovers(Track track, Hints hints, java.util.List<String> cands,
java.util.Map<String, CoverCand> byUrl) throws Exception {
long wantDur = track.durationSec > 0 ? track.durationSec * 1000L : -1;
int used = 0;
for (String q : hints.queries) {
if (used++ >= 3) break;
JSONObject r = new JSONObject(httpGet("https://c.y.qq.com/soso/fcgi-bin/search_for_qq_cp?format=json&p=1&n=10&w="
+ URLEncoder.encode(q, "UTF-8"), "https://y.qq.com/"));
JSONObject data = r.optJSONObject("data");
JSONObject song = data == null ? null : data.optJSONObject("song");
JSONArray list = song == null ? null : song.optJSONArray("list");
if (list == null) continue;
for (int i = 0; i < list.length(); i++) {
JSONObject sj = list.getJSONObject(i);
int score = nameScore(sj.optString("songname"), cands);
if (score < 80) continue;
String amid = sj.optString("albummid");
if (amid.isEmpty()) continue;
long diff = wantDur > 0 ? Math.abs(sj.optLong("interval") * 1000L - wantDur) : Long.MAX_VALUE / 2;
boolean artistHit = false;
JSONArray sgs = sj.optJSONArray("singer");
if (sgs != null) {
for (int a = 0; a < sgs.length(); a++) {
String an = sgs.getJSONObject(a).optString("name");
if (an.length() >= 2 && ((track.title != null && track.title.contains(an))
|| (!hints.artist.isEmpty() && (hints.artist.contains(an) || an.equals(hints.artist))))) { artistHit = true; break; }
}
}
String url = "https://y.gtimg.cn/music/photo_new/T002R500x500M000" + amid + ".jpg";
putCover(byUrl, new CoverCand(url, "QQ音乐", score, artistHit, diff));
}
}
}

/** 歌词不对时换下一候选版本：序号 +1、清缓存、重新匹配 */
public static void refetchNext(final Context ctx, final Track track, final BiliApi api, final Cb cb) {
POOL.execute(() -> {
Context app = ctx.getApplicationContext();
android.content.SharedPreferences sp = app.getSharedPreferences("lyrics_alt", Context.MODE_PRIVATE);
int next = sp.getInt("alt_" + track.bvid, 0) + 1;
sp.edit().putInt("alt_" + track.bvid, next).apply();
LyricVersions.clear(app,track.bvid);
LyricsDb.unbind(app, track.bvid); // 用户主动换版本：解除手动锁定，回到自动匹配
fireSongInfo(track.bvid);        // 先按新口径刷一次，随后 fetchSync 命中会再刷
try {
File dir = new File(app.getFilesDir(), "lyrics_v5");
new File(dir, track.bvid + ".lrc").delete();
new File(dir, track.bvid + ".none").delete();
} catch (Exception ignored) {}
Result r = fetchSync(app, track, api);
if (r != null && r.has()) fireLyricsEdit(track.bvid, r);
new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> cb.onResult(r));
});
}

private static Result fetchSync(Context ctx, Track track, BiliApi api) {
if (track==null || track.bvid==null) return new Result(new ArrayList<>(),"");
Result saved=LyricVersions.active(ctx,track.bvid);
if (saved!=null && saved.has()) return saved;
long retry = RetryPolicy.EMPTY;
File dir = new File(ctx.getFilesDir(), "lyrics_v5");
if (!dir.exists()) dir.mkdirs();
File cache = new File(dir, track.bvid + ".lrc");
File none = new File(dir, track.bvid + ".none");
Hints hints = hintsOf(track);
// 手动锁定的歌词版本（歌词页手动搜索确认后按 BV 存进 lyrics.db）：优先于自动匹配
LyricsDb.Bind bind = LyricsDb.get(ctx, track.bvid);
try {
if (cache.exists()) {
Result cr = parseCache(readFile(cache));
// 有锁定时只有「正是锁定版」的缓存才直接用；没锁定走原逻辑
if (cr != null && (bind == null || cr.source.equals(bind.label))) {
if (cr.source != null && cr.source.contains("视频字幕")) {
recordAutoSong(track.bvid, null, null);   // 视频字幕兜底：仍显示视频标题/UP主
} else if (cr.song != null && !cr.song.isEmpty()) {
recordAutoSong(track.bvid, cr.song, cr.singer);
} else {
recordAutoSong(track.bvid, hints.name, hints.artist); // 老缓存/源没回传歌名：与首次命中同口径
}
return maybeWords(ctx, track, maybeEnrich(ctx, track, cr, cache, dir), cache, dir);
}
}
if (bind != null) {
try {
MCand mc = new MCand();
mc.src = bind.src; mc.ref = bind.ref; mc.name = bind.name; mc.artist = bind.artist; mc.durMs = bind.durMs;
Result br = acceptPack(cache, fetchBoundPack(mc), bind.label);
if (br != null) { Diag.log(ctx, "🎤 歌词命中：手动锁定（" + srcShort(bind.src) + "）"); return maybeWords(ctx, track, maybeEnrich(ctx, track, br, cache, dir), cache, dir); }
} catch (Exception ignored) {}
retry = Math.min(retry,RetryPolicy.ERROR);
// 锁定源这次没取到：落到下面自动流程兜底，绑定保留、下次播放再试
}
if (none.exists() && RetryPolicy.blocked(System.currentTimeMillis()-none.lastModified(), readFile(none).trim())) {
recordAutoSong(track.bvid, null, null);
return new Result(new ArrayList<>(), "");
}
} catch (Exception ignored) {}

int alt = ctx.getSharedPreferences("lyrics_alt", Context.MODE_PRIVATE).getInt("alt_" + track.bvid, 0);

// 按用户设置的顺序逐源尝试（设置页可调；B 站字幕始终最后兜底）
for (String key : sourceOrder(ctx)) {
try {
LrcPack pack = null;
if (key.equals("qq")) pack = qqLyrics(track, hints, alt);
else if (key.equals("netease")) pack = neteaseLyrics(track, hints, alt);
else if (key.equals("kugou")) { pack = kugouLyrics(track, hints, alt); }
else if (key.equals("kuwo")) { pack = kuwoLyrics(track, hints, alt); }
else if (key.equals("amll")) { pack = amllLyrics(track, hints, alt); }
else if (key.equals("lrclib")) { String s1 = lrclibLyrics(track, hints, alt); if (s1 != null) pack = new LrcPack(s1); }
Result r = acceptPack(cache, pack, srcLabel(key));
if (r != null) {
recordAutoSong(track.bvid, (pack.song != null && !pack.song.isEmpty()) ? pack.song : hints.name, (pack.song != null && !pack.song.isEmpty()) ? pack.singer : hints.artist);
Diag.log(ctx, "🎤 歌词命中：" + srcShort(key) + "《" + hints.name + "》"); return maybeWords(ctx, track, maybeEnrich(ctx, track, r, cache, dir), cache, dir); }
} catch (Exception failure) { retry=RetryPolicy.failure(retry,failure); }
}

// B 站字幕兜底
boolean[] failed = {false};
Result sr = trySubtitles(ctx, track, api, cache, failed);
if (failed[0]) retry = Math.min(retry,RetryPolicy.ERROR);
if (sr != null) { recordAutoSong(track.bvid, null, null); return maybeWords(ctx, track, maybeEnrich(ctx, track, sr, cache, dir), cache, dir); }

try {
android.net.ConnectivityManager cm=(android.net.ConnectivityManager)ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
if (cm!=null && cm.getActiveNetwork()!=null && retry>0) {
writeFile(none,retry==RetryPolicy.EMPTY?"empty":retry==RetryPolicy.TIMEOUT?"timeout":"error");
trimLyricsDir(none);
}
} catch (Exception ignored) {}
Diag.log(ctx, "🎤 歌词未命中：《" + hints.name + "》");
recordAutoSong(track.bvid, null, null);
return new Result(new ArrayList<>(), "");
}

// ---------------- 手动搜索歌词（用户亲选 + 按 BV 锁定） ----------------
public static class MCand {
public String src = "";   // 源 key（qq/netease/kugou/kuwo/lrclib；amll 无独立搜索不参与）
public String ref = "";   // 源内定位：网易云/酷我=数字ID、QQ=songmid、酷狗=id:accesskey、LRCLIB=记录ID
public String name = "";
public String artist = "";
public long durMs;
public String cover = "";  // 专辑封面 URL（网易云/QQ/酷我搜索自带；酷狗/LRCLIB 无）
public String lrcText;    // 仅 LRCLIB：搜索结果自带歌词正文
}

/** 手动搜索：按用户设置的源顺序给原始候选（不做自动打分过滤，用户自己挑）。须在后台线程调用 */
public static List<MCand> manualSearch(Context ctx, String name, String artist) {
List<MCand> out = new ArrayList<>();
String q = artist == null || artist.trim().isEmpty() ? name : name + " " + artist.trim();
for (String key : sourceOrder(ctx)) {
try {
if (key.equals("qq")) manualQq(q, out);
else if (key.equals("netease")) manualNetease(q, out);
else if (key.equals("kugou")) manualKugou(q, out);
else if (key.equals("kuwo")) manualKuwo(q, out);
else if (key.equals("lrclib")) manualLrclib(name, artist, out);
} catch (Exception ignored) {}
}
return out;
}

private static void manualQq(String q, List<MCand> out) throws Exception {
JSONObject r = new JSONObject(httpGet("https://c.y.qq.com/soso/fcgi-bin/search_for_qq_cp?format=json&p=1&n=15&w="
+ URLEncoder.encode(q, "UTF-8"), "https://y.qq.com/"));
JSONObject data = r.optJSONObject("data");
JSONObject song = data == null ? null : data.optJSONObject("song");
JSONArray list = song == null ? null : song.optJSONArray("list");
if (list == null) return;
for (int i = 0; i < list.length(); i++) {
JSONObject sj = list.getJSONObject(i);
String mid = sj.optString("songmid");
if (mid.isEmpty()) continue;
MCand c = new MCand();
c.src = "qq"; c.ref = mid;
c.name = sj.optString("songname");
String albummid = sj.optString("albummid");
if (!albummid.isEmpty()) c.cover = "https://y.gtimg.cn/music/photo_new/T002R300x300M000" + albummid + ".jpg";
StringBuilder ab = new StringBuilder();
JSONArray sgs = sj.optJSONArray("singer");
if (sgs != null) for (int a = 0; a < sgs.length(); a++) {
if (ab.length() > 0) ab.append("、");
ab.append(sgs.getJSONObject(a).optString("name"));
}
c.artist = ab.toString();
c.durMs = sj.optLong("interval") * 1000L;
out.add(c);
}
}

private static void manualNetease(String q, List<MCand> out) throws Exception {
JSONObject r = new JSONObject(httpGet("https://music.163.com/api/cloudsearch/pc?type=1&limit=15&offset=0&s="
+ URLEncoder.encode(q, "UTF-8"), "https://music.163.com"));
JSONArray songs = r.optJSONObject("result") == null ? null : r.getJSONObject("result").optJSONArray("songs");
if (songs == null) return;
for (int i = 0; i < songs.length(); i++) {
JSONObject sj = songs.getJSONObject(i);
long id = sj.optLong("id");
if (id <= 0) continue;
MCand c = new MCand();
c.src = "netease"; c.ref = String.valueOf(id);
c.name = sj.optString("name");
StringBuilder ab = new StringBuilder();
JSONArray ars = sj.optJSONArray("ar");
if (ars != null) for (int a = 0; a < ars.length(); a++) {
if (ab.length() > 0) ab.append("、");
ab.append(ars.getJSONObject(a).optString("name"));
}
c.artist = ab.toString();
c.durMs = sj.optLong("dt");
JSONObject al = sj.optJSONObject("al");
if (al != null) {
String pu = al.optString("picUrl");
if (!pu.isEmpty()) c.cover = pu + "?param=500y500";
}
out.add(c);
}
}

private static void manualKugou(String q, List<MCand> out) throws Exception {
JSONObject r = new JSONObject(httpGet("https://lyrics.kugou.com/search?ver=1&man=yes&client=pc&keyword="
+ URLEncoder.encode(q, "UTF-8"), null));
JSONArray cands = r.optJSONArray("candidates");
if (cands == null) return;
for (int i = 0; i < cands.length() && i < 15; i++) {
JSONObject cj = cands.getJSONObject(i);
long id = cj.optLong("id");
if (id <= 0) continue;
MCand c = new MCand();
c.src = "kugou"; c.ref = id + ":" + cj.optString("accesskey");
c.name = cj.optString("song");
c.artist = cj.optString("singer");
c.durMs = cj.optLong("duration");
out.add(c);
}
}

private static void manualKuwo(String q, List<MCand> out) throws Exception {
JSONArray list = kuwoSearch(q, 20);
for (int i = 0; i < list.length(); i++) {
JSONObject sj = list.getJSONObject(i);
long rid = kuwoRid(sj);
if (rid <= 0) continue;
MCand c = new MCand();
c.src = "kuwo"; c.ref = String.valueOf(rid);
c.name = kuwoName(sj);
c.artist = kuwoUnescape(sj.optString("ARTIST"));
c.durMs = kuwoDurMs(sj);
String shortPic = sj.optString("web_albumpic_short");
if (!shortPic.isEmpty() && shortPic.indexOf('/') >= 0)
c.cover = "https://img1.kuwo.cn/star/albumcover/500/" + shortPic.substring(shortPic.indexOf('/') + 1);
out.add(c);
}
}

private static void manualLrclib(String name, String artist, List<MCand> out) throws Exception {
String u = "https://lrclib.net/api/search?track_name=" + URLEncoder.encode(name, "UTF-8")
+ (artist == null || artist.trim().isEmpty() ? "" : "&artist_name=" + URLEncoder.encode(artist.trim(), "UTF-8"));
JSONArray arr = new JSONArray(httpGet(u, null));
for (int i = 0; i < arr.length() && i < 15; i++) {
JSONObject r = arr.getJSONObject(i);
String syn = r.optString("syncedLyrics");
if (syn == null || !syn.contains("[")) continue;
MCand c = new MCand();
c.src = "lrclib"; c.ref = String.valueOf(r.optLong("id"));
c.name = r.optString("trackName");
c.artist = r.optString("artistName");
c.durMs = (long) (r.optDouble("duration") * 1000);
c.lrcText = syn;
out.add(c);
}
}

/** 按手动候选的定位直接取歌词（连带译文，罗马音由 maybeEnrich 统一补）。后台线程调用 */
public static LrcPack fetchBoundPack(MCand c) {
try {
if (c.src.equals("qq")) {
LrcPack mp = null;
try { mp = qqPackMusicu(c.ref); } catch (Throwable ignored) {}
if (mp != null) return mp;
JSONObject r = new JSONObject(httpGet(
"https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg?songmid=" + c.ref
+ "&format=json&nobase64=1&g_tk=5381", "https://y.qq.com/portal/player.html"));
String text = r.optString("lyric");
if (text != null && !text.contains("[")) {
try {
String dec = new String(Base64.decode(text, Base64.DEFAULT), StandardCharsets.UTF_8);
if (dec.contains("[")) text = dec;
} catch (Exception ignored) {}
}
if (text != null && text.contains("[")) {
LrcPack p = new LrcPack(text);
String tr = r.optString("trans");
if (tr != null && !tr.contains("[")) {
try {
String dec = new String(Base64.decode(tr, Base64.DEFAULT), StandardCharsets.UTF_8);
if (dec.contains("[")) tr = dec;
} catch (Exception ignored) {}
}
if (tr != null && tr.contains("[")) p.trans = tr;
p.song = c.name; p.singer = c.artist;
return p;
}
} else if (c.src.equals("netease")) {
// 先走 v1 接口：一次拿齐歌词+翻译+罗马音（旧 api/song/lyric 没有 romalrc，手动匹配就白选了）
try {
JSONObject d = new JSONObject(httpGet(
"https://music.163.com/api/song/lyric/v1?id=" + c.ref + "&cp=false&lv=1&kv=1&tv=1&rv=1&yv=1",
"https://music.163.com"));
JSONObject lrc = d.optJSONObject("lrc");
String text = lrc == null ? null : lrc.optString("lyric");
if (text != null && text.contains("[") && parseLrc(text).size() >= 5) {
LrcPack p = new LrcPack(text);
JSONObject tly = d.optJSONObject("tlyric");
if (tly != null) {
String tt = tly.optString("lyric");
if (tt != null && tt.contains("[")) p.trans = tt;
}
JSONObject rly = d.optJSONObject("romalrc");
if (rly != null) {
String rr = rly.optString("lyric");
if (rr != null && rr.contains("[")) p.roma = rr;
}
try { attachNeteaseWords(p, Long.parseLong(c.ref)); } catch (Exception ignored) {}
return p;
}
} catch (Exception ignored) {}
JSONObject lr = new JSONObject(httpGet(
"https://music.163.com/api/song/lyric?lv=1&kv=1&tv=-1&id=" + c.ref, "https://music.163.com"));
JSONObject lrc = lr.optJSONObject("lrc");
if (lrc != null) {
String text = lrc.optString("lyric");
if (text != null && text.contains("[")) {
LrcPack p = new LrcPack(text);
JSONObject tly = lr.optJSONObject("tlyric");
if (tly != null) {
String tt = tly.optString("lyric");
if (tt != null && tt.contains("[")) p.trans = tt;
}
try { attachNeteaseWords(p, Long.parseLong(c.ref)); } catch (Exception ignored) {}
return p;
}
}
} else if (c.src.equals("kugou")) {
int p = c.ref.indexOf(':');
if (p > 0) {
JSONObject r = new JSONObject(httpGet(
"https://lyrics.kugou.com/download?ver=1&client=pc&fmt=lrc&charset=utf8&id=" + c.ref.substring(0, p)
+ "&accesskey=" + c.ref.substring(p + 1), null));
String content = r.optString("content");
if (content != null && !content.isEmpty()) {
String text;
try { text = new String(Base64.decode(content, Base64.DEFAULT), StandardCharsets.UTF_8); }
catch (Exception e) { text = content; }
if (text.contains("[")) return new LrcPack(text);
}
}
} else if (c.src.equals("kuwo")) {
LrcPack kp = kuwoFetchLrc(Long.parseLong(c.ref));
if (kp != null) return kp;
} else if (c.src.equals("lrclib")) {
if (c.lrcText != null && c.lrcText.contains("[")) return new LrcPack(c.lrcText);
String u = "https://lrclib.net/api/get?track_name=" + URLEncoder.encode(c.name, "UTF-8")
+ "&artist_name=" + URLEncoder.encode(c.artist == null ? "" : c.artist, "UTF-8")
+ (c.durMs > 0 ? "&duration=" + (c.durMs / 1000) : "");
JSONObject r = new JSONObject(httpGet(u, null));
String syn = r.optString("syncedLyrics");
if (syn != null && syn.contains("[")) return new LrcPack(syn);
}
} catch (Exception ignored) {}
return null;
}

/** 只取歌词原文（手动页预览用） */
public static String fetchBoundLrc(MCand c) {
LrcPack p = fetchBoundPack(c);
return p == null ? null : p.lrc;
}

/** 用户确认某首歌：整包写入缓存（歌词+翻译+罗马音+逐字都在包里一次钉死，不再靠事后自动补齐碰运气）
 *  并按 BV 锁定（存 lyrics.db，含封面与原歌名），以后这首歌都用它 */
public static boolean applyManual(Context ctx, String bvid, MCand c, LrcPack pack) {
if (pack == null || pack.lrc == null || parseLrc(pack.lrc).size() < 5) return false;
String label = srcLabel(c.src) + "（手动）";
final Result applied;
try {
File dir = new File(ctx.getFilesDir(), "lyrics_v5");
if (!dir.exists()) dir.mkdirs();
File cache = new File(dir, bvid + ".lrc");
applied = acceptPack(cache, pack, label);
if (applied == null) return false;
new File(dir, bvid + ".none").delete();
} catch (Exception ignored) { return false; }
LyricsDb.Bind b = new LyricsDb.Bind();
b.src = c.src; b.ref = c.ref; b.name = c.name; b.artist = c.artist; b.durMs = c.durMs; b.label = label;
b.cover = c.cover;
LyricVersions.clear(ctx,bvid);
LyricsDb.bind(ctx, bvid, b);
COVER_MEM.remove(bvid);
ctx.getSharedPreferences("lyrics_alt", Context.MODE_PRIVATE).edit().remove("alt_" + bvid).apply();
fireSongInfo(bvid);   // 手动锁定改了歌名/歌手：通知栏与媒体会话即时跟上
fireLyricsEdit(bvid, applied);
return true;
}

/** 只锁封面+原歌名（选中歌曲的歌词取不到时的兜底）：歌词不写缓存、继续自动匹配，
 *  fetchSync 试过绑定源取不到也会自动落回自动流程，不会把歌词弄丢 */
public static void applyManualCoverOnly(Context ctx, String bvid, MCand c) {
String label = srcLabel(c.src) + "（手动）";
LyricsDb.Bind b = new LyricsDb.Bind();
b.src = c.src; b.ref = c.ref; b.name = c.name; b.artist = c.artist; b.durMs = c.durMs; b.label = label;
b.cover = c.cover;
LyricsDb.bind(ctx, bvid, b);
COVER_MEM.remove(bvid);
ctx.getSharedPreferences("lyrics_alt", Context.MODE_PRIVATE).edit().remove("alt_" + bvid).apply();
fireSongInfo(bvid);   // 只锁封面+原歌名：也要让通知栏换歌名
}

/** 解除手动锁定并清掉歌词缓存，回到自动匹配 */
public static void clearManual(Context ctx, String bvid) {
LyricVersions.clear(ctx,bvid);
LyricsDb.unbind(ctx, bvid);
COVER_MEM.remove(bvid);
recordAutoSong(bvid, null, null);
try {
File dir = new File(ctx.getFilesDir(), "lyrics_v5");
new File(dir, bvid + ".lrc").delete();
new File(dir, bvid + ".none").delete();
} catch (Exception ignored) {}
fireSongInfo(bvid);   // 解锁后回落到视频信息/自动匹配，通知栏同步刷新
INFLIGHT.remove(bvid);
fireLyricsEdit(bvid, null);
}

/** 这首歌的歌词是否被手动锁定 */
public static boolean isBound(Context ctx, String bvid) { return LyricsDb.get(ctx, bvid) != null; }

/** 播放/歌词页/通知栏显示用的歌名：手动匹配优先，其次自动匹配到的歌词所属歌曲，否则用视频标题 */
public static String displayName(Context ctx, Track t) {
if (t == null) return "";
String edited=ListeningTools.info(ctx).getString("t_"+t.bvid,null);
if (edited!=null) return edited;
LyricsDb.Bind bd = LyricsDb.get(ctx, t.bvid);
if (bd != null && bd.name != null && !bd.name.isEmpty()) return bd.name;
String[] a = songOf(ctx, t);
if (a != null && a[0] != null && !a[0].isEmpty()) return a[0];
return t.title == null ? "" : t.title;
}

/** 显示用的歌手：手动匹配优先，其次自动匹配到的歌词所属歌手，否则视频 UP 主 */
public static String displayArtist(Context ctx, Track t) {
if (t == null) return "";
String edited=ListeningTools.info(ctx).getString("a_"+t.bvid,null);
if (edited!=null) return edited;
LyricsDb.Bind bd = LyricsDb.get(ctx, t.bvid);
if (bd != null && bd.artist != null && !bd.artist.isEmpty()) return bd.artist;
String[] a = songOf(ctx, t);
if (a != null && a[1] != null && !a[1].isEmpty()) return a[1];
return t.author == null ? "" : t.author;
}

/** 本次匹配到的歌曲信息：内存没有时从本地歌词缓存头恢复（服务被系统杀掉后重建、或没打开过播放页也能对上）。
 *  只读缓存、绝不联网；恢复结果回填内存，避免每次显示都读文件。 */
private static String[] songOf(Context ctx, Track t) {
if (t == null || t.bvid == null) return null;
String[] a = AUTO_SONG.get(t.bvid);
if (a != null) return a;
String[] c = cachedSong(ctx, t);
if (c != null) AUTO_SONG.put(t.bvid, c);
return c;
}

/** 读歌词缓存头里的 #song/#singer（v1.52.0 起写入），不解析整份 LRC。
 *  视频字幕兜底与「近三天未命中」的 .none 一律返回 null，显示层回落视频标题/UP主；
 *  源没回传歌名时与 fetchSync 同口径，用标题线索兜底。 */
private static String[] cachedSong(Context ctx, Track t) {
File dir = new File(ctx.getFilesDir(), "lyrics_v5");
File f = new File(dir, t.bvid + ".lrc");
if (!f.exists()) return null;
File none = new File(dir, t.bvid + ".none");

String src = "", song = "", singer = "";
try (java.io.BufferedReader br = new java.io.BufferedReader(
        new java.io.InputStreamReader(new java.io.FileInputStream(f), java.nio.charset.StandardCharsets.UTF_8))) {
String line;
int n = 0;
while ((line = br.readLine()) != null && n++ < 12) {
if (line.startsWith("#src:")) src = line.substring(5).trim();
else if (line.startsWith("#song:")) song = line.substring(6).trim();
else if (line.startsWith("#singer:")) singer = line.substring(8).trim();
else if (!line.startsWith("#") && line.contains("[")) break; // 歌词正文开始
}
} catch (Exception ignored) { return null; }
if (src.contains("视频字幕")) return null;
if (!song.isEmpty()) return new String[]{song, singer};
Hints h = hintsOf(t);
if (h.name.isEmpty()) return null;
return new String[]{h.name, h.artist};
}

private static Result trySubtitles(Context ctx, Track track, BiliApi api, File cache, boolean[] failed) {
try {
final Object lock = new Object();
final List<Line>[] box = new List[1];
if (track.cid == 0) {
api.view(track.bvid, new BiliApi.Cb<Track>() {
@Override public void onOk(Track full) {
track.cid = full.cid;
fetchSubtitles(api, track, box, lock, failed);
}
@Override public void onErr(String msg) {
synchronized (lock) { failed[0]=true; box[0] = new ArrayList<>(); lock.notifyAll(); }
}
});
} else {
fetchSubtitles(api, track, box, lock, failed);
}
synchronized (lock) { if (box[0]==null) lock.wait(20000); if(box[0]==null) failed[0]=true; }
if (box[0] != null && box[0].size() >= 5) {
StringBuilder sb = new StringBuilder("#src:视频字幕\n");
for (Line l : box[0]) {
sb.append(String.format("[%02d:%02d.%03d]", l.timeMs / 60000, (l.timeMs % 60000) / 1000, l.timeMs % 1000))
.append(l.text).append("\n");
}
writeFile(cache, sb.toString());
trimLyricsDir(cache);
Diag.log(ctx, "🎤 歌词命中：视频字幕");
return new Result(box[0], "视频字幕");
}
} catch (Exception ignored) { failed[0]=true; }
return null;
}

static class LrcPack {
String lrc; String trans; String roma; String words;
/** 胜出候选的原歌名/歌手（自动匹配时由各源回填；取不到时为空，走线索兜底） */
String song = ""; String singer = "";
LrcPack(String l) { lrc = l; }
}

private static Result acceptPack(File cache, LrcPack pack, String src) {
if (pack == null || pack.lrc == null) return null;
List<Line> lines = parseLrc(pack.lrc);
if (lines.size() < 5) return null;
try {
StringBuilder sb = new StringBuilder();
appendHead(sb, src, pack.song, pack.singer);
sb.append(pack.lrc);
if (pack.trans != null && parseLrc(pack.trans).size() >= 3) sb.append("\n#trans:\n").append(pack.trans);
if (pack.roma != null && parseLrc(pack.roma).size() >= 3) sb.append("\n#roma:\n").append(pack.roma);
if (pack.words != null && !pack.words.isEmpty()) sb.append("\n#words:\n").append(pack.words);
writeFile(cache, sb.toString());
trimLyricsDir(cache);
} catch (Exception ignored) {}
Result out = buildResult(lines, src, pack.trans, pack.roma, pack.words);
// 回填原歌名/歌手：后续 maybeEnrich/maybeWords 重写缓存文件时要靠它保住 #song/#singer 头，
// 否则补过齐的歌进程重启后缓存头里就只剩 #src，显示层退回视频标题线索
out.song = pack.song == null ? "" : pack.song;
out.singer = pack.singer == null ? "" : pack.singer;
return out;
}

/** 统一写缓存头：#src 恒写；原歌名/歌手非空才写（视频字幕兜底与未命中没有头，显示层回落视频信息）。
 *  所有重写歌词缓存文件的地方都必须走这里，别手拼 —— 漏一次 #song 头，下次启动歌名就回退。 */
private static void appendHead(StringBuilder sb, String src, String song, String singer) {
sb.append("#src:").append(src).append("\n");
if (song != null && !song.isEmpty()) sb.append("#song:").append(song).append("\n#singer:").append(singer == null ? "" : singer).append("\n");
}

/** 把译文/罗马音 LRC 按时间戳（±800ms 最近行）对齐挂到主歌词行上 */
private static Result buildResult(List<Line> lines, String src, String transLrc, String romaLrc) {
return buildResult(lines, src, transLrc, romaLrc, null);
}

private static Result buildResult(List<Line> lines, String src, String transLrc, String romaLrc, String wordsData) {
if (transLrc != null) align(lines, transLrc, true);
if (romaLrc != null) align(lines, romaLrc, false);
if (wordsData != null) attachWords(lines, wordsData);
return new Result(lines, src);
}

private static void align(List<Line> main, String extraLrc, boolean isTrans) {
List<Line> sub = new ArrayList<>();
for (Line e : parseLrc(extraLrc)) {
if (e.text != null && !e.text.trim().isEmpty()) sub.add(e);
}
if (sub.isEmpty() || main.isEmpty()) return;
// 全局偏移估计：所有 ±3s 内配对的时间差取最密集的 200ms 桶中位数（两源时间轴整体漂移时先校正）
long off = 0;
List<Long> deltas = new ArrayList<>();
for (Line e : sub) for (Line m : main) {
long dd = e.timeMs - m.timeMs;
if (Math.abs(dd) <= 3000) deltas.add(dd);
}
if (deltas.size() >= 3) {
java.util.Map<Long, Integer> buckets = new java.util.HashMap<>();
for (long dd : deltas) {
long b = Math.round(dd / 200.0);
Integer c = buckets.get(b);
buckets.put(b, c == null ? 1 : c + 1);
}
long bestB = 0; int bestC = -1;
for (java.util.Map.Entry<Long, Integer> en : buckets.entrySet()) {
if (en.getValue() > bestC) { bestC = en.getValue(); bestB = en.getKey(); }
}
List<Long> sel = new ArrayList<>();
for (long dd : deltas) if (Math.round(dd / 200.0) == bestB) sel.add(dd);
java.util.Collections.sort(sel);
off = sel.get(sel.size() / 2);
}
// 第一遍：校正后 ±800ms 内按距离从小到大贪心分配（每行只用一次，防相邻行抢位丢行）
int[] m2s = new int[main.size()];
java.util.Arrays.fill(m2s, -1);
boolean[] usedS = new boolean[sub.size()];
List<long[]> pairs = new ArrayList<>();
for (int j = 0; j < sub.size(); j++) for (int i = 0; i < main.size(); i++) {
long dd = Math.abs(main.get(i).timeMs - (sub.get(j).timeMs - off));
if (dd <= 800) pairs.add(new long[]{dd, i, j});
}
java.util.Collections.sort(pairs, (a, b) -> Long.compare(a[0], b[0]));
int assigned = 0;
for (long[] p : pairs) {
int i = (int) p[1], j = (int) p[2];
if (m2s[i] >= 0 || usedS[j]) continue;
m2s[i] = j; usedS[j] = true; assigned++;
}
// 第二遍：顺序填充——未配上的行只许用「前后已配行之间」未被占用的副行，校正后 ±2000ms 内取最近（救单行漂移/时间戳重复造成的疏漏）
if (assigned >= 3) {
for (int i = 0; i < main.size(); i++) {
if (m2s[i] >= 0) continue;
int lo = -1, hi = Integer.MAX_VALUE;
for (int k = 0; k < i; k++) if (m2s[k] > lo) lo = m2s[k];
for (int k = i + 1; k < main.size(); k++) if (m2s[k] >= 0 && m2s[k] < hi) hi = m2s[k];
int best = -1; long bd = Long.MAX_VALUE;
for (int j = 0; j < sub.size(); j++) {
if (usedS[j] || j <= lo || j >= hi) continue;
long cd = Math.abs(main.get(i).timeMs - (sub.get(j).timeMs - off));
if (cd <= 2000 && cd < bd) { bd = cd; best = j; }
}
if (best >= 0) { m2s[i] = best; usedS[best] = true; }
}
}
for (int i = 0; i < main.size(); i++) {
if (m2s[i] < 0) continue;
Line m = main.get(i);
String txt = sub.get(m2s[i]).text;
if (isTrans) { if (m.trans == null) m.trans = txt; }
else if (m.roma == null) m.roma = txt;
}
}

/** 读缓存文件：拆出 #src 主歌词与 #trans/#roma 分段并对齐 */
static Result parseCache(String content) {
if (content == null) return null;
String src = "缓存";
if (content.startsWith("#src:")) {
int nl = content.indexOf('\n');
src = content.substring(5, nl < 0 ? content.length() : nl).trim(); // 残缺缓存没有换行，别让 substring 收到 -1
}
// 缓存头里的原歌名/歌手（v1.52.0 起写入；老缓存没有，走线索兜底）
String song = "", singer = "";
int si = content.indexOf("\n#song:");
if (si >= 0) { int e = content.indexOf('\n', si + 7); song = e >= 0 ? content.substring(si + 7, e) : content.substring(si + 7); }
int gi = content.indexOf("\n#singer:");
if (gi >= 0) { int e = content.indexOf('\n', gi + 9); singer = e >= 0 ? content.substring(gi + 9, e) : content.substring(gi + 9); }
String main = content, trans = null, roma = null, words = null;
int wi = main.indexOf("\n#words:\n");
if (wi >= 0) { words = main.substring(wi + 8); main = main.substring(0, wi); }
int ri = main.indexOf("\n#roma:\n");
if (ri >= 0) { roma = main.substring(ri + 7); main = main.substring(0, ri); }
int ti = main.indexOf("\n#trans:\n");
if (ti >= 0) { trans = main.substring(ti + 8); main = main.substring(0, ti); }
List<Line> lines = parseLrc(main);
if (lines.isEmpty()) return null;
Result out = buildResult(lines, src, trans, roma, words);
out.song = song; out.singer = singer;
return out;
}

private static boolean isForeignText(String s) {
for (int i = 0; i < s.length(); i++) {
char c = s.charAt(i);
if ((c >= 0x3040 && c <= 0x30FF) || (c >= 0xAC00 && c <= 0xD7A3)
|| (c >= 0x1100 && c <= 0x11FF) || (c >= 0x3130 && c <= 0x318F)) return true;
}
return false;
}

/** 译文/罗马音与主歌词的时间戳重合率（防补错歌的校验门槛） */
private static double correlate(List<Line> main, String extraLrc) {
List<Line> ex = parseLrc(extraLrc);
if (ex.isEmpty()) return 0;
int total = 0, hit = 0;
for (Line m : main) {
if (m.text == null || m.text.trim().isEmpty()) continue;
total++;
for (Line e : ex) if (Math.abs(e.timeMs - m.timeMs) <= 800) { hit++; break; }
}
return total == 0 ? 0 : (double) hit / total;
}

private static double asciiRatio(String lrc) {
List<Line> ex = parseLrc(lrc);
long tot = 0, ok = 0;
for (Line e : ex) {
if (e.text == null) continue;
for (int i = 0; i < e.text.length(); i++) {
char c = e.text.charAt(i);
if (c == ' ' || c == '\t') continue;
tot++;
if (c < 128) ok++;
}
}
return tot == 0 ? 0 : (double) ok / tot;
}

// ---------------- 逐字时间轴（YRC 解析 / 序列化 / 挂载） ----------------

private static class YLine { long startMs; List<Word> words = new ArrayList<>(); }

private static final Pattern YRC_LINE = Pattern.compile("^\\[(\\d+),(\\d+)\\](.*)$");

/** 解析网易云 YRC：唱词行是 [行起,行长](字起,字长,0)字(字起,字长,0)字…，开头是 JSON 制作信息行（自动跳过） */
private static List<YLine> parseYrc(String yrc) {
List<YLine> out = new ArrayList<>();
if (yrc == null) return out;
for (String raw : yrc.split("\n")) {
Matcher m = YRC_LINE.matcher(raw.trim());
if (!m.find()) continue;
YLine yl = new YLine();
try { yl.startMs = Long.parseLong(m.group(1)); } catch (Exception e) { continue; }
String rest = m.group(3);
int i = 0;
while (i < rest.length()) {
int lp = rest.indexOf('(', i);
if (lp < 0) break;
int rp = rest.indexOf(')', lp);
if (rp < 0) break;
int next = rest.indexOf('(', rp);
String text = next < 0 ? rest.substring(rp + 1) : rest.substring(rp + 1, next);
String[] parts = rest.substring(lp + 1, rp).split(",");
if (parts.length >= 2) {
try {
long ws = Long.parseLong(parts[0].trim());
long wd = Long.parseLong(parts[1].trim());
if (!text.isEmpty()) yl.words.add(new Word(ws, wd, text));
} catch (Exception ignored) {}
}
i = next < 0 ? rest.length() : next;
}
if (yl.words.size() >= 2) out.add(yl);
}
return out;
}

private static String escWord(String s) {
return s.replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,");
}

private static String unescWord(String s) {
StringBuilder sb = new StringBuilder();
for (int i = 0; i < s.length(); i++) {
char c = s.charAt(i);
if (c == '\\' && i + 1 < s.length()) sb.append(s.charAt(++i));
else sb.append(c);
}
return sb.toString();
}

/** 逐字轴可用性校验：防「有轴但轴是坏的」（起始塌缩/跨度≈0/TTML 相对轴使 start≈0）骗过只数个数的
 *  门控、挤掉模拟扫字兜底。规则全过才可用；dur 全零但 start 分散的轴是合法可扫的，不误杀。 */
static boolean axisUsable(List<Word> ws, long lineStartMs, long lineEndMs) {
return axisUsable(ws, null, lineStartMs, lineEndMs);
}

static boolean axisUsable(List<Word> ws, String lineText, long lineStartMs, long lineEndMs) {
if (ws == null || ws.size() < 2) return false;
// start 序列非递减（容忍 ≤50ms 局部回退）
for (int i = 1; i < ws.size(); i++) {
if (ws.get(i).startMs < ws.get(i - 1).startMs - 50) return false;
}
long first = Long.MAX_VALUE, lastEnd = Long.MIN_VALUE;
java.util.Set<Long> starts = new java.util.HashSet<>();
long textLen = 0;
for (Word w : ws) {
if (w.startMs < first) first = w.startMs;
long e = w.startMs + Math.max(0, w.durMs);
if (e > lastEnd) lastEnd = e;
starts.add(w.startMs);
if (w.text != null) textLen += w.text.length();
}
// distinct 起点足够分散（全词同 start 的塌缩轴在此出局）
if (starts.size() < 2 || starts.size() * 3 < ws.size()) return false;
// 跨度要占到行窗像样的比例（行窗上限 12s，跨度下限 400ms）
long win = Math.min(lineEndMs - lineStartMs, 12000);
if (lastEnd - first < Math.max(400, (long) (win * 0.3))) return false;
// 位置合理：轴不能整体飘离本行（相对轴 start≈0 在此出局）
if (first < lineStartMs - 1000 || lastEnd > lineEndMs + 2000) return false;
// 文本覆盖：轴文本至少要覆盖行文本一半（挂错行/残轴在此出局）
if (lineText != null && textLen * 2 < lineText.trim().length()) return false;
return true;
}

/** 轴体检明细 [跨度ms, distinct(startMs)数, 首词startMs]，供判定日志的坏行样本使用 */
private static long[] axisDetail(List<Word> ws) {
long first = Long.MAX_VALUE, lastEnd = Long.MIN_VALUE;
java.util.Set<Long> starts = new java.util.HashSet<>();
for (Word w : ws) {
if (w.startMs < first) first = w.startMs;
long e = w.startMs + Math.max(0, w.durMs);
if (e > lastEnd) lastEnd = e;
starts.add(w.startMs);
}
return new long[]{ lastEnd - first, starts.size(), ws.get(0).startMs };
}

/** 经轴校验的逐字访问器：坏轴视为无逐字（返回 null），调用方据此回落模拟扫字；存量坏缓存当场治愈 */
public static List<Word> usableWords(Line l, long nextMs) {
if (l == null || l.words == null) return null;
return axisUsable(l.words, l.text, l.timeMs, nextMs) ? l.words : null;
}

/** 逐字判定汇总（每首歌一条）：统计轴行/可用行并给首个坏行样本，写进诊断便于真机回传微调阈值 */
private static void logWordsVerdict(Context ctx, Track track, Result r, String wsrc) {
try {
if (r == null || r.lines == null || r.lines.isEmpty()) return;
int total = r.lines.size(), axis = 0, usable = 0;
String sample = null;
for (int i = 0; i < total; i++) {
Line l = r.lines.get(i);
if (l.words == null || l.words.size() < 2) continue;
axis++;
long end = i + 1 < total ? r.lines.get(i + 1).timeMs : l.timeMs + 6000;
if (axisUsable(l.words, l.text, l.timeMs, end)) { usable++; continue; }
if (sample == null) {
long[] d = axisDetail(l.words);
sample = " 坏行样本[行" + i + " 跨度=" + d[0] + "ms distinct=" + d[1] + " 首词起=" + (d[2] - l.timeMs) + "ms]";
}
}
String verdict;
if (axis == 0) verdict = "无逐字→模拟";
else if (usable == axis) verdict = "真逐字";
else if (usable == 0) verdict = "坏轴降级→模拟";
else verdict = "真逐字（坏行" + (axis - usable) + "行回落模拟）";
String src = (wsrc != null && !wsrc.isEmpty()) ? wsrc
: (r.source == null || r.source.isEmpty() ? "?" : r.source);
Diag.log(ctx, "🎤 逐字判定：《" + track.title + "》 来源=" + src
+ " 轴行=" + axis + "/" + total + " 可用=" + usable
+ (sample == null ? "" : sample) + " 判定=" + verdict);
} catch (Exception ignored) {}
}

/** 逐字轴序列化（缓存 #words 段）：每行一条「行时间<TAB>相对起,时长,字;相对起,时长,字…」 */
private static String serializeWords(List<Line> lines) {
StringBuilder sb = new StringBuilder();
for (int li = 0; li < lines.size(); li++) {
Line l = lines.get(li);
if (l.words == null || l.words.isEmpty()) continue;
// 坏轴不落盘：免得写进 #words 段后被回读复活、逐歌永久复现
long serEnd = li + 1 < lines.size() ? lines.get(li + 1).timeMs : l.timeMs + 6000;
if (!axisUsable(l.words, l.text, l.timeMs, serEnd)) continue;
sb.append(l.timeMs).append('\t');
for (int i = 0; i < l.words.size(); i++) {
Word w = l.words.get(i);
if (i > 0) sb.append(';');
sb.append(w.startMs - l.timeMs).append(',').append(w.durMs).append(',').append(escWord(w.text));
}
sb.append('\n');
}
return sb.length() == 0 ? null : sb.toString();
}

private static void attachWords(List<Line> lines, String data) {
java.util.Map<Long, Line> byTime = new java.util.HashMap<>();
for (Line l : lines) if (!byTime.containsKey(l.timeMs)) byTime.put(l.timeMs, l);
for (String row : data.split("\n")) {
int tab = row.indexOf('\t');
if (tab <= 0) continue;
Line target;
try { target = byTime.get(Long.parseLong(row.substring(0, tab).trim())); }
catch (Exception e) { continue; }
if (target == null) continue;
List<Word> ws = new ArrayList<>();
String body = row.substring(tab + 1);
List<String> segs = new ArrayList<>();
StringBuilder cur = new StringBuilder();
for (int i = 0; i < body.length(); i++) {
char c = body.charAt(i);
if (c == '\\' && i + 1 < body.length()) { cur.append(c).append(body.charAt(++i)); }
else if (c == ';') { segs.add(cur.toString()); cur.setLength(0); }
else cur.append(c);
}
if (cur.length() > 0) segs.add(cur.toString());
for (String seg : segs) {
int c1 = seg.indexOf(','), c2 = c1 < 0 ? -1 : seg.indexOf(',', c1 + 1);
if (c1 < 0 || c2 < 0) continue;
try {
long rel = Long.parseLong(seg.substring(0, c1).trim());
long dur = Long.parseLong(seg.substring(c1 + 1, c2).trim());
String text = unescWord(seg.substring(c2 + 1));
if (!text.isEmpty()) ws.add(new Word(target.timeMs + rel, dur, text));
} catch (Exception ignored) {}
}
int ti = lines.indexOf(target);
long attEnd = ti >= 0 && ti + 1 < lines.size() ? lines.get(ti + 1).timeMs : target.timeMs + 6000;
// 回读自愈：缓存里的坏轴挂载前丢弃（存量坏缓存不删文件也能失效）
if (ws.size() >= 2 && axisUsable(ws, target.text, target.timeMs, attEnd)) target.words = ws;
}
}

/** 给网易云歌词包补逐字轴：v1 接口 yv=1 取 YRC，按行起始时间（±150ms）贴到包内歌词行 */
private static void attachNeteaseWords(LrcPack p, long nid) {
try {
JSONObject d = new JSONObject(httpGet(
"https://music.163.com/api/song/lyric/v1?id=" + nid + "&cp=false&lv=0&kv=0&tv=0&rv=0&yv=1",
"https://music.163.com"));
JSONObject yo = d.optJSONObject("yrc");
if (yo == null) return;
List<YLine> yl = parseYrc(yo.optString("lyric"));
if (yl.isEmpty()) return;
List<Line> lines = parseLrc(p.lrc);
for (int mi = 0; mi < lines.size(); mi++) {
Line m = lines.get(mi);
YLine best = null; long bd = Long.MAX_VALUE;
for (YLine y : yl) { long dd = Math.abs(y.startMs - m.timeMs); if (dd < bd) { bd = dd; best = y; } }
long nwEnd = mi + 1 < lines.size() ? lines.get(mi + 1).timeMs : m.timeMs + 6000;
if (best != null && bd <= 150 && axisUsable(best.words, m.text, m.timeMs, nwEnd)) m.words = best.words;
}
p.words = serializeWords(lines);
} catch (Exception ignored) {}
}

private static String stamp(long ms) {
return String.format("[%02d:%02d.%03d]", ms / 60000, (ms % 60000) / 1000, ms % 1000);
}

private static String lrcTextOf(List<Line> lines) {
StringBuilder sb = new StringBuilder();
for (Line l : lines) {
if (l.text == null) continue;
sb.append(stamp(l.timeMs)).append(l.text).append("\n");
}
return sb.toString();
}

private static String extraTextOf(List<Line> lines, boolean isTrans) {
StringBuilder sb = new StringBuilder();
int n = 0;
for (Line l : lines) {
String v = isTrans ? l.trans : l.roma;
if (v == null || v.isEmpty()) continue;
sb.append(stamp(l.timeMs)).append(v).append("\n");
n++;
}
return n >= 3 ? sb.toString() : null;
}

/** 逐字补齐：结果没有逐字轴时，先去网易云取同曲 YRC，取不到再试酷狗 KRC（原生逐字、轻量解码）；
 *  两源共用同一套闸门：与主歌词的时间重合率 ≥0.5、整体偏移校正、单调归属、覆盖 ≥1/2，否则整体放弃（宁缺毋滥）。
 *  试过的歌 7 天内不重复试（.w4 标记），防一次网络抖动永久堵死。 */
private static Result maybeWords(Context ctx, Track track, Result r, File cache, File dir) {
try {
if (r == null || r.lines == null || r.lines.size() < 5) return r;
boolean hasWords = false;
for (Line l : r.lines) if (l.words != null && !l.words.isEmpty()) { hasWords = true; break; }
if (hasWords) { logWordsVerdict(ctx, track, r, null); return r; }
File mark = new File(dir, track.bvid + ".w4");
if (mark.exists() && System.currentTimeMillis() - mark.lastModified() < 7L * 24 * 3600 * 1000) { logWordsVerdict(ctx, track, r, null); return r; }
try { new java.io.FileOutputStream(mark).close(); } catch (Exception ignored) {}
Hints hints = hintsOf(track);
boolean done = false;
String wsrc = "";
// 1) 网易云 YRC
try {
long nid = neteaseBestId(track, hints);
if (nid > 0) {
JSONObject d = new JSONObject(httpGet(
"https://music.163.com/api/song/lyric/v1?id=" + nid + "&cp=false&lv=0&kv=0&tv=0&rv=0&yv=1",
"https://music.163.com"));
JSONObject yo = d.optJSONObject("yrc");
JSONObject lo = d.optJSONObject("lrc");
String yrc = yo == null ? null : yo.optString("lyric");
String lrc = lo == null ? null : lo.optString("lyric");
if (yrc != null && lrc != null) {
List<YLine> yl = parseYrc(yrc);
if (!yl.isEmpty() && attachYWords(r, yl, lrc)) { done = true; wsrc = "网易云YRC"; }
}
}
} catch (Exception ignored) {}
// 2) 酷狗 KRC（原生逐字格式、轻量混淆非加密，网易云没逐字数据的歌常能在这补上）
if (!done) {
try {
if (tryKugouKrc(track, hints, r)) { done = true; wsrc = "酷狗KRC"; }
} catch (Exception ignored) {}
}
if (!done) { logWordsVerdict(ctx, track, r, null); return r; }
writeFile(cache, cacheText(r));
Diag.log(ctx, "🎤 已补齐逐字歌词（" + wsrc + "）《" + track.title + "》");
logWordsVerdict(ctx, track, r, wsrc);
} catch (Exception ignored) {}
return r;
}

/** 把一份逐字轴（YLine 列表）重组进主歌词行：先与参考 LRC 做时间重合率校验（≥0.5），
 *  再估整体偏移、单调归属、覆盖率 ≥1/2 才保留，否则回滚。网易云 YRC 与酷狗 KRC 共用。 */
private static boolean attachYWords(Result r, List<YLine> yl, String refLrc) {
if (correlate(r.lines, refLrc) < 0.5) return false;
// 先估两边时间轴的整体偏移（各源时间戳常差几百毫秒，不校正会吞首字/串行）
List<Line> neLines = parseLrc(refLrc);
List<Long> deltas = new ArrayList<>();
for (Line e : neLines) for (Line m : r.lines) {
long dd = e.timeMs - m.timeMs;
if (Math.abs(dd) <= 4000) deltas.add(dd);
}
long off = 0;
if (deltas.size() >= 3) {
java.util.Map<Long, Integer> buckets = new java.util.HashMap<>();
for (long dd : deltas) {
long b = Math.round(dd / 200.0);
Integer c = buckets.get(b);
buckets.put(b, c == null ? 1 : c + 1);
}
long bestB = 0; int bestC = -1;
for (java.util.Map.Entry<Long, Integer> en : buckets.entrySet()) {
if (en.getValue() > bestC) { bestC = en.getValue(); bestB = en.getKey(); }
}
List<Long> sel = new ArrayList<>();
for (long dd : deltas) if (Math.round(dd / 200.0) == bestB) sel.add(dd);
java.util.Collections.sort(sel);
off = sel.get(sel.size() / 2);
}
// 单调归属：每个字归「校正后行戳 ≤ 字起＋250ms」的最后一行（一个字只归一行，不串行）
List<List<Word>> perLine = new ArrayList<>();
for (int i = 0; i < r.lines.size(); i++) perLine.add(new ArrayList<>());
int ptr = -1;
for (YLine y : yl) {
for (Word w : y.words) {
while (ptr + 1 < r.lines.size() && r.lines.get(ptr + 1).timeMs + off <= w.startMs + 250) ptr++;
if (ptr >= 0) perLine.get(ptr).add(w);
}
}
int total = 0, covered = 0;
for (int i = 0; i < r.lines.size(); i++) {
Line m = r.lines.get(i);
if (m.text == null || m.text.trim().isEmpty()) continue;
total++;
if (perLine.get(i).size() >= 2) {
long yEnd = i + 1 < r.lines.size() ? r.lines.get(i + 1).timeMs : m.timeMs + 6000;
if (axisUsable(perLine.get(i), m.text, m.timeMs, yEnd)) { m.words = perLine.get(i); covered++; }
}
}
if (total == 0 || covered * 2 < total) {
for (Line m : r.lines) m.words = null;
return false;
}
return true;
}

private static final byte[] KRC_KEY = {
0x40, 0x47, 0x61, 0x77, 0x5E, 0x32, 0x74, 0x47,
0x51, 0x36, 0x31, 0x2D, (byte) 0xCE, (byte) 0xD2, 0x6E, 0x69 };

/** 酷狗 KRC 解码：Base64 → 去 krc1 头 → 逐字节 XOR 固定密钥 → zlib 解压（轻量混淆、非加密） */
private static String decodeKrc(String b64) {
try {
byte[] raw = Base64.decode(b64, Base64.DEFAULT);
if (raw.length < 5 || raw[0] != 'k' || raw[1] != 'r' || raw[2] != 'c' || raw[3] != '1')
return new String(raw, StandardCharsets.UTF_8);
byte[] dec = new byte[raw.length - 4];
for (int i = 0; i < dec.length; i++) dec[i] = (byte) (raw[i + 4] ^ KRC_KEY[i % 16]);
java.util.zip.InflaterInputStream in = new java.util.zip.InflaterInputStream(
new java.io.ByteArrayInputStream(dec));
java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
byte[] buf = new byte[8192];
int n;
while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
in.close();
return bos.toString("UTF-8");
} catch (Exception e) { return null; }
}

private static final Pattern KRC_LINE = Pattern.compile("^\\[(\\d+),(\\d+)\\](.*)$");
private static final Pattern KRC_WORD = Pattern.compile("<(\\d+),(\\d+),\\d+>([^<]*)");

/** 解析 KRC：唱词行 [行起,行长]<字偏移,字长,0>字…（偏移相对行起） */
private static List<YLine> parseKrc(String text) {
List<YLine> out = new ArrayList<>();
for (String row : text.split("\n")) {
Matcher m = KRC_LINE.matcher(row.trim());
if (!m.find()) continue;
long start;
try { start = Long.parseLong(m.group(1)); } catch (Exception e) { continue; }
Matcher wm = KRC_WORD.matcher(m.group(3));
List<Word> ws = new ArrayList<>();
while (wm.find()) {
try {
long rel = Long.parseLong(wm.group(1));
long dur = Long.parseLong(wm.group(2));
String t = wm.group(3);
if (!t.isEmpty()) ws.add(new Word(start + rel, dur, t));
} catch (Exception ignored) {}
}
if (ws.size() >= 2) {
YLine y = new YLine();
y.startMs = start;
y.words = ws;
out.add(y);
}
}
return out;
}

/** 逐字第二来源：酷狗 KRC。选歌规则与酷狗歌词一致（歌名分+歌手+时长差），取 fmt=krc 解码后走同一套对齐闸门 */
private static boolean tryKugouKrc(Track track, Hints hints, Result r) throws Exception {
long wantDur = track.durationSec > 0 ? track.durationSec * 1000L : -1;
Cand best = null;
for (String q : hints.queries) {
JSONObject sr = new JSONObject(httpGet("https://lyrics.kugou.com/search?ver=1&man=yes&client=pc&keyword="
+ URLEncoder.encode(q, "UTF-8"), null));
JSONArray cands = sr.optJSONArray("candidates");
if (cands == null) continue;
for (int i = 0; i < cands.length(); i++) {
JSONObject cj = cands.getJSONObject(i);
long id = cj.optLong("id");
if (id <= 0) continue;
int score = nameScore(cj.optString("song"), hints.nameCands);
long diff = wantDur > 0 ? Math.abs(cj.optLong("duration") - wantDur) : Long.MAX_VALUE / 2;
String singer = cj.optString("singer");
boolean artistHit = singer.length() >= 2 && track.title != null
&& (track.title.contains(singer) || singer.equals(hints.artist));
int group;
if (score >= 80) group = 0;
else if (score == 50 && artistHit) group = 1;
else if (score == 0 && artistHit && diff <= 5000) group = 2;
else continue;
Cand c = new Cand(id, group, diff);
c.ak = cj.optString("accesskey");
if (best == null || c.group < best.group || (c.group == best.group && c.diff < best.diff)) best = c;
}
if (best != null) break;
}
if (best == null) return false;
JSONObject dl = new JSONObject(httpGet(
"https://lyrics.kugou.com/download?ver=1&client=pc&fmt=krc&charset=utf8&id=" + best.id
+ "&accesskey=" + best.ak, null));
String content = dl.optString("content");
if (content == null || content.isEmpty()) return false;
String text = decodeKrc(content);
if (text == null) return false;
List<YLine> yl = parseKrc(text);
if (yl.isEmpty()) return false;
StringBuilder ref = new StringBuilder();
for (YLine y : yl) {
StringBuilder lt = new StringBuilder();
for (Word w : y.words) lt.append(w.text);
ref.append(stamp(y.startMs)).append(lt).append("\n");
}
return attachYWords(r, yl, ref.toString());
}

static String cacheText(Result r) {
StringBuilder sb = new StringBuilder();
appendHead(sb, r.source, r.song, r.singer);
sb.append(lrcTextOf(r.lines));
String ts = extraTextOf(r.lines, true);
if (ts != null) sb.append("\n#trans:\n").append(ts);
String rs = extraTextOf(r.lines, false);
if (rs != null) sb.append("\n#roma:\n").append(rs);
String words = serializeWords(r.lines);
if (words != null) sb.append("\n#words:\n").append(words);
return sb.toString();
}

interface SupplementLookup {
LrcPack find(Track original, Hints hints) throws Exception;
}

private static LrcPack neteaseSupplement(Track track, Hints hints) throws Exception {
long nid = neteaseBestId(track, hints, true);
if (nid <= 0) return null;
JSONObject d = new JSONObject(httpGet(
"https://music.163.com/api/song/lyric/v1?id=" + nid + "&cp=false&lv=0&kv=0&tv=1&rv=1",
"https://music.163.com"));
JSONObject tly = d.optJSONObject("tlyric"), rly = d.optJSONObject("romalrc");
LrcPack p = new LrcPack(null);
p.trans = tly == null ? null : tly.optString("lyric");
p.roma = rly == null ? null : rly.optString("lyric");
return p;
}

private static Hints supplementHints(Track track, Result r, LyricsDb.Bind bind) {
boolean manual = bind != null && sameStr(r.source, bind.label);
String name = manual && bind.name != null && !bind.name.isEmpty() ? bind.name : r.song;
String artist = manual && bind.artist != null && !bind.artist.isEmpty() ? bind.artist : r.singer;
if (name == null || name.trim().isEmpty()) return hintsOf(track);
Hints h = new Hints();
h.name = name.trim();
h.artist = artist == null ? "" : artist.trim();
h.nameCands.add(h.name);
if (!h.artist.isEmpty()) h.queries.add(h.name + " " + h.artist);
h.queries.add(h.name);
return h;
}

private static final long SUPPLEMENT_RETRY_MS = 30 * 60 * 1000L;
private static boolean recentlyTried(File marker, String key) {
long age = System.currentTimeMillis() - marker.lastModified();
try { return marker.isFile() && age >= 0 && age < SUPPLEMENT_RETRY_MS
        && key.equals(readFile(marker).trim()); }
catch (Exception ignored) { return false; }
}

/** 旧 .x2 同时挡住两种补齐且永久不过期；新记录按字段、歌词版分别限频。 */
private static Result maybeEnrich(Context ctx, Track track, Result r, File cache, File dir) {
return enrichSupplement(ctx, track, r, cache, dir, Lyrics::neteaseSupplement);
}

static Result enrichSupplement(Context ctx, Track track, Result r, File cache, File dir,
                               SupplementLookup lookup) {
try {
if (r == null || r.lines == null || r.lines.size() < 5) return r;
int total = 0, nt = 0, nr = 0;
boolean foreign = false;
int axisKey = 1;
for (Line l : r.lines) {
if (l.text == null || l.text.trim().isEmpty()) continue;
total++;
if (isForeignText(l.text)) foreign = true;
if (l.trans != null && !l.trans.isEmpty()) nt++;
if (l.roma != null && !l.roma.isEmpty()) nr++;
axisKey = 31 * axisKey + (int) l.timeMs;
axisKey = 31 * axisKey + l.text.hashCode();
}
if (!foreign || total == 0) return r;
if ((!isShowTrans(ctx) || nt * 3 >= total) && (!isShowRoma(ctx) || nr * 3 >= total)) return r;
LyricsDb.Bind bind = LyricsDb.get(ctx, track.bvid);
Hints hints = supplementHints(track, r, bind);
String key = Integer.toHexString(java.util.Objects.hash(r.source, hints.name, hints.artist,
        bind == null ? null : bind.ref, axisKey));
File tm = new File(dir, track.bvid + ".x2t"), rm = new File(dir, track.bvid + ".x2r");
boolean wantT = isShowTrans(ctx) && nt * 3 < total && !recentlyTried(tm, key);
boolean wantR = isShowRoma(ctx) && nr * 3 < total && !recentlyTried(rm, key);
if (!wantT && !wantR) return r;
String snapshot;
synchronized (Lyrics.class) { snapshot = cache.isFile() ? readFile(cache) : null; }
if (snapshot != null && !samePrimaryLines(r, parseCache(snapshot))) return r;
LrcPack p;
try { p = lookup.find(track, hints); }
catch (Exception ignored) { p = null; }
synchronized (Lyrics.class) {
LyricsDb.Bind current = LyricsDb.get(ctx, track.bvid);
if ((bind == null) != (current == null)
        || (bind != null && (!sameStr(bind.src, current.src) || !sameStr(bind.ref, current.ref)))
        || !sameStr(snapshot, cache.isFile() ? readFile(cache) : null)) return r;
boolean added = false;
if (p != null && wantT && p.trans != null && correlate(r.lines, p.trans) >= 0.35) {
align(r.lines, p.trans, true); added = true;
}
if (p != null && wantR && p.roma != null && asciiRatio(p.roma) >= 0.75
        && correlate(r.lines, p.roma) >= 0.5) {
align(r.lines, p.roma, false); added = true;
}
if (added) {
writeSupplementCache(cache, cacheText(r));
Diag.log(ctx, "🎤 已补齐译文/罗马音（网易云）《" + track.title + "》");
}
if (wantT) writeFile(tm, key);
if (wantR) writeFile(rm, key);
}
} catch (Exception ignored) {}
return r;
}

private static boolean samePrimaryLines(Result a, Result b) {
if (b == null || !sameStr(a.source, b.source) || a.lines.size() != b.lines.size()) return false;
for (int i = 0; i < a.lines.size(); i++) {
Line x = a.lines.get(i), y = b.lines.get(i);
if (x.timeMs != y.timeMs || !sameStr(x.text, y.text)) return false;
}
return true;
}

// 保留原缓存直至新副本完整，且与现有的缓存写入串行；不用持锁等网络。
private static void writeSupplementCache(File file, String text) throws Exception {
android.util.AtomicFile out = new android.util.AtomicFile(file);
FileOutputStream stream = out.startWrite();
try { stream.write(text.getBytes(StandardCharsets.UTF_8)); out.finishWrite(stream); }
catch (Exception e) { out.failWrite(stream); throw e; }
}

private static void fetchSubtitles(BiliApi api, Track track, final List<Line>[] box, final Object lock, final boolean[] failed) {
api.subtitles(track.bvid, track.cid, new BiliApi.Cb<List<Line>>() {
@Override public void onOk(List<Line> lines) {
synchronized (lock) { box[0] = lines; lock.notifyAll(); }
}
@Override public void onErr(String msg) {
synchronized (lock) { failed[0]=true; box[0] = new ArrayList<>(); lock.notifyAll(); }
}
});
}

// ---------------- 网易云 ----------------
private static class Cand {
long id; int group; long diff; String ak; String name = ""; String artist = "";
Cand(long i, int g, long d) { id = i; group = g; diff = d; }
}

private static LrcPack neteaseLyrics(Track track, Hints hints, int alt) throws Exception {
long wantDur = track.durationSec > 0 ? track.durationSec * 1000L : -1;
Map<Long, Cand> byId = new HashMap<>();
for (String q : hints.queries) {
String url = "https://music.163.com/api/cloudsearch/pc?type=1&limit=10&offset=0&s="
+ URLEncoder.encode(q, "UTF-8");
JSONObject r = new JSONObject(httpGet(url, "https://music.163.com"));
JSONArray songs = r.optJSONObject("result") == null ? null : r.getJSONObject("result").optJSONArray("songs");
if (songs == null) continue;
for (int i = 0; i < songs.length(); i++) {
JSONObject sj = songs.getJSONObject(i);
long id = sj.optLong("id");
if (id <= 0 || byId.containsKey(id)) continue;
int score = nameScore(sj.optString("name"), hints.nameCands);
long dt = sj.optLong("dt");
long diff = wantDur > 0 ? Math.abs(dt - wantDur) : Long.MAX_VALUE / 2;
boolean artistHit = false;
StringBuilder ab = new StringBuilder();
JSONArray ars = sj.optJSONArray("ar");
if (ars != null) {
for (int a = 0; a < ars.length(); a++) {
String an = ars.getJSONObject(a).optString("name");
if (ab.length() > 0) ab.append("、");
ab.append(an);
if (an.length() >= 2 && track.title != null && track.title.contains(an)) artistHit = true;
}
}
int group;
if (score >= 80) group = 0;
else if (score == 50 && artistHit) group = 1;
else if (score == 0 && artistHit && diff <= 5000) group = 2;
else continue;
Cand nc = new Cand(id, group, diff);
nc.name = sj.optString("name");
nc.artist = ab.toString();
byId.put(id, nc);
}
}
List<Cand> pool = new ArrayList<>(byId.values());
Collections.sort(pool, (a, b) -> a.group != b.group ? Integer.compare(a.group, b.group)
: Long.compare(a.diff, b.diff));
if (pool.isEmpty()) return null;
for (int k = 0; k < pool.size(); k++) {
Cand c = pool.get(Math.floorMod(alt + k, pool.size()));
JSONObject lr = new JSONObject(httpGet(
"https://music.163.com/api/song/lyric?lv=1&kv=1&tv=-1&id=" + c.id,
"https://music.163.com"));
JSONObject lrc = lr.optJSONObject("lrc");
if (lrc != null) {
String text = lrc.optString("lyric");
if (text != null && text.contains("[")) {
LrcPack p = new LrcPack(text);
JSONObject tly = lr.optJSONObject("tlyric");
if (tly != null) {
String tt = tly.optString("lyric");
if (tt != null && tt.contains("[")) p.trans = tt;
}
p.song = c.name; p.singer = c.artist;
attachNeteaseWords(p, c.id);
return p;
}
}
}
return null;
}

// ---------------- LRCLIB ----------------
private static String lrclibLyrics(Track track, Hints hints, int alt) throws Exception {
if (hints.name.isEmpty()) return null;
long want = track.durationSec;
// 精确 get：歌名+歌手+时长
if (!hints.artist.isEmpty() && want > 0) {
try {
String u = "https://lrclib.net/api/get?track_name=" + URLEncoder.encode(hints.name, "UTF-8")
+ "&artist_name=" + URLEncoder.encode(hints.artist, "UTF-8") + "&duration=" + want;
JSONObject r = new JSONObject(httpGet(u, null));
String syn = r.optString("syncedLyrics");
if (syn != null && syn.contains("[")) return syn;
} catch (Exception ignored) {}
}
// search 候选：优先带时间轴的
String u = "https://lrclib.net/api/search?track_name=" + URLEncoder.encode(hints.name, "UTF-8")
+ (hints.artist.isEmpty() ? "" : "&artist_name=" + URLEncoder.encode(hints.artist, "UTF-8"));
JSONArray arr = new JSONArray(httpGet(u, null));
List<JSONObject> synced = new ArrayList<>();
String plainBest = null;
long plainBestDiff = Long.MAX_VALUE;
for (int i = 0; i < arr.length(); i++) {
JSONObject r = arr.getJSONObject(i);
if (nameScore(r.optString("trackName"), hints.nameCands) < 80) continue;
long diff = want > 0 ? Math.abs((long) (r.optDouble("duration") * 1000) - want * 1000) : 0;
if (want > 0 && diff > 12000) continue;
String syn = r.optString("syncedLyrics");
if (syn != null && syn.contains("[")) { synced.add(r); continue; }
String plain = r.optString("plainLyrics");
if (plain != null && plain.contains("\n") && diff < plainBestDiff) {
plainBestDiff = diff;
plainBest = plain;
}
}
if (!synced.isEmpty()) {
Collections.sort(synced, (a, b) -> Long.compare(
want > 0 ? Math.abs((long) (a.optDouble("duration") * 1000) - want * 1000) : 0,
want > 0 ? Math.abs((long) (b.optDouble("duration") * 1000) - want * 1000) : 0));
return synced.get(Math.floorMod(alt, synced.size())).optString("syncedLyrics");
}
if (plainBest != null) return synthPlain(plainBest, want);
return null;
}

/** 无时间轴的纯文本歌词：按时长均分生成近似时间轴 */
private static String synthPlain(String plain, long durSec) {
List<String> lines = new ArrayList<>();
for (String s : plain.split("\n")) {
String t = s.trim();
if (!t.isEmpty()) lines.add(t);
}
if (lines.size() < 5) return null;
long total = durSec > 0 ? durSec * 1000L : lines.size() * 4000L;
StringBuilder sb = new StringBuilder();
for (int i = 0; i < lines.size(); i++) {
long ms = total * i / lines.size();
sb.append(String.format("[%02d:%02d.%03d]", ms / 60000, (ms % 60000) / 1000, ms % 1000))
.append(lines.get(i)).append("\n");
}
return sb.toString();
}

// ---------------- 酷狗 ----------------
private static LrcPack kugouLyrics(Track track, Hints hints, int alt) throws Exception {
long wantDur = track.durationSec > 0 ? track.durationSec * 1000L : -1;
Map<Long, Cand> byId = new HashMap<>();
for (String q : hints.queries) {
if (byId.size() > 0 && q.equals(hints.queries.get(0)) == false) break; // 首个查询有结果就够了
String url = "https://lyrics.kugou.com/search?ver=1&man=yes&client=pc&keyword="
+ URLEncoder.encode(q, "UTF-8");
JSONObject r = new JSONObject(httpGet(url, null));
JSONArray cands = r.optJSONArray("candidates");
if (cands == null) continue;
for (int i = 0; i < cands.length(); i++) {
JSONObject cj = cands.getJSONObject(i);
long id = cj.optLong("id");
if (id <= 0 || byId.containsKey(id)) continue;
int score = nameScore(cj.optString("song"), hints.nameCands);
long diff = wantDur > 0 ? Math.abs(cj.optLong("duration") - wantDur) : 0;
if (wantDur > 0 && diff > 12000) continue;
String singer = cj.optString("singer");
boolean artistHit = singer.length() >= 2 && track.title != null
&& (track.title.contains(singer) || singer.equals(hints.artist));
int group;
if (score >= 80) group = 0;
else if (score == 50 && artistHit) group = 1;
else if (score == 0 && artistHit && diff <= 5000) group = 2;
else continue;
Cand c = new Cand(id, group, diff);
c.ak = cj.optString("accesskey");
c.name = cj.optString("song");
c.artist = singer;
byId.put(id, c);
}
}
List<Cand> pool = new ArrayList<>(byId.values());
Collections.sort(pool, (a, b) -> a.group != b.group ? Integer.compare(a.group, b.group)
: Long.compare(a.diff, b.diff));
if (pool.isEmpty()) return null;
for (int k = 0; k < pool.size(); k++) {
Cand c = pool.get(Math.floorMod(alt + k, pool.size()));
try {
JSONObject r = new JSONObject(httpGet(
"https://lyrics.kugou.com/download?ver=1&client=pc&fmt=lrc&charset=utf8&id=" + c.id
+ "&accesskey=" + c.ak, null));
String content = r.optString("content");
if (content == null || content.isEmpty()) continue;
String text;
try {
text = new String(Base64.decode(content, Base64.DEFAULT), StandardCharsets.UTF_8);
} catch (Exception e) {
text = content;
}
if (text.contains("[")) { LrcPack p = new LrcPack(text); p.song = c.name; p.singer = c.artist; return p; }
} catch (Exception ignored) {}
}
return null;
}


// ---------------- 酷我 ----------------
// 搜索走 search.kuwo.cn 经典 r.s 接口（免令牌）；歌词走 www.kuwo.cn openapi（lrclist 时间+文本）；
// 封面用搜索自带的 web_albumpic_short，把尺寸段 120 换成 500 取大图。老歌/冷门歌库存是它的强项。
private static JSONArray kuwoSearch(String q, int rn) throws Exception {
String url = "https://search.kuwo.cn/r.s?client=kt&all=" + URLEncoder.encode(q, "UTF-8")
+ "&pn=0&rn=" + rn + "&uid=221260053&ver=kwplayer_ar_9.2.2.1&vipver=1&show_copyright_off=1&newver=1"
+ "&ft=music&cluster=0&strategy=2012&encoding=utf8&rformat=json&vermerge=1&mobi=1&issubtitle=1";
JSONObject r = new JSONObject(httpGet(url, "https://www.kuwo.cn/"));
JSONArray out = new JSONArray();
JSONArray abs = r.optJSONArray("abslist");
if (abs == null) return out;
for (int i = 0; i < abs.length(); i++) {
JSONObject sj = abs.getJSONObject(i);
out.put(sj);
JSONArray sub = sj.optJSONArray("SUBLIST");
if (sub != null) for (int j = 0; j < sub.length(); j++) out.put(sub.getJSONObject(j));
}
return out;
}

private static String kuwoUnescape(String s) {
if (s == null) return "";
return s.replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'")
.replace("&lt;", "<").replace("&gt;", ">");
}

private static String kuwoName(JSONObject sj) {
String n = kuwoUnescape(sj.optString("SONGNAME"));
return n.isEmpty() ? kuwoUnescape(sj.optString("NAME")) : n;
}

private static long kuwoRid(JSONObject sj) {
String rid = sj.optString("MUSICRID").replace("MUSIC_", "").trim();
try { return Long.parseLong(rid); } catch (Exception e) { return sj.optLong("DC_TARGETID"); }
}

private static long kuwoDurMs(JSONObject sj) {
try { return Long.parseLong(sj.optString("DURATION").trim()) * 1000L; } catch (Exception e) { return 0; }
}

private static LrcPack kuwoLyrics(Track track, Hints hints, int alt) throws Exception {
long wantDur = track.durationSec > 0 ? track.durationSec * 1000L : -1;
Map<Long, Cand> byId = new HashMap<>();
for (String q : hints.queries) {
if (!byId.isEmpty()) break; // 首个有候选的查询就够了（同酷狗策略，省请求）
JSONArray list = kuwoSearch(q, 20);
for (int i = 0; i < list.length(); i++) {
JSONObject sj = list.getJSONObject(i);
long rid = kuwoRid(sj);
if (rid <= 0 || byId.containsKey(rid)) continue;
int score = nameScore(kuwoName(sj), hints.nameCands);
long diff = wantDur > 0 ? Math.abs(kuwoDurMs(sj) - wantDur) : Long.MAX_VALUE / 2;
if (wantDur > 0 && diff > 12000) continue;
String singer = kuwoUnescape(sj.optString("ARTIST"));
boolean artistHit = singer.length() >= 2 && track.title != null
&& (track.title.contains(singer) || singer.equals(hints.artist));
int group;
if (score >= 80) group = 0;
else if (score == 50 && artistHit) group = 1;
else if (score == 0 && artistHit && diff <= 5000) group = 2;
else continue;
Cand kc = new Cand(rid, group, diff);
kc.name = kuwoName(sj);
kc.artist = singer;
byId.put(rid, kc);
}
}
List<Cand> pool = new ArrayList<>(byId.values());
Collections.sort(pool, (a, b) -> a.group != b.group ? Integer.compare(a.group, b.group)
: Long.compare(a.diff, b.diff));
if (pool.isEmpty()) return null;
for (int k = 0; k < pool.size(); k++) {
Cand c = pool.get(Math.floorMod(alt + k, pool.size()));
try {
LrcPack p = kuwoFetchLrc(c.id);
if (p != null) { p.song = c.name; p.singer = c.artist; return p; }
} catch (Exception ignored) {}
}
return null;
}

private static boolean hasKana(String s) {
for (int i = 0; i < s.length(); i++) {
char c = s.charAt(i);
if ((c >= 0x3040 && c <= 0x30FF) || (c >= 0xFF66 && c <= 0xFF9D)) return true;
}
return false;
}

private static LrcPack kuwoFetchLrc(long rid) throws Exception {
JSONObject r = new JSONObject(httpGet(
"https://www.kuwo.cn/openapi/v1/www/lyric/getlyric?musicId=" + rid,
"https://www.kuwo.cn/"));
JSONObject data = r.optJSONObject("data");
JSONArray list = data == null ? null : data.optJSONArray("lrclist");
if (list == null) return null;
List<Long> times = new ArrayList<>();
List<String> texts = new ArrayList<>();
for (int i = 0; i < list.length(); i++) {
JSONObject lj = list.getJSONObject(i);
String text = kuwoUnescape(lj.optString("lineLyric")).trim();
if (text.isEmpty()) continue;
double sec;
try { sec = Double.parseDouble(lj.optString("time")); } catch (Exception e) { continue; }
times.add(Math.round(sec * 1000));
texts.add(text);
}
if (texts.size() < 5) return null;
// 酷我日语歌把译文行挂在原词行结束处（与下一句原词同一个时间戳），原词/译文交错成双行，
// 播放页和歌词页都会挤成一团、罗马音还会整体错位一行。识别到这种结构就把译文折回
// 它前面最近的原词行当翻译，恢复一句一行。特征：译文行时间戳与某句原词行精确重合。
int kana = 0;
java.util.Set<Long> kanaTimes = new java.util.HashSet<>();
for (int i = 0; i < texts.size(); i++) if (hasKana(texts.get(i))) { kana++; kanaTimes.add(times.get(i)); }
if (kana >= 5) {
StringBuilder main = new StringBuilder(), trans = new StringBuilder();
long lastKanaMs = -1;
int folded = 0;
for (int i = 0; i < texts.size(); i++) {
String t = texts.get(i);
long ms = times.get(i);
if (hasKana(t)) {
main.append(stamp(ms)).append(t).append("\n");
lastKanaMs = ms;
} else if (lastKanaMs >= 0 && (ms == lastKanaMs || kanaTimes.contains(ms))) {
trans.append(stamp(lastKanaMs)).append(t).append("\n");
folded++;
} else {
main.append(stamp(ms)).append(t).append("\n");
}
}
if (folded >= 3) {
LrcPack p = new LrcPack(main.toString());
p.trans = trans.toString();
return p;
}
}
StringBuilder sb = new StringBuilder();
for (int i = 0; i < texts.size(); i++) sb.append(stamp(times.get(i))).append(texts.get(i)).append("\n");
return new LrcPack(sb.toString());
}

private static void collectKuwoCovers(Track track, Hints hints, java.util.List<String> cands,
java.util.Map<String, CoverCand> byUrl) throws Exception {
long wantDur = track.durationSec > 0 ? track.durationSec * 1000L : -1;
int used = 0;
for (String q : hints.queries) {
if (used++ >= 3) break;
JSONArray list = kuwoSearch(q, 10);
for (int i = 0; i < list.length(); i++) {
JSONObject sj = list.getJSONObject(i);
int score = nameScore(kuwoName(sj), cands);
if (score < 80) continue;
String shortPic = sj.optString("web_albumpic_short");
if (shortPic.isEmpty() || shortPic.indexOf('/') < 0) continue;
long diff = wantDur > 0 ? Math.abs(kuwoDurMs(sj) - wantDur) : Long.MAX_VALUE / 2;
String singer = kuwoUnescape(sj.optString("ARTIST"));
boolean artistHit = singer.length() >= 2 && ((track.title != null && track.title.contains(singer))
|| (!hints.artist.isEmpty() && (hints.artist.contains(singer) || singer.contains(hints.artist))));
String url = "https://img1.kuwo.cn/star/albumcover/500/"
+ shortPic.substring(shortPic.indexOf('/') + 1);
putCover(byUrl, new CoverCand(url, "酷我", score, artistHit, diff));
}
}
}

// ---------------- 歌词源顺序配置 ----------------
public static final String[] SRC_KEYS = {"qq", "netease", "kugou", "kuwo", "amll", "lrclib"};
public static final String[] SRC_NAMES = {"QQ音乐", "网易云音乐", "酷狗音乐", "酷我音乐", "AMLL TTML", "LRCLIB"};
private static final String DEFAULT_ORDER = "qq,netease,kugou,kuwo,amll,lrclib";

public static List<String> sourceOrder(Context ctx) {
String saved = ctx.getSharedPreferences("lyrics_cfg", Context.MODE_PRIVATE).getString("source_order", "");
List<String> out = new ArrayList<>();
if (saved != null && !saved.isEmpty()) {
for (String k : saved.split(",")) {
k = k.trim();
if (isSrcKey(k) && !out.contains(k)) out.add(k);
}
}
for (String k : DEFAULT_ORDER.split(",")) if (!out.contains(k)) out.add(k);
return out;
}

public static void setSourceOrder(Context ctx, List<String> order) {
StringBuilder sb = new StringBuilder();
for (String k : order) { if (sb.length() > 0) sb.append(","); sb.append(k); }
ctx.getSharedPreferences("lyrics_cfg", Context.MODE_PRIVATE).edit()
.putString("source_order", sb.toString()).apply();
}

private static boolean isSrcKey(String k) {
for (String s : SRC_KEYS) if (s.equals(k)) return true;
return false;
}

public static String srcName(String key) {
for (int i = 0; i < SRC_KEYS.length; i++) if (SRC_KEYS[i].equals(key)) return SRC_NAMES[i];
return key;
}

private static String srcLabel(String key) {
if (key.equals("qq")) return "QQ音乐歌词";
if (key.equals("amll")) return "AMLL TTML 歌词";
if (key.equals("lrclib")) return "LRCLIB 歌词";
if (key.equals("kugou")) return "酷狗歌词";
if (key.equals("kuwo")) return "酷我歌词";
return "网易云歌词";
}

private static String srcShort(String key) {
if (key.equals("qq")) return "QQ音乐";
if (key.equals("amll")) return "AMLL TTML";
if (key.equals("lrclib")) return "LRCLIB";
if (key.equals("kugou")) return "酷狗";
if (key.equals("kuwo")) return "酷我";
return "网易云";
}

// ---------------- QQ 音乐 ----------------
private static class QCand {
String mid; int group; long diff; String name = ""; String artist = "";
QCand(String m, int g, long d) { mid = m; group = g; diff = d; }
}

private static List<QCand> qqCandidates(Track track, Hints hints) throws Exception {
long wantDur = track.durationSec > 0 ? track.durationSec * 1000L : -1;
Map<String, QCand> byMid = new HashMap<>();
for (String q : hints.queries) {
String url = "https://c.y.qq.com/soso/fcgi-bin/search_for_qq_cp?format=json&p=1&n=10&w="
+ URLEncoder.encode(q, "UTF-8");
JSONObject r = new JSONObject(httpGet(url, "https://y.qq.com/"));
JSONObject data = r.optJSONObject("data");
JSONObject song = data == null ? null : data.optJSONObject("song");
JSONArray list = song == null ? null : song.optJSONArray("list");
if (list == null) continue;
for (int i = 0; i < list.length(); i++) {
JSONObject sj = list.getJSONObject(i);
String mid = sj.optString("songmid");
if (mid.isEmpty() || byMid.containsKey(mid)) continue;
int score = nameScore(sj.optString("songname"), hints.nameCands);
long diff = wantDur > 0 ? Math.abs(sj.optLong("interval") * 1000L - wantDur) : Long.MAX_VALUE / 2;
boolean artistHit = false;
StringBuilder ab = new StringBuilder();
JSONArray sgs = sj.optJSONArray("singer");
if (sgs != null) {
for (int a = 0; a < sgs.length(); a++) {
String an = sgs.getJSONObject(a).optString("name");
if (ab.length() > 0) ab.append("、");
ab.append(an);
if (an.length() >= 2 && ((track.title != null && track.title.contains(an)) || an.equals(hints.artist))) artistHit = true;
}
}
int group;
if (score >= 80) group = 0;
else if (score == 50 && artistHit) group = 1;
else if (score == 0 && artistHit && diff <= 5000) group = 2;
else continue;
QCand qc = new QCand(mid, group, diff);
qc.name = sj.optString("songname");
qc.artist = ab.toString();
byMid.put(mid, qc);
}
if (!byMid.isEmpty()) break;
}
List<QCand> pool = new ArrayList<>(byMid.values());
Collections.sort(pool, (a, b) -> a.group != b.group ? Integer.compare(a.group, b.group)
: Long.compare(a.diff, b.diff));
return pool;
}

private static String b64Text(String b64) {
if (b64 == null || b64.length() == 0) return null;
try {
String t = new String(Base64.decode(b64, Base64.DEFAULT), StandardCharsets.UTF_8);
if (!t.contains("[")) return null;
int cnt = 0;
for (int i = 0; i + 1 < t.length(); i++) if (t.charAt(i) == '\n' && t.charAt(i + 1) == '[') cnt++;
if (cnt < 3 && !t.startsWith("[")) return null;
return t;
} catch (Exception e) { return null; }
}
private static String httpPostJson(String url, String json) {
java.net.HttpURLConnection c = null;
try {
c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
c.setConnectTimeout(6000); c.setReadTimeout(8000);
c.setRequestMethod("POST"); c.setDoOutput(true);
c.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36");
c.setRequestProperty("Referer", "https://y.qq.com/");
c.setRequestProperty("Content-Type", "application/json");
byte[] payload = json.getBytes(StandardCharsets.UTF_8);
c.setRequestProperty("Content-Length", String.valueOf(payload.length));
java.io.OutputStream os = c.getOutputStream(); os.write(payload); os.close();
if (c.getResponseCode() != 200) return null;
java.io.InputStream in = c.getInputStream();
java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
byte[] buf = new byte[8192]; int n;
while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
in.close();
return new String(bos.toByteArray(), StandardCharsets.UTF_8);
} catch (Exception e) { return null; }
finally { if (c != null) c.disconnect(); }
}
private static LrcPack qqPackMusicu(String mid) {
try {
JSONObject param = new JSONObject();
param.put("songMID", mid); param.put("songID", 0); param.put("index", 0);
param.put("crypt", 0); param.put("lrc_t", 0); param.put("qrc", 0); param.put("qrc_t", 0);
param.put("roma", 1); param.put("roma_t", 0); param.put("trans", 1); param.put("trans_t", 0); param.put("type", 1);
JSONObject reqO = new JSONObject();
reqO.put("module", "music.musichallSong.PlayLyricInfo"); reqO.put("method", "GetPlayLyricInfo"); reqO.put("param", param);
JSONObject comm = new JSONObject();
comm.put("g_tk", 5381); comm.put("uin", 0); comm.put("format", "json"); comm.put("ct", 20); comm.put("cv", 0);
JSONObject root = new JSONObject(); root.put("comm", comm); root.put("req", reqO);
String body = httpPostJson("https://u.y.qq.com/cgi-bin/musicu.fcg", root.toString());
if (body == null) return null;
JSONObject data = new JSONObject(body).optJSONObject("req");
if (data == null) return null;
data = data.optJSONObject("data");
if (data == null) return null;
String lyric = b64Text(data.optString("lyric", ""));
if (lyric == null) return null;
LrcPack p = new LrcPack(lyric);
String trans = b64Text(data.optString("trans", ""));
if (trans != null) p.trans = trans;
return p;
} catch (Exception e) { return null; }
}
private static LrcPack qqLyrics(Track track, Hints hints, int alt) throws Exception {
List<QCand> pool = qqCandidates(track, hints);
if (pool.isEmpty()) return null;
for (int k = 0; k < pool.size(); k++) {
QCand c = pool.get(Math.floorMod(alt + k, pool.size()));
LrcPack mp = null;
try { mp = qqPackMusicu(c.mid); } catch (Exception ignored) {}
if (mp != null) { mp.song = c.name; mp.singer = c.artist; return mp; }
try {
JSONObject r = new JSONObject(httpGet(
"https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg?songmid=" + c.mid
+ "&format=json&nobase64=1&g_tk=5381", "https://y.qq.com/portal/player.html"));
String text = r.optString("lyric");
if (text != null && !text.contains("[")) {
try {
String dec = new String(Base64.decode(text, Base64.DEFAULT), StandardCharsets.UTF_8);
if (dec.contains("[")) text = dec;
} catch (Exception ignored) {}
}
if (text != null && text.contains("[")) {
LrcPack p = new LrcPack(text);
String tr = r.optString("trans");
if (tr != null && !tr.contains("[")) {
try {
String dec = new String(Base64.decode(tr, Base64.DEFAULT), StandardCharsets.UTF_8);
if (dec.contains("[")) tr = dec;
} catch (Exception ignored) {}
}
if (tr != null && tr.contains("[")) p.trans = tr;
p.song = c.name; p.singer = c.artist;
return p;
}
} catch (Exception ignored) {}
}
return null;
}

// ---------------- AMLL TTML（按平台歌曲 ID 查 amll-ttml-db） ----------------
private static LrcPack amllLyrics(Track track, Hints hints, int alt) throws Exception {
try {
List<QCand> pool = qqCandidates(track, hints);
int n = Math.min(pool.size(), 3);
for (int k = 0; k < n; k++) {
QCand c = pool.get(Math.floorMod(alt + k, pool.size()));
LrcPack p = amllFetch("qq-lyrics/" + c.mid + ".ttml");
if (p != null) { p.song = c.name; p.singer = c.artist; return p; }
}
} catch (Exception ignored) {}
try {
long id = neteaseBestId(track, hints);
if (id > 0) {
LrcPack p = amllFetch("ncm-lyrics/" + id + ".ttml");
if (p != null) return p;
}
} catch (Exception ignored) {}
return null;
}

private static LrcPack amllFetch(String path) {
String[] bases = {
"https://cdn.jsdelivr.net/gh/amll-dev/amll-ttml-db@main/",
"https://raw.githubusercontent.com/amll-dev/amll-ttml-db/main/"
};
for (String b : bases) {
try {
String ttml = httpGet(b + path, null, 512 * 1024);
if (ttml != null && ttml.contains("<tt")) {
String lrc = ttmlToLrc(ttml);
if (lrc != null) {
LrcPack p = new LrcPack(lrc);
p.words = ttmlWordsData(ttml, lrc);
return p;
}
}
} catch (Exception ignored) {}
}
return null;
}

private static final Pattern TTML_WORD = Pattern.compile("<span\\b([^>]*)>([^<]*)</span>");
private static final Pattern TTML_ATTR_T = Pattern.compile("(begin|end)=\"([^\"]+)\"");

/** 从 TTML 提取逐字跨度：每行 <p> 里带 begin/end 的普通 span（排除翻译/罗马音/背景声部），按行时间贴到 LRC 行后序列化 */
private static String ttmlWordsData(String ttml, String lrcText) {
try {
Matcher m = TTML_P.matcher(ttml);
java.util.Map<Long, List<Word>> byBegin = new java.util.HashMap<>();
while (m.find()) {
long pBegin = ttmlTime(m.group(1));
if (pBegin < 0) continue;
// CWE-1333：正文不再由正则跨越匹配，改为从开标签末尾线性定位 </p>
int[] blk = ttmlBlock(ttml, m.end(), "</p>");
if (blk == null) break;
String inner = stripTtmlTrans(ttml.substring(blk[0], blk[1]));
m.region(blk[1], ttml.length());   // 从块尾继续 find，避免重复扫描
Matcher sm = TTML_WORD.matcher(inner);
List<Word> ws = new ArrayList<>();
while (sm.find()) {
String attrs = sm.group(1);
if (attrs.contains("x-bg")) continue;
long wb = -1, we = -1;
Matcher am = TTML_ATTR_T.matcher(attrs);
while (am.find()) {
if (am.group(1).equals("begin")) wb = ttmlTime(am.group(2));
else we = ttmlTime(am.group(2));
}
if (wb < 0 || we <= wb) continue;
String text = sm.group(2).replace("&lt;", "<").replace("&gt;", ">")
.replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&");
if (!text.isEmpty()) ws.add(new Word(wb, we - wb, text));
}
if (ws.size() >= 2) byBegin.put(pBegin, ws);
}
if (byBegin.isEmpty()) return null;
List<Line> lines = parseLrc(lrcText);
for (int li = 0; li < lines.size(); li++) {
Line ln = lines.get(li);
List<Word> ws = byBegin.get(ln.timeMs);
if (ws == null) {
long bd = Long.MAX_VALUE;
for (java.util.Map.Entry<Long, List<Word>> e : byBegin.entrySet()) {
long dd = Math.abs(e.getKey() - ln.timeMs);
if (dd < bd) { bd = dd; ws = e.getValue(); }
}
if (bd > 150) ws = null;
}
long tEnd = li + 1 < lines.size() ? lines.get(li + 1).timeMs : ln.timeMs + 6000;
if (ws != null && axisUsable(ws, ln.text, ln.timeMs, tEnd)) ln.words = ws;
}
return serializeWords(lines);
} catch (Exception e) { return null; }
}

private static long neteaseBestId(Track track, Hints hints) throws Exception {
return neteaseBestId(track, hints, false);
}

private static long neteaseBestId(Track track, Hints hints, boolean preferMatchedArtist) throws Exception {
long wantDur = track.durationSec > 0 ? track.durationSec * 1000L : -1;
long bestId = -1; int bestGroup = 99; long bestDiff = Long.MAX_VALUE;
for (String q : hints.queries) {
String url = "https://music.163.com/api/cloudsearch/pc?type=1&limit=10&offset=0&s="
+ URLEncoder.encode(q, "UTF-8");
JSONObject r = new JSONObject(httpGet(url, "https://music.163.com"));
JSONObject res = r.optJSONObject("result");
JSONArray songs = res == null ? null : res.optJSONArray("songs");
if (songs == null) continue;
for (int i = 0; i < songs.length(); i++) {
JSONObject sj = songs.getJSONObject(i);
long id = sj.optLong("id");
if (id <= 0) continue;
int score = nameScore(sj.optString("name"), hints.nameCands);
long diff = wantDur > 0 ? Math.abs(sj.optLong("dt") - wantDur) : Long.MAX_VALUE / 2;
boolean artistHit = false;
JSONArray ars = sj.optJSONArray("ar");
if (ars != null) {
for (int a = 0; a < ars.length(); a++) {
String an = ars.getJSONObject(a).optString("name");
if (an.length() >= 2 && ((preferMatchedArtist && normName(an).equals(normName(hints.artist)))
        || (track.title != null && track.title.contains(an)))) { artistHit = true; break; }
}
}
int group;
if (!preferMatchedArtist) {
if (score >= 80) group = 0;
else if (score == 50 && artistHit) group = 1;
else if (score == 0 && artistHit && diff <= 5000) group = 2;
else continue;
} else if (score == 100 && artistHit) group = 0;
else if (score == 100) group = 1;
else if (score >= 80 && artistHit) group = 2;
else if (score >= 80) group = 3;
else if (score == 50 && artistHit) group = 4;
else if (score == 0 && artistHit && diff <= 5000) group = 5;
else continue;
if (group < bestGroup || (group == bestGroup && diff < bestDiff)) { bestGroup = group; bestDiff = diff; bestId = id; }
}
if (bestId > 0) break;
}
return bestId;
}

// CWE-1333：原来的 "<p\\b[^>]*?\\bbegin=\"([^\"]+)\"[^>]*>(.*?)</p>" 在 DOTALL
// 下用 (.*?) 匹配正文：begin 引号未闭合、或正文缺 </p> 时，每个候选起点都把
// 剩余全文扫一遍，实测 61KB 输入 637ms 且平方增长。
// 修法分两层：① 正则只匹配开始标签，不再跨越正文（有界属性、无歧义）；
// ② 正文用 String.indexOf("</p>") 线性切分。绝不用 (?:...)* 递归组去匹配正文——
// 那虽消除回溯，却会在长串上把 JVM 正则栈压爆（实测 StackOverflowError）。
private static final Pattern TTML_P = Pattern.compile(
"<p\\b[^>]{0,512}?\\bbegin=\"([^\"]{1,64})\"[^>]{0,512}>");
// 同理：只匹配带 x-translation/x-roman 的 span 开始标签，正文交给 indexOf。
private static final Pattern TTML_TRANS = Pattern.compile(
"<span\\b[^>]{0,512}(?:x-translation|x-roman)[^>]{0,512}>");

/**
 * 从位置 from 起找下一个 </p>，返回开标签正文区间；找不到返回 null。
 * 线性扫描，不构造任何可能回溯的正则。
 */
private static int[] ttmlBlock(String s, int from, String close) {
int end = s.indexOf(close, from);
if (end < 0) return null;
return new int[]{from, end};
}

/**
 * 剥掉带 x-translation / x-roman 的 span 及其正文（原来靠 TTML_TRANS.replaceAll）。
 * 用 indexOf 线性成对扫描，行为与原正则一致：连开始带结束整段删除。
 */
private static String stripTtmlTrans(String s) {
StringBuilder out = new StringBuilder(s.length());
int pos = 0;
Matcher m = TTML_TRANS.matcher(s);
while (m.find()) {
int start = m.start();
if (start < pos) continue;
int close = s.indexOf("</span>", m.end());
if (close < 0) break;
out.append(s, pos, start);
pos = close + "</span>".length();
m.region(pos, s.length());
}
out.append(s, pos, s.length());
return out.toString();
}

/** TTML（逐字轴）转行级 LRC：取每行 begin 时间，剥掉翻译/罗马音 span 与全部标签 */
private static String ttmlToLrc(String ttml) {
Matcher m = TTML_P.matcher(ttml);
StringBuilder sb = new StringBuilder();
int count = 0;
while (m.find()) {
long ms = ttmlTime(m.group(1));
if (ms < 0) continue;
int[] blk = ttmlBlock(ttml, m.end(), "</p>");
if (blk == null) break;
String inner = stripTtmlTrans(ttml.substring(blk[0], blk[1]));
m.region(blk[1], ttml.length());   // 从块尾继续，避免重复扫描
inner = inner.replaceAll("<[^>]+>", "");
inner = inner.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
.replace("&apos;", "'").replace("&amp;", "&");
inner = inner.replaceAll("\\s+", " ").trim();
if (inner.isEmpty()) continue;
sb.append(String.format("[%02d:%02d.%03d]", ms / 60000, (ms % 60000) / 1000, ms % 1000))
.append(inner).append("\n");
count++;
}
return count >= 5 ? sb.toString() : null;
}

private static long ttmlTime(String s) {
try {
s = s.trim();
if (s.endsWith("s")) return (long) (Double.parseDouble(s.substring(0, s.length() - 1)) * 1000);
String[] parts = s.split(":");
double sec = Double.parseDouble(parts[parts.length - 1]);
long min = parts.length >= 2 ? Long.parseLong(parts[parts.length - 2]) : 0;
long hr = parts.length >= 3 ? Long.parseLong(parts[parts.length - 3]) : 0;
return (long) ((hr * 3600 + min * 60) * 1000 + sec * 1000);
} catch (Exception e) { return -1; }
}

static String httpGet(String url, String referer) throws Exception {
return httpGet(url, referer, 0);
}

private static String httpGet(String url, String referer, int limit) throws Exception {
if (url.startsWith("http://")) url = "https://" + url.substring(7); // 与 ImgLoader/PlaylistImport 同口径
HttpURLConnection c = null;
try {
c = (HttpURLConnection) new URL(url).openConnection();
c.setConnectTimeout(8000);
c.setReadTimeout(10000);
c.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36");
if (referer != null) c.setRequestProperty("Referer", referer);
int code = c.getResponseCode();
java.io.InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
if (in == null) throw new Exception("HTTP " + code + "（无响应体）");
if (limit > 0) {
// 与此前 readLine 拼接保持一致，保留歌词内部空格但移除 XML 换行。
try { return NetBody.readUtf8(in, limit).replace("\r", "").replace("\n", ""); }
finally { in.close(); }
}
BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
StringBuilder sb = new StringBuilder();
String line;
try { while ((line = r.readLine()) != null) sb.append(line); }
finally { r.close(); }
return sb.toString();
} finally { if (c != null) c.disconnect(); }
}

/** 歌词缓存上限：目录文件超 1000 个（约 500 首）时删最旧的，防越用越大 */
private static void trimLyricsDir(File anyInDir) {
try {
File dir = anyInDir == null ? null : anyInDir.getParentFile();
if (dir == null) return;
File[] fs = dir.listFiles();
if (fs == null || fs.length <= 1000) return;
java.util.Arrays.sort(fs, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
int excess = fs.length - 1000;
for (int i = 0; i < excess; i++) fs[i].delete();
} catch (Exception ignored) {}
}

private static String readFile(File f) throws Exception {
BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8));
StringBuilder sb = new StringBuilder();
String line;
try { while ((line = r.readLine()) != null) sb.append(line).append("\n"); }
finally { r.close(); }
return sb.toString();
}

private static synchronized void writeFile(File f, String content) throws Exception {
FileOutputStream out = new FileOutputStream(f);
out.write(content.getBytes(StandardCharsets.UTF_8));
out.close();
}
}
