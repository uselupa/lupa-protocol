package dev.lupa.protocol;

import java.lang.reflect.InvocationTargetException;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The programs running on this machine, and how the agent is loaded into one of them without a
 * restart. Used by the server for its own machine and by the host agent for every other machine.
 * It sees processes of the same operating-system user and needs a full JDK.
 */
public final class Processes {
    private Processes() {
    }

    /** The programs found: {available, why, processes: [{pid, name, app, language, connected, detail, started}]}. */
    public static Map<String, Object> list(Set<Long> connected) {
        List<Object> found = new ArrayList<>();
        long self = ProcessHandle.current().pid();
        String why = "";
        boolean available = true;
        try {
            Class<?> machine = Class.forName("com.sun.tools.attach.VirtualMachine");
            for (Object descriptor : (List<?>) machine.getMethod("list").invoke(null)) {
                long pid = Long.parseLong((String) descriptor.getClass().getMethod("id").invoke(descriptor));
                String display = (String) descriptor.getClass().getMethod("displayName").invoke(descriptor);
                String name = name(display);
                String what = display == null ? "" : display.trim().split("\\s+")[0];
                if (pid == self || name.isEmpty() || tool(name) || tooling(what)) {
                    continue;
                }
                found.add(Json.object("pid", pid, "name", name, "app", suggested(name), "language", "java", "connected", connected.contains(pid),
                        "detail", what, "started", started(pid)));
            }
        } catch (ClassNotFoundException | LinkageError noJdk) {
            available = false;
            why = "This runs on a Java runtime without the attach module. Run it with a full JDK to connect running programs.";
        } catch (ReflectiveOperationException | RuntimeException failure) {
            available = false;
            why = "The running Java programs could not be listed (" + words(failure) + ")";
        }
        // Python programs can be seen but not joined while they run; they are listed with how to start them.
        ProcessHandle.allProcesses().forEach(process -> {
            Optional<String> command = process.info().command();
            String[] arguments = process.info().arguments().orElse(new String[0]);
            String program = command.map(path -> path.substring(path.lastIndexOf('/') + 1)).orElse("");
            if (process.pid() == self || !program.startsWith("python") || arguments.length == 0 || found.size() > 60) {
                return;
            }
            String first = "-m".equals(arguments[0]) && arguments.length > 1 ? arguments[1] : arguments[0];
            if (first.startsWith("-") || first.equals("lupa_agent")) {
                return;
            }
            String name = first.substring(first.lastIndexOf('/') + 1).replaceAll("\\.py$", "");
            Map<String, Object> one = Json.object("pid", process.pid(), "name", name, "app", suggested(name), "language", "python",
                    "connected", connected.contains(process.pid()), "detail", first, "started", started(process.pid()));
            String version = pythonVersion(process.pid());
            one.put("version", version);
            // A running Python program can be joined from 3.14 on, which has a way in for debuggers; a
            // worker started by another Python program is joined together with the one that started it.
            boolean worker = process.parent().map(Processes::python).orElse(false);
            one.put("joinable", !worker && version.matches("3\\.(1[4-9]|[2-9]\\d)"));
            one.put("worker", worker);
            // A server such as gunicorn or uvicorn only starts its workers: they connect, it does not. Their numbers
            // let the server say that the program is connected.
            List<Object> workers = new ArrayList<>();
            process.children().filter(child -> workerOf(child, arguments) && workers.size() < 64).forEach(child -> workers.add(innerOrOwn(child.pid())));
            one.put("workers", workers);
            try {
                if (apart(process.pid(), "mnt")) {
                    one.put("inner", inner(process.pid()));
                    one.put("at", Files.readString(Path.of("/proc/" + process.pid() + "/root/etc/hostname")).trim());
                }
            } catch (IOException | RuntimeException unreadable) {
                // not ours to look into: it is listed without its container
            }
            found.add(one);
        });
        inContainers(found, self);
        return Json.object("available", available, "why", why, "processes", found);
    }

    /**
     * Java programs inside containers on this machine. They have their own process numbers and
     * their own files, so the usual listing does not show them; the kernel's process table does.
     * Seen only by a process that may look into them: root on the machine, or a container that
     * shares the machine's process table.
     */
    private static void inContainers(List<Object> found, long self) {
        Path table = Path.of("/proc");
        if (!Files.isReadable(table.resolve("self/ns/mnt"))) {
            return;
        }
        Set<Long> known = new java.util.HashSet<>();
        for (Object process : found) {
            known.add(Json.number(castMap(process), "pid", 0));
        }
        try (java.util.stream.Stream<Path> entries = Files.list(table)) {
            for (Path entry : (Iterable<Path>) entries::iterator) {
                String number = entry.getFileName().toString();
                if (!number.matches("\\d+") || found.size() > 200) {
                    continue;
                }
                long pid = Long.parseLong(number);
                try {
                    if (pid == self || !apart(pid, "mnt") || !Files.readString(entry.resolve("comm")).trim().equals("java")) {
                        continue;
                    }
                    String display = program(new String(Files.readAllBytes(entry.resolve("cmdline")), java.nio.charset.StandardCharsets.UTF_8).split("\0"));
                    String name = name(display);
                    if (name.isEmpty() || tool(name) || tooling(display)) {
                        continue;
                    }
                    String inside = Files.readString(entry.resolve("root/etc/hostname")).trim();
                    long inner = inner(pid);
                    Map<String, Object> one = known.contains(pid) ? null : Json.object("pid", pid, "name", name, "app", suggested(name), "language", "java",
                            "connected", false, "detail", display, "started", started(pid));
                    if (one == null) {
                        for (Object process : found) {
                            one = Json.number(castMap(process), "pid", 0) == pid ? castMap(process) : one;
                        }
                    } else {
                        found.add(one);
                    }
                    one.put("inner", inner);
                    one.put("at", inside);
                } catch (IOException | RuntimeException gone) {
                    // the process ended, or it is not ours to look into
                }
            }
        } catch (IOException | RuntimeException unreadable) {
            // no process table to read: nothing more to list
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castMap(Object value) {
        return (Map<String, Object>) value;
    }

    /** True if the process lives in another namespace of that kind (mnt: its own files, net: its own network). */
    public static boolean apart(long pid, String kind) {
        try {
            return !Files.readSymbolicLink(Path.of("/proc/" + pid + "/ns/" + kind)).equals(Files.readSymbolicLink(Path.of("/proc/self/ns/" + kind)));
        } catch (IOException | RuntimeException unknown) {
            return false;
        }
    }

    /** The number the process has inside its container; its own number when it is in none. */
    private static long inner(long pid) throws IOException {
        for (String line : Files.readAllLines(Path.of("/proc/" + pid + "/status"))) {
            if (line.startsWith("NSpid:")) {
                String[] numbers = line.substring(6).trim().split("\\s+");
                return Long.parseLong(numbers[numbers.length - 1]);
            }
        }
        return pid;
    }

    /** A failure in words for people: what it says itself, or its kind written out ("access denied"), never the name of a Java class with "null". */
    public static String words(Throwable failure) {
        Throwable cause = failure instanceof java.lang.reflect.InvocationTargetException && failure.getCause() != null ? failure.getCause() : failure;
        String said = cause.getMessage();
        String kind = cause.getClass().getSimpleName().replaceAll("(Exception|Error)$", "").replaceAll("(?<=[a-z])(?=[A-Z])", " ").toLowerCase(java.util.Locale.ROOT);
        if (said == null || said.isBlank()) {
            return cause instanceof java.net.ConnectException ? "connection refused" : kind.isEmpty() ? "no reason given" : kind;
        }
        // of a file only its name is said, without what is wrong with it
        return cause instanceof java.nio.file.FileSystemException && !said.contains(": ") ? kind + ": " + said : said;
    }

    private static long innerOrOwn(long pid) {
        try {
            return inner(pid);
        } catch (IOException | RuntimeException noTable) {
            return pid;
        }
    }

    /**
     * True for a worker of the program itself: a copy made by fork has the same command line, and one that Python starts
     * fresh (uvicorn) says multiprocessing in it. Another program that a script happens to start is no worker of it.
     */
    private static boolean workerOf(ProcessHandle child, String[] arguments) {
        String[] own = child.info().arguments().orElse(new String[0]);
        return python(child) && (java.util.Arrays.equals(own, arguments) || String.join(" ", own).contains("multiprocessing"));
    }

    /** True when the process is a Python interpreter, whatever its version is called. */
    private static boolean python(ProcessHandle process) {
        return process.info().command().map(path -> path.substring(path.lastIndexOf('/') + 1).startsWith("python")).orElse(false);
    }

    /** From a java command line, the jar or main class and nothing after it. */
    static String program(String[] command) {
        Set<String> takesValue = Set.of("-cp", "-classpath", "--class-path", "-p", "--module-path", "--add-modules", "--add-opens", "--add-exports",
                "--add-reads", "--upgrade-module-path", "--patch-module", "--limit-modules", "-d", "--describe-module");
        for (int i = 1; i < command.length; i++) {
            if ("-jar".equals(command[i])) {
                return i + 1 < command.length ? command[i + 1] : "";
            }
            if ("-m".equals(command[i]) || "--module".equals(command[i])) {
                return i + 1 < command.length ? command[i + 1].replaceAll("^.*/", "") : "";
            }
            if (takesValue.contains(command[i])) {
                i++;
            } else if (!command[i].startsWith("-") && !command[i].startsWith("@") && !command[i].isEmpty()) {
                return command[i];
            }
        }
        return "";
    }

    /** "3.14" for a process running that Python, read from what it has loaded; "" when it cannot be told. */
    static String pythonVersion(long pid) {
        java.util.regex.Pattern numbered = java.util.regex.Pattern.compile("python(3\\.\\d+)");
        try {
            java.util.regex.Matcher inName = numbered.matcher(Files.readSymbolicLink(Path.of("/proc/" + pid + "/exe")).toString());
            if (inName.find()) {
                return inName.group(1);
            }
            for (String line : Files.readAllLines(Path.of("/proc/" + pid + "/maps"))) {
                java.util.regex.Matcher loaded = numbered.matcher(line);
                if (loaded.find()) {
                    return loaded.group(1);
                }
            }
        } catch (IOException | RuntimeException unreadable) {
            // another system, or not ours to read
        }
        return "";
    }

    /**
     * Starts the Lupa agent inside a running Python program (3.14 or newer) and the workers it has
     * started. The program's own interpreter is asked to do it, through Python's entry for debuggers:
     * a small script is left for the program, which runs it at its next safe moment. Null if it
     * worked, else a sentence.
     */
    public static String joinPython(long pid, Path agentZip, String server, String app, String key) {
        if (!Files.isRegularFile(agentZip)) {
            return "the Python part of the agent is missing (" + agentZip + ")";
        }
        List<Long> all = new ArrayList<>();
        all.add(pid);
        ProcessHandle.of(pid).ifPresent(main -> main.descendants().forEach(child -> {
            if (python(child) && all.size() < 64) {
                all.add(child.pid());
            }
        }));
        String first = null;
        int joined = 0;
        for (long one : all) {
            String problem = joinOnePython(one, agentZip, server, app, key);
            if (problem == null) {
                joined++;
            } else if (first == null) {
                first = problem;
            }
        }
        return joined > 0 ? null : first;
    }

    private static String joinOnePython(long pid, Path agentZip, String server, String app, String key) {
        try {
            boolean boxed = apart(pid, "mnt");
            String root = boxed ? "/proc/" + pid + "/root" : "";
            String zip = boxed ? "/tmp/lupa-agent-python.zip" : agentZip.toAbsolutePath().toString();
            if (boxed) {
                Files.copy(agentZip, Path.of(root + zip), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                Path.of(root + zip).toFile().setReadable(true, false);
            }
            long inner = boxed ? inner(pid) : pid;
            String script = "/tmp/lupa-join-" + inner + ".py";
            String result = "/tmp/lupa-join-" + inner + ".txt";
            Files.deleteIfExists(Path.of(root + result));
            // The key is in a file only the program's user and root can read, and the script removes itself.
            Files.writeString(Path.of(root + script), String.join("\n",
                    "import os, sys",
                    "answer = ''",
                    "try:",
                    "    sys.path.insert(0, " + quoted(zip) + ")",
                    "    import lupa_agent",
                    "    answer = lupa_agent.start(server=" + quoted(server) + ", app=" + quoted(app) + ", key=" + quoted(key) + ", quiet=True)",
                    "    if 'already running' in str(answer):",
                    "        lupa_agent.stop()",
                    "        answer = lupa_agent.start(server=" + quoted(server) + ", app=" + quoted(app) + ", key=" + quoted(key) + ", quiet=True)",
                    "except BaseException as failure:",
                    "    answer = 'Lupa is off: ' + repr(failure)",
                    "try:",
                    "    open(" + quoted(result) + ", 'w').write(str(answer))",
                    "    os.remove(" + quoted(script) + ")",
                    "except OSError:",
                    "    pass",
                    ""));
            Path written = Path.of(root + script);
            written.toFile().setReadable(false, false);
            written.toFile().setReadable(true, true);
            String owner = String.valueOf(Files.getAttribute(Path.of("/proc/" + pid), "unix:uid"));
            try {
                Files.setAttribute(written, "unix:uid", Integer.parseInt(owner));
            } catch (IOException | RuntimeException notRoot) {
                // same user as the program: the file is already its own
            }
            String exe = Files.readSymbolicLink(Path.of("/proc/" + pid + "/exe")).toString();
            String ask = "import sys; sys.remote_exec(" + inner + ", " + quoted(script) + ")";
            List<String> command = boxed
                    ? List.of("nsenter", "-t", String.valueOf(pid), "-m", "-p", "-n", "-u", "-i", "--", exe, "-I", "-c", ask)
                    : List.of(exe, "-I", "-c", ask);
            Process asking = new ProcessBuilder(command).redirectErrorStream(true).start();
            String said = new String(asking.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).trim();
            if (!asking.waitFor(20, java.util.concurrent.TimeUnit.SECONDS) || asking.exitValue() != 0) {
                asking.destroyForcibly();
                Files.deleteIfExists(written);
                String last = said.isEmpty() ? "no answer" : said.substring(said.lastIndexOf('\n') + 1);
                return "Python process " + pid + " could not be asked to load the agent (" + last + "). It needs Python 3.14 or newer, and the rights to debug that process";
            }
            // The program runs the script at its next safe moment: at once when busy, at its next wake-up when idle.
            for (int tries = 0; tries < 60; tries++) {
                Path answer = Path.of(root + result);
                if (Files.isRegularFile(answer)) {
                    String text = Files.readString(answer).trim();
                    Files.deleteIfExists(answer);
                    return text.startsWith("Lupa is off") ? "Python process " + pid + ": " + text : null;
                }
                Thread.sleep(250);
            }
            return "Python process " + pid + " was asked to load the agent and has not done so yet; it will at its next step. A program waiting on something for long takes that long";
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            return "interrupted";
        } catch (IOException | RuntimeException failure) {
            return "Python process " + pid + " could not be joined (" + words(failure) + ")";
        }
    }

    private static String quoted(String text) {
        return "'" + text.replace("\\", "\\\\").replace("'", "\\'") + "'";
    }

    /** A sentence if a program in a container could not reach the server at that address, else null. */
    public static String unreachable(long pid, String server) {
        String host = server.replaceFirst("^[a-z]+://", "").replaceFirst("[:/].*$", "");
        if (apart(pid, "net") && (host.equals("127.0.0.1") || host.equals("localhost") || host.equals("::1") || host.equals("[::1]"))) {
            return "process " + pid + " runs in a container, where " + host + " is the container itself, so it could not reach the server at " + server
                    + ". Give the address containers can use (for Docker usually http://172.17.0.1:<port>)";
        }
        return null;
    }

    /** Loads the agent jar into the process with these options. Null if it worked, else a sentence. */
    public static String attach(long pid, String jar, String options) {
        Object machine = null;
        Class<?> type;
        try {
            type = Class.forName("com.sun.tools.attach.VirtualMachine");
        } catch (ClassNotFoundException | LinkageError noJdk) {
            return "a full JDK is needed to connect a running program";
        }
        try {
            String path = jar;
            if (apart(pid, "mnt")) {
                // The program has its own files and cannot see ours: the agent is put into its temporary folder.
                Path inside = Path.of("/proc/" + pid + "/root/tmp/lupa-agent.jar");
                try {
                    Files.copy(Path.of(jar), inside, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    inside.toFile().setReadable(true, false);
                } catch (IOException failure) {
                    return "the agent could not be put into the container of process " + pid + " (its /tmp has to be writable; " + words(failure) + ")";
                }
                path = "/tmp/lupa-agent.jar";
            }
            machine = type.getMethod("attach", String.class).invoke(null, String.valueOf(pid));
            Method load = type.getMethod("loadAgent", String.class, String.class);
            load.invoke(machine, path, options);
            return null;
        } catch (InvocationTargetException failure) {
            Throwable cause = failure.getCause() == null ? failure : failure.getCause();
            return "process " + pid + " did not take the agent: " + words(cause);
        } catch (ReflectiveOperationException | RuntimeException failure) {
            return "process " + pid + " could not be reached (" + words(failure) + ")";
        } finally {
            if (machine != null) {
                try {
                    type.getMethod("detach").invoke(machine);
                } catch (ReflectiveOperationException | RuntimeException ignored) {
                    // the program keeps the agent either way
                }
            }
        }
    }

    /** "/opt/app/orders-1.4.jar --port 80" is orders-1.4; "shop.OrderApp x" is OrderApp. Arguments may hold secrets and are dropped. */
    public static String name(String display) {
        String first = display == null ? "" : display.trim().split("\\s+")[0];
        if (first.endsWith(".jar")) {
            return first.substring(Math.max(first.lastIndexOf('/'), first.lastIndexOf('\\')) + 1, first.length() - 4);
        }
        return first.substring(first.lastIndexOf('.') + 1);
    }

    /** A name the server accepts for an application: orders-1.4.2-SNAPSHOT becomes orders, OrderApp becomes orderapp. */
    public static String suggested(String name) {
        String plain = name.replaceAll("[-_.]?\\d[\\w.]*(-SNAPSHOT)?$", "").replaceAll("(?i)(application|app|main)$", "")
                .replaceAll("[^A-Za-z0-9._-]+", "-").replaceAll("^[-._]+|[-._]+$", "").toLowerCase();
        return plain.isEmpty() ? name.replaceAll("[^A-Za-z0-9._-]+", "-").toLowerCase() : plain;
    }

    /** When the process began, so that two programs with the same name can be told apart. */
    private static String started(long pid) {
        return ProcessHandle.of(pid).flatMap(process -> process.info().startInstant()).map(java.time.Instant::toString).orElse("");
    }

    /** The editor itself and the helpers it and the build tools start: recognised by where their main class lives. */
    public static boolean tooling(String mainClassOrJar) {
        String lower = mainClassOrJar.toLowerCase();
        for (String prefix : List.of("com.intellij.", "org.jetbrains.", "com.jetbrains.", "org.gradle.", "org.apache.maven.", "org.codehaus.plexus.",
                "org.eclipse.", "kotlin.daemon", "org.jetbrains.kotlin.", "sun.tools.", "jdk.", "com.sun.tools.", "worker.org.gradle.", "scala.tools.", "sbt.",
                "org.sonarsource.", "com.redhat.", "org.netbeans.")) {
            if (lower.startsWith(prefix)) {
                return true;
            }
        }
        return lower.contains("/jetbrains/") || lower.contains("/.gradle/") || lower.contains("/.m2/wrapper/") || lower.contains("intellij idea")
                || lower.endsWith("/idea.jar") || lower.contains("/.vscode") || lower.contains("jdt.ls") || lower.contains("lombok");
    }

    /** Build tools and IDE helpers that happen to be Java programs are not what anyone is looking for. */
    private static boolean tool(String name) {
        String lower = name.toLowerCase();
        for (String known : List.of("jps", "jcmd", "jshell", "gradledaemon", "gradlewrappermain", "gradle-wrapper", "plexus-classworlds",
                "launcher", "kotlincompiledaemon", "remotemavenserver", "lupa-server", "lupaserver", "lupa-agent", "surefirebooter", "forkedbooter")) {
            if (lower.startsWith(known)) {
                return true;
            }
        }
        return false;
    }
}
