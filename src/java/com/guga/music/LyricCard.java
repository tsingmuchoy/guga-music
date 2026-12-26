package com.guga.music;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.net.Uri;
import android.text.*;
import java.io.*;

final class LyricCard {
    static final int SAVE=8245;
    static void request(LyricsActivity a,Track t,String words) {
        a.cardText=words;
        a.cardTitle=Lyrics.displayName(a,t)+" · "+Lyrics.displayArtist(a,t);
        a.cardCover=t.cover;
        Intent it=new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("image/png")
            .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE,"Apollo.png");
        try { a.startActivityForResult(it,SAVE); }
        catch(ActivityNotFoundException e) { ListeningTools.toast(a,"未找到系统文件选择器"); }
    }
    static void save(LyricsActivity a,Uri uri) {
        String words=a.cardText, title=a.cardTitle;
        if(words==null) { ListeningTools.toast(a,"请重新选择歌词"); return; }
        ThemeUtil.Def theme=ThemeUtil.effective(a);
        int accent=ThemeUtil.color(a,R.attr.gAccent), text=ThemeUtil.color(a,R.attr.gTextPri);
        ImgLoader.loadBitmap(a.cardCover,cover->ListeningTools.IO.execute(()->{
            try {
                Bitmap out=Bitmap.createBitmap(1080,1350,Bitmap.Config.ARGB_8888);
                Canvas c=new Canvas(out);
                Paint p=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
                p.setShader(new LinearGradient(0,0,1080,1350,theme.surface,theme.bg,Shader.TileMode.CLAMP));
                c.drawPaint(p);
                p.setShader(null);
                if(cover!=null && !cover.isRecycled()) {
                    int x=cover.getWidth()/2,y=cover.getHeight()/2,r=Math.min(x,y);
                    c.drawBitmap(cover,new Rect(x-r,y-r,x+r,y+r),new Rect(92,98,356,362),p);
                }
                p.setColor(accent);
                p.setTextSize(42);
                c.drawText("APOLLO",808,156,p);
                draw(c,words,92,464,60,8,text);
                draw(c,title,92,1140,34,2,accent);
                try(OutputStream stream=a.getContentResolver().openOutputStream(uri,"wt")) {
                    if(!out.compress(Bitmap.CompressFormat.PNG,100,stream)) throw new IOException();
                } finally { out.recycle(); }
                a.runOnUiThread(()->{
                    if(!ListeningTools.alive(a)) return;
                    Intent send=new Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM,uri)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    a.startActivity(Intent.createChooser(send,"分享歌词卡片"));
                });
            } catch(Exception e) { a.runOnUiThread(()->ListeningTools.toast(a,"生成卡片失败")); }
        }));
    }
    private static void draw(Canvas c,String text,int x,int y,int size,int lines,int color) {
        TextPaint p=new TextPaint(Paint.ANTI_ALIAS_FLAG);
        p.setTextSize(size);
        p.setColor(color);
        StaticLayout layout=StaticLayout.Builder.obtain(text,0,text.length(),p,896)
            .setEllipsize(TextUtils.TruncateAt.END).setMaxLines(lines).build();
        c.save();
        c.translate(x,y);
        layout.draw(c);
        c.restore();
    }
}
