package com.cryptotrading.alpacaprobe.controller;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import org.jspecify.annotations.Nullable;
import org.springframework.shell.core.command.CommandContext;
import org.springframework.stereotype.Component;

/**
 * Asks before an order is sent: only the exact answer {@code yes} goes ahead. Reads through the shell in
 * interactive mode; a single command (non-interactive mode, where the shell has no input) reads standard
 * input, so {@code echo yes | alpaca-probe ... order-limit ...} also works.
 */
@Component
public class Confirmation {

    static final String PROMPT = "Type 'yes' to send the order (anything else cancels): ";

    private @Nullable BufferedReader stdin;

    public boolean confirm(CommandContext context, String summary) {
        PrintWriter out = context.outputWriter();
        out.println(summary);
        out.flush();
        String answer;
        try {
            answer = context.inputReader().readInput(PROMPT);
        } catch (UnsupportedOperationException e) {
            out.print(PROMPT);
            out.flush();
            answer = readStandardInput();
        } catch (Exception e) {
            throw new IllegalStateException("Cannot read the confirmation: " + e.getMessage(), e);
        }
        return answer != null && answer.trim().equals("yes");
    }

    private synchronized @Nullable String readStandardInput() {
        try {
            BufferedReader reader = stdin;
            if (reader == null) {
                reader = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
                stdin = reader;
            }
            return reader.readLine();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
