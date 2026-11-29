package com.coursehub.backend.core;

import java.nio.file.Path;

/** 独立启动 REST API（无界面）。用法：ApiMain [root] [port] */
public final class ApiMain {
    public static void main(String[] args) throws Exception {
        Path root = Path.of(args.length > 0 ? args[0] : System.getProperty("user.dir"));
        int port = args.length > 1 ? Integer.parseInt(args[1]) : 8765;
        Backend backend = new Backend(root, (level, msg) ->
                System.out.printf("[%s] %s%n", level.toUpperCase(), msg));
        ApiServer api = new ApiServer(backend);
        api.start(port);
        System.out.println("CourseHub API listening on http://127.0.0.1:" + port);
        Runtime.getRuntime().addShutdownHook(new Thread(api::stop));
        Thread.currentThread().join();
    }
}
