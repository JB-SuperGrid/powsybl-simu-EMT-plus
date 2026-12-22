/*
 * Copyright (c) 2026, SuperGrid Institute
 * All rights reserved. Proprietary and confidential.
 */
package com.supergrid.simuemt.emtp;

import com.powsybl.commons.PowsyblException;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Runs an EMTP netlist ({@code <name>.net}) with EMTP's solver alone, {@code emtpopt.exe}, without EMTPWorks: as EMTPWorks starts it
 * once it has written a design's netlist, with no progress panel. The solver writes everything into the netlist's project folder,
 * {@code <name>_pj} beside it - which it does not create: missing, it reports the error on its console only and exits with code 0,
 * having written nothing. So this creates it, removes the outputs of an earlier run, and refuses a run that did not end in EMTP's
 * {@code EMTP terminated} or that reported an error ({@code !!Error: ...}, {@code Error, ...}), with the solver's console and its log's end.
 *
 * <p>The outputs ({@link EmtpOutput}, {@link EmtpSteadyState}): {@code <name>.out}, the log; {@code <name>m.m} and {@code <name>.mda},
 * the scopes; {@code <name>ss.xml}, the steady-state solution the time-domain run starts from.
 *
 * @author Jean-Baptiste Heyberger : jean-baptiste.heyberger@supergrid-institute.com
 */
public final class EmtpRunner {

    /** What EMTP prints last on a run that went through. */
    static final String TERMINATED = "EMTP terminated";
    /** How EMTP flags an error, on its console and in its log: {@code !!Error: ...} for its input, {@code Error, ...} for a network
     * it cannot solve - which it still runs to its end, its log ending in {@link #TERMINATED}. */
    private static final Pattern ERROR = Pattern.compile("^\\s*(!!)?Error\\b");

    /** A run: the netlist's name, its project folder and what the solver printed on its console. */
    public record Run(String name, Path projectDirectory, List<String> console) {

        public Run {
            console = List.copyOf(console);
        }

        /** The scopes the run recorded. */
        public EmtpOutput output() {
            return EmtpOutput.read(projectDirectory, name);
        }

        /** The steady-state solution the run started from. */
        public EmtpSteadyState steadyState() {
            return EmtpSteadyState.read(projectDirectory, name);
        }
    }

    private EmtpRunner() {
    }

    /** Runs {@code netlist}; refused, with EMTP's messages, unless it ran through. */
    public static Run run(Path netlist, EmtpSettings settings) {
        Path file = netlist.toAbsolutePath();
        String name = name(file);
        Path project = file.resolveSibling(name + "_pj");
        Path console = project.resolve(name + ".console");
        try {
            Files.createDirectories(project);
            for (String output : List.of(name + ".out", name + "m.m", name + ".mda", name + "ss.xml", name + ".console")) {
                Files.deleteIfExists(project.resolve(output));
            }
            ensureInfoToolRunning(settings);
            Process process = new ProcessBuilder(command(file, settings)).directory(file.getParent().toFile()).redirectErrorStream(true)
                    .redirectOutput(console.toFile()).start();
            if (!process.waitFor(settings.timeout().toMillis(), TimeUnit.MILLISECONDS)) {
                process.destroyForcibly();
                throw new PowsyblException("SimuEmt Plus: EMTP took longer than " + settings.timeout() + " on " + file + messages(project, name));
            }
        } catch (IOException e) {
            throw new UncheckedIOException("SimuEmt Plus: could not run EMTP on " + file, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new PowsyblException("SimuEmt Plus: interrupted while EMTP ran " + file, e);
        }
        List<String> printed = lines(console);
        List<String> log = lines(project.resolve(name + ".out"));
        if (log.stream().noneMatch(line -> line.contains(TERMINATED)) || hasError(printed) || hasError(log)) {
            throw new PowsyblException("SimuEmt Plus: EMTP did not run " + file + " through" + messages(project, name));
        }
        return new Run(name, project, printed);
    }

    /** EMTPWorks' info tool, which EMTP's licensing starts with elevation - Windows asking for administrator rights - when it is not
     * running already. */
    static final String INFO_TOOL = "EMTPInfoTool5.exe";
    /** The lock file, in the temporary folder, the JVMs start EMTP's info tool under. */
    static final String INFO_TOOL_LOCK = "simuemt-plus-emtp-info-tool.lock";
    /** How long EMTP's info tool is given, once started, before a solver runs. */
    static final long INFO_TOOL_SETTLING_MILLIS = 5_000;

    /**
     * Starts EMTPWorks' info tool, {@code EMTPInfoTool5.exe} beside {@code EMTP\emtpopt.exe}'s folder, unless it runs: left to EMTP's
     * licensing, which starts it at each run of the solver, it asks for administrator rights every time (2026-11-16), where started
     * here, as an ordinary process - its manifest asks for none -, it asks for nothing, and the solver then starts nothing. EMTPWorks
     * starts it too, and while it was open nothing was asked. Left running after the run, as EMTPWorks leaves it.
     *
     * <p>Under a lock shared by every JVM on the machine, {@link #INFO_TOOL_LOCK} in the temporary folder, and, once started, given
     * {@link #INFO_TOOL_SETTLING_MILLIS} before any solver runs: test JVMs side by side each found it missing, and their solvers, started
     * before it was up, asked for it elevated - refused, each stopped on an assertion's dialog after its run, waited on forever (2026-12-22).
     */
    static void ensureInfoToolRunning(EmtpSettings settings) throws IOException {
        Path installation = settings.emtpopt().toAbsolutePath().getParent().getParent();
        Path tool = installation.resolve(INFO_TOOL);
        if (!Files.isRegularFile(tool)) {
            return;
        }
        Path lockFile = Path.of(System.getProperty("java.io.tmpdir"), INFO_TOOL_LOCK);
        try (FileChannel channel = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             FileLock ignored = channel.lock()) {
            // Checked under the lock only: started by another JVM, it has settled once that JVM let the lock go.
            if (infoToolRuns()) {
                return;
            }
            new ProcessBuilder(tool.toString()).directory(installation.toFile()).start();
            Thread.sleep(INFO_TOOL_SETTLING_MILLIS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new PowsyblException("SimuEmt Plus: interrupted while EMTP's info tool started", e);
        }
    }

    private static boolean infoToolRuns() {
        return ProcessHandle.allProcesses().anyMatch(p -> p.info().command().map(c -> c.toLowerCase(java.util.Locale.ROOT)
                .endsWith(INFO_TOOL.toLowerCase(java.util.Locale.ROOT))).orElse(false));
    }

    /** Whether EMTP reported an error among {@code lines}. */
    static boolean hasError(List<String> lines) {
        return lines.stream().anyMatch(line -> ERROR.matcher(line).find());
    }

    /**
     * The solver's command line: its one argument the fields EMTPWorks gives it, separated by semicolons - the state file twice, the
     * netlist, {@code 0} for no progress window, {@code 1}, and the progress panel's identifier, none here. Unquoted: Java quotes the
     * whole argument when a path has a space in it, which the solver reads as EMTPWorks' quoted paths.
     */
    static List<String> command(Path netlist, EmtpSettings settings) {
        return List.of(settings.emtpopt().toString(), settings.stateFile() + ";" + settings.stateFile() + ";" + netlist + ";0;1;;");
    }

    /** {@code <name>.net}'s {@code <name>}; refused for a file of another extension. */
    static String name(Path netlist) {
        String file = netlist.getFileName().toString();
        if (!file.toLowerCase(java.util.Locale.ROOT).endsWith(".net")) {
            throw new PowsyblException("SimuEmt Plus: an EMTP netlist is a .net file, not " + file);
        }
        return file.substring(0, file.length() - ".net".length());
    }

    private static String messages(Path project, String name) {
        List<String> printed = lines(project.resolve(name + ".console"));
        List<String> log = lines(project.resolve(name + ".out"));
        return "\n--- EMTP's console:\n" + String.join("\n", tail(printed)) + "\n--- " + project.resolve(name + ".out") + ":\n"
                + String.join("\n", tail(log));
    }

    private static List<String> tail(List<String> lines) {
        return lines.subList(Math.max(0, lines.size() - 20), lines.size());
    }

    private static List<String> lines(Path file) {
        if (!Files.exists(file)) {
            return List.of();
        }
        try {
            return Files.readAllLines(file, StandardCharsets.ISO_8859_1).stream().map(String::stripTrailing).toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
