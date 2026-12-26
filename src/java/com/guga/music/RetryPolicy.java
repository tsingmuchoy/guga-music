package com.guga.music;

final class RetryPolicy {
    static final long TIMEOUT=300000L, ERROR=1800000L, EMPTY=259200000L;
    static long failure(long current,Throwable error) {
        for(Throwable t=error;t!=null;t=t.getCause()) {
            if(t instanceof java.net.UnknownHostException || t instanceof java.net.NoRouteToHostException) return 0;
            if(t instanceof java.net.SocketTimeoutException) return Math.min(current,TIMEOUT);
        }
        return Math.min(current,ERROR);
    }
    static boolean blocked(long age,String reason) {
        long ttl="empty".equals(reason)?EMPTY:"timeout".equals(reason)?TIMEOUT:ERROR;
        return age>=0 && age<ttl;
    }
}
