package com.guga.music;

import org.json.JSONArray;
import org.json.JSONObject;
import java.util.*;

final class VideoReplies {
    final List<String> rows = new ArrayList<>();
    String next = "";

    // BV and AV are two representations of the same public video ID.
    // Decode locally so a separate video-detail request cannot block comments.
    static long aid(String key) {
        String bv = key == null ? "" : Track.video(key);
        if (bv.length()!=12 || !bv.startsWith("BV1")) return 0;
        String digits="FcwAPNKTMug3GV5Lj7EJnHpWsx4tb8haYeviqBz6rkCy12mUSDQX9RdoZf";
        long n=0;
        for(int i:new int[]{9,7,5,6,4,8,3,10,11}) {
            int d=digits.indexOf(bv.charAt(i));
            if(d<0) return 0;
            n=n*58+d;
        }
        if((n>>>51)!=1) return 0;
        return (n & ((1L<<51)-1)) ^ 23442827791579L;
    }

    static Map<String,String> query(long aid,String offset) throws Exception {
        Map<String,String> p=new HashMap<>();
        p.put("type","1");
        p.put("oid",Long.toString(aid));
        p.put("mode","3");
        p.put("plat","1");
        p.put("web_location","1315875");
        if(offset.isEmpty()) p.put("seek_rpid","");
        p.put("pagination_str",new JSONObject().put("offset",offset).toString());
        return p;
    }

    static String reason(int code) {
        switch(code) {
            case -101: return "请先登录 B 站或重新登录";
            case -352: case -412: case -509: case -799: return "B 站暂时限制请求，请稍后再试";
            case -403: return "B 站拒绝访问，请重试或在 B 站查看";
            case 12002: return "该视频已关闭评论";
            default: return "B 站评论请求失败";
        }
    }

    static VideoReplies parse(JSONObject response,String offset) throws Exception {
        int code=response.getInt("code");
        if(code!=0) throw new Failure(reason(code)+"（"+code+"）");
        JSONObject data=response.getJSONObject("data");
        JSONObject cursor=data.optJSONObject("cursor");
        JSONArray replies=data.optJSONArray("replies");
        VideoReplies page=new VideoReplies();
        if(replies!=null) for(int i=0;i<replies.length();i++) {
            JSONObject r=replies.optJSONObject(i);
            if(r==null) continue;
            JSONObject user=r.optJSONObject("member"), body=r.optJSONObject("content");
            if(body==null) continue;
            String message=body.isNull("message")?"":body.optString("message","").trim();
            if(message.isEmpty() && body.optJSONArray("pictures")!=null) message="[图片]";
            if(message.isEmpty()) continue;
            String name=user==null?"匿名":user.optString("uname","匿名");
            page.rows.add(name+"   ·   "+r.optInt("like")+" 赞"+"\n"+message);
        }
        if(page.rows.isEmpty() && (cursor==null || cursor.optLong("all_count",-1)!=0
                || !cursor.optBoolean("is_end") || !offset.isEmpty()
                || (replies!=null && replies.length()>0)))
            throw new Failure("B 站未返回可显示的评论，请重试或在 B 站查看");
        if(cursor!=null && !cursor.optBoolean("is_end") && !page.rows.isEmpty()) {
            JSONObject pagination=cursor.optJSONObject("pagination_reply");
            if(pagination!=null && !pagination.isNull("next_offset")) {
                String next=pagination.optString("next_offset","");
                if(!next.equals(offset)) page.next=next;
            }
        }
        return page;
    }

    static final class Failure extends Exception {
        Failure(String message) { super(message); }
    }
}
