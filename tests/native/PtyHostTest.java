// SPDX-License-Identifier: GPL-3.0-only
import com.termux.terminal.JNI;
import java.io.*;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.*;

/** Runs the same JNI PTY source on Linux; this does not certify Android policy or IME. */
public final class PtyHostTest {
    private static FileDescriptor descriptor(int fd) throws Exception {
        FileDescriptor result = new FileDescriptor();
        Field field = FileDescriptor.class.getDeclaredField("fd"); field.setAccessible(true); field.set(result, fd);
        return result;
    }
    private static String readUntil(FileInputStream input, String marker) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        while (System.nanoTime() < deadline) {
            if (input.available() > 0) {
                byte[] data = new byte[4096]; int n = input.read(data);
                if (n < 0) break; bytes.write(data, 0, n);
                if (bytes.toString(StandardCharsets.UTF_8).contains(marker)) return bytes.toString(StandardCharsets.UTF_8);
            } else Thread.sleep(10);
        }
        throw new AssertionError("Missing " + marker + ": " + bytes.toString(StandardCharsets.UTF_8));
    }
    private static long descriptorCount() throws IOException {
        try (var files = Files.list(Path.of("/proc/self/fd"))) { return files.count(); }
    }

    private static void launchChecks() throws Exception {
        String text = "بغداد-📚-界";
        Path root = Files.createTempDirectory("pty-");
        Path working = Files.createDirectory(root.resolve(text));
        try {
            long before = descriptorCount();
            for (int i = 0; i < 16; i++) {
                int[] pid = {0};
                // No shell interpolation: the text passes as UTF-8 argv and environment.
                String[] arguments = new String[550];
                Arrays.fill(arguments, "arg");
                arguments[0] = "/bin/sh"; arguments[1] = "-c";
                arguments[2] = "printf '%s|%s|%s' \"$PWD\" \"$1\" \"$LABEL\"";
                arguments[4] = text;
                int fd = JNI.createSubprocess("/bin/sh", working.toString(), arguments,
                    new String[] {"LABEL=" + text}, pid, 24, 80, 0, 0);
                try (var input = new FileInputStream(descriptor(fd))) {
                    readUntil(input, working + "|" + text + "|" + text);
                    if (JNI.waitFor(pid[0]) != 0) throw new AssertionError("UTF-8 launch");
                }
                fd = JNI.createSubprocess("/bin/sh", root.resolve("missing").toString(),
                    new String[]{"sh", "-c", "exit 99"}, null, pid, 24, 80, 0, 0);
                try {
                    if (JNI.waitFor(pid[0]) != 126) throw new AssertionError("Ran in wrong directory");
                } finally { JNI.close(fd); }
                try {
                    JNI.createSubprocess("/bin/sh", "/tmp", new String[]{"sh", "bad\0data"},
                        null, pid, 24, 80, 0, 0);
                    throw new AssertionError("NUL accepted");
                } catch (RuntimeException expected) {
                    if (!expected.getMessage().contains("NUL")) throw expected;
                }
            }
            long after = descriptorCount();
            if (after != before) throw new AssertionError("FD count " + before + " -> " + after);
            System.out.println("PASS: 16 UTF-8 launches, 16 refused cwd fallbacks, 16 NUL rejections, FD delta=0");
        } finally { Files.delete(working); Files.delete(root); }
    }

    private static void failedSetupDoesNotLeak() throws Exception {
        long before = descriptorCount();
        for (int i = 0; i < 128; i++) {
            try {
                JNI.createSubprocess("/bin/true", "/tmp", new String[]{"true"}, null, new int[1], 24, 80, 0, 0);
                throw new AssertionError("Expected PTY setup failure");
            } catch (RuntimeException error) {
                String expected = i % 2 == 0 ? "grantpt" : "Fork failed";
                if (!error.getMessage().contains(expected)) throw error;
            }
        }
        long after = descriptorCount();
        if (after != before) throw new AssertionError("Failed setup leaked FDs: " + before + " -> " + after);
        System.out.println("PASS: 64 grantpt failures + 64 fork failures, FD delta=0");
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 1 && args[0].equals("failed-setup")) {
            failedSetupDoesNotLeak();
            return;
        }
        launchChecks();
        int[] pid = new int[1];
        String[] env = {"PATH=/usr/bin:/bin", "TERM=xterm-256color", "PS1=PTY_READY> "};
        int fd = JNI.createSubprocess("/bin/sh", "/tmp", new String[]{"/bin/sh", "-i"}, env, pid, 24, 80, 0, 0);
        FileDescriptor descriptor = descriptor(fd);
        FileInputStream input = new FileInputStream(descriptor);
        FileOutputStream output = new FileOutputStream(descriptor);
        try {
            readUntil(input, "PTY_READY>");
            output.write("test -t 0 && test -t 1 && echo PTY_OK; stty size\n".getBytes(StandardCharsets.UTF_8));
            String first = readUntil(input, "PTY_READY>");
            if (!first.contains("PTY_OK\r\n") || !first.contains("24 80")) throw new AssertionError(first);
            JNI.setPtyWindowSize(fd, 40, 120, 0, 0);
            output.write("stty size\n".getBytes(StandardCharsets.UTF_8));
            String resized = readUntil(input, "PTY_READY>");
            if (!resized.contains("40 120")) throw new AssertionError(resized);
            output.write("sleep 20\n".getBytes(StandardCharsets.UTF_8)); output.flush(); Thread.sleep(200);
            output.write(new byte[]{3}); output.flush();
            readUntil(input, "PTY_READY>");
            output.write("exit 23\n".getBytes(StandardCharsets.UTF_8)); output.flush();
            ExecutorService executor = Executors.newSingleThreadExecutor();
            try { if (executor.submit(() -> JNI.waitFor(pid[0])).get(5, TimeUnit.SECONDS) != 23) throw new AssertionError("Exit code"); }
            finally { executor.shutdownNow(); }
        } finally {
            ProcessHandle.of(pid[0]).ifPresent(ProcessHandle::destroyForcibly);
            input.close(); output.close();
        }
        System.out.println("PASS: real PTY, terminal dimensions, resize, Ctrl-C/job control, and exit status");
    }
}
