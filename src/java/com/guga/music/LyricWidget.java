package com.guga.music;

import android.app.*;
import android.appwidget.*;
import android.content.*;
import android.widget.RemoteViews;

public final class LyricWidget extends AppWidgetProvider {
    private static String title="Apollo", line="点此打开播放器";
    public void onUpdate(Context c,AppWidgetManager m,int[] ids) { draw(c,m,ids); }
    static void show(Context c,String name,String words) {
        if(title.equals(name) && line.equals(words)) return;
        title=name==null?"Apollo":name;
        line=words==null?"":words;
        try {
            AppWidgetManager m=AppWidgetManager.getInstance(c);
            int[] ids=m.getAppWidgetIds(new ComponentName(c,LyricWidget.class));
            if(ids.length>0) draw(c,m,ids);
        } catch(RuntimeException ignored) {}
    }
    private static void draw(Context c,AppWidgetManager m,int[] ids) {
        RemoteViews views=new RemoteViews(c.getPackageName(),R.layout.apollo_lyrics);
        views.setTextViewText(R.id.widgetSong,title);
        views.setTextViewText(R.id.widgetLine,line);
        Intent intent=new Intent(c,PlayerService.get()==null?MainActivity.class:PlayerActivity.class);
        views.setOnClickPendingIntent(R.id.lyricWidget,PendingIntent.getActivity(c,251,intent,
                PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE));
        m.updateAppWidget(ids,views);
    }
}
