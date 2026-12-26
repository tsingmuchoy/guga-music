package com.guga.music;

import android.app.*;
import android.content.*;
import android.widget.*;
import java.util.*;

final class LyricVersions {
    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences("lyric_versions",0); }

    static Lyrics.Result active(Context c,String id) {
        String value=prefs(c).getString(id+":active",null);
        if(value==null) return null;
        try { return Lyrics.parseCache(value); } catch(Exception e) { return null; }
    }

    static void clear(Context c,String id) { prefs(c).edit().remove(id+":active").apply(); }

    static void actions(Activity a,Track t,Lyrics.Result r,int row,Runnable reload) {
        if(t==null || r==null || row>=r.lines.size()) return;
        UiDialog.menu(a,"歌词工具",new String[]{"微调这一行","保存版本","切换版本","使用原匹配","分享歌词卡片"},k->{
            if(k==0) adjust(a,t,r,row,reload);
            if(k==1) slots(a,t,r,true,reload);
            if(k==2) slots(a,t,r,false,reload);
            if(k==3) {
                clear(a,t.bvid);
                Lyrics.fireLyricsEdit(t.bvid,null);
                reload.run();
            }
            if(k==4) share(a,t,r,row);
        });
    }
    private static void apply(Activity a,Track t,Lyrics.Result r,Runnable reload) {
        String value=Lyrics.cacheText(r);
        if(value.length()>250000) { ListeningTools.toast(a,"歌词过长，未保存"); return; }
        prefs(a).edit().putString(t.bvid+":active",value).apply();
        Lyrics.fireLyricsEdit(t.bvid,r);
        reload.run();
    }
    private static void slots(Activity a,Track t,Lyrics.Result r,boolean save,Runnable reload) {
        String[] labels=new String[3];
        for(int i=0;i<3;i++) labels[i]="版本 "+(i+1)+" · "+prefs(a).getString(t.bvid+":name"+i,"空");
        UiDialog.menu(a,save?"保存当前版本":"恢复版本",labels,i->{
            String key=t.bvid+":slot"+i;
            if(save) {
                String value=Lyrics.cacheText(r);
                if(value.length()>250000) { ListeningTools.toast(a,"歌词过长，未保存"); return; }
                UiDialog.confirm(a,"写入版本 "+(i+1)+"？","该位置的旧版本将被替换。","保存",()->{
                    prefs(a).edit().putString(key,value).putString(t.bvid+":name"+i,r.source)
                        .putInt(key+":offset",Lyrics.offsetOf(a,t.bvid)).apply();
                    ListeningTools.toast(a,"已保存");
                });
            } else try {
                Lyrics.Result restored=Lyrics.parseCache(prefs(a).getString(key,""));
                if(restored==null || !restored.has()) throw new Exception();
                Lyrics.setOffset(a,t.bvid,prefs(a).getInt(key+":offset",0));
                apply(a,t,restored,reload);
            } catch(Exception e) { ListeningTools.toast(a,"该位置没有可用版本"); }
        });
    }

    private static void adjust(Activity a,Track t,Lyrics.Result r,int i,Runnable reload) {
        Lyrics.Line old=r.lines.get(i);
        LinearLayout box=new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        TextView label=new TextView(a);
        label.setText("  0 ms");
        SeekBar slider=new SeekBar(a);
        slider.setMax(400);
        slider.setProgress(200);
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onStartTrackingTouch(SeekBar b){}
            public void onStopTrackingTouch(SeekBar b){}
            public void onProgressChanged(SeekBar b,int n,boolean user){label.setText("  "+(n-200)*10+" ms");}
        });
        box.addView(label);
        box.addView(slider);
        new AlertDialog.Builder(a).setTitle(old.text).setView(box).setPositiveButton("应用",(d,k)->{
            long delta=(slider.getProgress()-200)*10L;
            long at=old.timeMs+delta;
            if(at<0 || (i>0 && at<=r.lines.get(i-1).timeMs) ||
                (i+1<r.lines.size() && at>=r.lines.get(i+1).timeMs)) {
                ListeningTools.toast(a,"请勿越过相邻歌词"); return;
            }
            Lyrics.Line line=new Lyrics.Line(at,old.text);
            line.trans=old.trans;
            line.roma=old.roma;
            if(old.words!=null) {
                line.words=new ArrayList<>();
                for(Lyrics.Word w:old.words) line.words.add(new Lyrics.Word(Math.max(0,w.startMs+delta),w.durMs,w.text));
            }
            Lyrics.Result result=new Lyrics.Result(new ArrayList<>(r.lines),r.source);
            result.lines.set(i,line);
            result.song=r.song;
            result.singer=r.singer;
            apply(a,t,result,reload);
        }).setNegativeButton("取消",null).show();
    }

    private static void share(Activity a,Track t,Lyrics.Result r,int i) {
        String[] labels=new String[Math.min(4,r.lines.size()-i)];
        for(int n=0;n<labels.length;n++) labels[n]="分享 "+(n+1)+" 行";
        UiDialog.menu(a,"从该行开始",labels,n->{
            StringBuilder b=new StringBuilder();
            for(int j=i;j<=i+n;j++) b.append(r.lines.get(j).text).append("\n");
            LyricCard.request((LyricsActivity)a,t,b.toString().trim());
        });
    }
}
