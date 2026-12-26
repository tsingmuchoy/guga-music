package com.guga.music;

import android.app.*;
import android.content.*;
import android.widget.*;
import android.view.*;
import java.util.*;
import java.util.concurrent.*;

final class ListeningTools {
    static final ExecutorService IO = Executors.newSingleThreadExecutor();
    static void toast(Context c,String msg) { Toast.makeText(c,msg,Toast.LENGTH_SHORT).show(); }
    static boolean alive(Activity a) { return !a.isFinishing() && !a.isDestroyed(); }
    static SharedPreferences info(Context c) { return c.getSharedPreferences("song_edits",0); }
    static String title(Context c,Track t) { return info(c).getString("t_"+t.bvid,t.title); }
    static String artist(Context c,Track t) { return info(c).getString("a_"+t.bvid,t.author); }

    static String album(Context c,Track t) {
        return info(c).getString("album_"+t.bvid,info(c).getString("auto_album_"+t.bvid,""));
    }

    static void song(Activity a,Track t) {
        UiDialog.menu(a,title(a,t),new String[]{"加入歌单","下一首播放","编辑歌曲信息","选择分 P","查看视频评论"},i -> {
            if (i==0) PlaylistPicker.show(a,t);
            if (i==1) {
                PlayerService s=PlayerService.get();
                if (s==null) toast(a,"请先启动播放");
                else { s.enqueueNext(t); toast(a,"已加入播放队列"); }
            }
            if (i==2) edit(a,t);
            if (i==3) new BiliApi(a).parts(t.bvid,new BiliApi.Cb<List<Track>>() {
                public void onErr(String msg) { if (alive(a)) toast(a,msg); }
                public void onOk(List<Track> parts) {
                    if (!alive(a)) return;
                    if (parts.isEmpty()) { toast(a,"没有可用分 P"); return; }
                    String[] names=new String[parts.size()];
                    for(int j=0;j<names.length;j++) names[j]="P"+(j+1)+"  "+parts.get(j).title;
                    new AlertDialog.Builder(a).setTitle("从选中分 P 连播").setItems(names,(d,k)->{
                        PlayerService s=PlayerService.get();
                        if(s!=null) s.playQueue(parts,k);
                        else toast(a,"请先启动播放服务");
                    }).show();
                }
            });
            if(i==4) SongComments.open(a,t,1);
        });
    }

    private static void edit(Activity a,Track t) {
        LinearLayout box=new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad=(int)(20*a.getResources().getDisplayMetrics().density);
        box.setPadding(pad,0,pad,0);
        String[] keys={"t_","a_","album_"};
        String[] hints={"歌曲名","歌手","专辑"};
        String[] values={Lyrics.displayName(a,t),Lyrics.displayArtist(a,t),album(a,t)};
        EditText[] fields=new EditText[3];
        for(int i=0;i<3;i++) {
            fields[i]=new EditText(a);
            fields[i].setSingleLine();
            fields[i].setHint(hints[i]);
            fields[i].setText(values[i]);
            box.addView(fields[i]);
        }
        Button lookup=new Button(a);
        lookup.setText("按歌曲信息查找专辑");
        box.addView(lookup);
        lookup.setOnClickListener(v->{
            lookup.setEnabled(false);
            lookup.setText("正在匹配…");
            Track query=new Track(t.bvid,fields[1].getText()+"《"+fields[0].getText()+"》",
                    t.cover,t.author,t.durationSec);
            IO.execute(()->{
                String result=Lyrics.lookupAlbum(query);
                a.runOnUiThread(()->{
                    if(!alive(a)) return;
                    lookup.setEnabled(true);
                    lookup.setText(result.isEmpty()?"没有可靠匹配，点此重试":"已填入候选，保存后生效");
                    if(!result.isEmpty()) fields[2].setText(result);
                });
            });
        });
        new AlertDialog.Builder(a).setTitle("歌曲信息").setView(box)
            .setPositiveButton("保存并锁定",(d,w)->{
                SharedPreferences.Editor ed=info(a).edit();
                for(int i=0;i<3;i++) {
                    String v=fields[i].getText().toString().trim();
                    if (v.isEmpty()) ed.remove(keys[i]+t.bvid);
                    else ed.putString(keys[i]+t.bvid,v);
                }
                ed.apply();
                Lyrics.fireSongInfo(t.bvid);
                a.recreate();
            }).setNeutralButton("恢复原视频",(d,w)->{
                info(a).edit().putString("t_"+t.bvid,t.title).putString("a_"+t.bvid,t.author)
                    .remove("album_"+t.bvid).apply();
                Lyrics.fireSongInfo(t.bvid);
                a.recreate();
            }).setNegativeButton("取消",null).show();
    }

    static void menu(PlayerActivity a) {
        PlayerService s=PlayerService.get();
        if (s==null || s.current()==null) return;
        Track t=s.current();
        String album=album(a,t);
        UiDialog.menu(a,album.isEmpty()?"播放工具":album,new String[]{
            "歌曲操作与分 P",s.timerLabel(),"下一首预加载","智能歌单","整理当前队列的歌名",
            "年度听歌报告","备份与恢复","横屏大按钮","音效与均衡器","封面取色背景","歌曲衔接"},i -> {
            switch(i) {
                case 0: song(a,t); break;
                case 1: UiDialog.menu(a,"定时关闭",new String[]{"关闭定时","本曲结束","15 分钟","30 分钟","60 分钟","90 分钟"},k->{
                    s.sleep(new int[]{0,-1,15,30,60,90}[k]);
                    toast(a,k==0?"已取消定时":s.timerLabel());
                }); break;
                case 2: UiDialog.menu(a,"预加载 · 默认仅非计费网络",new String[]{"关闭","仅非计费网络","允许流量下预取地址、封面和歌词"},k->{
                    a.getSharedPreferences("player",0).edit().putInt("warm",k).apply();
                    s.cancelWarm();
                }); break;
                case 3: UiDialog.menu(a,"智能歌单",new String[]{"近 30 天常听","30 天没听的本地歌曲","最近加入本地歌单"},k->report(a,s,k)); break;
                case 4: {
                    List<Track> queue=s.getQueue();
                    UiDialog.confirm(a,"整理 "+queue.size()+" 首歌曲？","仅补充未锁定的歌名和歌手，保留原始视频信息。","整理",()->IO.execute(()->{
                        SharedPreferences.Editor ed=info(a).edit();
                        for(Track row:queue) {
                            Lyrics.Hints h=Lyrics.hintsOf(row);
                            if (!h.name.isEmpty()&&!info(a).contains("t_"+row.bvid)) ed.putString("t_"+row.bvid,h.name);
                            if (!h.artist.isEmpty()&&!info(a).contains("a_"+row.bvid)) ed.putString("a_"+row.bvid,h.artist);
                        }
                        ed.apply();
                        a.runOnUiThread(()->{ if(alive(a)) a.recreate(); });
                    }));
                    break;
                }
                case 5: report(a,s,3); break;
                case 6: ApolloBackup.choose(a); break;
                case 7: a.startActivity(new Intent(a,DriveActivity.class)); break;
                case 8: s.effects.show(a,s.audioSession()); break;
                case 9:
                    SharedPreferences prefs=a.getSharedPreferences("player",0);
                    boolean on=!prefs.getBoolean("tint",false);
                    prefs.edit().putBoolean("tint",on).apply();
                    toast(a,on?"已开启取色":"已恢复主题背景");
                    a.recreate();
                    break;
                case 10:
                    UiDialog.menu(a,"非计费网络 · AAC 转 AAC",new String[]{"普通播放","无缝衔接","交叉淡化 2 秒","交叉淡化 5 秒"},k->{
                        a.getSharedPreferences("player",0).edit().putInt("transition",new int[]{-1,0,2000,5000}[k]).apply();
                        s.cancelWarm();
                        ListeningTools.toast(a,k==0?"已关闭衔接":"需要开启预加载，其他格式自动回退");
                    });
            }
        });
    }

    private static void report(PlayerActivity a,PlayerService s,int mode) {
        IO.execute(()->{
            StatsDb db=new StatsDb(a);
            LocalDb local=new LocalDb(a);
            try {
                String end=StatsDb.todayKey();
                String start=mode==3 ? end.substring(0,4)+"-01-01" : StatsDb.daysAgoKey(30);
                List<Track> items=new ArrayList<>();
                if(mode==3) {
                    StatsDb.Sum sum=db.summary(start,end);
                    StringBuilder b=new StringBuilder("累计听歌 "+sum.seconds/60+" 分钟 · "+sum.plays+" 次\n涉及 "+sum.tracks+" 个视频\n");
                    int n=0;
                    for(StatsDb.Row r:db.top(start,end,10)) b.append("\n").append(++n).append("   ").append(r.title).append(" · ").append(r.plays).append(" 次");
                    a.runOnUiThread(()->{if(alive(a)) new AlertDialog.Builder(a).setTitle(end.substring(0,4)+" 年的听歌记录")
                        .setMessage(b.toString()).setPositiveButton("关闭",null).show();});
                    return;
                }
                if (mode==0) {
                    for(StatsDb.Row r:db.top(start,end,50))
                        items.add(new Track(r.bvid,r.title,r.cover,r.author,0));
                } else {
                    Set<String> skip=new HashSet<>();
                    if(mode==1) try(android.database.Cursor c=db.getReadableDatabase().rawQuery(
                        "SELECT DISTINCT bvid FROM play_day WHERE day>=?",new String[]{start})) {
                        while(c.moveToNext()) skip.add(c.getString(0));
                    }
                    try(android.database.Cursor c=local.getReadableDatabase().rawQuery(
                        "SELECT bvid,title,cover,author,dur,cid FROM ptracks ORDER BY added DESC,id DESC",null)) {
                        while(c.moveToNext() && items.size()<100) if(skip.add(c.getString(0))) {
                            Track t=new Track(c.getString(0),c.getString(1),c.getString(2),c.getString(3),c.getInt(4));
                            t.cid=c.getLong(5);
                            items.add(t);
                        }
                    }
                }
                a.runOnUiThread(()->{
                    if (!alive(a)) return;
                    if(items.isEmpty()) { toast(a,"还没有符合条件的歌曲"); return; }
                    String[] names=new String[items.size()];
                    for(int i=0;i<names.length;i++) names[i]=title(a,items.get(i));
                    new AlertDialog.Builder(a).setTitle("选一首开始播放").setItems(names,(d,k)->{
                        if(s==PlayerService.get()) s.playQueue(items,k);
                    }).show();
                });
            } catch(Exception e) { a.runOnUiThread(()->toast(a,"无法读取记录")); }
            finally { db.close(); local.close(); }
        });
    }
}
