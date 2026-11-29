package com.coursehub.backend;

import com.coursehub.backend.core.*;
import java.nio.file.Path;

/** 后端自检：直接调 Java 后端，打印真实登录态与课程（对应 Python tools/check_ui.py）。 */
public class BackendCheck {
    public static void main(String[] args) throws Exception {
        Path root = Path.of(args.length > 0 ? args[0] : System.getProperty("user.dir"));
        Backend backend = new Backend(root, (level, msg) ->
                System.out.printf("[%s] %s%n", level.toUpperCase(), msg));

        System.out.println("ROOT = " + root.toAbsolutePath());
        System.out.println("=== 登录态 ===");
        Profiles.LoginStatus st = backend.loginStatus();
        System.out.printf("智慧树=%s 智慧职教=%s 学习通=%s%n",
                st.zhs(), st.icve(), st.chaoxing());

        System.out.println("=== 课程（deep=详情）===");
        for (String p : new String[]{"zhs", "icve", "chaoxing"}) {
            try {
                var rows = backend.courses(p, true);
                System.out.printf("%s：%d 门%n", p, rows.size());
                for (var r : rows) {
                    System.out.printf("   - %s | %s | %d/%d%n", r.name(), r.status(), r.done(), r.total());
                }
            } catch (Exception e) {
                System.out.printf("%s：失败 %s: %s%n", p,
                        e.getClass().getSimpleName(), e.getMessage());
            }
        }
        System.out.println("=== 作业扫描 ===");
        for (var h : backend.homework("")) {
            System.out.printf("   [%s] %s | %s | %s%n", h.platform(), h.course(), h.name(), h.state());
        }
        System.out.println("=== 账号验证 ===");
        for (var row : backend.verifyAllAccounts()) {
            System.out.println("   " + row);
        }
    }
}
