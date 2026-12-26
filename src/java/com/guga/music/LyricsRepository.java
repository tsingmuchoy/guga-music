package com.guga.music;

import android.content.Context;
import android.net.ConnectivityManager;
import java.io.File;

final class LyricsRepository {
    final File folder, lyrics, miss;
    LyricsRepository(Context c,String key) {
        folder=new File(c.getFilesDir(),"lyrics_v5");
        if(!folder.exists()) folder.mkdirs();
        lyrics=new File(folder,key+".lrc");
        miss=new File(folder,key+".none");
    }
    boolean blocked() throws Exception {
        return miss.exists() && RetryPolicy.blocked(System.currentTimeMillis()-miss.lastModified(),
                Lyrics.readFile(miss).trim());
    }
    void recordMiss(Context c,long retry) {
        try {
            ConnectivityManager cm=(ConnectivityManager)c.getSystemService(Context.CONNECTIVITY_SERVICE);
            if(cm==null || cm.getActiveNetwork()==null || retry<=0) return;
            Lyrics.writeFile(miss,retry==RetryPolicy.EMPTY?"empty":retry==RetryPolicy.TIMEOUT?"timeout":"error");
            Lyrics.trimLyricsDir(miss);
        } catch(Exception ignored) {}
    }
}
