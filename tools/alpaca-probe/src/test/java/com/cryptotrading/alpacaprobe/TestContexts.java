package com.cryptotrading.alpacaprobe;

import java.io.PrintWriter;
import java.io.StringWriter;
import org.springframework.shell.core.InputReader;
import org.springframework.shell.core.command.CommandContext;
import org.springframework.shell.core.command.CommandRegistry;
import org.springframework.shell.core.command.ParsedInput;

/** A command context whose output is kept and whose input answers with a fixed line. */
final class TestContexts {

    final StringWriter output = new StringWriter();

    CommandContext answering(String answer) {
        return context(new InputReader() {
            @Override
            public String readInput(String prompt) {
                output.append(prompt).append(answer).append('\n');
                return answer;
            }
        });
    }

    /** Like the non-interactive runner: the shell cannot read input. */
    CommandContext withoutInput() {
        return context(new InputReader() {});
    }

    private CommandContext context(InputReader reader) {
        return new CommandContext(
                ParsedInput.builder().commandName("test").build(),
                new CommandRegistry(),
                new PrintWriter(output, true),
                reader);
    }

    String text() {
        return output.toString();
    }
}
