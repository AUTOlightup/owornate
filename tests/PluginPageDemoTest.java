package dev.codex.watchworkshop;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.concurrent.TimeUnit;

/** Runs the packed app-v1 example's real control.sh through PluginRunner with fake Android commands. */
public final class PluginPageDemoTest {
    static Path root, bin;
    static String bash;
    static int passed;
    interface Checked { void run() throws Exception; }

    public static void main(String[] args) throws Exception {
        root = Paths.get(args[0]);
        Path archive = Paths.get(args[1]);
        bash = args[2];
        Files.createDirectories(root);
        Path dir = Files.createTempDirectory(root, "page demo '");
        bin = Files.createDirectory(dir.resolve("bin"));
        write(bin.resolve("id"), "#!/bin/sh\necho 0\n");
        write(bin.resolve("getprop"), "#!/bin/sh\ncase \"$1\" in\n"
                + "ro.product.model) echo OW20W1;;\nro.build.display.id) echo OW20W1_11_A.92;;\n"
                + "ro.build.version.sdk) echo 27;;\nro.product.cpu.abi) echo armeabi-v7a;;\nesac\n");
        PluginRepository repository = new PluginRepository(dir.resolve("repository").toFile());
        String id = repository.install(repository.stage(Files.newInputStream(archive))).id;
        PluginRunner runner = new PluginRunner(repository, PluginPageDemoTest::shell);
        Path data = repository.dataDir(id).toPath();

        test("lifecycle uses the shared lock and receipts", () -> {
            check(!runner.read(id), "initially disabled");
            check(runner.perform(id, "enable", null), "enabled");
            check(Files.exists(data.resolve("demo-enabled")), "state in plugin data");
            check(!Files.exists(data.resolve(".operation-lock")), "lock released");
            check(!runner.perform(id, "disable", null), "disabled");
        });
        test("operations return JSON and keep their own data", () -> {
            org.json.JSONObject ping = new org.json.JSONObject(runner.operate(id, "ping"));
            check(ping.length() == 3 && ping.getBoolean("pong") && !ping.getBoolean("enabled")
                    && ping.getInt("configBytes") == 0, "ping result " + ping);
            check(runner.operate(id, "count").equals("{\"count\":1}"), "first count");
            check(runner.operate(id, "count").equals("{\"count\":2}"), "second count");
        });
        test("configure reads the candidate and commits it", () -> {
            String saved = runner.configure(id, "{\"greeting\":\"你好 'x'\",\"showSystem\":true}");
            check(saved.equals(repository.appConfig(id)), "committed");
            int bytes = new org.json.JSONObject(runner.operate(id, "ping")).getInt("configBytes");
            check(bytes == saved.getBytes(StandardCharsets.UTF_8).length + 1,
                    "saved config visible to operations: " + bytes);
        });
        test("uninstall cleans behaviour and keeps user data", () -> {
            check(runner.perform(id, "enable", null), "enabled before uninstall");
            check(!runner.perform(id, "uninstall", null), "uninstalled");
            check(repository.load(id) == null, "package removed");
            check(Files.exists(data.resolve("demo-count")) && Files.exists(data.resolve("config.json")),
                    "counter and config kept");
            check(!Files.exists(data.resolve("demo-enabled")), "state removed");
        });
        System.out.println("PluginPageDemoTest: OK (" + passed + " cases)");
    }

    static PluginRunner.Result shell(String command) throws Exception {
        command = posix(command);
        command = "export PATH=" + PluginRunner.quote(posix(bin.toString()) + ":/usr/bin:/bin") + "; " + command;
        ProcessBuilder builder = new ProcessBuilder(bash, "-s").redirectErrorStream(true);
        builder.environment().put("PATH", posix(bin.toString()) + ":/usr/bin:/bin");
        Process process = builder.start();
        try (OutputStream input = process.getOutputStream()) {
            input.write((command + "\n").getBytes(StandardCharsets.UTF_8));
        }
        if (!process.waitFor(15, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new IOException("fake shell timeout");
        }
        return new PluginRunner.Result(process.exitValue(),
                new String(readAll(process.getInputStream()), StandardCharsets.UTF_8));
    }

    static String posix(String value) {
        value = value.replace('\\', '/');
        for (char drive = 'A'; drive <= 'Z'; drive++) {
            value = value.replace(drive + ":/", "/" + Character.toLowerCase(drive) + "/");
        }
        return value;
    }

    static void test(String name, Checked action) throws Exception {
        action.run();
        passed++;
        System.out.println("PASS " + name);
    }

    static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    static void write(Path file, String value) throws IOException {
        Files.write(file, value.getBytes(StandardCharsets.UTF_8));
    }

    static byte[] readAll(InputStream input) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[1024];
        int count;
        while ((count = input.read(buffer)) != -1) out.write(buffer, 0, count);
        return out.toByteArray();
    }
}
