package com.coursehub.backend.core;

import java.util.List;

/**
 * 智慧树视频上报加密（对应 Python zhs/crypto.py encode_ev）。
 * data 用 ';' 连成串，逐字符 XOR 循环 key，hex 取末4位拼接。
 */
public final class EvEncode {
    private final String key;
    private int ki = 0;

    public EvEncode(String key) { this.key = key; }

    public String encode(List<Object> data) {
        ki = 0;
        StringBuilder sb = new StringBuilder();
        StringBuilder raw = new StringBuilder();
        for (int i = 0; i < data.size(); i++) {
            if (i > 0) raw.append(';');
            raw.append(String.valueOf(data.get(i)));
        }
        String s = raw.toString();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            int kc = key.charAt(ki % key.length());
            ki++;
            String hex = Integer.toHexString(c ^ kc);
            if (hex.length() < 2) hex = "0" + hex;
            if (hex.length() > 4) hex = hex.substring(hex.length() - 4);
            sb.append(hex);
        }
        return sb.toString();
    }
}
