package com.cryptotrading.alpacaprobe.config;

import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.ExitCodeGenerator;
import org.springframework.shell.core.NonInteractiveShellRunner;
import org.springframework.shell.core.ShellRunner;
import org.springframework.shell.core.command.CommandNotFoundException;
import org.springframework.shell.core.command.CommandParser;
import org.springframework.shell.core.command.CommandRegistry;
import org.springframework.stereotype.Component;

/**
 * Replaces Spring Shell's runner (same bean name): the leading {@code --name=value} arguments are Spring
 * properties (such as {@code --target=paper}); the words after them are one command to run before exiting.
 * Without a command the interactive shell starts.
 *
 * <pre>
 * alpaca-probe --target=mock                              interactive
 * alpaca-probe --target=mock order-get probe-123          one command; exit code 1 when it fails
 * </pre>
 */
@Component("springShellApplicationRunner")
public class ProbeShellRunner implements ApplicationRunner, ExitCodeGenerator {

    private final ShellRunner interactive;
    private final CommandParser parser;
    private final CommandRegistry registry;
    private volatile int exitCode;

    public ProbeShellRunner(ShellRunner interactive, CommandParser parser, CommandRegistry registry) {
        this.interactive = interactive;
        this.parser = parser;
        this.registry = registry;
    }

    @Override
    public void run(ApplicationArguments args) throws Exception {
        List<String> command = commandWords(args.getSourceArgs());
        if (command.isEmpty()) {
            interactive.run(new String[0]);
            return;
        }
        PrintWriter out = new PrintWriter(System.out, true, StandardCharsets.UTF_8);
        try {
            new NonInteractiveShellRunner(parser, registry, out).run(command.toArray(String[]::new));
        } catch (CommandNotFoundException e) {
            exitCode = 1;
            System.err.println("Unknown command '" + e.getCommandName() + "' (the command 'help' lists them)");
        } catch (RuntimeException e) {
            exitCode = 1;
            System.err.println("Error: " + messages(e));
        } finally {
            out.flush();
        }
    }

    @Override
    public int getExitCode() {
        return exitCode;
    }

    /** Drops the leading {@code --name=value} Spring properties; the rest is the command. */
    static List<String> commandWords(String[] sourceArgs) {
        List<String> words = new ArrayList<>(Arrays.asList(sourceArgs));
        while (!words.isEmpty()
                && words.getFirst().startsWith("--")
                && words.getFirst().contains("=")) {
            words.removeFirst();
        }
        return words;
    }

    /** The messages of the exception and its causes, without repeats. */
    static String messages(Throwable error) {
        List<String> parts = new ArrayList<>();
        for (Throwable t = error; t != null; t = t.getCause()) {
            String message = t.getMessage();
            if (message != null && parts.stream().noneMatch(message::contains)) {
                parts.add(message);
            }
        }
        return parts.isEmpty() ? error.getClass().getSimpleName() : String.join(": ", parts);
    }
}
