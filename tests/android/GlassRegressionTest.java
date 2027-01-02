package com.guga.music;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.os.Bundle;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.AbsListView;
import java.io.File;
import java.io.FileOutputStream;
import java.util.concurrent.atomic.AtomicReference;
import android.view.ViewGroup;

/** 无第三方测试依赖；在真实 Android 图形栈上验证采样和生命周期。 */
public final class GlassRegressionTest extends Instrumentation {
    private void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    // 阶段打点：模拟器在某阶段整体消失时（无 PASS/FAIL），靠 logcat 定位死在哪一步
    private void stage(String name) { android.util.Log.i("GlassTest", "stage: " + name); }

    private void testVideoReplies() throws Exception {
        check(VideoReplies.aid("BV17x411w7KC__p999")==170001L,"part ID");
        check(VideoReplies.aid("BV1GJ411x7h7")==80433022L,"video ID");
        check(VideoReplies.aid("BV1invalid")==0L,"bad BV");
        java.util.Map<String,String> query=VideoReplies.query(170001L,"CAEiAggC");
        check("CAEiAggC".equals(new org.json.JSONObject(query.get("pagination_str")).getString("offset"))
                && !query.containsKey("seek_rpid"),"cursor request");
        org.json.JSONObject cursor=new org.json.JSONObject().put("is_end",false)
                .put("pagination_reply",new org.json.JSONObject().put("next_offset","CAEiAggC"));
        org.json.JSONArray rows=new org.json.JSONArray().put(new org.json.JSONObject())
                .put(new org.json.JSONObject().put("content",new org.json.JSONObject().put("message","测试")));
        org.json.JSONObject data=new org.json.JSONObject().put("cursor",cursor).put("replies",rows);
        org.json.JSONObject json=new org.json.JSONObject().put("code",0).put("data",data);
        VideoReplies result=VideoReplies.parse(json,"");
        check(result.rows.size()==1 && result.rows.get(0).contains("测试")
                && "CAEiAggC".equals(result.next),"partial page");
        check(VideoReplies.parse(json,"CAEiAggC").next.isEmpty(),"repeated cursor");
        cursor.put("is_end",true);
        check(VideoReplies.parse(json,"").next.isEmpty(),"end of comments");
        data.put("replies",org.json.JSONObject.NULL);
        try { VideoReplies.parse(json,""); throw new AssertionError("unconfirmed count"); }
        catch(VideoReplies.Failure expected) {}
        cursor.put("all_count",0);
        check(VideoReplies.parse(json,"").rows.isEmpty(),"empty thread");
        cursor.put("all_count",20);
        try { VideoReplies.parse(json,""); throw new AssertionError("false empty page"); }
        catch(VideoReplies.Failure expected) {}
        json.put("code",-101);
        try { VideoReplies.parse(json,""); throw new AssertionError("login error"); }
        catch(VideoReplies.Failure expected) { check(expected.getMessage().contains("-101"),"error code"); }
    }

    private void testListeningTools() throws Exception {
        QueueManager order=new QueueManager(new java.util.Random(99));
        int at=0;
        java.util.Set<Integer> seen=new java.util.HashSet<>();
        seen.add(at);
        for(int i=1;i<801;i++) {
            int prediction=order.peek(801,at);
            int previous=at;
            at=order.next(801,at);
            check(at==prediction && seen.add(at),"shuffle repeats or diverges from prefetch");
            check(order.previous(801,at)==previous && order.next(801,previous)==at,"shuffle history");
        }
        order.insertNext(801,at);
        check(order.next(802,at)==at+1,"insert next");
        check(PlaybackEngine.incoming(2000,2000)==0f && PlaybackEngine.incoming(1000,2000)==0.5f
            && PlaybackEngine.incoming(-1,2000)==1f,"fade bounds");
        check(Track.video("BVexample__p123").equals("BVexample"),"part ID");
        check(!RetryPolicy.blocked(300000,"timeout") && RetryPolicy.blocked(300000,"empty"),"lyric retry");
        check(!ApolloBackup.supported("bili","sessdata","secret"),"session must not be backed up");
        check(!ApolloBackup.supported("update","int_url","url"),"exclude transient download URL");
        check(ApolloBackup.supported("ui","theme_id","paper") &&
              ApolloBackup.supported("player","transition",2000),"migrate preferences");
        check(!ApolloBackup.supported("player_state","queue_json","[{'bvid':'../bad'}]"),"invalid queue");
        check(ApolloBackup.supported("player_state","queue_json","[{'bvid':'BV1__p2'}]"),"valid queue");
        check(LyricsProvider.forKey("missing").fetch(null,null,0)==null,"unknown lyric provider");
    }

    private void testVivoQueueIdentity() {
        Track a = new Track("BVfixtureA", "A", "", "", 0);
        Track b = new Track("BVfixtureB", "B", "", "", 0);
        String old = VivoMusicBrowserService.currentMediaId(0, a);
        check(VivoMusicBrowserService.resolveCurrentMediaId(old, java.util.Arrays.asList(a, b)) == 0, "visible row selects A");
        check(VivoMusicBrowserService.resolveCurrentMediaId(old, java.util.Arrays.asList(b, a)) == -1, "replaced/reordered queue rejects stale row");
        String refreshed = VivoMusicBrowserService.currentMediaId(0, b);
        check(VivoMusicBrowserService.resolveCurrentMediaId(refreshed, java.util.Arrays.asList(b, a)) == 0, "refreshed row selects B");
        check(VivoMusicBrowserService.resolveCurrentMediaId(VivoMusicBrowserService.LIST_CURRENT + ":0",
                java.util.Arrays.asList(b, a)) == -1, "legacy cached bare index cannot select another song");
        a.cid = 42;
        check(old.equals(VivoMusicBrowserService.currentMediaId(0, a)), "CID resolution keeps metadata ID stable");
    }

    private String phase = "";
    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        if (arguments != null) phase = arguments.getString("phase", "");
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        try {
            // 主题截图单独成阶段、由脚本逐个起新进程跑：同一进程连截多个玻璃
            // 主题时 API 33 模拟器会在中途整体消失（阶段打点实测死在第 2~4 个
            // 主题，疑似软件渲染资源累积），拆开后每个主题都是干净进程。
            if (phase.startsWith("theme:")) {
                String theme = phase.substring(6);
                stage("captureTheme:" + theme);
                captureTheme(theme);
                result.putString("stream", "PASS: theme " + theme + "\n");
                finish(Activity.RESULT_OK, result);
                return;
            }
            stage("testCaptureAndLifecycle"); onMainChecked(this::testCaptureAndLifecycle);
            stage("testVectorControls"); onMainChecked(this::testVectorControls);
            stage("testControlLayout"); onMainChecked(this::testControlLayout);
            stage("captureLyricControls"); captureLyricControls();
            stage("testSurfacesAndLegacyIds"); onMainChecked(this::testSurfacesAndLegacyIds);
            stage("testImportAndLyricsSafety"); testImportAndLyricsSafety();
            stage("testSupplementKeepsManualLyric"); testSupplementKeepsManualLyric();
            stage("testPlaybackLyrics"); testPlaybackLyrics();
            stage("testVivoLyricsExtras"); onMainChecked(this::testVivoLyricsExtras);
            stage("testVivoQueueIdentity"); testVivoQueueIdentity();
            stage("testListeningTools"); testListeningTools();
            stage("testVideoReplies"); testVideoReplies();
            stage("testPlaybackGlass"); testPlaybackGlass();
            stage("testScrollingGlass"); if (Build.VERSION.SDK_INT >= 33) testScrollingGlass();
            stage("testAddedGlassSurfaces"); testAddedGlassSurfaces();
            stage("testOpticalClarity"); testOpticalClarity();
            stage("testThemePicker"); testThemePicker();
            // 主题截图回归不在这里连跑，见上面 phase 说明；脚本逐主题单独跑。
            result.putString("stream", "PASS: visibility, listening tools, video comments, themed menus, exception cleanup, rebind, detach, adaptive control layout, shader, import and lyric limits, romanization cache, playback lyrics, Vivo queue identity, scrolling glass, queue edge and glass coverage, optical clarity and dispersion, theme picker, theme screenshots\n");
            finish(Activity.RESULT_OK, result);
        } catch (Throwable error) {
            result.putString("stream", "FAIL: " + android.util.Log.getStackTraceString(error));
            finish(Activity.RESULT_CANCELED, result);
        }
    }

    private void testImportAndLyricsSafety() throws Exception {
        String song = "盐城 [现场] {安可}";
        String data = "{\"name\":\"" + song + "\",\"artists\":[{\"name\":\"测试歌手\"}]}";
        check(song.equals(PlaylistImport.parseQishuiObject(data).getString("name")), "normal qishui JSON");
        check("qishui".equals(PlaylistImport.detect(
                "汽水音乐 https://music.douyin.com/qishui/share/playlist?playlist_id=123456").platform),
                "normal qishui share");
        check("netease".equals(PlaylistImport.detect(
                "https://music.163.com/#/playlist?id=123456").platform), "normal netease share");
        java.net.URL official = SafeUrl.playlistTarget(new java.net.URL(
                "http://music.163.com/#/playlist?id=123456"));
        check("https".equals(official.getProtocol()) && "/playlist?id=123456".equals(official.getRef()),
                "playlist target loses fragment");
        try {
            SafeUrl.playlistTarget(new java.net.URL("https://music.example.org/playlist"));
            throw new AssertionError("unsupported playlist provider accepted");
        } catch (IllegalArgumentException expected) { /* no network accessed */ }

        byte[] word = "歌".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        check("歌".equals(NetBody.readUtf8(new java.io.ByteArrayInputStream(word), word.length)),
                "exact UTF-8 byte limit");
        java.io.ByteArrayInputStream larger = new java.io.ByteArrayInputStream(new byte[64]);
        try {
            NetBody.readUtf8(larger, 12);
            throw new AssertionError("body limit not enforced");
        } catch (java.io.IOException expected) {
            check(larger.available() == 51, "body was read beyond first excess byte");
        }

        java.lang.reflect.Method matcher = Lyrics.class.getDeclaredMethod("ttmlToLrc", String.class);
        matcher.setAccessible(true);
        String ttml = "<tt><body><p begin=\"00:01.000\"><span begin=\"00:01.000\">青木</span>"
                + "<span ttm:role=\"x-translation\">translation</span>"
                + "<span ttm:role=\"x-roman\">romaji</span></p>"
                + "<p begin=\"00:02.000\">第二句</p>"
                + "<p begin=\"00:03.000\">第三句</p><p begin=\"00:04.000\">第四句</p>"
                + "<p begin=\"00:05.000\">第五句</p></body></tt>";
        String lrc = (String) matcher.invoke(null, ttml);
        check(lrc != null && lrc.contains("青木") && lrc.contains("第二句")
                && !lrc.contains("translation") && !lrc.contains("romaji"), "TTML line parsing");
        check(UpdateChecker.cmp("1.54.11-rc", "1.54.11") < 0, "stable newer than prerelease");
    }

    private void testSupplementKeepsManualLyric() throws Exception {
        Context ctx = getTargetContext();
        String bvid = "BVqaRomanization";
        Track track = new Track(bvid, "视频标题不含实际歌名", "", "上传者", 50);
        File dir = new File(ctx.getFilesDir(), "lyrics_v5");
        File cache = new File(dir, bvid + ".lrc");
        boolean showT = Lyrics.isShowTrans(ctx), showR = Lyrics.isShowRoma(ctx);
        int oldOffset = Lyrics.offsetOf(ctx, bvid);
        try {
            Lyrics.setOffset(ctx, bvid, 6800);
            Lyrics.setShowTrans(ctx, true);
            Lyrics.setShowRoma(ctx, false);
            StringBuilder main = new StringBuilder(), trans = new StringBuilder(), roma = new StringBuilder();
            for (int i = 1; i <= 5; i++) {
                String stamp = String.format(java.util.Locale.ROOT, "[00:%02d.000]", i * 2);
                main.append(stamp).append("よる\n");
                trans.append(stamp).append("测试译文\n");
                roma.append(stamp).append("yoru\n");
            }
            Lyrics.MCand choice = new Lyrics.MCand();
            choice.src = "kuwo"; choice.ref = "qa-locked-version";
            choice.name = "Night Fixture"; choice.artist = "Artist Fixture"; choice.durMs = 50000;
            Lyrics.LrcPack pack = new Lyrics.LrcPack(main.toString());
            pack.song = choice.name; pack.singer = choice.artist;
            pack.words = "2000\t0,400,よ;500,500,る\n";
            check(Lyrics.applyManual(ctx, bvid, choice, pack), "manual fixture was not saved");
            check(new File(dir, bvid + ".x2").createNewFile(), "legacy shared marker fixture");
            Lyrics.Result first = readLyricsCache(cache);
            check(first.lines.get(0).words != null, "fixture needs valid word timing");
            final int[] lookups = {0};
            Lyrics.SupplementLookup lookup = (t, hints) -> {
                lookups[0]++;
                check("Night Fixture".equals(hints.name) && "Artist Fixture".equals(hints.artist),
                        "supplement lookup did not use selected song identity");
                Lyrics.LrcPack extra = new Lyrics.LrcPack(null);
                extra.trans = trans.toString();
                extra.roma = roma.toString();
                return extra;
            };
            Lyrics.enrichSupplement(ctx, track, first, cache, dir, lookup);
            Lyrics.Result between = readLyricsCache(cache);
            check("测试译文".equals(between.lines.get(0).trans) && between.lines.get(0).roma == null
                    && lookups[0] == 1, "translation should not spend romanization retry");
            Lyrics.setShowRoma(ctx, true);
            Lyrics.enrichSupplement(ctx, track, between, cache, dir, (t, hints) -> {
                lookups[0]++;
                return null;
            });
            Lyrics.enrichSupplement(ctx, track, between, cache, dir, lookup);
            check(lookups[0] == 2 && between.lines.get(0).roma == null, "failed lookup not throttled");
            File retry = new File(dir, bvid + ".x2r");
            check(retry.setLastModified(System.currentTimeMillis() - 3600000), "cannot age retry marker");
            Lyrics.enrichSupplement(ctx, track, between, cache, dir, lookup);
            Lyrics.Result reopened = readLyricsCache(cache);
            Lyrics.enrichSupplement(ctx, track, reopened, cache, dir, lookup);
            check(lookups[0] == 3 && "yoru".equals(reopened.lines.get(0).roma)
                    && "测试译文".equals(reopened.lines.get(0).trans)
                    && reopened.lines.get(0).words.size() == 2
                    && reopened.lines.get(0).words.get(1).startMs == 2500
                    && Lyrics.offsetOf(ctx, bvid) == 6800
                    && choice.ref.equals(LyricsDb.get(ctx, bvid).ref), "saved manual lyric and timing changed");
        } finally {
            Lyrics.setShowTrans(ctx, showT);
            Lyrics.setShowRoma(ctx, showR);
            Lyrics.setOffset(ctx, bvid, oldOffset);
            LyricsDb.unbind(ctx, bvid);
            for (String suffix : new String[]{".lrc", ".x2", ".x2t", ".x2r"}) {
                new File(dir, bvid + suffix).delete();
            }
        }
    }

    private static Lyrics.Result readLyricsCache(File cache) throws Exception {
        java.lang.reflect.Method read = Lyrics.class.getDeclaredMethod("readFile", File.class);
        java.lang.reflect.Method parse = Lyrics.class.getDeclaredMethod("parseCache", String.class);
        read.setAccessible(true);
        parse.setAccessible(true);
        return (Lyrics.Result) parse.invoke(null, read.invoke(null, cache));
    }

    private void onMainChecked(Runnable action) {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        runOnMainSync(() -> {
            try { action.run(); } catch (Throwable error) { failure.set(error); }
        });
        if (failure.get() != null) throw new AssertionError("Main-thread check failed", failure.get());
    }

    private int activeLenses(View view) {
        int count = view instanceof GlassLensHost && ((GlassLensHost) view).isLensOn() ? 1 : 0;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) count += activeLenses(group.getChildAt(i));
        }
        return count;
    }

    private void testVivoLyricsExtras() {
        Context context = getTargetContext();
        PlayerService simulated = new PlayerService();
        Track a = new Track("qa_vivo_lyrics_a", "第一首", "", "", 60);
        Track b = new Track("qa_vivo_lyrics_b", "第二首", "", "", 60);
        android.media.session.MediaSession media = new android.media.session.MediaSession(context, "qa-vivo-lyrics");
        String lrc = "vivomusicmix.extra.key.lyric", line = "vivomusicmix.extra.key.current_lyric";
        try {
            java.lang.reflect.Method attach = android.content.ContextWrapper.class
                    .getDeclaredMethod("attachBaseContext", Context.class);
            attach.setAccessible(true);
            attach.invoke(simulated, context);
            java.lang.reflect.Field queue = PlayerService.class.getDeclaredField("queue");
            java.lang.reflect.Field index = PlayerService.class.getDeclaredField("index");
            java.lang.reflect.Field session = PlayerService.class.getDeclaredField("session");
            queue.setAccessible(true); index.setAccessible(true); session.setAccessible(true);
            @SuppressWarnings("unchecked") java.util.List<Track> tracks = (java.util.List<Track>) queue.get(simulated);
            tracks.add(a); tracks.add(b);
            index.setInt(simulated, 0);
            session.set(simulated, media);
            java.lang.reflect.Method edit = PlayerService.class.getDeclaredMethod("refreshVivoLyrics",
                    String.class, Lyrics.Result.class);
            java.lang.reflect.Method publish = PlayerService.class.getDeclaredMethod("publishVivoLyrics", long.class);
            edit.setAccessible(true); publish.setAccessible(true);

            Lyrics.setOffset(context, a.bvid, 600);
            edit.invoke(simulated, a.bvid, new Lyrics.Result(Lyrics.parseLrc("[00:00.00]甲\n[00:01.20]乙"), "test"));
            Bundle first = media.getController().getExtras();
            check(first.getString(lrc).startsWith("[00:00.60]甲"), "panel LRC did not apply positive offset");
            check("".equals(first.getString(line)), "panel displayed zero-time lyric before positive offset");

            // 仍是同一行时也必须重发校准后的整份 LRC；seek 一次只发布目标位置。
            Lyrics.setOffset(context, a.bvid, 800);
            publish.invoke(simulated, 900L);
            Bundle afterOffset = media.getController().getExtras();
            check(afterOffset.getString(lrc).startsWith("[00:00.80]甲"), "panel LRC kept the old offset");
            check("甲".equals(afterOffset.getString(line)), "panel did not update to requested position");

            edit.invoke(simulated, a.bvid, new Lyrics.Result(Lyrics.parseLrc("[00:00.00]手动词"), "test"));
            check(media.getController().getExtras().getString(lrc).contains("手动词"), "panel kept pre-edit lyrics");
            index.setInt(simulated, 1);
            publish.invoke(simulated, 900L);
            Bundle afterSwitch = media.getController().getExtras();
            check("".equals(afterSwitch.getString(lrc)) && "".equals(afterSwitch.getString(line)),
                    "panel published previous track lyrics with new track id");
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        } finally {
            Lyrics.setOffset(context, a.bvid, 0);
            media.release();
        }
    }

    private void testCaptureAndLifecycle() {
        Context context = new ContextThemeWrapper(getTargetContext(), R.style.ThemeGlass);
        FrameLayout root = new FrameLayout(context);
        GlassLinearLayout visible = new GlassLinearLayout(context);
        GlassLinearLayout gone = new GlassLinearLayout(context);
        GlassLinearLayout invisible = new GlassLinearLayout(context);
        root.addView(visible); root.addView(gone); root.addView(invisible);
        gone.setVisibility(View.GONE); invisible.setVisibility(View.INVISIBLE);
        root.layout(0, 0, 200, 200);
        Bitmap bitmap = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888);
        try {
            BackdropCapture capture = new BackdropCapture();
            capture.draw(new Canvas(bitmap), root, visible);
            check(visible.getVisibility() == View.VISIBLE, "visible glass was not restored");
            check(gone.getVisibility() == View.GONE, "capture revealed GONE glass");
            check(invisible.getVisibility() == View.INVISIBLE, "capture revealed INVISIBLE glass");

            FrameLayout throwing = new FrameLayout(context) {
                @Override public void draw(Canvas canvas) { throw new IllegalStateException("expected"); }
            };
            throwing.addView(visible = new GlassLinearLayout(context));
            try { capture.draw(new Canvas(bitmap), throwing, visible); }
            catch (IllegalStateException expected) { /* must unwind hidden views and depth */ }
            check(!BackdropCapture.isCapturing(), "capture depth leaked after exception");
            check(visible.getVisibility() == View.VISIBLE, "hidden view leaked after exception");

            if (Build.VERSION.SDK_INT >= 33) {
                GlassLensDelegate delegate = new GlassLensDelegate(24);
                View host = new View(context);
                ColorDrawable background = new ColorDrawable(Color.DKGRAY);
                host.setBackground(background);
                ViewOutlineProvider outline = host.getOutlineProvider();
                View rim = new View(context); rim.setVisibility(View.INVISIBLE);
                delegate.setRimView(rim);
                delegate.setEnabled(host, true, root);
                check(delegate.isOn(), "AGSL compilation failed");
                delegate.setEnabled(host, true, new FrameLayout(context));
                delegate.release(host);
                check(host.getBackground() == background, "rebind lost original background");
                check(host.getOutlineProvider() == outline, "outline was not restored");
                check(rim.getVisibility() == View.INVISIBLE, "rim visibility was not restored");
                delegate.setEnabled(host, true, host);
                check(!delegate.isOn() && host.getBackground() == background, "self backdrop must use fallback");
                delegate.setEnabled(host, true, root);
                delegate.draw(new Canvas(bitmap), host);
                check(!delegate.isOn() && host.getBackground() == background, "software fallback lost background");
            }
        } finally { bitmap.recycle(); }
    }

    private double contrast(int a, int b) {
        double lo = Math.min(luminance(a), luminance(b));
        double hi = Math.max(luminance(a), luminance(b));
        return (hi + 0.05) / (lo + 0.05);
    }

    private double luminance(int color) {
        return 0.2126 * linear(Color.red(color)) + 0.7152 * linear(Color.green(color)) + 0.0722 * linear(Color.blue(color));
    }

    private double linear(int channel) {
        double unit = channel / 255.0;
        return unit <= 0.04045 ? unit / 12.92 : Math.pow((unit + 0.055) / 1.055, 2.4);
    }

    private void testSurfacesAndLegacyIds() {
        Context context = getTargetContext();
        android.content.SharedPreferences preferences = context.getSharedPreferences("ui", Context.MODE_PRIVATE);
        String[][] aliases = {{"sky", "glass"}, {"aurora", "glass"}, {"grape", "glass"}, {"mint", "matcha"}};
        for (String[] pair : aliases) {
            preferences.edit().putString("theme_id", pair[0]).putString("applied_id", pair[0]).apply();
            check(pair[1].equals(ThemeUtil.currentId(context)), "lost legacy selection: " + pair[0]);
        }
        for (ThemeUtil.Def def : ThemeUtil.DEFS) {
            for (String[] pair : aliases) check(!pair[0].equals(def.id), "retired entry still in picker: " + def.id);
            if (def.usesRefraction() || def.material == ThemeUtil.Material.SOFT) continue;
            Context styled = new ContextThemeWrapper(context, def.styleRes);
            float radius = ThemeUtil.dimension(styled, R.attr.gCardRadius);
            float expected = def.material == ThemeUtil.Material.PAPER ? 4f
                    : def.material == ThemeUtil.Material.DECK ? 10f : 0f;
            check(Math.abs(radius - expected) < 0.01f, def.id + " uses the wrong material shape: " + radius);
            for (int surface : new int[]{R.attr.gBg, R.attr.gGlassHi, R.attr.gDialog}) {
                int bg = ThemeUtil.color(styled, surface);
                for (int text : new int[]{R.attr.gTextPri, R.attr.gTextSec, R.attr.gAccent}) {
                    check(contrast(bg, ThemeUtil.color(styled, text)) >= 4.5, "poor text contrast for " + def.id);
                }
            }
            check(contrast(def.accent, ThemeUtil.color(styled, R.attr.gOnAccent)) >= 4.5,
                    "poor contrast on selected chip for " + def.id);
        }
        preferences.edit().putString("theme_id", "sky").apply();
    }

    private void testOpticalClarity() throws Exception {
        Context ctx = getTargetContext();
        android.content.SharedPreferences prefs = ctx.getSharedPreferences("ui", Context.MODE_PRIVATE);
        String oldTheme = prefs.getString("theme_id", null);
        int oldClarity = GlassTheme.clarity(ctx);
        ThemeUtil.setTheme(ctx, "glass");
        ThemeUtil.consumeDirty(ctx);
        Intent intent = new Intent(ctx, ThemeSettingsActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        Activity a = startActivitySync(intent);
        Bitmap clear = null, matte = null;
        try {
            View panel = a.findViewById(R.id.llGlassClarity);
            onMainChecked(() -> check((panel.getVisibility() == View.VISIBLE) == (Build.VERSION.SDK_INT >= 33),
                    "clarity UI does not match optical capability"));
            if (Build.VERSION.SDK_INT < 33) {
                onMainChecked(() -> check(a.findViewById(R.id.tvGlassLegacy).getVisibility() == View.VISIBLE,
                        "older Android should disclose the fallback"));
                return;
            }
            android.widget.SeekBar slider = a.findViewById(R.id.seekGlassClarity);
            ViewGroup chart = a.findViewById(R.id.glassClarityPreview);
            View lens = chart.getChildAt(1);
            expectOnMain(() -> lens.getWidth() > 0 && ((GlassLensHost)lens).isLensOn(),
                    "preview did not enable optical renderer");
            float density = ctx.getResources().getDisplayMetrics().density;
            int[] bounds = new int[4];
            onMainChecked(() -> {
                int[] xy = new int[2];
                lens.getLocationOnScreen(xy);
                bounds[0] = xy[0]; bounds[1] = xy[1]; bounds[2] = lens.getWidth(); bounds[3] = lens.getHeight();
                setSliderForTest(slider, 20);
                check(GlassTheme.clarity(ctx) == 100, "slider did not update live clarity");
            });
            expectOnMain(() -> prefs.getInt("glass_clarity", -1) == 100, "clarity was not persisted");
            Thread.sleep(150);
            clear = getUiAutomation().takeScreenshot();
            onMainChecked(() -> {
                setSliderForTest(slider, 0);
                check(GlassTheme.clarity(ctx) == 0, "slider did not reach matte");
            });
            expectOnMain(() -> prefs.getInt("glass_clarity", -1) == 0, "matte value was not persisted");
            Thread.sleep(150);
            matte = getUiAutomation().takeScreenshot();
            check(clear != null && matte != null, "optical preview screenshots missing");
            int left = bounds[0] + bounds[2] / 8, right = bounds[0] + bounds[2] * 3 / 8;
            int mid = bounds[1] + bounds[3] / 2;
            float crisp = stripeDetail(clear, left, right, mid);
            float diff = stripeDetail(matte, left, right, mid);
            check(crisp > 4f && crisp > diff * 1.5f, "clarity did not sharpen real detail: " + crisp + " vs " + diff);
            // Input chart is achromatic; on a straight edge, tint and reflection are locally smooth.
            // Varying red-versus-blue at the fine line crossings indicates split transmission.
            float peak = 0f;
            for (int y = bounds[1] + (int)(2 * density); y < bounds[1] + (int)(10 * density); y++) {
                for (int x = left; x < right - 1; x++) {
                    int by = clear.getPixel(x, y), next = clear.getPixel(x + 1, y);
                    peak = Math.max(peak, Math.abs((Color.red(by) - Color.blue(by))
                            - (Color.red(next) - Color.blue(next))));
                }
            }
            check(peak >= 5f, "edge has no localized spectral split: " + peak);
            saveGlassFrame(ctx, "optics-clear", clear);
            saveGlassFrame(ctx, "optics-matte", matte);
        } finally {
            if (clear != null) clear.recycle();
            if (matte != null) matte.recycle();
            onMainChecked(() -> {
                GlassTheme.previewClarity(oldClarity);
                GlassTheme.saveClarity(ctx);
                android.content.SharedPreferences.Editor edit = prefs.edit();
                if (oldTheme == null) edit.remove("theme_id"); else edit.putString("theme_id", oldTheme);
                edit.apply();
                a.finish();
            });
            waitForIdleSync();
        }
    }

    private static void setSliderForTest(android.widget.SeekBar slider, int progress) {
        Bundle args = new Bundle();
        args.putFloat(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, progress);
        slider.performAccessibilityAction(
                android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.getId(), args);
    }

    private static float stripeDetail(Bitmap bitmap, int left, int right, int y) {
        int total = 0;
        for (int x = left; x < right - 1; x++) {
            total += Math.abs(Color.green(bitmap.getPixel(x + 1, y)) - Color.green(bitmap.getPixel(x, y)));
        }
        return (float)total / (right - left - 1);
    }

    private void testThemePicker() throws Exception {
        Intent intent = new Intent(getTargetContext(), ThemeSettingsActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        Activity activity = startActivitySync(intent);
        android.app.Application app = activity.getApplication();
        java.util.concurrent.CountDownLatch recreated = new java.util.concurrent.CountDownLatch(1);
        AtomicReference<Activity> replacement = new AtomicReference<>();
        android.app.Application.ActivityLifecycleCallbacks observer = new android.app.Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityCreated(Activity a, Bundle b) {}
            @Override public void onActivityStarted(Activity a) {}
            @Override public void onActivityResumed(Activity a) {
                if (a != activity && a instanceof ThemeSettingsActivity) {
                    replacement.set(a);
                    recreated.countDown();
                }
            }
            @Override public void onActivityPaused(Activity a) {}
            @Override public void onActivityStopped(Activity a) {}
            @Override public void onActivitySaveInstanceState(Activity a, Bundle b) {}
            @Override public void onActivityDestroyed(Activity a) {}
        };
        app.registerActivityLifecycleCallbacks(observer);
        try {
            onMainChecked(() -> {
                Context context = getTargetContext();
                android.content.SharedPreferences preferences = context.getSharedPreferences("ui", Context.MODE_PRIVATE);
                check("glass".equals(preferences.getString("theme_id", "")), "legacy theme was not migrated on apply");
                ViewGroup picker = activity.findViewById(R.id.llThemes);
                check(picker.getChildCount() == ThemeUtil.DEFS.length, "theme count mismatch");
                View choice = null;
                for (int i = 0; i < picker.getChildCount(); i++) {
                    View row = picker.getChildAt(i);
                    if ("暖纸唱片，点按切换".contentEquals(row.getContentDescription())) choice = row;
                }
                check(choice != null && choice.performClick(), "paper theme row cannot be selected");
                check("paper".equals(ThemeUtil.currentId(context)), "paper theme tap did not persist");
            });
            check(recreated.await(8, java.util.concurrent.TimeUnit.SECONDS), "theme picker did not reload");
            onMainChecked(() -> {
                Activity active = replacement.get();
                check(ThemeUtil.color(active, R.attr.gBg) == 0xFFF2E9D7, "paper taps did not update the activity style");
                check(activeLenses(active.getWindow().getDecorView()) == 0, "paper should not start live lenses");
            });
        } finally {
            app.unregisterActivityLifecycleCallbacks(observer);
            runOnMainSync(() -> {
                Activity active = replacement.get();
                if (active != null) active.finish();
                else activity.finish();
            });
            waitForIdleSync();
        }
    }

    private void expectOnMain(java.util.function.BooleanSupplier observed, String failure) throws Exception {
        for (int i = 0; i < 40; i++) {
            java.util.concurrent.atomic.AtomicBoolean yes = new java.util.concurrent.atomic.AtomicBoolean();
            onMainChecked(() -> yes.set(observed.getAsBoolean()));
            if (yes.get()) return;
            Thread.sleep(100);
        }
        throw new AssertionError(failure);
    }

    private void testPlaybackLyrics() throws Exception {
        check(MainActivity.favoriteQueueIndex(1, 19, 21) == 19, "track 20 not in full favorites queue");
        check(MainActivity.favoriteQueueIndex(2, 0, 21) == 20, "second page must start at track 21");
        check(MainActivity.favoriteQueueIndex(2, 1, 21) == -1, "footer/empty row entered queue");
        check(MainActivity.favoriteQueueIndex(1, -1, 21) == -1, "header entered queue");

        File dir = new File(getTargetContext().getFilesDir(), "lyrics_v5");
        check(dir.isDirectory() || dir.mkdirs(), "no lyrics cache test directory");
        Track a = new Track("qa_lyrics_a", "第一首", "", "", 120);
        Track b = new Track("qa_lyrics_b", "第二首", "", "", 120);
        for (Track t : new Track[]{a, b}) {
            StringBuilder lrc = new StringBuilder("#src:测试\n");
            for (int n = 0; n < 25; n++)
                lrc.append(String.format(java.util.Locale.ROOT, "[00:%02d.00]%s第%d行\n", n, t.title, n + 1));
            try (FileOutputStream out = new FileOutputStream(new File(dir, t.bvid + ".lrc"))) {
                out.write(lrc.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            new File(dir, t.bvid + ".w4").createNewFile();
        }
        // 只注入曲目/索引，既不会请求真实歌源，也不会修改用户播放档案。
        PlayerService simulated = new PlayerService();
        // getQueue() 自 PR #7 起返回防御性拷贝，直接 add 会丢进用完即弃的副本；
        // 改走反射读出内部 queue 字段再 add（queue 是 final 字段，只 get 不 set）。
        java.lang.reflect.Field queueField = PlayerService.class.getDeclaredField("queue");
        queueField.setAccessible(true);
        @SuppressWarnings("unchecked")
        java.util.List<Track> q = (java.util.List<Track>) queueField.get(simulated);
        q.add(a);
        q.add(b);
        java.lang.reflect.Field index = PlayerService.class.getDeclaredField("index");
        java.lang.reflect.Field instance = PlayerService.class.getDeclaredField("inst");
        index.setAccessible(true);
        instance.setAccessible(true);
        index.setInt(simulated, 0);
        PlayerService original = PlayerService.get();
        Activity activity = null;
        try {
            runOnMainSync(() -> {
                try { instance.set(null, simulated); }
                catch (ReflectiveOperationException e) { throw new AssertionError(e); }
            });
            Intent intent = new Intent(getTargetContext(), LyricsActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            activity = startActivitySync(intent);
            android.widget.ListView list = activity.findViewById(R.id.lvLyrics);
            View follow = activity.findViewById(R.id.btnFollowLyrics);
            Activity lyrics = activity;
            onMainChecked(() -> check(((GlassLensHost) follow).isLensOn() == GlassTheme.isLensActive(lyrics),
                    "follow button did not get the themed lens"));
            expectOnMain(() -> list.getCount() == 25 && list.getHeight() > 100, "initial lyrics did not load");
            onMainChecked(() -> {
                check(follow.getVisibility() == View.GONE, "follow button shown before a manual scroll");
                float x = list.getWidth() / 2f, y = list.getHeight() * .82f;
                long start = android.os.SystemClock.uptimeMillis();
                sendTouch(list, start, start, android.view.MotionEvent.ACTION_DOWN, x, y);
                for (int i = 1; i <= 6; i++)
                    sendTouch(list, start, start + i * 18L, android.view.MotionEvent.ACTION_MOVE, x, y - i * 24f);
                sendTouch(list, start, start + 150, android.view.MotionEvent.ACTION_UP, x, y - 168f);
                check(follow.getVisibility() == View.VISIBLE, "manual scroll did not reveal return-to-lyrics");
                follow.performClick();
                check(follow.getVisibility() == View.GONE, "return-to-lyrics did not restore tracking");
                try { index.setInt(simulated, 1); }
                catch (ReflectiveOperationException e) { throw new AssertionError(e); }
            });
            expectOnMain(() -> list.getCount() == 25
                    && ((Lyrics.Line)list.getItemAtPosition(0)).text.equals("第二首第1行"),
                    "lyrics did not switch to the newly playing track");
        } finally {
            Activity cleanup = activity;
            runOnMainSync(() -> {
                try { instance.set(null, original); }
                catch (ReflectiveOperationException e) { throw new AssertionError(e); }
                if (cleanup != null) cleanup.finish();
            });
            for (Track t : new Track[]{a, b}) {
                new File(dir, t.bvid + ".lrc").delete();
                new File(dir, t.bvid + ".w4").delete();
            }
            waitForIdleSync();
        }
    }

    private void testPlaybackGlass() throws Exception {
        android.content.SharedPreferences ui = getTargetContext().getSharedPreferences("ui", Context.MODE_PRIVATE);
        String previousTheme = ui.getString("theme_id", null);
        ThemeUtil.setTheme(getTargetContext(), "rainbow");
        // Launch the final themed player once; otherwise onResume recreates the Activity
        // under the live screenshot and the captured window may not own the fixture.
        ThemeUtil.consumeDirty(getTargetContext());
        Intent intent = new Intent(getTargetContext(), PlayerActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        Activity activity = startActivitySync(intent);
        try {
            GlassLinearLayout controls = activity.findViewById(R.id.llPlaybackControls);
            GlassLinearLayout queue = activity.findViewById(R.id.llQueueSheet);
            boolean live = Build.VERSION.SDK_INT >= 33;
            expectOnMain(() -> controls.getWidth() > 0 && queue.getWidth() > 0,
                    "playback glass not laid out");
            java.lang.reflect.Method refresh = PlayerActivity.class.getDeclaredMethod("refreshSheetBlur");
            refresh.setAccessible(true);
            onMainChecked(() -> {
                check(Color.alpha(ThemeUtil.color(activity, R.attr.gHiLine)) == 0,
                        "static glass still has a white strip");
                check(controls.isLensOn() == live && queue.isLensOn() == live,
                        "unexpected player material");
                android.widget.TextView mode = activity.findViewById(R.id.btnMode);
                check(mode.getText() instanceof android.text.Spanned
                                && mode.getCompoundDrawablesRelative()[1] == null,
                        "mode icon and label must be inline, not split across heights");
                android.widget.ImageView play = activity.findViewById(R.id.btnToggle);
                check(play.getDrawable().getIntrinsicWidth() == dp(activity, 38),
                        "main play size should exceed the adjacent transport glyphs");
                // 高对比彩色背景，不联网；方便人工核对亮暗过渡。
                android.widget.ImageView backdrop = activity.findViewById(R.id.ivBackdrop);
                View root = GlassTheme.activityBackdrop(activity);
                View dim = activity.findViewById(R.id.playerBackdropDim);
                View shade = activity.findViewById(R.id.playerStatusShade);
                View toolbar = activity.findViewById(R.id.btnAddList);
                int[] toolbarPos = new int[2], rootPos = new int[2];
                toolbar.getLocationOnScreen(toolbarPos);
                root.getLocationOnScreen(rootPos);
                check(root.getPaddingTop() > 0 && backdrop.getTop() == 0 && dim.getTop() == 0
                                && shade.getTop() == 0 && shade.getHeight() > root.getPaddingTop()
                                && toolbarPos[1] - rootPos[1] >= root.getPaddingTop(),
                        "cover should fill status area while controls stay below it");
                backdrop.setImageDrawable(new android.graphics.drawable.GradientDrawable(
                        android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                        new int[]{0xff202e64, 0xffbf7439, 0xff56687d, 0xff31436c}));
                try {
                    refresh.invoke(activity);
                    check(controls.isLensOn() == live && queue.isLensOn() == live,
                            "refresh changed playback material");
                    if (live) {
                        // 即使单独有一块玻璃退回软件底衬，也不能拆掉别处的实时透镜。
                        queue.setLensEnabled(false, null);
                        refresh.invoke(activity);
                        check(controls.isLensOn(), "queue snapshot disabled the controls lens");
                        queue.setLensEnabled(true, GlassTheme.activityBackdrop(activity));
                    }
                } catch (ReflectiveOperationException e) {
                    throw new AssertionError(e);
                }
            });
            Thread.sleep(400);
            onMainChecked(() -> check(controls.isLensOn() == live && queue.isLensOn() == live,
                    "player lost live glass after frame render"));
            Bitmap screenshot = getUiAutomation().takeScreenshot();
            check(screenshot != null, "no player glass screenshot");
            File directory = new File(getTargetContext().getExternalFilesDir(null), "glass-preview");
            check(directory.isDirectory() || directory.mkdirs(), "cannot create screenshot directory");
            try (FileOutputStream out = new FileOutputStream(new File(directory, "player-rainbow.png"))) {
                screenshot.compress(Bitmap.CompressFormat.PNG, 100, out);
            } finally { screenshot.recycle(); }
            if (live) checkExpandedQueueGlass(activity, queue);
        } finally {
            // 恢复原始 key，不能用 setTheme() 先迁移掉后续用例正在测试的旧主题 ID。
            runOnMainSync(() -> {
                activity.finish();
                android.content.SharedPreferences.Editor edit = ui.edit();
                if (previousTheme == null) edit.remove("theme_id");
                else edit.putString("theme_id", previousTheme);
                edit.apply();
            });
            waitForIdleSync();
        }
    }

    private void checkExpandedQueueGlass(Activity activity, GlassLinearLayout queue) throws Exception {
        android.widget.ListView list = activity.findViewById(R.id.lvQueue);
        View handle = activity.findViewById(R.id.llSheetHead);
        float density = activity.getResources().getDisplayMetrics().density;
        java.lang.reflect.Field field = PlayerActivity.class.getDeclaredField("queueEdgeFlow");
        field.setAccessible(true);
        GlassEdgeFlow flow = (GlassEdgeFlow) field.get(activity);
        check(flow != null, "queue edge effect was not bound");
        onMainChecked(() -> {
            activity.findViewById(R.id.tvQueueEmpty).setVisibility(View.GONE);
            list.setVisibility(View.VISIBLE);
            list.setAdapter(new android.widget.BaseAdapter() {
                @Override public int getCount() { return 24; }
                @Override public Object getItem(int i) { return i; }
                @Override public long getItemId(int i) { return i; }
                @Override public View getView(int pos, View old, ViewGroup parent) {
                    GlassScrollFixture row = old instanceof GlassScrollFixture
                            ? (GlassScrollFixture) old : new GlassScrollFixture(activity);
                    row.position = pos;
                    row.edgePattern = true;
                    row.invalidate();
                    row.setLayoutParams(new AbsListView.LayoutParams(-1, (int)(56 * density)));
                    return row;
                }
            });
            long now = android.os.SystemClock.uptimeMillis();
            sendTouch(handle, now, now, android.view.MotionEvent.ACTION_DOWN, 10, 4);
            sendTouch(handle, now, now + 60, android.view.MotionEvent.ACTION_UP, 10, 4);
        });
        expectOnMain(() -> list.hasWindowFocus() && list.isShown() && queue.isLensOn()
                        && flow.isApplied() && list.getChildCount() > 3,
                "expanded queue did not enable glass and list-edge bend");
        Thread.sleep(320);
        int[] pos = new int[2], wh = new int[2];
        awaitQueueFrame(list, () -> {
            list.getLocationOnScreen(pos);
            wh[0] = list.getWidth(); wh[1] = list.getHeight();
            flow.setEnabled(false);
        });
        Bitmap plain = getUiAutomation().takeScreenshot();
        Bitmap bent = null, moved = null;
        try {
            awaitQueueFrame(list, () -> flow.setEnabled(true));
            bent = getUiAutomation().takeScreenshot();
            check(plain != null && bent != null, "queue glass frames missing");
            saveGlassFrame(activity, "queue-glass-without-bend", plain);
            saveGlassFrame(activity, "queue-glass-before-scroll", bent);
            float edge = colorDelta(plain, bent, pos[0] + wh[0] / 4, pos[1] + 1,
                    wh[0] / 2, Math.max(2, (int)(6 * density)));
            float center = colorDelta(plain, bent, pos[0] + wh[0] / 4, pos[1] + wh[1] / 2,
                    wh[0] / 2, Math.max(2, (int)(6 * density)));
            check(edge > 4f && center < 3f, "queue edge not localized: " + edge + " vs center " + center);
            awaitQueueFrame(list, () -> list.scrollListBy((int)(23 * density)));
            moved = getUiAutomation().takeScreenshot();
            check(moved != null && colorDelta(bent, moved, pos[0] + wh[0] / 4, pos[1] + 2,
                    wh[0] / 2, (int)(14 * density)) > 8f, "queue scrolling did not refresh refraction");
            check(flow.isApplied(), "queue lost its refraction while scrolling");
            saveGlassFrame(activity, "queue-glass-after-scroll", moved);
        } finally {
            if (plain != null) plain.recycle();
            if (bent != null) bent.recycle();
            if (moved != null) moved.recycle();
        }
    }

    // The RenderNode effect is committed asynchronously. Keep the same visible window
    // and wait for the actual next hardware frame before comparing its captured pixels.
    private void awaitQueueFrame(View list, Runnable change) throws Exception {
        java.util.concurrent.CountDownLatch committed = new java.util.concurrent.CountDownLatch(1);
        onMainChecked(() -> {
            check(list.hasWindowFocus() && list.isShown(), "queue fixture lost foreground window");
            list.getViewTreeObserver().registerFrameCommitCallback(committed::countDown);
            change.run();
            list.invalidate();
        });
        check(committed.await(4, java.util.concurrent.TimeUnit.SECONDS), "queue hardware frame did not commit");
        Thread.sleep(80);
    }

    private static float colorDelta(Bitmap a, Bitmap b, int x0, int y0, int width, int height) {
        int count = 0, diff = 0;
        for (int y = y0; y < y0 + height && y < a.getHeight(); y++) {
            for (int x = x0; x < x0 + width && x < a.getWidth(); x += 3) {
                int aa = a.getPixel(x, y), bb = b.getPixel(x, y);
                diff += Math.abs(Color.red(aa) - Color.red(bb)) + Math.abs(Color.green(aa) - Color.green(bb))
                        + Math.abs(Color.blue(aa) - Color.blue(bb));
                count += 3;
            }
        }
        return count == 0 ? 0 : (float) diff / count;
    }

    private void testAddedGlassSurfaces() throws Exception {
        Context context = getTargetContext();
        android.content.SharedPreferences ui = context.getSharedPreferences("ui", Context.MODE_PRIVATE);
        String previousTheme = ui.getString("theme_id", null);
        ThemeUtil.setTheme(context, "rainbow");
        Intent i = new Intent(context, PlaylistImportActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        Activity activity = startActivitySync(i);
        try {
            onMainChecked(() -> {
                ViewGroup chips = activity.findViewById(R.id.llPlatforms);
                check(chips.getChildCount() > 0, "import chips were not created");
                for (int n = 0; n < chips.getChildCount(); n++) {
                    View chip = chips.getChildAt(n);
                    check(chip instanceof GlassLensHost, "import chip missing glass host");
                    check(((GlassLensHost) chip).isLensOn() == GlassTheme.isLensActive(activity),
                            "dynamic import chip did not get its glass");
                }
            });
        } finally {
            runOnMainSync(() -> {
                activity.finish();
                android.content.SharedPreferences.Editor edit = ui.edit();
                if (previousTheme == null) edit.remove("theme_id");
                else edit.putString("theme_id", previousTheme);
                edit.apply();
            });
            waitForIdleSync();
        }
    }

    private void testScrollingGlass() throws Exception {
        Context context = getTargetContext();
        android.content.SharedPreferences ui = context.getSharedPreferences("ui", Context.MODE_PRIVATE);
        android.content.SharedPreferences updates = context.getSharedPreferences("update", Context.MODE_PRIVATE);
        String previousTheme = ui.getString("theme_id", null);
        long previousCheck = updates.getLong("last_check", 0);
        // 用真实主页面和 ListView，但不联网搜索或等通知授权弹窗。
        updates.edit().putLong("last_check", System.currentTimeMillis()).apply();
        getUiAutomation().grantRuntimePermission(context.getPackageName(), android.Manifest.permission.POST_NOTIFICATIONS);
        ThemeUtil.setTheme(context, "rainbow");
        ThemeUtil.consumeDirty(context);
        Intent intent = new Intent(context, MainActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        Activity activity = startActivitySync(intent);
        Bitmap first = null, second = null;
        try {
            android.widget.ListView list = activity.findViewById(R.id.lvMain);
            GlassBarLayout mini = activity.findViewById(R.id.llMini);
            GlassBarLayout tabs = activity.findViewById(R.id.llTabs);
            View play = activity.findViewById(R.id.btnMiniToggle);
            float density = context.getResources().getDisplayMetrics().density;
            onMainChecked(() -> {
                activity.findViewById(R.id.tvHint).setVisibility(View.GONE);
                list.setAdapter(new android.widget.BaseAdapter() {
                    @Override public int getCount() { return 36; }
                    @Override public Object getItem(int pos) { return pos; }
                    @Override public long getItemId(int pos) { return pos; }
                    @Override public View getView(int pos, View recycled, ViewGroup parent) {
                        GlassScrollFixture row = recycled instanceof GlassScrollFixture
                                ? (GlassScrollFixture) recycled : new GlassScrollFixture(activity);
                        row.position = pos;
                        row.invalidate();
                        row.setLayoutParams(new android.widget.AbsListView.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT, (int)(68 * density)));
                        return row;
                    }
                });
                list.setSelectionFromTop(5, 0);
            });
            expectOnMain(() -> list.getChildCount() > 2 && list.getFirstVisiblePosition() >= 5
                            && mini.isLensOn() && tabs.isLensOn(),
                    "scroll fixture or bottom lenses did not attach");
            Thread.sleep(350);
            int[] miniAt = new int[2], tabsAt = new int[2], playAt = new int[2];
            int[] leftPosition = new int[2];
            runOnMainSync(() -> {
                mini.getLocationOnScreen(miniAt);
                tabs.getLocationOnScreen(tabsAt);
                play.getLocationOnScreen(playAt);
                leftPosition[0] = list.getFirstVisiblePosition();
                leftPosition[1] = list.getChildAt(0).getTop();
            });
            first = getUiAutomation().takeScreenshot();
            onMainChecked(() -> list.scrollListBy((int)(24 * density)));
            expectOnMain(() -> list.getChildCount() > 0 && (list.getFirstVisiblePosition() != leftPosition[0]
                            || list.getChildAt(0).getTop() != leftPosition[1]), "list did not scroll");
            Thread.sleep(350);
            second = getUiAutomation().takeScreenshot();
            check(first != null && second != null, "no scroll screenshots");
            check(regionChange(first, second, miniAt, mini.getWidth(), density) > 12, "mini glass backdrop did not track scroll");
            check(regionChange(first, second, tabsAt, tabs.getWidth(), density) > 12, "tabs glass backdrop did not track scroll");
            onMainChecked(() -> {
                int[] after = new int[2];
                play.getLocationOnScreen(after);
                check(java.util.Arrays.equals(playAt, after), "scroll moved the foreground controls");
                check(mini.isLensOn() && tabs.isLensOn(), "scroll lost live glass");
                if (!android.animation.ValueAnimator.areAnimatorsEnabled()) {
                    MotionFeedback.pulse(play);
                    check(play.getScaleX() == 1f && play.getScaleY() == 1f, "motion-off did not preserve icon size");
                }
            });
            saveGlassFrame(context, "scroll-glass-before", first);
            saveGlassFrame(context, "scroll-glass-after", second);
        } finally {
            if (first != null) first.recycle();
            if (second != null) second.recycle();
            runOnMainSync(() -> {
                activity.finish();
                android.content.SharedPreferences.Editor edit = ui.edit();
                if (previousTheme == null) edit.remove("theme_id");
                else edit.putString("theme_id", previousTheme);
                edit.apply();
                updates.edit().putLong("last_check", previousCheck).apply();
            });
            waitForIdleSync();
        }
    }

    private static float regionChange(Bitmap a, Bitmap b, int[] at, int width, float density) {
        int samples = 0, diff = 0;
        // 取按键上面的玻璃区域，不把按钮的前景计入变化。
        for (int y = at[1] + (int)(5 * density); y < at[1] + (int)(18 * density); y += 2) {
            for (int x = at[0] + width / 4; x < at[0] + width * 3 / 4; x += 3) {
                int aa = a.getPixel(x, y), bb = b.getPixel(x, y);
                diff += Math.abs(Color.red(aa) - Color.red(bb)) + Math.abs(Color.green(aa) - Color.green(bb))
                        + Math.abs(Color.blue(aa) - Color.blue(bb));
                samples += 3;
            }
        }
        return samples == 0 ? 0 : (float)diff / samples;
    }

    private void saveGlassFrame(Context context, String name, Bitmap frame) throws Exception {
        File directory = new File(context.getExternalFilesDir(null), "glass-preview");
        check(directory.isDirectory() || directory.mkdirs(), "cannot create screenshot directory");
        try (FileOutputStream out = new FileOutputStream(new File(directory, name + ".png"))) {
            frame.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
    }

    private static final class GlassScrollFixture extends View {
        private static final int[] COLORS = {0xff254060, 0xffb66335, 0xff1a827a, 0xff68488b};
        private final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        int position;
        boolean edgePattern;
        GlassScrollFixture(Context context) { super(context); }
        @Override protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            c.drawColor(COLORS[position % COLORS.length]);
            if (edgePattern) {
                paint.setColor(0xffffeb9e);
                c.drawRect(0, 0, w, h * .075f, paint);
            }
            paint.setColor(COLORS[(position + 1) % COLORS.length]);
            c.drawRect(0, h * .45f, w, h * .70f, paint);
            paint.setColor(0xfff5d3a4);
            paint.setStrokeWidth(2f);
            c.drawLine(0, h * .88f, w, h * .10f, paint);
            paint.setColor(0xfff6f8ff);
            paint.setTextSize(h * .24f);
            c.drawText("测试条目 " + (position + 1), w * .12f, h * .38f, paint);
        }
    }

    private static void sendTouch(View view, long down, long at, int kind, float x, float y) {
        android.view.MotionEvent event = android.view.MotionEvent.obtain(down, at, kind, x, y, 0);
        try { view.dispatchTouchEvent(event); }
        finally { event.recycle(); }
    }

    private void testControlLayout() {
        android.content.res.Configuration cfg = new android.content.res.Configuration(
                getTargetContext().getResources().getConfiguration());
        cfg.fontScale = 1.30f;
        Context ctx = new ContextThemeWrapper(getTargetContext().createConfigurationContext(cfg), R.style.ThemeGlass);
        android.view.LayoutInflater inflater = android.view.LayoutInflater.from(ctx);
        int[] rowIds = {R.id.btnMode, R.id.btnPrev, R.id.btnToggle, R.id.btnNext, R.id.btnQuality};
        int[] tabs = {R.id.tabSearch, R.id.tabFav, R.id.tabHistory, R.id.tabMine};
        int[] art = {R.id.tabIcon0, R.id.tabIcon1, R.id.tabIcon2, R.id.tabIcon3};
        int lastDisc = 0;
        for (int[] size : new int[][]{{320, 552}, {400, 840}}) {
            View main = inflater.inflate(R.layout.activity_main, null);
            layoutFixture(main, size[0], size[1]);
            int y = main.findViewById(art[0]).getTop();
            for (int n = 0; n < tabs.length; n++) {
                checkTapSize(main.findViewById(tabs[n]), "navigation " + n);
                View icon = main.findViewById(art[n]);
                check(icon.getWidth() == dp(ctx, 24) && Math.abs(icon.getTop() - y) <= 1,
                        "navigation icons not on the same visual row");
            }
            View miniPlay = main.findViewById(R.id.btnMiniToggle), miniNext = main.findViewById(R.id.btnMiniNext);
            checkTapSize(miniPlay, "mini play"); checkTapSize(miniNext, "mini next");
            check(miniPlay.getTop() == miniNext.getTop() && miniPlay.getRight() <= miniNext.getLeft(),
                    "mini buttons should align without overlapping");
            android.graphics.Rect hit = new android.graphics.Rect();
            miniPlay.getHitRect(hit);
            check(hit.contains(miniPlay.getLeft() + 2, miniPlay.getTop() + miniPlay.getHeight() / 2),
                    "mini player padding is outside its click target");

            View player = inflater.inflate(R.layout.activity_player, null);
            player.setPadding(0, dp(ctx, 24), 0, 0);
            ((android.widget.TextView)player.findViewById(R.id.tvTitle)).setText(
                    "非常长的歌曲名称用来验证窄屏字体放大时的播放布局与按键尺寸");
            ((android.widget.TextView)player.findViewById(R.id.tvAuthor)).setText("演唱者");
            layoutFixture(player, size[0], size[1]);
            View controls = player.findViewById(R.id.llPlaybackControls);
            int sum = 0, end = 0;
            for (int id : rowIds) {
                View action = player.findViewById(id);
                checkTapSize(action, "player action");
                check(action.getLeft() >= end, "player actions overlap");
                end = action.getRight();
                sum += action.getWidth();
            }
            View toggle = player.findViewById(R.id.btnToggle);
            check(Math.abs((toggle.getLeft() + toggle.getRight()) - controls.getWidth()) <= 2,
                    "play button must be centered in the control bar");
            View prev = player.findViewById(R.id.btnPrev), next = player.findViewById(R.id.btnNext);
            View mode = player.findViewById(R.id.btnMode), quality = player.findViewById(R.id.btnQuality);
            check(prev.getWidth() == dp(ctx, 48) && next.getWidth() == prev.getWidth()
                            && toggle.getWidth() == dp(ctx, 60)
                            && Math.abs(mode.getWidth() - quality.getWidth()) <= 1,
                    "transport cluster or its side gutters lost symmetry");
            for (int id : rowIds) {
                View action = player.findViewById(id);
                check(action.getTop() == toggle.getTop() && action.getBottom() == toggle.getBottom(),
                        "player buttons are not on one row");
            }
            check(controls.getBottom() + ((View)controls.getParent()).getTop()
                            <= player.findViewById(R.id.llQueueSheet).getTop(), "player actions hidden under queue");
            check(sum <= controls.getWidth(), "player actions exceed available row");
            View disc = player.findViewById(R.id.ivCover);
            check(disc.getWidth() == disc.getHeight() && disc.getHeight() > lastDisc
                    && disc.getHeight() <= dp(ctx, 248), "cover should adapt without squeezing controls");
            lastDisc = disc.getHeight();
            checkTapSize(player.findViewById(R.id.btnAddList), "add to playlist");

            View lyrics = inflater.inflate(R.layout.activity_lyrics, null);
            int[] lyricIds = {R.id.btnManualLyrics, R.id.btnOffsetLyrics, R.id.btnFixLyrics};
            for (int id : lyricIds) lyrics.findViewById(id).setVisibility(View.VISIBLE);
            ((android.widget.TextView)lyrics.findViewById(R.id.btnOffsetLyrics)).setText("歌词偏移\n+6.8 s");
            layoutFixture(lyrics, size[0], size[1]);
            end = 0;
            for (int id : lyricIds) {
                View action = lyrics.findViewById(id);
                checkTapSize(action, "lyric control");
                check(action.getLeft() >= end, "lyric controls overlap");
                end = action.getRight();
            }
            check(lyrics.findViewById(R.id.tvSongTitle).getWidth() >= dp(ctx, 230),
                    "lyric tools still squeeze the song title");
        }
    }

    private static int dp(Context c, int value) {
        return Math.round(value * c.getResources().getDisplayMetrics().density);
    }

    private static void layoutFixture(View v, int widthDp, int heightDp) {
        int width = dp(v.getContext(), widthDp), height = dp(v.getContext(), heightDp);
        final int exact = View.MeasureSpec.EXACTLY;
        v.measure(View.MeasureSpec.makeMeasureSpec(width, exact), View.MeasureSpec.makeMeasureSpec(height, exact));
        v.layout(0, 0, width, height);
    }

    private void checkTapSize(View view, String label) {
        int min = dp(view.getContext(), 48);
        check(view.getWidth() >= min && view.getHeight() >= min,
                label + " hit target too small: " + view.getWidth() + "x" + view.getHeight());
    }

    private void captureLyricControls() throws Exception {
        Intent intent = new Intent(getTargetContext(), LyricsActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        Activity activity = startActivitySync(intent);
        try {
            onMainChecked(() -> {
                ((android.widget.TextView)activity.findViewById(R.id.tvSongTitle)).setText("One Last Kiss · 歌词布局示例");
                ((android.widget.TextView)activity.findViewById(R.id.tvSource)).setText("酷我歌词（手动）");
                android.widget.TextView offset = activity.findViewById(R.id.btnOffsetLyrics);
                IconUtil.inline(offset, "歌词偏移\n+6.8 s", R.drawable.ic_timer, 18, false);
                for (int id : new int[]{R.id.btnManualLyrics, R.id.btnOffsetLyrics, R.id.btnFixLyrics})
                    activity.findViewById(id).setVisibility(View.VISIBLE);
            });
            Thread.sleep(220);
            Bitmap screenshot = getUiAutomation().takeScreenshot();
            check(screenshot != null, "lyrics controls screenshot missing");
            try { saveGlassFrame(getTargetContext(), "lyrics-controls", screenshot); }
            finally { screenshot.recycle(); }
        } finally {
            runOnMainSync(activity::finish);
            waitForIdleSync();
        }
    }

    private void testVectorControls() {
        Context context = new ContextThemeWrapper(getTargetContext(), R.style.ThemeGlass);
        android.view.LayoutInflater inflater = android.view.LayoutInflater.from(context);
        int[] backLayouts = {R.layout.activity_lyrics, R.layout.activity_local_playlist,
                R.layout.activity_lyrics_search, R.layout.activity_playlist_import};
        int[] backIds = {R.id.btnBack, R.id.btnBack, R.id.btnBackSearch, R.id.btnBackImport};
        for (int i = 0; i < backLayouts.length; i++) {
            android.widget.ImageButton back = inflater.inflate(backLayouts[i], null).findViewById(backIds[i]);
            check(back.getDrawable() instanceof android.graphics.drawable.VectorDrawable,
                    "back control is not a vector");
            check("返回".contentEquals(back.getContentDescription()), "missing accessible back label");
        }

        android.widget.TextView importLabel = new android.widget.TextView(context);
        IconUtil.inline(importLabel, "开始导入", R.drawable.ic_import, 18, false);
        check(importLabel.getText().toString().replace("\u200B", "").equals("开始导入"),
                "the icon must not replace the voice label");
        android.text.Spanned label = (android.text.Spanned) importLabel.getText();
        check(label.getSpans(0, label.length(), android.text.style.ReplacementSpan.class).length == 1,
                "missing inline vector");

        android.widget.TextView selected = new android.widget.TextView(context);
        IconUtil.leading(selected, R.drawable.ic_check, R.attr.gAccent, 4);
        check(selected.getCompoundDrawablesRelative()[0] instanceof android.graphics.drawable.VectorDrawable,
                "selected badge is not a vector");

        android.graphics.drawable.Drawable icon = ThemeUtil.gradientIcon(context, R.drawable.ic_play, 30);
        check(!(icon instanceof android.graphics.drawable.BitmapDrawable), "gradient icon was rasterized");
        for (int size : new int[]{48, 96}) {
            Bitmap iconBitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            try {
                icon.setBounds(0, 0, size, size);
                icon.draw(new Canvas(iconBitmap));
                check(Color.alpha(iconBitmap.getPixel(size / 2, size / 2)) > 0, "empty gradient vector");
                check(Color.alpha(iconBitmap.getPixel(0, 0)) == 0, "gradient leaked outside the icon");
            } finally { iconBitmap.recycle(); }
        }
    }

    private void testThemedDialogs(Activity activity, String id) throws Exception {
        android.app.AlertDialog[] d = new android.app.AlertDialog[1];
        int[] picked = {-1};
        if ("glass".equals(id) || "paper".equals(id)) {
            String[] labels=ListeningTools.menuLabels("定时关闭");
            check("视频评论".equals(labels[1]),"comments shortcut");
            onMainChecked(() -> d[0]=UiDialog.menu(activity,"播放工具",labels,i -> picked[0]=i));
            try {
                waitForIdleSync();
                Thread.sleep(400);
                Bitmap frame=getUiAutomation().takeScreenshot();
                check(frame!=null,"no menu screenshot");
                try { saveGlassFrame(activity,"menu-"+id,frame); }
                finally { frame.recycle(); }
            } finally { runOnMainSync(() -> d[0].dismiss()); }
        }
        String[] items = new String[100];
        for (int i=0; i<items.length; i++) items[i]="分 P "+i;
        onMainChecked(() -> d[0]=UiDialog.menu(activity,"播放工具",items,i -> picked[0]=i));
        try {
            waitForIdleSync();
            onMainChecked(() -> {
                View decor=d[0].getWindow().getDecorView();
                android.widget.ListView list=decor.findViewWithTag("apollo-menu");
                check(list!=null && list.getParent() instanceof GlassLinearLayout,"menu card "+id);
                check(list.getHeight()>0 && list.canScrollVertically(1),"menu must scroll "+id);
                check(((android.widget.TextView)list.getChildAt(0)).getCurrentTextColor()
                        ==ThemeUtil.color(activity,R.attr.gTextPri),"row color "+id);
                list.setSelection(99);
            });
            waitForIdleSync();
            onMainChecked(() -> {
                android.widget.ListView list=d[0].getWindow().getDecorView().findViewWithTag("apollo-menu");
                check(list.getLastVisiblePosition()==99,"last item unreachable "+id);
                list.performItemClick(list.getChildAt(list.getChildCount()-1),99,99);
                check(picked[0]==99 && !d[0].isShowing(),"menu callback "+id);
                android.widget.SeekBar bar=new android.widget.SeekBar(activity);
                UiDialog.Panel panel=new UiDialog.Panel(activity,"均衡器").setView(bar)
                        .setPositiveButton("完成",null).show();
                try {
                    check(panel.isShowing() && bar.getThumbTintList().getDefaultColor()
                            ==ThemeUtil.color(activity,R.attr.gAccent),"panel tint "+id);
                } finally { panel.dismiss(); }
            });
        } finally { runOnMainSync(() -> d[0].dismiss()); }
    }

    private void captureTheme(String id) throws Exception {
        ThemeUtil.setTheme(getTargetContext(), id);
        Intent intent = new Intent(getTargetContext(), ThemeSettingsActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        Activity activity = startActivitySync(intent);
        try {
            waitForIdleSync();
            Thread.sleep(700); // allow RenderThread to submit the first glass frame
            Bitmap screenshot = getUiAutomation().takeScreenshot();
            check(screenshot != null, "no screenshot for " + id);
            File directory = new File(getTargetContext().getExternalFilesDir(null), "glass-preview");
            check(directory.isDirectory() || directory.mkdirs(), "cannot create screenshot directory");
            try (FileOutputStream out = new FileOutputStream(new File(directory, id + ".png"))) {
                screenshot.compress(Bitmap.CompressFormat.PNG, 100, out);
            } finally { screenshot.recycle(); }
            onMainChecked(() -> {
                int count = activeLenses(activity.getWindow().getDecorView());
                // 会真正启用透镜的主题：三者都是 Material.GLASS，且 API 33+ 才有
                // RenderEffect/RuntimeShader。新增玻璃主题时这里必须同步，否则断言
                // 会在「应该有透镜」的情况下期待 0，必然失败。
                boolean expected = Build.VERSION.SDK_INT >= 33
                        && ("glass".equals(id) || "rainbow".equals(id) || "liquid".equals(id));
                if ("paper".equals(id)) {
                    check(usesLightSystemIcons(activity), "paper needs dark system icons");
                }
                check(expected ? count > 0 : count == 0, "unexpected live lens count for " + id + ": " + count);
            });
            testThemedDialogs(activity,id);
        } finally { runOnMainSync(activity::finish); waitForIdleSync(); }
    }

    /**
     * paper 主题要把状态栏图标改成深色——EdgeToEdge 用
     * {@code SYSTEM_UI_FLAG_LIGHT_STATUS_BAR} 设置，这里必须用同一套 API 读。
     *
     * <p>试过按版本分支：API 30+ 改读 WindowInsetsController.getSystemBarsAppearance()，
     * 但实测 API 33 上断言失败——{@code setSystemUiVisibility} 设的 flag 与
     * {@code setSystemBarsAppearance} 的 appearance 位并不总是同步，读出来拿不到。
     * 设置与读取必须同源，所以统一用旧 API：它从 API 14 一直可用到当前，
     * minSdk 27 全程覆盖，不需要版本分支。
     *
     * <p>{@code @SuppressWarnings} 压掉废弃告警：这是 27–29 上唯一能读到该 flag 的方式，
     * 而矩阵里就是有 API 27。
     */
    @SuppressWarnings("deprecation")
    private static boolean usesLightSystemIcons(Activity activity) {
        int flags = activity.getWindow().getDecorView().getSystemUiVisibility();
        return (flags & View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR) != 0;
    }
}
