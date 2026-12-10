package com.coursehub.backend.platform;

import com.coursehub.backend.core.Json;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/**
 * 学习通加密字体解码（移植自 XueXiTong-Plus api/cxsecret_font.py + font_decoder.py）。
 * TTF glyf 字形轮廓 MD5 → font_map_table.json 反查真实字符 → 康熙部首替换。
 * hash 算法已用 fontTools 对照验证（y 坐标必须用独立变量累加）。
 */
public final class FontDecoder {
    private final Map<String, String> hashToChar = new HashMap<>();
    private final Map<String, String> glyphHash = new HashMap<>();
    private final boolean available;

    private static final String KX_RADICALS =
            "⼀⼁⼂⼃⼄⼅⼆⼇⼈⼉⼊⼋⼌⼍⼎⼏⼐⼑⼒⼓⼔⼕⼖⼗⼘⼙⼚⼛⼜⼝⼞⼟⼠⼡⼢⼣⼤⼥⼦⼧⼨⼩⼪⼫⼬⼭⼮⼯⼰⼱⼲⼳⼴⼵⼶⼷⼸⼹⼺⼻⼼⼽⼾⼿⽀⽁⽂⽃⽄⽅⽆⽇⽈⽉⽊⽋⽌⽍⽎⽏⽐⽑⽒⽓⽔⽕⽖⽗⽘⽙⽚⽛⽜⽝⽞⽟⽠⽡⽢⽣⽤⽥⽦⽧⽨⽩⽪⽫⽬⽭⽮⽯⽰⽱⽲⽳⽴⽵⽶⽷⽸⽹⽺⽻⽼⽽⽾⽿⾀⾁⾂⾃⾄⾅⾆⾇⾈⾉⾊⾋⾌⾍⾎⾏⾐⾑⾒⾓⾔⾕⾖⾗⾘⾙⾚⾛⾜⾝⾞⾟⾠⾡⾢⾣⾤⾥⾦⾧⾨⾩⾪⾫⾬⾭⾮⾯⾰⾱⾲⾳⾴⾵⾶⾷⾸⾹⾺⾻⾼髙⾽⾾⾿⿀⿁⿂⿃⿄⿅⿆⿇⿈⿉⿊⿋⿌⿍⿎⿏⿇⿑⿒⿓⿔⿕⺠⻬⻩⻢⻜⻅⺟⻓";
    private static final String KX_CHARS =
            "一丨丶丿乙亅二亠人儿入八冂冖冫几凵刀力勹匕匚匸十卜卩厂厶又口囗土士夂夊夕大女子宀寸小尢尸屮山巛工己巾干幺广廴廾弋弓彐彡彳心戈戶手支攴文斗斤方无日曰月木欠止歹殳毋比毛氏气水火爪父爻爿片牙牛犬玄玉瓜瓦甘生用田疋疒癶白皮皿目矛矢石示禸禾穴立竹米糸缶网羊羽老而耒耳聿肉臣自至臼舌舛舟艮色艸虍虫血行衣襾見角言谷豆豕豸貝赤走足身車辛辰辵邑酉采里金長門阜隶隹雨青非面革韋韭音頁風飛食首香馬骨高高髟鬥鬯鬲鬼魚鳥鹵鹿麥麻黃黍黑黹黽鼎鼓鼠鼻齊齒龍龜龠民齐黄马飞见母长";

    private static final java.util.regex.Pattern STYLE_RE = java.util.regex.Pattern.compile(
            "(?s)<style[^>]*id=[\"']cxSecretStyle[\"'][^>]*>(.*?)</style>");
    private static final java.util.regex.Pattern B64_RE = java.util.regex.Pattern.compile("base64,([\\w\\W]+?)['\")]");

    public FontDecoder(String html) {
        // 加载映射表
        try (var in = FontDecoder.class.getResourceAsStream("/font_map_table.json")) {
            if (in != null) {
                Map<String, Object> root = Json.obj(Json.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8)));
                for (var e : root.entrySet()) {
                    String ch = glyphToChar(e.getKey());
                    if (!ch.isEmpty()) hashToChar.put(String.valueOf(e.getValue()), ch);
                }
            }
        } catch (Exception ignored) {}
        // 解析字体
        if (html != null) {
            var sm = STYLE_RE.matcher(html);
            if (sm.find()) {
                var bm = B64_RE.matcher(sm.group(1));
                if (bm.find()) {
                    try {
                        byte[] ttf = Base64.getDecoder().decode(bm.group(1).replaceAll("\\s", ""));
                        parseTTF(ttf);
                    } catch (Exception ignored) {}
                }
            }
        }
        available = !glyphHash.isEmpty() && !hashToChar.isEmpty();
    }

    public boolean available() { return available; }

    public String decode(String text) {
        if (!available || text == null) return text;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            String glyph = "uni" + Integer.toHexString(c).toUpperCase();
            String h = glyphHash.get(glyph);
            String real = h == null ? null : hashToChar.get(h);
            sb.append(real != null ? real : c);
        }
        StringBuilder fin = new StringBuilder();
        for (int i = 0; i < sb.length(); i++) {
            int k = KX_RADICALS.indexOf(sb.charAt(i));
            if (k >= 0 && k < KX_CHARS.length()) fin.append(KX_CHARS.charAt(k));
            else fin.append(sb.charAt(i));
        }
        return fin.toString();
    }

    private static String glyphToChar(String g) {
        try {
            if (g.startsWith("uni")) {
                int cp = Integer.parseInt(g.substring(3), 16);
                if (cp > 0) return new String(Character.toChars(cp));
            }
        } catch (Exception ignored) {}
        return g.length() == 1 ? g : "";
    }

    // ---- TTF 解析 ----
    private void parseTTF(byte[] b) {
        java.util.function.Function<Integer, Integer> u16 = i -> {
            if (i == null || i < 0 || i + 1 >= b.length) return 0;
            return ((b[i] & 0xff) << 8) | (b[i + 1] & 0xff);
        };
        java.util.function.Function<Integer, Integer> i16 = i -> {
            int v = u16.apply(i); return v >= 0x8000 ? v - 0x10000 : v;
        };
        java.util.function.Function<Integer, Integer> u32 = i -> {
            if (i == null || i < 0 || i + 3 >= b.length) return 0;
            return ((b[i]&0xff)<<24)|((b[i+1]&0xff)<<16)|((b[i+2]&0xff)<<8)|(b[i+3]&0xff);
        };
        Map<String, int[]> tables = new HashMap<>();
        int n = u16.apply(4);
        for (int i = 0; i < n; i++) {
            int off = 12 + i * 16;
            if (off + 15 >= b.length) break;
            String tag = new String(b, off, 4, StandardCharsets.ISO_8859_1);
            tables.put(tag, new int[]{u32.apply(off+8), u32.apply(off+12)});
        }
        int[] head = tables.get("head"), loca = tables.get("loca"), glyf = tables.get("glyf"),
                cmap = tables.get("cmap"), maxp = tables.get("maxp");
        if (head == null || loca == null || glyf == null || cmap == null || maxp == null) return;
        int idxFmt = i16.apply(head[0] + 50);
        Map<Integer, Integer> cpGid = parseCmap(b, cmap[0], u16, u32, i16);
        Map<Integer, String> gidName = new HashMap<>();
        for (var e : cpGid.entrySet())
            gidName.put(e.getValue(), "uni" + Integer.toHexString(e.getKey()).toUpperCase());
        int nGlyphs = u16.apply(maxp[0] + 4);
        for (int gid = 0; gid < nGlyphs; gid++) {
            String name = gidName.get(gid);
            if (name == null) continue;
            int start = idxFmt == 0 ? u16.apply(loca[0]+gid*2)*2 : u32.apply(loca[0]+gid*4);
            int end = idxFmt == 0 ? u16.apply(loca[0]+(gid+1)*2)*2 : u32.apply(loca[0]+(gid+1)*4);
            if (end <= start) continue;
            String h = glyphHash(b, glyf[0]+start, u16, i16);
            if (!h.isEmpty()) glyphHash.put(name, h);
        }
    }

    private Map<Integer, Integer> parseCmap(byte[] b, int off,
            java.util.function.Function<Integer, Integer> u16, java.util.function.Function<Integer, Integer> u32,
            java.util.function.Function<Integer, Integer> i16) {
        Map<Integer, Integer> out = new HashMap<>();
        int n = u16.apply(off+2), best = -1;
        for (int i = 0; i < n; i++) {
            int p = u16.apply(off+4+i*8), e = u16.apply(off+6+i*8), o = u32.apply(off+8+i*8);
            int f = u16.apply(off+o);
            if (f == 12 && p == 3 && e == 10) { parseCmap12(off+o, out, u32); return out; }
            if (f == 4 && (p == 3 || p == 0)) {
                if (p == 3 && e == 1) { best = off+o; break; }
                if (best < 0) best = off+o;
            }
        }
        if (best >= 0) {
            int seg2 = u16.apply(best+6), seg = seg2/2;
            int endBase = best+14, startBase = endBase+seg2+2;
            int deltaBase = startBase+seg2, rangeBase = startBase+seg2*2;
            for (int i = 0; i < seg; i++) {
                int end = u16.apply(endBase+i*2), start = u16.apply(startBase+i*2);
                int delta = i16.apply(deltaBase+i*2), ro = u16.apply(rangeBase+i*2);
                if (start > end) continue;
                for (int c = start; c <= end && c != 0xFFFF; c++) {
                    int gid = 0;
                    if (ro == 0) gid = (c + delta) & 0xFFFF;
                    else {
                        int g = u16.apply(rangeBase+i*2+ro+(c-start)*2);
                        if (g != 0) gid = (g + delta) & 0xFFFF;
                    }
                    if (gid > 0) out.put(c, gid);
                }
            }
        }
        return out;
    }

    private void parseCmap12(int off, Map<Integer, Integer> out, java.util.function.Function<Integer, Integer> u32) {
        int n = u32.apply(off+12);
        for (int i = 0; i < n; i++) {
            int p = off+16+i*12;
            int start = u32.apply(p), end = u32.apply(p+4), gid = u32.apply(p+8);
            for (int c = start; c <= end && c-start < 65535; c++) out.put(c, gid+(c-start));
        }
    }

    private String glyphHash(byte[] b, int off, java.util.function.Function<Integer, Integer> u16,
                             java.util.function.Function<Integer, Integer> i16) {
        int contours = i16.apply(off);
        if (contours <= 0) return "";
        int[] endPts = new int[contours]; int maxEnd = 0;
        for (int i = 0; i < contours; i++) { endPts[i] = u16.apply(off+10+i*2); maxEnd = Math.max(maxEnd, endPts[i]); }
        int nPts = maxEnd+1;
        int il = off+10+contours*2, instrLen = u16.apply(il), flagOff = il+2+instrLen;
        int[] flags = new int[nPts]; int p = flagOff;
        for (int i = 0; i < nPts;) {
            if (p >= b.length) break;
            int f = b[p++] & 0xff; flags[i++] = f;
            if ((f & 0x08) != 0) { int rep = b[p++] & 0xff; for (int r = 0; r < rep && i < nPts; r++) flags[i++] = f; }
        }
        int[] xs = new int[nPts], ys = new int[nPts];
        int x = 0;
        for (int i = 0; i < nPts; i++) {
            int f = flags[i];
            if ((f & 0x02) != 0) { int dx = b[p++] & 0xff; x += ((f & 0x10) != 0) ? dx : -dx; }
            else if ((f & 0x10) == 0) { x += i16.apply(p); p += 2; }
            xs[i] = x;
        }
        int y = 0; // 独立变量（关键 bug 点：不能用 x）
        for (int i = 0; i < nPts; i++) {
            int f = flags[i];
            if ((f & 0x04) != 0) { int dy = b[p++] & 0xff; y += ((f & 0x20) != 0) ? dy : -dy; }
            else if ((f & 0x20) == 0) { y += i16.apply(p); p += 2; }
            ys[i] = y;
        }
        StringBuilder sb = new StringBuilder();
        int last = 0;
        for (int c = 0; c < contours; c++) {
            for (int j = last; j <= endPts[c] && j < nPts; j++)
                sb.append(xs[j]).append(ys[j]).append(flags[j] & 1);
            last = endPts[c] + 1;
        }
        try {
            byte[] md = MessageDigest.getInstance("MD5").digest(sb.toString().getBytes(StandardCharsets.UTF_8));
            StringBuilder h = new StringBuilder(); for (byte bb : md) h.append(String.format("%02x", bb & 0xff));
            return h.toString();
        } catch (Exception e) { return ""; }
    }
}
