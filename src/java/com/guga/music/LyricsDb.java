package com.guga.music;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

/** 手动锁定的歌词版本：按 BV 号绑定「歌词源 + 源内定位」，存 lyrics.db（一行几十字节）。
 *  用户在歌词页手动搜到并确认的版本记在这里，不受歌词文件缓存的轮转影响 */
public class LyricsDb extends SQLiteOpenHelper {

    public static class Bind {
        public String src, ref, name, artist, label, cover;
        public long durMs;
    }

    private static LyricsDb inst;

    /** 单曲绑定信息的内存缓存。
     *  displayName/displayArtist 每个条目要各查一次库，小部件分页一页 20 条就是 40 次同步
     *  SQLite 查询，播放页/通知栏刷新时也在反复查同一个 bvid。这里按 bvid 缓存最近用过的
     *  绑定，写到 lyrics.db 的 bind/unbind 会同步失效，不会读到脏数据。
     *  容量 128：一条 Bind 只有几个短字符串，占用可忽略。 */
    private static final android.util.LruCache<String, Bind> CACHE =
            new android.util.LruCache<String, Bind>(128) {
                @Override protected int sizeOf(String k, Bind v) { return 1; }
            };

    static synchronized LyricsDb of(Context ctx) {
        if (inst == null) inst = new LyricsDb(ctx.getApplicationContext());
        return inst;
    }

    private LyricsDb(Context ctx) { super(ctx, "lyrics.db", null, 2); }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE lyric_bind (bvid TEXT PRIMARY KEY, src TEXT, ref TEXT,"
                + " name TEXT, artist TEXT, dur INTEGER, label TEXT, ts INTEGER, cover TEXT)");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int o, int n) {
        if (o < 2) db.execSQL("ALTER TABLE lyric_bind ADD COLUMN cover TEXT");
    }

    /** 表示"查过、确实没有绑定"。LruCache 不能存 null，用它把 miss 也缓存住——
     *  绝大多数歌都没有手动绑定，如果只缓存命中，N+1 查询的问题依然存在。 */
    static void clearMemory() { CACHE.evictAll(); }
    private static final Bind MISS = new Bind();

    /** 取绑定。注意：返回值可能是缓存里的共享对象，**调用方只读，不要修改字段**。 */
    public static Bind get(Context ctx, String bvid) {
        if (bvid == null || bvid.isEmpty()) return null;
        Bind cached = CACHE.get(bvid);
        if (cached != null) return cached == MISS ? null : cached;
        Bind hit = query(ctx, bvid);
        CACHE.put(bvid, hit == null ? MISS : hit);
        return hit;
    }

    private static Bind query(Context ctx, String bvid) {
        Cursor c = of(ctx).getReadableDatabase().query("lyric_bind",
                new String[]{"src", "ref", "name", "artist", "dur", "label", "cover"},
                "bvid=?", new String[]{bvid}, null, null, null);
        try {
            if (!c.moveToFirst()) return null;
            Bind b = new Bind();
            b.src = c.getString(0);
            b.ref = c.getString(1);
            b.name = c.getString(2);
            b.artist = c.getString(3);
            b.durMs = c.getLong(4);
            b.label = c.getString(5);
            b.cover = c.getString(6);
            return b;
        } finally { c.close(); }
    }

    public static void bind(Context ctx, String bvid, Bind b) {
        if (bvid == null || b == null) return;   // bvid 是主键，空值写库与 CACHE.remove 都会出事
        ContentValues v = new ContentValues();
        v.put("bvid", bvid);
        v.put("src", b.src);
        v.put("ref", b.ref);
        v.put("name", b.name);
        v.put("artist", b.artist);
        v.put("dur", b.durMs);
        v.put("label", b.label);
        v.put("cover", b.cover);
        v.put("ts", System.currentTimeMillis());
        of(ctx).getWritableDatabase().insertWithOnConflict("lyric_bind", null, v, SQLiteDatabase.CONFLICT_REPLACE);
        CACHE.remove(bvid);   // 写库后失效，避免 displayName/displayArtist 读到旧绑定
    }

    public static void unbind(Context ctx, String bvid) {
        if (bvid == null) return;
        of(ctx).getWritableDatabase().delete("lyric_bind", "bvid=?", new String[]{bvid});
        CACHE.remove(bvid);   // 同上：解除锁定后要立刻显示回视频原标题
    }
}
