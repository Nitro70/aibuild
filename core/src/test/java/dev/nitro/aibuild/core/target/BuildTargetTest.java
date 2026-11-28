package dev.nitro.aibuild.core.target;

import dev.nitro.aibuild.core.plan.Pos;
import dev.nitro.aibuild.core.transform.Cardinal;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BuildTargetTest {

    private static final Map<String, Pos> MARKS = Map.of("Gate", new Pos(10, 70, 10));
    private static final Pos FEET = new Pos(100, 64, -20);

    @Test
    void aPlainPromptBuildsWhereThePlayerLooks() {
        BuildTarget.Parsed parsed = BuildTarget.parse("a stone tower", MARKS);
        assertEquals(BuildTarget.Kind.LOOK, parsed.kind());
        assertEquals("a stone tower", parsed.prompt());

        Pos looking = new Pos(130, 66, -25);
        BuildTarget.Resolved resolved = BuildTarget.resolve(parsed, FEET, 180, looking, MARKS, true, 3);
        assertEquals(looking, resolved.origin());
        assertEquals(Cardinal.NORTH, resolved.facing());
        assertTrue(resolved.where().contains("looking"));
    }

    @Test
    void withoutATargetItFallsBackToInFront() {
        BuildTarget.Parsed parsed = BuildTarget.parse("a stone tower", MARKS);
        BuildTarget.Resolved resolved = BuildTarget.resolve(parsed, FEET, 180, null, MARKS, true, 3);
        assertEquals(new Pos(100, 64, -23), resolved.origin());

        // And when looking is switched off, even with a target.
        BuildTarget.Resolved off = BuildTarget.resolve(parsed, FEET, 0, new Pos(1, 2, 3), MARKS, false, 5);
        assertEquals(new Pos(100, 64, -15), off.origin());
    }

    @Test
    void absoluteAndRelativeCoordinates() {
        BuildTarget.Parsed parsed = BuildTarget.parse("at 12 70 -4 a fountain", MARKS);
        assertEquals(BuildTarget.Kind.COORDS, parsed.kind());
        assertEquals("a fountain", parsed.prompt());
        assertEquals(new Pos(12, 70, -4), BuildTarget.resolve(parsed, FEET, 0, null, MARKS, true, 3).origin());

        BuildTarget.Parsed relative = BuildTarget.parse("at ~5 ~ ~-2, a fountain", MARKS);
        assertEquals("a fountain", relative.prompt());
        assertEquals(new Pos(105, 64, -22), BuildTarget.resolve(relative, FEET, 0, null, MARKS, true, 3).origin());
    }

    @Test
    void decimalsFromTheDebugScreenAreFloored() {
        BuildTarget.Parsed parsed = BuildTarget.parse("at 12.7 64.0 -3.2 a hut", MARKS);
        assertEquals(new Pos(12, 64, -4), BuildTarget.resolve(parsed, FEET, 0, null, MARKS, true, 3).origin());
    }

    @Test
    void marksAreMatchedIgnoringCase() {
        BuildTarget.Parsed parsed = BuildTarget.parse("at gate an archway", MARKS);
        assertEquals(BuildTarget.Kind.MARK, parsed.kind());
        assertEquals("Gate", parsed.mark());
        assertEquals("an archway", parsed.prompt());
        assertEquals(new Pos(10, 70, 10), BuildTarget.resolve(parsed, FEET, 0, null, MARKS, true, 3).origin());
    }

    @Test
    void atMeMeansTheFeet() {
        BuildTarget.Parsed parsed = BuildTarget.parse("at me a campfire ring", MARKS);
        assertEquals(BuildTarget.Kind.FEET, parsed.kind());
        assertEquals(FEET, BuildTarget.resolve(parsed, FEET, 0, null, MARKS, true, 3).origin());
    }

    @Test
    void anythingElseAfterAtIsJustPartOfThePrompt() {
        BuildTarget.Parsed parsed = BuildTarget.parse("at the beach, a small hut", MARKS);
        assertEquals(BuildTarget.Kind.LOOK, parsed.kind());
        assertEquals("at the beach, a small hut", parsed.prompt());

        // Two numbers is not a position.
        BuildTarget.Parsed partial = BuildTarget.parse("at 3 4 towers", MARKS);
        assertEquals(BuildTarget.Kind.LOOK, partial.kind());
    }
}
