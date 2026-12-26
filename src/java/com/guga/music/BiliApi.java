package com.guga.music;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class BiliApi {

    public interface Cb<T> {
        void onOk(T v);
        void onErr(String msg);
    }

    public static class FavFolder {
        public long id;
        public String title;
        public int count;
    }

    public static class MyInfo {
        public boolean login;
        public String uname = "";
        public String face = "";
        public long mid;
    }

    private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";
    private static final ExecutorService POOL = Executors.newCachedThreadPool();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private final SharedPreferences sp;
    private final Context appCtx;

    /** 最近一次搜索接口返回的总条数（data.numResults），-1 表示接口没给 */
    public volatile int lastSearchTotal = -1;

    public BiliApi(Context ctx) {
        appCtx = ctx.getApplicationContext();
        sp = ctx.getSharedPreferences("bili", Context.MODE_PRIVATE);
    }

    // ---------------- 登录态 ----------------
    public boolean isLoggedIn() {
        String v = sp.getString("sessdata", null);
        return v != null && !v.isEmpty();
    }

    public void saveLoginCookies(Map<String, String> cookies) {
        SharedPreferences.Editor e = sp.edit();
        // 覆盖式写入：新会话没带上的键要删掉旧值，否则换账号后新旧 bili_jct/mid 会混用
        e.remove("sessdata").remove("mid").remove("bili_jct");
        if (cookies.containsKey("SESSDATA")) e.putString("sessdata", cookies.get("SESSDATA"));
        if (cookies.containsKey("DedeUserID")) e.putString("mid", cookies.get("DedeUserID"));
        if (cookies.containsKey("bili_jct")) e.putString("bili_jct", cookies.get("bili_jct"));
        e.apply();
    }

    public void logout() {
        sp.edit().remove("sessdata").remove("mid").remove("bili_jct").remove("uname").remove("face").apply();
        // WebView 的全局 cookie 也要清：否则下次进登录页 onPageFinished 会读到残留的
        // SESSDATA 立刻判定「登录成功」，用户既退不掉也换不了账号
        try {
            android.webkit.CookieManager cm = android.webkit.CookieManager.getInstance();
            cm.removeAllCookies(null);
            cm.flush();
        } catch (Exception ignored) {}
    }

    private String cookieHeader() {
        StringBuilder sb = new StringBuilder();
        appendCookie(sb, "buvid3", sp.getString("buvid3", null));
        appendCookie(sb, "buvid4", sp.getString("buvid4", null));
        appendCookie(sb, "SESSDATA", sp.getString("sessdata", null));
        appendCookie(sb, "DedeUserID", sp.getString("mid", null));
        appendCookie(sb, "bili_jct", sp.getString("bili_jct", null));
        return sb.toString();
    }

    private static void appendCookie(StringBuilder sb, String k, String v) {
        if (v == null || v.isEmpty()) return;
        if (sb.length() > 0) sb.append("; ");
        sb.append(k).append('=').append(v);
    }

    // ---------------- 基础请求 ----------------
    private JSONObject getJson(String url) throws Exception {
        if (url == null) throw new Exception("url is empty");
        if (url.startsWith("http://")) url = "https://" + url.substring(7);
        if (!url.startsWith("https://")) throw new Exception("不支持的地址协议");
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(12000);
            c.setRequestProperty("User-Agent", UA);
            c.setRequestProperty("Referer", "https://www.bilibili.com");
            String ck = cookieHeader();
            if (!ck.isEmpty()) c.setRequestProperty("Cookie", ck);
            int code = c.getResponseCode();
            java.io.InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            if (in == null) throw new Exception("HTTP " + code + "（无响应体）");
            try {
                // 限制响应体上限，防异常/恶意大响应把内存吃光
                return new JSONObject(NetBody.readUtf8(in, 4 * 1024 * 1024));
            } finally {
                try { in.close(); } catch (Exception ignored) {}
            }
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private <T> void run(java.util.concurrent.Callable<T> job, Cb<T> cb) {
        POOL.execute(() -> {
            try {
                T v = job.call();
                MAIN.post(() -> cb.onOk(v));
            } catch (Exception e) {
                String m = e.getMessage() == null ? "网络异常" : e.getMessage();
                MAIN.post(() -> cb.onErr(m));
            }
        });
    }

    /** 确保 buvid 与当日 mixin key 就绪，并刷新登录信息 */
    private void prepare() throws Exception {
        if (sp.getString("buvid3", null) == null) {
            JSONObject spi = getJson("https://api.bilibili.com/x/frontend/finger/spi");
            JSONObject sd = spi.optJSONObject("data");
            String b3 = sd == null ? "" : sd.optString("b_3", "");
            if (!b3.isEmpty()) {
                sp.edit().putString("buvid3", b3)
                        .putString("buvid4", sd.optString("b_4", "")).apply();
            }
        }
        // 本地自然日（北京时间），不再用 UTC 天导致每天早上 8 点前不刷新密钥
        String today = new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.CHINA)
                .format(new java.util.Date());
        if (!today.equals(sp.getString("mixin_day", "")) || sp.getString("mixin", null) == null) {
            JSONObject nav = getJson("https://api.bilibili.com/x/web-interface/nav");
            JSONObject d = nav.optJSONObject("data");
            boolean mixinUpdated = false;
            SharedPreferences.Editor e = sp.edit();
            JSONObject wi = d == null ? null : d.optJSONObject("wbi_img");
            String img = wi == null ? "" : wi.optString("img_url", "");
            String sub = wi == null ? "" : wi.optString("sub_url", "");
            if (!img.isEmpty() && !sub.isEmpty()) {
                img = img.substring(img.lastIndexOf('/') + 1).replace(".png", "");
                sub = sub.substring(sub.lastIndexOf('/') + 1).replace(".png", "");
                e.putString("mixin", Wbi.mixinKey(img, sub));
                e.putString("mixin_day", today);
            } else {
                // 偶发风控/字段缺失：沿用手上旧密钥，别让一次 nav 异常把全部 WBI 接口打死；
                // 但指纹日不落盘——否则当天后续请求会认为已刷新过，永远不再重试 nav，
                // 在手上一份密钥都没有的情况下会让所有 WBI 接口整天失败。
                Diag.log(appCtx, "🔑 nav 未返回 wbi_img，沿用旧签名密钥");
                if (sp.getString("mixin", null) != null) {
                    // 有旧密钥可用：今天先不重复打 nav
                    e.putString("mixin_day", today);
                }
            }
            if (d != null && d.optBoolean("isLogin")) {
                e.putString("uname", d.optString("uname"));
                e.putString("face", d.optString("face"));
                e.putString("mid", String.valueOf(d.optLong("mid")));
            }
            e.apply();
        }
    }

    private String mixin() {
        return sp.getString("mixin", "");
    }

    /** 让下次 prepare() 强制重新拉取签名密钥（签名疑似失效时用） */
    public void invalidateMixin() {
        sp.edit().remove("mixin_day").apply();
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    // ---------------- 业务接口 ----------------
    public void myInfo(Cb<MyInfo> cb) {
        run(() -> {
            prepare();
            MyInfo mi = new MyInfo();
            mi.login = isLoggedIn();
            mi.uname = sp.getString("uname", "");
            mi.face = sp.getString("face", "");
            try { mi.mid = Long.parseLong(sp.getString("mid", "0")); } catch (Exception ignored) {}
            // 若已登录但还没缓存用户信息，主动拉一次 nav
            if (mi.login && mi.uname.isEmpty()) {
                JSONObject nav = getJson("https://api.bilibili.com/x/web-interface/nav");
                JSONObject d = nav.getJSONObject("data");
                if (d.optBoolean("isLogin")) {
                    mi.uname = d.optString("uname");
                    mi.face = d.optString("face");
                    mi.mid = d.optLong("mid");
                    sp.edit().putString("uname", mi.uname).putString("face", mi.face)
                            .putString("mid", String.valueOf(mi.mid)).apply();
                } else {
                    mi.login = false;
                }
            }
            return mi;
        }, cb);
    }

    public void search(String keyword, int page, String order, Cb<List<Track>> cb) {
        run(() -> {
            prepare();
            if (page > 1) {
                // 翻页续接：单次尝试 + 老接口兜底，不走凭证自愈（返回空即没有更多）
                try {
                    return searchWbi(keyword, page, order);
                } catch (Exception e) {
                    return searchLegacy(keyword, page, order);
                }
            }
            try {
                List<Track> r1 = searchWbi(keyword, page, order);
                if (!r1.isEmpty()) return r1;
                Diag.log(appCtx, "🔍 搜索首试结果为空，走自愈/兜底");
            } catch (Exception e1) {
                Diag.log(appCtx, "🔍 搜索首试失败：" + e1.getMessage());
            }
            // 自愈：buvid 与 WBI 签名密钥强制刷新后重试（多为风控/密钥过期导致的间歇空白）
            Exception healErr = null;
            try {
                sp.edit().remove("buvid3").remove("buvid4").remove("mixin_day").apply();
                prepare();
                List<Track> r = searchWbi(keyword, page, order);
                if (!r.isEmpty()) {
                    Diag.log(appCtx, "🔍 搜索刷新凭证后重试成功");
                    return r;
                }
                Diag.log(appCtx, "🔍 搜索刷新凭证后仍为空，走兜底");
            } catch (Exception e2) {
                healErr = e2;
                Diag.log(appCtx, "🔍 搜索重试失败：" + e2.getMessage());
            }
            // 换了新凭证仍被风控：如实上抛给调用方（别拿老接口的报错把原因盖住）
            if (healErr != null && healErr.getMessage() != null
                    && healErr.getMessage().startsWith("VOUCHER")) throw healErr;
            // 兜底：非 WBI 老搜索接口（风控较松）
            List<Track> r = searchLegacy(keyword, page, order);
            Diag.log(appCtx, "🔍 搜索走兜底接口，结果 " + r.size() + " 条");
            return r;
        }, cb);
    }

    private List<Track> searchWbi(String keyword, int page, String order) throws Exception {
        Map<String, String> p = new HashMap<>();
        p.put("search_type", "video");
        p.put("keyword", keyword);
        p.put("page", String.valueOf(page));
        p.put("page_size", "20");
        if (order != null && !order.isEmpty()) p.put("order", order);
        String url = "https://api.bilibili.com/x/web-interface/wbi/search/type?" + Wbi.signQuery(p, mixin());
        JSONObject j = getJson(url);
        if (j.getInt("code") != 0) throw new Exception("code " + j.getInt("code") + "：" + j.optString("message"));
        JSONObject sdata = j.optJSONObject("data");
        // 风控拦截时 code 仍是 0、但 data 只剩一张验证票据——必须与「真没结果」区分开
        if (sdata != null && sdata.has("v_voucher")) throw new Exception("VOUCHER:搜索被风控拦截");
        return parseSearch(j);
    }

    private List<Track> searchLegacy(String keyword, int page, String order) throws Exception {
        String url = "https://api.bilibili.com/x/web-interface/search/type?search_type=video&keyword="
                + enc(keyword) + "&page=" + page + "&page_size=20"
                + (order == null || order.isEmpty() ? "" : "&order=" + order);
        JSONObject j = getJson(url);
        if (j.getInt("code") != 0) throw new Exception("搜索失败：" + j.optString("message"));
        return parseSearch(j);
    }

    private List<Track> parseSearch(JSONObject j) throws Exception {
        List<Track> out = new ArrayList<>();
        JSONObject d = j.optJSONObject("data");
        lastSearchTotal = d == null ? -1 : d.optInt("numResults", -1);
        JSONArray arr = j.getJSONObject("data").optJSONArray("result");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                Track t = new Track();
                t.bvid = o.optString("bvid");
                t.title = stripHtml(o.optString("title"));
                String pic = o.optString("pic");
                t.cover = pic.startsWith("//") ? "https:" + pic : pic;
                t.author = o.optString("author");
                t.durationSec = parseDur(o.optString("duration"));
                if (!t.bvid.isEmpty()) out.add(t);
            }
        }
        return out;
    }

    /** 取视频字幕（歌词兜底用）：优先中文字幕轨 */
    public void subtitles(String bvid, long cid, Cb<List<Lyrics.Line>> cb) {
        run(() -> {
            JSONObject r = getJson("https://api.bilibili.com/x/player/v2?bvid=" + Track.video(bvid) + "&cid=" + cid);
            if (r.optInt("code") != 0) throw new Exception("字幕接口错误 " + r.optInt("code") + "：" + r.optString("message"));
            JSONObject data = r.getJSONObject("data");
            JSONObject sub = data.optJSONObject("subtitle");
            List<Lyrics.Line> empty = new ArrayList<>();
            if (sub == null) return empty;
            JSONArray arr = sub.optJSONArray("subtitles");
            if (arr == null || arr.length() == 0) return empty;
            JSONObject pick = null;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                if (o.optString("lan").startsWith("zh")) { pick = o; break; }
                if (pick == null) pick = o;
            }
            if (pick == null) return empty;
            String url = pick.optString("subtitle_url");
            if (url.startsWith("//")) url = "https:" + url;
            else if (url.startsWith("http://")) url = "https://" + url.substring(7); // 系统默认禁明文，字幕接口偶尔给 http
            if (url.isEmpty()) return empty;
            JSONObject body = getJson(url);
            JSONArray items = body.optJSONArray("body");
            List<Lyrics.Line> out = new ArrayList<>();
            if (items != null) {
                for (int i = 0; i < items.length(); i++) {
                    JSONObject o = items.getJSONObject(i);
                    String text = o.optString("content").trim();
                    if (!text.isEmpty()) out.add(new Lyrics.Line((long) (o.optDouble("from") * 1000), text));
                }
            }
            return out;
        }, cb);
    }

    void comments(String key,int page,Cb<List<String>> cb) {
        run(()->{
            prepare();
            Map<String,String> params=new HashMap<>();
            params.put("bvid",Track.video(key));
            long aid=getJson("https://api.bilibili.com/x/web-interface/wbi/view?"+
                    Wbi.signQuery(params,mixin())).getJSONObject("data").getLong("aid");
            JSONObject response=getJson("https://api.bilibili.com/x/v2/reply?type=1&sort=0&ps=20&pn="
                    +Math.max(1,page)+"&oid="+aid);
            if(response.optInt("code",-1)!=0) throw new Exception("评论暂不可用");
            JSONArray rows=response.getJSONObject("data").optJSONArray("replies");
            List<String> result=new ArrayList<>();
            if(rows!=null) for(int j=0;j<rows.length();j++) {
                JSONObject r=rows.getJSONObject(j);
                result.add(r.getJSONObject("member").optString("uname","匿名")+"   ·   "+r.optInt("like")+" 赞"+
                        "\n"+r.getJSONObject("content").optString("message"));
            }
            return result;
        },cb);
    }

    private List<Track> partsOf(JSONObject d,String video) throws Exception {
        List<Track> out = new ArrayList<>();
        JSONArray pages = d.getJSONArray("pages");
        for (int i=0; i<pages.length(); i++) {
            JSONObject p = pages.getJSONObject(i);
            long cid = p.getLong("cid");
            if (cid <= 0) continue;
            Track t = new Track(pages.length()==1 ? video : video+"__p"+cid,
                p.optString("part",d.optString("title")),d.optString("pic"),
                d.getJSONObject("owner").optString("name"),p.optInt("duration"));
            t.cid = cid;
            out.add(t);
        }
        return out;
    }

    void parts(String key,Cb<List<Track>> cb) {
        run(() -> {
            prepare();
            String video = Track.video(key);
            Map<String,String> p = new HashMap<>();
            p.put("bvid",video);
            JSONObject data = getJson("https://api.bilibili.com/x/web-interface/wbi/view?" + Wbi.signQuery(p,mixin()));
            return partsOf(data.getJSONObject("data"),video);
        },cb);
    }

    public void view(String bvid, Cb<Track> cb) {
        run(() -> {
            prepare();
            Map<String, String> p = new HashMap<>();
            p.put("bvid", Track.video(bvid));
            String url = "https://api.bilibili.com/x/web-interface/wbi/view?" + Wbi.signQuery(p, mixin());
            JSONObject j = getJson(url);
            if (j.getInt("code") != 0) throw new Exception("获取视频信息失败：" + j.optString("message"));
            JSONObject d = j.getJSONObject("data");
            Track t = new Track();
            t.bvid = bvid;
            t.cid = d.optLong("cid");
            if (bvid.contains("__p")) {
                long wanted = Long.parseLong(bvid.substring(bvid.indexOf("__p")+3));
                for (Track part : partsOf(d,Track.video(bvid))) if (part.cid == wanted) return part;
                throw new Exception("分 P 已失效");
            }
            t.title = d.optString("title");
            t.cover = d.optString("pic");
            t.author = d.optJSONObject("owner") != null ? d.getJSONObject("owner").optString("name") : "";
            t.durationSec = d.optInt("duration");
            return t;
        }, cb);
    }

    // 音质档位：0=64K 1=132K 2=192K 3=Hi-Res(FLAC) 4=杜比全景声
    static final int TIER_64K = 0, TIER_132K = 1, TIER_192K = 2, TIER_HIRES = 3, TIER_DOLBY = 4;

    private static class StreamCand {
        int rank;          // 档位 0..4
        int bandwidth;
        String baseUrl;
        String backupUrl;
        String kind;       // aac / flac / dolby
    }

    private static StreamCand cand(JSONObject a, int rank, String kind) {
        if (a == null) return null;
        String base = a.optString("baseUrl");
        if (base.isEmpty()) base = a.optString("base_url");
        if (base.isEmpty()) return null;
        StreamCand c = new StreamCand();
        c.rank = rank;
        c.kind = kind;
        c.baseUrl = base;
        c.bandwidth = a.optInt("bandwidth");
        JSONArray bk = a.optJSONArray("backupUrl");
        if (bk == null) bk = a.optJSONArray("backup_url");
        if (bk != null && bk.length() > 0) c.backupUrl = bk.optString(0);
        return c;
    }

    /** AAC 流的档位：优先按 B 站流 id（30216/30232/30280），未知 id 按带宽估算 */
    private static int aacRank(JSONObject a) {
        int id = a.optInt("id");
        if (id == 30216) return TIER_64K;
        if (id == 30232) return TIER_132K;
        if (id == 30280) return TIER_192K;
        int bw = a.optInt("bandwidth");
        if (bw > 0 && bw < 100000) return TIER_64K;
        if (bw >= 200000) return TIER_192K;
        return TIER_132K;
    }

    /**
     * 按档位取播放地址。返回 {主地址, 备用地址(可空), 实际流类型 aac/flac/dolby}。
     * 选流规则：精确命中所选档 > 不高于所选档的最高档 > 全部比所选档高时取最低档。
     */
    public void playUrl(Track t, int tier, Cb<String[]> cb) {
        run(() -> {
            prepare();
            Map<String, String> p = new HashMap<>();
            p.put("bvid", Track.video(t.bvid));
            p.put("cid", String.valueOf(t.cid));
            p.put("fnval", "4048"); // 请求 DASH + FLAC + 杜比等全部流
            p.put("fnver", "0");
            p.put("fourk", "1");
            String url = "https://api.bilibili.com/x/player/wbi/playurl?" + Wbi.signQuery(p, mixin());
            JSONObject j = getJson(url);
            if (j.getInt("code") != 0) throw new Exception("获取播放地址失败（" + j.getInt("code") + "）：" + j.optString("message"));
            JSONObject d = j.getJSONObject("data");
            JSONObject dash = d.optJSONObject("dash");
            if (dash != null) {
                List<StreamCand> cands = new ArrayList<>();
                JSONArray auds = dash.optJSONArray("audio");
                if (auds != null) {
                    for (int i = 0; i < auds.length(); i++) {
                        JSONObject a = auds.getJSONObject(i);
                        String codecs = a.optString("codecs").toLowerCase();
                        StreamCand c;
                        if (codecs.startsWith("mp4a")) c = cand(a, aacRank(a), "aac");
                        else if (codecs.startsWith("ec-3") || codecs.startsWith("ac-3")) c = cand(a, TIER_DOLBY, "dolby");
                        else if (codecs.contains("flac")) c = cand(a, TIER_HIRES, "flac");
                        else c = cand(a, aacRank(a), "aac");
                        if (c != null) cands.add(c);
                    }
                }
                // Hi-Res：dash.flac.audio（部分响应里 FLAC 也直接出现在 audio 列表，已在上面处理）
                JSONObject flac = dash.optJSONObject("flac");
                if (flac != null) {
                    StreamCand c = cand(flac.optJSONObject("audio"), TIER_HIRES, "flac");
                    if (c != null) cands.add(c);
                }
                // 杜比：dash.dolby.audio[]
                JSONObject dolby = dash.optJSONObject("dolby");
                if (dolby != null) {
                    JSONArray da = dolby.optJSONArray("audio");
                    if (da != null) {
                        for (int i = 0; i < da.length(); i++) {
                            StreamCand c = cand(da.getJSONObject(i), TIER_DOLBY, "dolby");
                            if (c != null) cands.add(c);
                        }
                    }
                }
                if (!cands.isEmpty()) {
                    StreamCand pick = null;
                    // 1) 精确命中（同档取带宽最高）
                    for (StreamCand c : cands) {
                        if (c.rank == tier && (pick == null || c.bandwidth > pick.bandwidth)) pick = c;
                    }
                    // 2) 不高于所选档的最高档
                    if (pick == null) {
                        int bestRank = -1;
                        for (StreamCand c : cands) if (c.rank < tier && c.rank > bestRank) bestRank = c.rank;
                        if (bestRank >= 0) {
                            for (StreamCand c : cands) {
                                if (c.rank == bestRank && (pick == null || c.bandwidth > pick.bandwidth)) pick = c;
                            }
                        }
                    }
                    // 3) 全部比所选档高：取最低档
                    if (pick == null) {
                        int minRank = Integer.MAX_VALUE;
                        for (StreamCand c : cands) if (c.rank < minRank) minRank = c.rank;
                        for (StreamCand c : cands) {
                            if (c.rank == minRank && (pick == null || c.bandwidth > pick.bandwidth)) pick = c;
                        }
                    }
                    StringBuilder av = new StringBuilder();
                    for (int r2 = 0; r2 <= 4; r2++) {
                        for (StreamCand c : cands) if (c.rank == r2) { if (av.length() > 0) av.append(','); av.append(r2); break; }
                    }
                    // urls[3]=实际选中的档位，urls[4]=本曲可用档位列表（逗号分隔）
                    return new String[]{pick.baseUrl, pick.backupUrl, pick.kind, String.valueOf(pick.rank), av.toString()};
                }
            }
            JSONArray durl = d.optJSONArray("durl");
            if (durl != null && durl.length() > 0) return new String[]{durl.getJSONObject(0).getString("url"), null, "aac", "-1", ""};
            throw new Exception("该视频没有可播放的音频流");
        }, cb);
    }

    public void favFolders(Cb<List<FavFolder>> cb) {
        run(() -> {
            prepare();
            long mid = 0;
            try { mid = Long.parseLong(sp.getString("mid", "0")); } catch (Exception ignored) {}
            if (mid == 0) throw new Exception("还没登录");
            JSONObject j = getJson("https://api.bilibili.com/x/v3/fav/folder/created/list-all?up_mid=" + mid);
            if (j.getInt("code") != 0) throw new Exception("收藏夹读取失败：" + j.optString("message"));
            List<FavFolder> out = new ArrayList<>();
            JSONObject d = j.optJSONObject("data");
            JSONArray arr = d == null ? null : d.optJSONArray("list");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.getJSONObject(i);
                    FavFolder f = new FavFolder();
                    f.id = o.optLong("id");
                    f.title = o.optString("title");
                    f.count = o.optInt("media_count");
                    out.add(f);
                }
            }
            return out;
        }, cb);
    }

    public void favTracks(long mediaId, Cb<List<Track>> cb) {
        favTracks(mediaId, () -> true, null, cb);
    }

    void favTracks(long mediaId, java.util.function.BooleanSupplier active,
                   java.util.function.Consumer<List<Track>> progress, Cb<List<Track>> cb) {
        run(() -> {
            prepare();
            List<Track> out = new ArrayList<>();
            int pn = 1;
            java.util.HashSet<String> seen = new java.util.HashSet<>();
            while (active.getAsBoolean()) {
                JSONObject j = getJson("https://api.bilibili.com/x/v3/fav/resource/list?media_id=" + mediaId + "&pn=" + pn + "&ps=20&platform=web");
                if (j.getInt("code") != 0) throw new Exception("收藏内容读取失败（" + j.getInt("code") + "）：" + j.optString("message"));
                JSONObject d = j.getJSONObject("data");
                JSONArray arr = d.optJSONArray("medias");
                if (arr == null || arr.length() == 0) break;
                if (!seen.add(arr.getJSONObject(0).optString("id") + ":" + arr.getJSONObject(0).optString("bvid"))) break;
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.getJSONObject(i);
                    String bvid = o.optString("bvid");
                    String title = o.optString("title");
                    if (bvid.isEmpty() || "已失效视频".equals(title)) continue;
                    Track t = new Track();
                    t.bvid = bvid;
                    t.title = title;
                    t.cover = o.optString("cover");
                    JSONObject up = o.optJSONObject("upper");
                    t.author = up != null ? up.optString("name") : "";
                    t.durationSec = o.optInt("duration");
                    out.add(t);
                }
                if (!d.optBoolean("has_more")) break;
                if (progress != null && (pn == 1 || pn % 5 == 0)) {
                    List<Track> snapshot = new ArrayList<>(out);
                    MAIN.post(() -> { if (active.getAsBoolean()) progress.accept(snapshot); });
                }
                if (pn >= 1000) throw new Exception("已达到两万条保护上限");
                pn++;
            }
            return out;
        }, cb);
    }

    // ---------------- 工具 ----------------
    public static String stripHtml(String s) {
        if (s == null) return "";
        // CWE-400：s 来自网络返回（标题/简介），正常不足 1KB。
        // <[^>]+> 本身是线性正则（实测 50 万字符 2ms），但 replaceAll 会分配
        // 多个等长中间字符串；超长输入会放大内存占用，先截断再处理。
        if (s.length() > 8192) s = s.substring(0, 8192);
        return s.replaceAll("<[^>]+>", "")
                .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&#39;", "'");
    }

    public static int parseDur(String s) {
        if (s == null || s.isEmpty()) return 0;
        try {
            String[] parts = s.split(":");
            int v = 0;
            for (String part : parts) v = v * 60 + Integer.parseInt(part.trim());
            return v;
        } catch (Exception e) {
            return 0;
        }
    }
}
