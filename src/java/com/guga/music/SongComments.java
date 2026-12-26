package com.guga.music;

import android.app.*;
import android.content.*;
import android.widget.*;
import java.util.List;

/** Read-only comments. A page belongs to the song originally selected. */
final class SongComments {
    static void open(Activity a,Track t,int page) {
        TextView body=new TextView(a);
        body.setPadding(44,30,44,30);
        body.setTextSize(15);
        body.setLineSpacing(3f,1.15f);
        body.setTextIsSelectable(true);
        body.setText("正在加载评论…");
        ScrollView scroll=new ScrollView(a);
        scroll.addView(body);
        AlertDialog d=new AlertDialog.Builder(a).setTitle("视频评论 · 第 "+page+" 页")
            .setView(scroll).setNegativeButton("关闭",null)
            .setNeutralButton(page>1?"上一页":"去 B 站",(dialog,i)->{
                if(page>1) open(a,t,page-1);
                else try {
                    a.startActivity(new Intent(Intent.ACTION_VIEW,android.net.Uri.parse(
                        "https://www.bilibili.com/video/"+android.net.Uri.encode(Track.video(t.bvid))+"/#reply-title")));
                } catch(ActivityNotFoundException ignored) { ListeningTools.toast(a,"没有可打开链接的应用"); }
            }).setPositiveButton("下一页",(dialog,i)->open(a,t,page+1)).show();
        d.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
        new BiliApi(a).comments(t.bvid,page,new BiliApi.Cb<List<String>>(){
            public void onOk(List<String> rows) {
                if(!d.isShowing() || !ListeningTools.alive(a)) return;
                body.setText(rows.isEmpty()?"暂无更多评论":android.text.TextUtils.join("\n\n",rows));
                d.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(rows.size()==20);
            }
            public void onErr(String msg) {
                if(d.isShowing()) body.setText("暂时无法读取评论，可在 B 站查看。");
            }
        });
    }
}
