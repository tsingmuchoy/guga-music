package com.guga.music;

import java.util.Map;
import java.net.*;
import java.io.*;

/** Short-lived, memory-only prefix, never writes into an active .part file. */
final class NextTrack {
    final Track source;
    final int tier;
    final long born = android.os.SystemClock.elapsedRealtime();
    Track resolved;
    String[] urls;
    volatile boolean cancelled;
    volatile byte[] prefix;
    long length;

    NextTrack(Track source, int tier) { this.source = source; this.tier = tier; }

    boolean valid(Track t, int quality) {
        return !cancelled && source == t && quality == tier
            && android.os.SystemClock.elapsedRealtime() - born < 90000;
    }

    void preload(PlayerService s, boolean audio, Map<String,String> headers) {
        if (source.cid != 0) resolve(s, source, audio, headers);
        else s.getApi().view(source.bvid, new BiliApi.Cb<Track>() {
            public void onOk(Track t) { resolve(s, t, audio, headers); }
            public void onErr(String reason) {}
        });
    }

    private void resolve(PlayerService s, Track t, boolean audio, Map<String,String> headers) {
        if (cancelled || !s.allowWarmup()) return;
        resolved = t;
        s.getApi().playUrl(t, tier, new BiliApi.Cb<String[]>() {
            public void onErr(String reason) {}
            public void onOk(String[] values) {
                if (cancelled || !s.allowWarmup() || values == null || values.length == 0 || values[0] == null) return;
                urls = values;
                if (t.cover != null) ImgLoader.loadBitmap(t.cover, ignored -> {});
                Lyrics.fetchFor(s.getApplicationContext(), t, s.getApi(), ignored -> {});
                if (!s.prepareTransition(NextTrack.this) && audio && !s.isMeteredNet()) new Thread(() -> readPrefix(values[0], headers), "apollo-prefix").start();
            }
        });
    }

    private void readPrefix(String url, Map<String,String> headers) {
        HttpURLConnection c = null;
        try {
            if (cancelled) return;
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(4000);
            c.setReadTimeout(4000);
            for (Map.Entry<String,String> e : headers.entrySet()) c.setRequestProperty(e.getKey(),e.getValue());
            c.setRequestProperty("Range", "bytes=0-524287");
            c.setRequestProperty("Accept-Encoding", "identity");
            if (c.getResponseCode() != 206) return;
            String range = c.getHeaderField("Content-Range");
            if (range == null || !range.matches("bytes 0-524287/[0-9]+")) return;
            length = Long.parseLong(range.substring(range.indexOf('/') + 1));
            if (length <= 524288 || length > 2147483648L) return;
            byte[] bytes = new byte[524288];
            try (InputStream in = c.getInputStream()) {
                for (int pos = 0; pos < bytes.length && !cancelled;) {
                    int n = in.read(bytes,pos,bytes.length-pos);
                    if (n <= 0) return;
                    pos += n;
                }
                if (!cancelled) prefix = bytes;
            }
        } catch (Exception ignored) {
            // Normal stream setup is the fallback.
        } finally { if (c != null) c.disconnect(); }
    }
}
