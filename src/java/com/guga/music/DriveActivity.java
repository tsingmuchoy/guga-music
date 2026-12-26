package com.guga.music;

import android.app.Activity;
import android.widget.*;
import android.view.*;

public final class DriveActivity extends Activity {
    private TextView title;
    private Button play;
    private final Runnable update=new Runnable(){
        public void run(){
            PlayerService s=PlayerService.get();
            Track t=s==null?null:s.current();
            title.setText(t==null?"暂无播放":Lyrics.displayName(DriveActivity.this,t));
            play.setText(s!=null&&s.isPlaying()?"暂停":"播放");
            title.postDelayed(this,800);
        }
    };
    protected void onCreate(android.os.Bundle b){
        super.onCreate(b);
        ThemeUtil.apply(this);
        LinearLayout root=new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setBackgroundColor(ThemeUtil.color(this,R.attr.gBg));
        root.setPadding(48,28,48,28);
        title=new TextView(this);
        title.setGravity(Gravity.CENTER);
        title.setTextSize(28);
        title.setTextColor(ThemeUtil.color(this,R.attr.gTextPri));
        title.setSingleLine();
        root.addView(title,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout controls=new LinearLayout(this);
        for(int i=0;i<4;i++){
            Button button=new Button(this);
            final int action=i;
            button.setText(new String[]{"上一首","播放","下一首","退出"}[i]);
            button.setTextSize(20);
            if(i==1) play=button;
            button.setOnClickListener(v->{
                PlayerService s=PlayerService.get();
                if(action==3) finish();
                else if(s!=null) {
                    if(action==0) s.prev();
                    if(action==1) s.toggle();
                    if(action==2) s.next(true);
                }
            });
            controls.addView(button,new LinearLayout.LayoutParams(0,-1,1));
        }
        root.addView(controls,new LinearLayout.LayoutParams(-1,0,1));
        UiDialog.style(this,controls);
        setContentView(root);
        GlassTheme.bindActivity(this);
    }
    protected void onStart(){super.onStart();update.run();}
    protected void onStop(){title.removeCallbacks(update);super.onStop();}
}
