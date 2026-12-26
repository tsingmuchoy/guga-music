package com.guga.music;

import android.media.*;
import android.os.*;
import java.util.Map;

/** The service owns the active player. This class owns only its pending successor. */
final class PlaybackEngine {
    private final PlayerService owner;
    private final Handler main = new Handler(Looper.getMainLooper());
    private MediaPlayer current, pending;
    private NextTrack candidate;
    private boolean ready, started, linked;
    private int fadeMs;

    PlaybackEngine(PlayerService owner) { this.owner=owner; }

    static AudioAttributes attributes() {
        return new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build();
    }

    static float incoming(int remaining, int duration) {
        return duration<=0 ? 1f : Math.max(0f,Math.min(1f,1f-remaining/(float)duration));
    }

    void prepare(MediaPlayer active, NextTrack next, Map<String,String> headers, int fade) {
        cancel();
        try {
            current=active;
            candidate=next;
            fadeMs=fade;
            pending=new MediaPlayer();
            pending.setAudioAttributes(attributes());
            pending.setWakeMode(owner,PowerManager.PARTIAL_WAKE_LOCK);
            pending.setOnErrorListener((p,w,x)->{ if(p==pending) cancel(); return true; });
            pending.setOnPreparedListener(p->{
                if(p!=pending) return;
                if(!owner.canTransition(candidate)) { cancel(); return; }
                try {
                    ready=true;
                    if(fadeMs==0) {
                        current.setNextMediaPlayer(p);
                        linked=true;
                    } else {
                        fadeMs=Math.min(fadeMs,p.getDuration()/2);
                        if(fadeMs<=0) { cancel(); return; }
                    }
                    main.post(tick);
                } catch(RuntimeException ex) { cancel(); }
            });
            pending.setDataSource(owner,android.net.Uri.parse(next.urls[0]),headers);
            pending.prepareAsync();
        } catch(Exception e) { cancel(); }
    }

    private final Runnable tick=new Runnable() {
        public void run() {
            if(!ready || !owner.canTransition(candidate)) { cancel(); return; }
            try {
                int remaining=current.getDuration()-current.getCurrentPosition();
                if(!linked && remaining<=fadeMs && current.isPlaying()) {
                    float gain=incoming(remaining,fadeMs);
                    pending.setVolume(gain,gain);
                    if(!started) { pending.start(); started=true; }
                    current.setVolume(1f-gain,1f-gain);
                }
                main.postDelayed(this,started?40:180);
            } catch(RuntimeException e) { cancel(); }
        }
    };

    MediaPlayer take(NextTrack expected) {
        if(!ready || expected!=candidate || !owner.canTransition(candidate)) return null;
        try {
            pending.setVolume(1,1);
            if(!pending.isPlaying()) pending.start();
            MediaPlayer result=pending;
            pending=null;
            clear();
            return result;
        } catch(RuntimeException e) { cancel(); return null; }
    }

    void cancel() {
        if(linked) try { current.setNextMediaPlayer(null); } catch(RuntimeException ignored) {}
        if(started) try { current.setVolume(1,1); } catch(RuntimeException ignored) {}
        if(pending!=null) {
            MediaPlayer old=pending;
            pending=null;
            old.release();
        }
        clear();
    }

    private void clear() {
        main.removeCallbacks(tick);
        current=null;
        candidate=null;
        started=ready=linked=false;
    }
}
