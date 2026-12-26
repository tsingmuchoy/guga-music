package com.guga.music;

import android.app.AlertDialog;
import android.os.*;
import android.text.*;
import android.text.style.ClickableSpan;
import android.view.View;
import android.widget.TextView;
import java.util.List;

/** Audition candidate timestamps against the current queue item, without rebinding it. */
final class LyricPreview {
    private final Handler handler=new Handler(Looper.getMainLooper());
    private final PlayerService service=PlayerService.get();
    private final Track track=service==null?null:service.current();
    private int original=-1;
    private boolean resume;
    private int end;

    private boolean same() {
        return track!=null && PlayerService.get()==service && service.current()==track && service.isPrepared();
    }
    private void stop() {
        handler.removeCallbacksAndMessages(null);
        if(original<0) return;
        if(same()) {
            if(!resume && service.isPlaying()) service.toggle();
            service.seekTo(original);
        }
        original=-1;
    }

    void bind(AlertDialog dialog,TextView view,List<Lyrics.Line> lines,String key) {
        if(!same() || !key.equals(track.bvid)) return;
        view.setLinkTextColor(ThemeUtil.color(view.getContext(),R.attr.gAccent));
        SpannableStringBuilder content=new SpannableStringBuilder("点歌词用当前歌曲试听 8 秒，结束后回到原进度\n\n");
        for(Lyrics.Line line:lines) {
            int start=content.length();
            content.append(line.text);
            if(content.length()>start) content.setSpan(new ClickableSpan(){
                public void onClick(View v) {
                    if(!same()) return;
                    int position=(int)Math.max(0,line.timeMs+Lyrics.offsetOf(service,key));
                    int duration=service.getDuration();
                    if(duration<=0 || position>=duration-1500) return;
                    if(original<0) {
                        resume=service.isPlaying();
                        original=service.getPosition();
                    }
                    handler.removeCallbacksAndMessages(null);
                    service.seekTo(position);
                    if(!service.isPlaying()) service.toggle();
                    end=Math.min(duration-900,position+8000);
                    handler.postDelayed(LyricPreview.this::stop,end-position);
                }
            },start,content.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            content.append('\n');
        }
        view.setText(content);
        view.setMovementMethod(android.text.method.LinkMovementMethod.getInstance());
        dialog.setOnDismissListener(d->stop());
    }
}
