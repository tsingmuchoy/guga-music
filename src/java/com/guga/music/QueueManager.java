package com.guga.music;

import java.util.*;

/** Caller holds the playback queue lock. All positions refer to the visible list. */
final class QueueManager {
    private final Random random;
    private final ArrayList<Integer> bag = new ArrayList<>();
    private final Deque<Integer> past = new ArrayDeque<>(), future = new ArrayDeque<>();
    private int size, current = -1;
    QueueManager(Random random) { this.random = random; }

    void reset() {
        bag.clear();
        past.clear();
        future.clear();
        current = -1;
    }

    private void sync(int n, int at) {
        if (size == n && current == at) return;
        reset();
        size = n;
        current = at;
        for (int i = 0; i < n; i++) if (i != at) bag.add(i);
        Collections.shuffle(bag, random);
    }

    int peek(int n, int at) {
        sync(n, at);
        if (n < 2) return at;
        if (!future.isEmpty()) return future.peek();
        if (bag.isEmpty()) {
            for (int i = 0; i < n; i++) bag.add(i);
            Collections.shuffle(bag, random);
            if (bag.get(n - 1) == at) Collections.swap(bag, n - 1, random.nextInt(n - 1));
        }
        return bag.get(bag.size() - 1);
    }

    int next(int n, int at) {
        int result = peek(n, at);
        if (n < 2) return result;
        past.push(at);
        if (past.size() > 2000) past.removeLast();
        current = future.isEmpty() ? bag.remove(bag.size() - 1) : future.pop();
        return current;
    }

    int previous(int n, int at) {
        sync(n, at);
        if (past.isEmpty()) return at;
        future.push(at);
        return current = past.pop();
    }

    void insertNext(int oldSize, int at) {
        sync(oldSize, at);
        int pos = at + 1;
        bag.replaceAll(i -> i >= pos ? i + 1 : i);
        for (Deque<Integer> stack : Arrays.asList(past, future)) {
            int count = stack.size();
            while (count-- > 0) {
                int i = stack.removeFirst();
                stack.addLast(i >= pos ? i + 1 : i);
            }
        }
        size++;
        future.push(pos);
    }
}
