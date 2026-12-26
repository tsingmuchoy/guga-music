package com.guga.music;

import android.app.*;
import android.content.*;
import android.database.Cursor;
import android.database.sqlite.*;
import android.net.Uri;
import java.io.*;
import java.util.*;
import org.json.*;

final class ApolloBackup {
    private static final int SAVE=8312, LOAD=8313, LIMIT=12*1024*1024;
    private static final String[] TABLES={"playlists","ptracks","plays","play_day","lyric_bind"};
    private static final String[] COLUMNS={"id name created","id pid bvid cid title author cover dur added",
        "bvid title cover author duration last_played","bvid day plays seconds title author cover",
        "bvid src ref name artist dur label ts cover"};
    private static final String[] PREFS={"song_edits","lyric_offset","lyrics_cfg","lyric_versions","effects","player"};

    static void choose(Activity a) {
        UiDialog.menu(a,"个人资料 · 不包含登录凭证",new String[]{"导出 JSON","合并备份"},i->{
            Intent it=new Intent(i==0?Intent.ACTION_CREATE_DOCUMENT:Intent.ACTION_OPEN_DOCUMENT);
            it.addCategory(Intent.CATEGORY_OPENABLE).setType(i==0?"application/json":"*/*");
            if(i==0) it.putExtra(Intent.EXTRA_TITLE,"Apollo-"+StatsDb.todayKey()+".json");
            try { a.startActivityForResult(it,i==0?SAVE:LOAD); }
            catch(ActivityNotFoundException e) { ListeningTools.toast(a,"未找到系统文件选择器"); }
        });
    }

    static void run(Activity a,int request,Uri uri) {
        if(request!=LOAD && request!=SAVE) return;
        Runnable job=()->ListeningTools.IO.execute(()->{
            LocalDb local=new LocalDb(a);
            HistoryDb history=new HistoryDb(a);
            StatsDb stats=new StatsDb(a);
            try {
                SQLiteDatabase[] databases={local.getWritableDatabase(),local.getWritableDatabase(),
                    history.getWritableDatabase(),stats.getWritableDatabase(),LyricsDb.of(a).getWritableDatabase()};
                if(request==SAVE) {
                    byte[] bytes=exportData(a,databases).toString().getBytes("UTF-8");
                    if(bytes.length>LIMIT) throw new IOException("备份超过 12 MiB");
                    try(OutputStream out=a.getContentResolver().openOutputStream(uri,"wt")) { out.write(bytes); }
                } else {
                    ByteArrayOutputStream bytes=new ByteArrayOutputStream();
                    try(InputStream in=a.getContentResolver().openInputStream(uri)) {
                        byte[] buffer=new byte[16384];
                        int n;
                        while((n=in.read(buffer))!=-1) {
                            if(bytes.size()+n>LIMIT) throw new IOException("文件超过 12 MiB");
                            bytes.write(buffer,0,n);
                        }
                    }
                    merge(a,databases,new JSONObject(bytes.toString("UTF-8")));
                }
                a.runOnUiThread(()->{
                    if(!ListeningTools.alive(a)) return;
                    ListeningTools.toast(a,request==SAVE?"已导出":"已合并，重启应用后生效");
                });
            } catch(Exception e) {
                a.runOnUiThread(()->ListeningTools.toast(a,"操作失败，请检查文件格式、大小和存储位置"));
            } finally { local.close(); history.close(); stats.close(); }
        });
        if(request==SAVE) job.run();
        else UiDialog.confirm(a,"合并个人资料？","请只使用自己导出的文件。保留本机已有记录和设置，缺少的歌单会补入。","合并",job);
    }

    private static boolean supported(String name,String key,Object value) {
        switch(name) {
            case "song_edits": return value instanceof String && key.matches("(t|a|album)_[A-Za-z0-9_]+");
            case "lyric_offset": return value instanceof Integer && key.startsWith("off_");
            case "lyrics_cfg": return key.equals("source_order") ? value instanceof String : value instanceof Boolean;
            case "lyric_versions": return key.endsWith(":offset") ? value instanceof Integer : value instanceof String;
            case "effects": return key.startsWith("hz") ? value instanceof Integer : value instanceof Boolean;
            case "player": return (key.matches("mode|warm|quality_tier") && value instanceof Integer
                    && (Integer)value>=0 && (Integer)value<=(key.equals("quality_tier")?4:2))
                    || (key.matches("tint|metered_cap_on") && value instanceof Boolean);
            default: return false;
        }
    }

    private static JSONObject exportData(Context a,SQLiteDatabase[] db) throws Exception {
        JSONObject root=new JSONObject().put("format","apollo.personal.1");
        for(int i=0;i<TABLES.length;i++) {
            JSONArray rows=new JSONArray();
            try(Cursor c=db[i].query(TABLES[i],COLUMNS[i].split(" "),null,null,null,null,
                    i==1?"id ASC":null)) {
                while(c.moveToNext()) {
                    JSONArray row=new JSONArray();
                    for(int j=0;j<c.getColumnCount();j++) row.put(c.isNull(j)?JSONObject.NULL:c.getString(j));
                    rows.put(row);
                }
            }
            root.put(TABLES[i],rows);
        }
        for(String name:PREFS) {
            JSONObject obj=new JSONObject();
            for(Map.Entry<String,?> e:a.getSharedPreferences(name,0).getAll().entrySet())
                if(supported(name,e.getKey(),e.getValue())) obj.put(e.getKey(),e.getValue());
            root.put(name,obj);
        }
        return root;
    }

    private static void merge(Context a,SQLiteDatabase[] db,JSONObject root) throws Exception {
        if(!"apollo.personal.1".equals(root.getString("format"))) throw new IOException();
        for(String name:PREFS) root.getJSONObject(name);
        for(int i=0;i<TABLES.length;i++) {
            JSONArray rows=root.getJSONArray(TABLES[i]);
            String[] cols=COLUMNS[i].split(" ");
            for(int n=0;n<rows.length();n++) {
                JSONArray row=rows.getJSONArray(n);
                if(row.length()!=cols.length) throw new IOException();
                for(int j=0;j<cols.length;j++) {
                    String col=cols[j];
                    if(col.equals("bvid") && !row.getString(j).matches("[A-Za-z0-9_]{1,80}")) throw new IOException();
                    if(col.matches("id|pid|plays|seconds|created|last_played|ts|added") && row.getLong(j)<0) throw new IOException();
                    if(col.equals("cover") && !row.isNull(j) && !row.getString(j).matches("(|https?://.*|//.*)"))
                        row.put(j,"");
                }
            }
        }
        Map<Long,Long> ids=new HashMap<>();
        Set<SQLiteDatabase> stores=new LinkedHashSet<>(Arrays.asList(db));
        List<SQLiteDatabase> opened=new ArrayList<>();
        try {
            for(SQLiteDatabase store:stores) {store.beginTransaction(); opened.add(store);}
            for(int i=0;i<TABLES.length;i++) {
                JSONArray rows=root.getJSONArray(TABLES[i]);
                String[] cols=COLUMNS[i].split(" ");
                for(int n=0;n<rows.length();n++) {
                    JSONArray row=rows.getJSONArray(n);
                    ContentValues values=new ContentValues();
                    for(int j=0;j<cols.length;j++) if(!row.isNull(j)) values.put(cols[j],row.getString(j));
                    if(i==0) {
                        long old=row.getLong(0);
                        values.remove("id");
                        try(Cursor c=db[i].rawQuery("SELECT id FROM playlists WHERE name=? AND created=?",
                                new String[]{row.getString(1),row.getString(2)})) {
                            ids.put(old,c.moveToFirst()?c.getLong(0):db[i].insertOrThrow(TABLES[i],null,values));
                        }
                    } else if(i==1) {
                        values.remove("id");
                        long pid=ids.get(row.getLong(1));
                        values.put("pid",pid);
                        try(Cursor c=db[i].rawQuery("SELECT 1 FROM ptracks WHERE pid=? AND bvid=?",
                                new String[]{Long.toString(pid),row.getString(2)})) {
                            if(!c.moveToFirst()) db[i].insertOrThrow(TABLES[i],null,values);
                        }
                    } else db[i].insertWithOnConflict(TABLES[i],null,values,SQLiteDatabase.CONFLICT_IGNORE);
                }
            }
            for(SQLiteDatabase store:opened) store.setTransactionSuccessful();
        } finally {
            Collections.reverse(opened);
            for(SQLiteDatabase store:opened) store.endTransaction();
        }
        LyricsDb.clearMemory();
        for(String name:PREFS) {
            SharedPreferences p=a.getSharedPreferences(name,0);
            SharedPreferences.Editor ed=p.edit();
            JSONObject obj=root.getJSONObject(name);
            Iterator<String> keys=obj.keys();
            while(keys.hasNext()) {
                String key=keys.next();
                Object v=obj.get(key);
                if(p.contains(key) || !supported(name,key,v)) continue;
                if(v instanceof Integer) ed.putInt(key,(Integer)v);
                else if(v instanceof String) ed.putString(key,(String)v);
                else if(v instanceof Boolean) ed.putBoolean(key,(Boolean)v);
            }
            ed.apply();
        }
    }
}
