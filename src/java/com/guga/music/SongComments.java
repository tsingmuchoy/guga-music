package com.guga.music;

import android.app.*;
import android.content.*;
import android.widget.*;
import java.util.ArrayList;

/** Read-only comments. A page belongs to the song originally selected. */
final class SongComments {
    static void open(Activity a,Track t) {
        ArrayList<String> offsets=new ArrayList<>();
        offsets.add("");
        show(a,t,offsets);
    }

    private static void show(Activity a,Track t,ArrayList<String> offsets) {
        int page=offsets.size();
        String offset=offsets.get(page-1);
        String[] next={""};
        TextView body=new TextView(a);
        body.setTextSize(15);
        body.setLineSpacing(3f,1.15f);
        body.setTextIsSelectable(true);
        body.setText("正在加载评论…");
        UiDialog.Panel d=new UiDialog.Panel(a,"视频评论 · 第 "+page+" 页")
            .setView(body).setNegativeButton("关闭",null)
            .setNeutralButton(page>1?"上一页":"去 B 站",(dialog,i)->{
                if(page>1) { offsets.remove(page-1); show(a,t,offsets); }
                else try {
                    a.startActivity(new Intent(Intent.ACTION_VIEW,android.net.Uri.parse(
                        "https://www.bilibili.com/video/"+android.net.Uri.encode(Track.video(t.bvid))+"/#reply-title")));
                } catch(ActivityNotFoundException ignored) { ListeningTools.toast(a,"没有可打开链接的应用"); }
            }).setPositiveButton("下一页",(dialog,i)->{
                if(!next[0].isEmpty()) offsets.add(next[0]);
                show(a,t,offsets);
            }).show();
        d.setPositiveEnabled(false);
        new BiliApi(a).comments(t.bvid,offset,new BiliApi.Cb<VideoReplies>(){
            public void onOk(VideoReplies result) {
                if(!d.isShowing() || !ListeningTools.alive(a)) return;
                body.setText(result.rows.isEmpty()?"暂无评论":android.text.TextUtils.join("\n\n",result.rows));
                if(!offsets.contains(result.next)) next[0]=result.next;
                d.setPositiveEnabled(!next[0].isEmpty());
            }
            public void onErr(String msg) {
                if(!d.isShowing() || !ListeningTools.alive(a)) return;
                body.setText(msg);
                d.setPositiveText("重试");
                d.setPositiveEnabled(true);
            }
        });
    }
}
