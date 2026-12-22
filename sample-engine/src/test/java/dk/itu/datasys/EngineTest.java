package dk.itu.datasys;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dk.itu.datasys.execution.JoinMode;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class EngineTest {

    @Test
    void teamName() {
        assertEquals("Team Sample Solution", new Engine().teamName());
    }

    @Test
    void addsTheSemicolonThatAStatementOnTheCommandLineMayLack() {
        assertEquals("SELECT * FROM trips;", Engine.terminated("SELECT * FROM trips"));
        assertEquals("SELECT * FROM trips;", Engine.terminated("  SELECT * FROM trips  "));
        assertEquals("SELECT * FROM trips;", Engine.terminated("SELECT * FROM trips;"));
    }

    /** The flag is taken off the command line, so what is left is what says which SQL to run. */
    @Test
    void readsTheJoinModeOfTheCommandLineAndRemovesIt() {
        List<String> arguments = new ArrayList<>(List.of("-j", "syntax", "-f", "script.sql"));

        assertEquals(JoinMode.SYNTAX, Engine.joinMode(arguments));
        assertEquals(List.of("-f", "script.sql"), arguments);
    }

    @Test
    void optimizesTheJoinOrderWithoutTheFlag() {
        List<String> arguments = new ArrayList<>(List.of("-c", "SELECT * FROM trips"));

        assertEquals(JoinMode.OPTIMIZED, Engine.joinMode(arguments));
        assertEquals(List.of("-c", "SELECT * FROM trips"), arguments);
    }

    @Test
    void rejectsAJoinModeItDoesNotHave() {
        assertThrows(IllegalArgumentException.class,
                () -> Engine.joinMode(new ArrayList<>(List.of("-j", "greedy", "-f", "script.sql"))));
        assertThrows(IllegalArgumentException.class,
                () -> Engine.joinMode(new ArrayList<>(List.of("-f", "script.sql", "-j"))));
    }
}
