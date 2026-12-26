package com.guga.music;
import java.util.*;
public class ListeningTest {
    public static void main(String[] args) {
        for (int n : new int[]{1,2,3,7,100,801}) {
            QueueManager m = new QueueManager(new Random(n));
            int at = n / 2;
            for (int round = 0; round < 10; round++) {
                Set<Integer> seen = new HashSet<>();
                if (n == 1 || round == 0) seen.add(at);
                while (seen.size() < n) {
                    int old = at, predicted = m.peek(n, at);
                    at = m.next(n, at);
                    if (at == old || predicted != at || !seen.add(at)) throw new AssertionError();
                    if (m.previous(n, at) != old || m.next(n, old) != at) throw new AssertionError();
                }
            }
            m.insertNext(n,at);
            if (m.next(n+1,at) != at+1 || m.previous(n+1,at+1)!=at) throw new AssertionError();
        }
        System.out.println("QueueManager OK");
        if (RetryPolicy.failure(RetryPolicy.EMPTY,new java.net.SocketTimeoutException())!=300000L
                || RetryPolicy.failure(RetryPolicy.EMPTY,new java.net.UnknownHostException())!=0L
                || RetryPolicy.blocked(300000L,"timeout") || !RetryPolicy.blocked(299999L,"timeout")
                || RetryPolicy.blocked(1800000L,"error") || RetryPolicy.blocked(1800000L,"")
                || RetryPolicy.blocked(259200000L,"empty") || !RetryPolicy.blocked(259199999L,"empty")) throw new AssertionError();
        if (!Track.video("BV123__p456").equals("BV123") || !Track.video("BV123").equals("BV123")) throw new AssertionError();
        FolderCache cache=new FolderCache();
        List<Track> rows=new ArrayList<>(); rows.add(new Track());
        for(long id=0;id<5;id++) cache.put(id,rows);
        rows.clear();
        if(cache.get(0)!=null || cache.get(1).size()!=1) throw new AssertionError();
        cache.clear();
        if(cache.get(1)!=null) throw new AssertionError();
        System.out.println("RetryPolicy, part IDs, folder cache OK");
    }
}
