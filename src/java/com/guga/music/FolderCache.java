package com.guga.music;

import java.util.*;

final class FolderCache {
    private final LinkedHashMap<Long,List<Track>> recent = new LinkedHashMap<>();
    void put(long id,List<Track> tracks) {
        recent.remove(id);
        recent.put(id,new ArrayList<>(tracks));
        if (recent.size()>4) recent.remove(recent.keySet().iterator().next());
    }
    List<Track> get(long id) { return recent.get(id); }
    void clear() { recent.clear(); }
}
