package com.guga.music;

import android.app.*;
import android.content.*;
import android.media.audiofx.*;
import android.widget.*;

final class SessionEffects {
    private final Context context;
    private Equalizer eq;
    private AudioEffect compressor;
    private int id;
    SessionEffects(Context c) { context=c; }
    void release() {
        if (eq!=null) eq.release();
        if (compressor!=null) compressor.release();
        eq=null;
        compressor=null;
        id=0;
    }
    void attach(int session) {
        if (session==id) return;
        release();
        if(session<=0) return;
        id=session;
        SharedPreferences p=context.getSharedPreferences("effects",0);
        if (p.getBoolean("eq",false)) try {
            eq=new Equalizer(0,id);
            short[] r=eq.getBandLevelRange();
            for(short i=0;i<eq.getNumberOfBands();i++)
                eq.setBandLevel(i,(short)Math.max(r[0],Math.min(r[1],p.getInt("hz"+eq.getCenterFreq(i),0))));
            eq.setEnabled(true);
        } catch(RuntimeException e) { if(eq!=null) eq.release(); eq=null; }
        if (android.os.Build.VERSION.SDK_INT>=28 && p.getBoolean("compress",false)) try {
            compressor=Api28.create(id);
        } catch(RuntimeException ignored) {}
    }
    private static class Api28 {
        static AudioEffect create(int id) {
            DynamicsProcessing dp=new DynamicsProcessing(id);
            try {
                for(int ch=0;ch<dp.getChannelCount();ch++) {
                    DynamicsProcessing.Mbc m=dp.getMbcByChannelIndex(ch);
                    m.setEnabled(true);
                    for(int i=0;i<m.getBandCount();i++) {
                        DynamicsProcessing.MbcBand b=m.getBand(i);
                        b.setEnabled(true);
                        b.setThreshold(-16f);
                        b.setRatio(2.5f);
                        b.setAttackTime(12f);
                        b.setReleaseTime(220f);
                        m.setBand(i,b);
                    }
                    dp.setMbcByChannelIndex(ch,m);
                }
                dp.setEnabled(true);
                return dp;
            } catch(RuntimeException e) { dp.release(); throw e; }
        }
    }
    void show(Activity a,int session) {
        if(session<=0) { ListeningTools.toast(a,"请等待音频准备完成"); return; }
        SharedPreferences p=context.getSharedPreferences("effects",0);
        UiDialog.menu(a,"音效",new String[]{"均衡器 · "+(eq==null?"关":"开"),"调节频段",
            "音量压缩 · "+(compressor==null?"关":"开")},k->{
            if (k!=1) {
                String key=k==0?"eq":"compress";
                boolean on=!p.getBoolean(key,false);
                p.edit().putBoolean(key,on).apply();
                release();
                attach(session);
                if (on && (k==0?eq==null:compressor==null)) {
                    p.edit().putBoolean(key,false).apply();
                    ListeningTools.toast(a,"当前设备或音频通道不支持该音效");
                } else ListeningTools.toast(a,on?"已开启":"已关闭");
                return;
            }
            if(eq==null) { ListeningTools.toast(a,"请先开启均衡器"); return; }
            final Equalizer target=eq;
            try {
                LinearLayout box=new LinearLayout(a);
                box.setOrientation(LinearLayout.VERTICAL);
                short[] range=target.getBandLevelRange();
                for(short i=0;i<target.getNumberOfBands();i++) {
                    final short band=i;
                    int hz=target.getCenterFreq(i);
                    TextView label=new TextView(a);
                    label.setText("   "+hz/1000+" Hz");
                    box.addView(label);
                    SeekBar bar=new SeekBar(a);
                    bar.setMax(range[1]-range[0]);
                    bar.setProgress(target.getBandLevel(i)-range[0]);
                    bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
                        public void onStartTrackingTouch(SeekBar b){}
                        public void onStopTrackingTouch(SeekBar b){}
                        public void onProgressChanged(SeekBar b,int value,boolean user){
                            if(user && eq==target) try {
                                int level=range[0]+value;
                                target.setBandLevel(band,(short)level);
                                p.edit().putInt("hz"+hz,level).apply();
                                label.setText("   "+hz/1000+" Hz   "+level/100f+" dB");
                            } catch(RuntimeException ignored) {}
                        }
                    });
                    box.addView(bar);
                }
                ScrollView view=new ScrollView(a);
                view.addView(box);
                new AlertDialog.Builder(a).setTitle("均衡器").setView(view).setPositiveButton("完成",null).show();
            } catch(RuntimeException e) { ListeningTools.toast(a,"当前音效不可用"); }
        });
    }
}
