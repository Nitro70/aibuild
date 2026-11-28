package dev.nitro.aibuild.fabric.client.mcp;

import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * The last few system messages the client received, so a command sent over MCP
 * can report what the server said back. Only system messages (command feedback),
 * never player chat.
 */
public final class RecentChat {

    private record Line(long sequence, String text) {}

    private static final int KEEP = 200;
    private static final Deque<Line> LINES = new ArrayDeque<>();
    private static long sequence;

    private RecentChat() {}

    public static void register() {
        ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
            if (!overlay) {
                add(message.getString());
            }
        });
    }

    private static synchronized void add(String text) {
        LINES.addLast(new Line(++sequence, text));
        while (LINES.size() > KEEP) {
            LINES.removeFirst();
        }
    }

    /** A position to read from later. */
    public static synchronized long mark() {
        return sequence;
    }

    public static synchronized List<String> since(long mark) {
        List<String> out = new ArrayList<>();
        for (Line line : LINES) {
            if (line.sequence() > mark) {
                out.add(line.text());
            }
        }
        return out;
    }
}
