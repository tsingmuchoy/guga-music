package com.guga.music;

import android.media.*;
final class AudioFocusManager {
    private AudioFocusRequest request;
    boolean acquire(AudioManager audio, AudioManager.OnAudioFocusChangeListener callback) {
        if(audio==null) return false;
        if(request==null) request=new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(PlaybackEngine.attributes())
                .setOnAudioFocusChangeListener(callback).build();
        return audio.requestAudioFocus(request)==AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
    }
    void abandon(AudioManager audio) {
        if(audio!=null && request!=null) audio.abandonAudioFocusRequest(request);
    }
}
