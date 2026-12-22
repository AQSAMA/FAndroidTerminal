// SPDX-License-Identifier: GPL-3.0-only
import com.termux.terminal.JNI;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Exercises actual Linux PTYs and JNI. It does not certify Android process or IME behavior. */
public final class PtyHostTest {
    private static final int WAIT_SECONDS = 5;
    private static final String[] SHELL_ENV = {
        "PATH=/usr/bin:/bin", "TERM=xterm-256color", "PS1=PTY_READY> "
    };

    private static void check(boolean condition, String context) {
        if (!condition) throw new AssertionError(context);
    }

    private static FileDescriptor descriptor(int fd) throws ReflectiveOperationException {
        FileDescriptor result = new FileDescriptor();
        Field field = FileDescriptor.class.getDeclaredField("fd");
        field.setAccessible(true);
        field.set(result, fd);
        return result;
    }

    /** Exactly one waitpid per child and one shared FileDescriptor for the two streams. */
    private static final class Pty implements AutoCloseable {
        private final int fd;
        private final FileInputStream input;
        private final FileOutputStream output;
        private final ProcessHandle child;
        private final FutureTask<Integer> exit;
        private final byte[] buffer = new byte[32 * 1024];
        private int length;

        private Pty(int fd, int pid, FileDescriptor owner) {
            this.fd = fd;
            input = new FileInputStream(owner);
            output = new FileOutputStream(owner);
            child = ProcessHandle.of(pid).orElse(null);
            exit = new FutureTask<>(() -> JNI.waitFor(pid));
            Thread reaper = new Thread(exit, "pty-host-reap-" + pid);
            reaper.setDaemon(true);
            reaper.start();
        }

        static Pty start(Path cwd, String[] arguments, String[] environment) throws Exception {
            int[] pid = new int[1];
            int fd = JNI.createSubprocess("/bin/sh", cwd.toString(), arguments, environment, pid, 24, 80, 0, 0);
            check(fd >= 0 && pid[0] > 0, "Child launch did not return a PTY and PID");
            try {
                return new Pty(fd, pid[0], descriptor(fd));
            } catch (ReflectiveOperationException | RuntimeException failure) {
                JNI.close(fd);
                ProcessHandle.of(pid[0]).ifPresent(ProcessHandle::destroyForcibly);
                JNI.waitFor(pid[0]);
                throw failure;
            }
        }

        static Pty shell(Path cwd, String command, String... arguments) throws Exception {
            String[] argv = new String[4 + arguments.length];
            argv[0] = "/bin/sh";
            argv[1] = "-c";
            argv[2] = command;
            argv[3] = "pty-host-fixture";
            System.arraycopy(arguments, 0, argv, 4, arguments.length);
            return start(cwd, argv, SHELL_ENV);
        }

        void write(byte[] bytes) throws IOException { output.write(bytes); }
        void send(String command) throws IOException { write((command + "\n").getBytes(StandardCharsets.UTF_8)); }
        void resize(int rows, int columns) { JNI.setPtyWindowSize(fd, rows, columns, 0, 0); }

        int status() throws Exception { return exit.get(WAIT_SECONDS, TimeUnit.SECONDS); }

        String through(String token) throws Exception {
            byte[] marker = token.getBytes(StandardCharsets.UTF_8);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
            int scan = 0;
            while (true) {
                for (; scan + marker.length <= length; scan++) {
                    if (Arrays.equals(buffer, scan, scan + marker.length, marker, 0, marker.length)) {
                        return new String(consume(scan + marker.length), StandardCharsets.UTF_8);
                    }
                }
                readMore(deadline, "waiting for " + printable(token));
            }
        }

        byte[] bytes(int count) throws Exception {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
            while (length < count) readMore(deadline, "waiting for " + count + " raw bytes");
            return consume(count);
        }

        private byte[] consume(int count) {
            byte[] consumed = Arrays.copyOf(buffer, count);
            length -= count;
            System.arraycopy(buffer, count, buffer, 0, length);
            return consumed;
        }

        private void readMore(long deadline, String context) throws Exception {
            if (length == buffer.length || System.nanoTime() >= deadline) {
                throw new AssertionError(context + "; buffered " + length + " bytes: " +
                    printable(new String(buffer, 0, Math.min(length, 320), StandardCharsets.UTF_8)));
            }
            int ready = input.available();
            if (ready > 0) {
                int count = input.read(buffer, length, Math.min(ready, buffer.length - length));
                check(count > 0, "Unexpected PTY EOF " + context);
                length += count;
            } else {
                Thread.sleep(2);
            }
        }

        @Override public void close() throws Exception {
            // Kernel hangup first, then reclaim only this fixture's child on timeout.
            try {
                output.close();
            } finally {
                try {
                    input.close();
                } finally {
                    try {
                        exit.get(400, TimeUnit.MILLISECONDS);
                    } catch (TimeoutException hung) {
                        if (child != null) child.destroyForcibly();
                        exit.get(WAIT_SECONDS, TimeUnit.SECONDS);
                    }
                }
            }
        }
    }

    private static String printable(String value) {
        return value.replace("\r", "\\r").replace("\n", "\\n");
    }

    private static long descriptorCount() throws IOException {
        try (var files = Files.list(Path.of("/proc/self/fd"))) { return files.count(); }
    }

    private static void unchangedDescriptors(long before, String scenario) throws IOException {
        long after = descriptorCount();
        check(after == before, scenario + " leaked descriptors: " + before + " -> " + after);
    }

    private static void utf8AndRejectedLaunches(Path root) throws Exception {
        String text = "بغداد-📚-界";
        Path working = Files.createDirectory(root.resolve(text));
        try {
            long before = descriptorCount();
            for (int i = 0; i < 16; i++) {
                // Exercises supplementary code points and JNI local references beyond 512 items.
                String[] argv = new String[550];
                Arrays.fill(argv, "arg");
                argv[0] = "/bin/sh";
                argv[1] = "-c";
                argv[2] = "printf '%s|%s|%s' \"$PWD\" \"$1\" \"$LABEL\"";
                argv[4] = text;
                try (Pty pty = Pty.start(working, argv, new String[]{"LABEL=" + text})) {
                    pty.through(working + "|" + text + "|" + text);
                    check(pty.status() == 0, "UTF-8 launch " + i + " did not exit successfully");
                }
                try (Pty pty = Pty.shell(root.resolve("missing"), "exit 99")) {
                    pty.through("Terminal working directory unavailable\r\n");
                    check(pty.status() == 126, "A missing cwd did not reject launch " + i);
                }
                expectRefusal(root, new String[]{"sh", "bad\0data"}, 24, new int[1], "NUL");
            }
            expectRefusal(root, new String[]{"sh"}, 0, new int[1], "Invalid PTY parameters");
            expectRefusal(root, new String[]{"sh"}, 24, new int[0], "Invalid PTY parameters");
            unchangedDescriptors(before, "UTF-8 and rejected launches");
        } finally {
            Files.delete(working);
        }
        System.out.println("PASS: UTF-8 cwd/argv/env, long vectors, rejected cwd/NUL/dimensions/PID array, FD delta=0");
    }

    private static void expectRefusal(Path cwd, String[] argv, int rows, int[] pid, String diagnostic) throws IOException {
        try {
            int unexpected = JNI.createSubprocess("/bin/sh", cwd.toString(), argv, SHELL_ENV, pid, rows, 80, 0, 0);
            if (unexpected >= 0) JNI.close(unexpected);
            if (pid.length > 0 && pid[0] > 0) {
                ProcessHandle.of(pid[0]).ifPresent(ProcessHandle::destroyForcibly);
                JNI.waitFor(pid[0]);
            }
            throw new AssertionError("Expected refusal: " + diagnostic);
        } catch (RuntimeException error) {
            check(error.getMessage() != null && error.getMessage().contains(diagnostic),
                "Expected diagnostic " + diagnostic + ", got " + error);
        }
    }

    private static void interactiveResizeAndInterrupt(Path root) throws Exception {
        try (Pty pty = Pty.start(root, new String[]{"/bin/sh", "-i"}, SHELL_ENV)) {
            pty.through("PTY_READY> ");
            pty.send("test -t 0 && test -t 1 && test -t 2 && printf 'TTY:%s\\n' OK; stty size");
            String first = pty.through("PTY_READY> ");
            check(first.contains("TTY:OK\r\n") && first.contains("24 80\r\n"),
                "Wrong tty / initial size: " + printable(first));
            pty.resize(40, 120);
            pty.send("stty size");
            String resized = pty.through("PTY_READY> ");
            check(resized.contains("40 120\r\n"), "Resize not visible to child: " + printable(resized));
            // Synchronize with the foreground job itself. The echoed command cannot contain either assembled marker.
            pty.send("sh -c 'printf \"BLOCKING:%s\\n\" READY; exec sleep 10'");
            pty.through("BLOCKING:READY\r\n");
            pty.write(new byte[]{3});
            pty.through("PTY_READY> ");
            // Interactive shells may abort the rest of the interrupted command list.
            pty.send("printf 'INT_STATUS:%s\\n' \"$?\"");
            pty.through("INT_STATUS:130\r\n");
            pty.through("PTY_READY> ");
            pty.send("exit 23");
            check(pty.status() == 23 && pty.status() == 23, "Wrong exit code after Ctrl-C");
        }
        System.out.println("PASS: interactive stdin/stdout/stderr, exact sizes, CTRL-C foreground job, exit 23");
    }

    private static void rawBytesAndSignalStatus(Path root) throws Exception {
        byte[] payload = new byte[2048];
        new Random(23).nextBytes(payload);
        payload[0] = 0;
        payload[1] = 3;
        payload[2] = 13;

        try (Pty pty = Pty.shell(root, "stty raw -echo; printf RAW_READY; exec head -c \"$1\"",
            Integer.toString(payload.length))) {
            pty.through("RAW_READY");
            pty.write(payload);
            byte[] received = pty.bytes(payload.length);
            int mismatch = Arrays.mismatch(payload, received);
            check(mismatch == -1, "Raw PTY modified byte " + mismatch);
            check(pty.status() == 0, "Raw byte consumer did not exit successfully");
        }
        try (Pty pty = Pty.shell(root, "kill -TERM $$")) {
            check(pty.status() == -15, "Signal exit must be reported as -SIGTERM");
        }
        System.out.println("PASS: raw PTY transport preserves 2048 bytes, SIGTERM reported as -15");
    }

    private static void failedSetupDoesNotLeak() throws Exception {
        long before = descriptorCount();
        Path cwd = Path.of(System.getProperty("java.io.tmpdir"));
        for (int i = 0; i < 128; i++) {
            expectRefusal(cwd, new String[]{"sh", "-c", "exit 0"}, 24, new int[1],
                i % 2 == 0 ? "grantpt" : "Fork failed");
        }
        unchangedDescriptors(before, "Injected setup failures");
        System.out.println("PASS: 64 grantpt failures + 64 fork failures, FD delta=0");
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 1 && args[0].equals("failed-setup")) {
            failedSetupDoesNotLeak();
            return;
        }
        Path root = Files.createTempDirectory("fandroid-pty-");
        try {
            utf8AndRejectedLaunches(root);
            long before = descriptorCount();
            interactiveResizeAndInterrupt(root);
            rawBytesAndSignalStatus(root);
            unchangedDescriptors(before, "Interactive and raw sessions");
        } finally {
            Files.delete(root);
        }
    }
}
