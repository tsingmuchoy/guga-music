package com.guga.music;

interface LyricsProvider {
    Lyrics.LrcPack fetch(Track track,Lyrics.Hints hints,int alternate) throws Exception;

    static LyricsProvider forKey(String key) {
        switch(key) {
            case "qq": return Lyrics::qqLyrics;
            case "netease": return Lyrics::neteaseLyrics;
            case "kuwo": return Lyrics::kuwoLyrics;
            case "kugou": return Lyrics::kugouLyrics;
            case "amll": return Lyrics::amllLyrics;
            case "lrclib": return (t,h,a)->{
                String lrc=Lyrics.lrclibLyrics(t,h,a);
                return lrc==null?null:new Lyrics.LrcPack(lrc);
            };
            default: return (t,h,a)->null;
        }
    }
}
