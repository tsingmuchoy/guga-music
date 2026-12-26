package com.guga.music;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.widget.TextView;

final class OverlayController {
    private final Context app;
    OverlayController(Context c) { app=c; }
    boolean visible(String key,Track track,boolean preview,boolean yielded) {
        return track!=null && !yielded && (GugaApp.startedCount==0 || preview)
                && app.getSharedPreferences("player",0).getBoolean(key,false)
                && android.provider.Settings.canDrawOverlays(app);
    }
    void style(TextView label,int coverColor) {
        if(label==null) return;
        SharedPreferences p=app.getSharedPreferences("player",0);
        label.setTextSize(Math.max(8,Math.min(48,p.getInt("sb_font_sp",13))));
        label.setTextColor(p.getBoolean("sb_follow",true)?coverColor:p.getInt("sb_color",0xff00e676));
        int alpha=Math.max(0,Math.min(100,p.getInt("sb_bg_alpha",0)));
        GradientDrawable bg=new GradientDrawable();
        bg.setColor(Color.argb(alpha*255/100,0,0,0));
        bg.setCornerRadius(999f);
        label.setBackground(bg);
    }
}
