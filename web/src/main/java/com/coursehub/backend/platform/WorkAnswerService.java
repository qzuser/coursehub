package com.coursehub.backend.platform;

import com.coursehub.backend.core.BankClient;
import com.coursehub.backend.core.Http;
import com.coursehub.backend.core.Json;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.BiConsumer;

/**
 * 学习通章节检测（workid）自动答题——对标 XueXiTong-Plus study_work + _fill_answers。
 * 取题目页 → 题库/手动/AI 查答案 → POST 提交。
 */
public final class WorkAnswerService {
    private final Http http;
    private final BankClient bank;
    private final AiAnswerClient ai;
    private final com.coursehub.backend.core.ManualBank manual;
    private final BiConsumer<String, String> log;
    private java.util.function.Consumer<Map<String, Object>> preview = null;

    public WorkAnswerService(Http http, BankClient bank, AiAnswerClient ai,
                             com.coursehub.backend.core.ManualBank manual, BiConsumer<String, String> log) {
        this.http = http; this.bank = bank; this.ai = ai; this.manual = manual; this.log = log;
    }
    public void setPreviewSink(java.util.function.Consumer<Map<String, Object>> p) { this.preview = p; }

    private record Q(String id, String code, String title, List<String> opts) {}
    private static int qtype(String code) { return switch (code == null ? "" : code) {
        case "0" -> 1; case "1" -> 2; case "2" -> 3; case "3" -> 14; default -> 1; }; }

    /** 答一道章节检测。返回 true=提交成功/已通过。 */
    public boolean answer(String courseId, String clazzId, String cpi, String knowledgeid,
                          String ktoken, String jobid, String enc, String name, String workId) {
        try {
            String wid = (workId == null || workId.isEmpty()) ? jobid.replace("work-", "") : workId;
            StringBuilder u = new StringBuilder("https://mooc1.chaoxing.com/mooc-ans/api/work")
                    .append("?api=1&workId=").append(enc(wid))
                    .append("&jobid=").append(enc(jobid)).append("&originJobId=").append(enc(jobid))
                    .append("&needRedirect=true&skipHeader=true")
                    .append("&knowledgeid=").append(enc(knowledgeid))
                    .append("&ktoken=").append(enc(ktoken))
                    .append("&cpi=").append(enc(cpi))
                    .append("&ut=s&clazzId=").append(enc(clazzId))
                    .append("&type=&enc=").append(enc(enc == null ? "" : enc))
                    .append("&mooc2=1&courseid=").append(enc(courseId));
            Http.Resp resp = http.get(u.toString(), Map.of("Referer", "https://mooc1.chaoxing.com/"));
            if (!resp.ok()) return false;
            String html = resp.body();
            if (html.contains("教师未创建完成") || html.contains("已批阅")) return true;
            Document doc = Jsoup.parse(html);
            Element form = doc.selectFirst("form");
            if (form == null) return true;
            Map<String, String> fields = new LinkedHashMap<>();
            for (Element input : form.select("input[name]")) {
                String n = input.attr("name");
                if (n.contains("answer")) continue;
                fields.put(n, input.attr("value"));
            }
            FontDecoder decoder = new FontDecoder(html);
            List<Q> qs = new ArrayList<>();
            for (Element div : form.select("div.singleQuesId")) {
                Element timu = div.selectFirst("div.TiMu");
                String code = timu == null ? "" : timu.attr("data");
                String qid = div.attr("data"); if (qid.isEmpty()) continue;
                Element titleEl = div.selectFirst("div.Zy_TItle");
                String title = titleEl == null ? "" : clean(titleEl.text());
                if (decoder.available()) title = decoder.decode(title);
                List<String> opts = new ArrayList<>();
                Element ul = div.selectFirst("ul");
                if (ul != null) for (Element li : ul.select("li")) {
                    String o = li.attr("aria-label"); if (o.isEmpty()) o = li.text();
                    o = clean(o); if (decoder.available()) o = decoder.decode(o);
                    if (o.endsWith("选择")) o = o.substring(0, o.length() - 2).trim();
                    if (!o.isEmpty()) opts.add(o);
                }
                qs.add(new Q(qid, code, title, opts));
            }
            if (qs.isEmpty()) return true;
            log.accept("info", "章节检测「" + name + "」共 " + qs.size() + " 题");
            // 查答案：题库 → 手动 → AI
            String[] raw = new String[qs.size()];
            List<AiAnswerClient.Q> aiQs = new ArrayList<>();
            List<Integer> aiIdx = new ArrayList<>();
            for (int i = 0; i < qs.size(); i++) {
                Q q = qs.get(i);
                raw[i] = bank.query(q.title(), qtype(q.code()));
                if (raw[i].isEmpty() && manual != null) raw[i] = manual.get(q.title());
                if (raw[i].isEmpty()) { aiIdx.add(i); aiQs.add(new AiAnswerClient.Q(q.code(), q.title(), q.opts())); }
            }
            if (ai != null && ai.available() && !aiQs.isEmpty()) {
                log.accept("info", "题库未命中 " + aiQs.size() + " 题，交 AI 作答");
                List<String> aiAns = ai.answer(aiQs);
                for (int k = 0; k < aiIdx.size() && k < aiAns.size(); k++)
                    if (aiAns.get(k) != null && !aiAns.get(k).isEmpty()) raw[aiIdx.get(k)] = aiAns.get(k);
            }
            // 预览
            if (preview != null) {
                List<Map<String, Object>> pq = new ArrayList<>();
                for (int i = 0; i < qs.size(); i++) pq.add(Json.map("title", qs.get(i).title(), "answer", raw[i] == null ? "" : raw[i]));
                preview.accept(Json.map("title", name, "total", qs.size(), "questions", pq, "phase", "已填答案"));
            }
            // 组答案（AI 返回的是选项内容，需映射到表单的 option id；这里沿用文本，学习通一般接受文本）
            List<String> ids = new ArrayList<>();
            for (int i = 0; i < qs.size(); i++) {
                Q q = qs.get(i);
                String ans = raw[i] == null ? "" : raw[i].trim();
                if (ans.isEmpty()) ans = randomAns(q);
                else ans = mapAnswer(ans, q);
                fields.put("answer" + q.id(), ans);
                fields.put("answertype" + q.id(), q.code());
                ids.add(q.id());
            }
            fields.put("answerwqbid", String.join(",", ids) + ",");
            fields.put("pyFlag", ""); // 提交
            StringBuilder body = new StringBuilder();
            for (var e : fields.entrySet()) {
                if (body.length() > 0) body.append('&');
                body.append(enc(e.getKey())).append('=').append(enc(e.getValue()));
            }
            Http.Resp sub = http.postForm("https://mooc1.chaoxing.com/mooc-ans/work/addStudentWorkNew", body.toString(), Map.of(
                    "X-Requested-With", "XMLHttpRequest", "Origin", "https://mooc1.chaoxing.com",
                    "Referer", "https://mooc1.chaoxing.com/"));
            boolean ok = sub.ok() && (sub.body().contains("\"status\":true") || sub.body().contains("\"status\":1") || sub.body().contains("成功"));
            log.accept(ok ? "ok" : "warn", "章节检测「" + name + "」提交" + (ok ? "成功" : "失败：" + brief(sub.body())));
            return ok;
        } catch (Exception e) {
            log.accept("warn", "章节检测异常 " + name + "：" + e.getMessage());
            return false;
        }
    }

    private static String mapAnswer(String ans, Q q) {
        // 题库/AI 返回选项内容或字母：转成选项序号（学习通表单按选项 id 提交，这里用字母映射）
        String a = ans.trim();
        if (a.length() == 1 && a.charAt(0) >= 'A' && a.charAt(0) <= 'Z') return a;
        for (int i = 0; i < q.opts().size(); i++) {
            String o = q.opts().get(i).replaceAll("^[A-Z]\\s*", "").trim();
            if (!o.isEmpty() && (o.equals(a) || o.contains(a) || a.contains(o))) return String.valueOf((char)('A' + i));
        }
        return a;
    }
    private static String randomAns(Q q) { return q.opts().isEmpty() ? "A" : "A"; }
    private static String clean(String s) { return s == null ? "" : s.replaceAll("[\\r\\t\\n]", "").trim(); }
    private static String brief(String s) { return s == null ? "" : s.substring(0, Math.min(120, s.length())); }
    private static String enc(String s) { try { return URLEncoder.encode(s == null ? "" : s, StandardCharsets.UTF_8); } catch (Exception e) { return ""; } }
}
