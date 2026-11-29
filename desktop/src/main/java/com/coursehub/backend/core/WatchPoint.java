package com.coursehub.backend.core;

import java.util.ArrayList;
import java.util.List;

/**
 * 智慧树心跳序列（对应 Python zhs/crypto.py WatchPoint）。
 * 初始 [0,1]；add(end,start) 从 start 到 end 每 2 秒一个 gen(i)=i/5+2；get() 逗号拼接。
 */
public final class WatchPoint {
    private final List<Integer> pts = new ArrayList<>(List.of(0, 1));
    private int last = 1;

    public WatchPoint() { this(1); }
    public WatchPoint(int init) { this.last = init <= 0 ? 1 : init; }

    public void add(int end) { add(end, last); }

    public void add(int end, int start) {
        int s = start > 0 ? start : last;
        for (int i = s; i <= end; i += 2) {
            pts.add(i / 5 + 2);
        }
        last = end;
    }

    public void reset() { pts.clear(); pts.add(0); pts.add(1); last = 1; }

    public String get() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < pts.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(pts.get(i));
        }
        return sb.toString();
    }
}
