package com.jamlee.ds4ipad.test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Map;

import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.engine.TestSource;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;

/**
 * Writes one JSON line per JVM case into the same `test-results/v1` file the Python suites write.
 *
 * The runner already knows status and duration; this listener adds the two things JUnit XML cannot
 * carry: which behaviour the case mounts to and which layer it ran in. No report framework is in
 * the path: the file is the contract.
 */
public final class JvmResults implements TestExecutionListener {

    private final Map<String, Long> started = new ConcurrentHashMap<>();
    private final java.util.Set<String> claimed = ConcurrentHashMap.newKeySet();

    @Override
    public void executionStarted(TestIdentifier id) {
        if (id.isTest()) {
            started.put(id.getUniqueId(), System.nanoTime());
        }
    }

    @Override
    public void executionFinished(TestIdentifier id, TestExecutionResult result) {
        if (!id.isTest()) {
            return;
        }
        Long begin = started.remove(id.getUniqueId());
        long ms = begin == null ? 0 : Math.max(0, (System.nanoTime() - begin) / 1_000_000L);

        String status;
        String skip = null;
        String error = null;
        if (result.getStatus() == TestExecutionResult.Status.SUCCESSFUL) {
            status = "passed";
        } else if (result.getStatus() == TestExecutionResult.Status.ABORTED) {
            status = "skipped";
            skip = message(result);
        } else {
            status = "failed";
            error = message(result);
        }
        writeRecord(id, status, ms, skip, error);
    }

    @Override
    public void executionSkipped(TestIdentifier id, String reason) {
        if (id.isTest()) {
            writeRecord(id, "skipped", 0, reason, null);
        }
    }

    private void writeRecord(TestIdentifier id, String status, long ms, String skip, String error) {
        String cls = "";
        String method = "";
        Optional<TestSource> source = id.getSource();
        if (source.isPresent() && source.get() instanceof MethodSource) {
            MethodSource msrc = (MethodSource) source.get();
            cls = msrc.getClassName();
            method = msrc.getMethodName();
        }
        Class<?> type = null;
        try {
            if (!cls.isEmpty()) {
                type = Class.forName(cls);
            }
        } catch (ClassNotFoundException ignored) {
            // A missing class is not a reason to lose the case; the id still carries its name.
        }
        String display = id.getDisplayName();
        String caseId = (cls.isEmpty() ? display : cls + "#" + method);
        // 参数化与动态用例（@ParameterizedTest、@TestFactory）共用一个方法名，只按 类#方法 取
        // case_id 会让六行合成一条：单行变红读成整组失败，跨轮也看不出只有第 5 行坏了。
        // 撞了就补上这一行的显示名；没撞的保持原样，历史库的 key 不会漂。
        if (!claimed.add(caseId)) {
            caseId = caseId + "[" + display + "]";
            claimed.add(caseId);
        }
        String epic = annotation(type, method, Epic.class);
        String feature = annotation(type, method, Feature.class);
        String description = annotation(type, method, Description.class);

        String line = "{"
                + "\"id\":" + json(caseId + "#" + Integer.toHexString(id.getUniqueId().hashCode())) + ","
                + "\"case_id\":" + json(caseId) + ","
                + "\"name\":" + json(display) + ","
                + "\"title\":" + json(display) + ","
                + "\"description\":" + json(description) + ","
                + "\"status\":" + json(status) + ","
                + "\"duration_ms\":" + ms + ","
                + "\"layer\":" + json(layer(epic)) + ","
                + "\"mounts\":" + array(epic, feature) + ","
                + "\"labels\":" + labels(epic, feature) + ","
                + "\"behaviors\":[],"
                + "\"scenarios\":[],"
                + "\"skip_reason\":" + (skip == null ? "null" : json(skip)) + ","
                + "\"attempt\":1,"
                + "\"error\":" + (error == null ? "null" : json(error)) + ","
                + "\"source\":\"junit5\""
                + "}";
        write(line);
    }

    @Override
    public void testPlanExecutionFinished(TestPlan plan) {
        // The file is written as cases finish; nothing to flush.
    }

    private static String annotation(Class<?> type, String method, Class<? extends java.lang.annotation.Annotation> kind) {
        if (type != null) {
            try {
                java.lang.reflect.Method m = type.getDeclaredMethod(method);
                java.lang.annotation.Annotation a = m.getAnnotation(kind);
                if (a != null) {
                    return value(a);
                }
            } catch (NoSuchMethodException ignored) {
                // Parameterized methods keep the source method name; if it is absent, fall through.
            }
            java.lang.annotation.Annotation a = type.getAnnotation(kind);
            if (a != null) {
                return value(a);
            }
        }
        return "";
    }

    private static String value(java.lang.annotation.Annotation a) {
        try {
            return String.valueOf(a.annotationType().getMethod("value").invoke(a));
        } catch (ReflectiveOperationException e) {
            return "";
        }
    }

    private static String layer(String epic) {
        if (epic == null) {
            return "unit";
        }
        if (epic.contains("单元")) {
            return "unit";
        }
        if (epic.contains("契约")) {
            return "contract";
        }
        if (epic.contains("环回")) {
            return "loopback";
        }
        if (epic.contains("BDD") && epic.contains("单机")) {
            return "bdd-single";
        }
        if (epic.contains("BDD") && epic.contains("跨端")) {
            return "bdd-cross";
        }
        if (epic.contains("BDD")) {
            return "bdd-module";
        }
        if (epic.contains("模拟器")) {
            return "device-emulator";
        }
        if (epic.contains("真机") || epic.contains("设备")) {
            return "device-real";
        }
        if (epic.contains("UI") || epic.contains("界面") || epic.contains("交付质量")) {
            return "ui";
        }
        return "unit";
    }

    private static String message(TestExecutionResult result) {
        Throwable t = result.getThrowable().orElse(null);
        if (t == null) {
            return "";
        }
        String msg = t.getMessage();
        return (msg == null || msg.isEmpty()) ? t.getClass().getSimpleName() : msg;
    }

    private static String array(String... values) {
        StringBuilder sb = new StringBuilder("[");
        boolean first = true;
        for (String v : values) {
            if (v == null || v.isEmpty()) {
                continue;
            }
            if (!first) {
                sb.append(',');
            }
            sb.append(json(v));
            first = false;
        }
        return sb.append(']').toString();
    }

    private static String labels(String epic, String feature) {
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        if (epic != null && !epic.isEmpty()) {
            sb.append("\"epic\":[").append(json(epic)).append(']');
            first = false;
        }
        if (feature != null && !feature.isEmpty()) {
            if (!first) {
                sb.append(',');
            }
            sb.append("\"feature\":[").append(json(feature)).append(']');
        }
        return sb.append('}').toString();
    }

    private static String json(String s) {
        if (s == null) {
            return "null";
        }
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        return sb.append('"').toString();
    }

    private static void write(String line) {
        String dir = System.getProperty("dsipad.results.dir");
        Path path = (dir == null || dir.isEmpty())
                ? Paths.get("android", "out", "test-results", "junit5.jsonl")
                : Paths.get(dir, "junit5.jsonl");
        try {
            Files.createDirectories(path.getParent());
            Files.write(path, (line + System.lineSeparator()).getBytes(StandardCharsets.UTF_8),
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new IllegalStateException("cannot write " + path, e);
        }
    }
}
