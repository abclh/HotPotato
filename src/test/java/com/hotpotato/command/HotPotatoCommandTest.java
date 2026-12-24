package com.hotpotato.command;

import com.hotpotato.game.MatchOutcome;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HotPotatoCommandTest {
    @Test
    void successfulSpectatorExitHasNoMessageKey() {
        assertNull(HotPotatoCommand.spectatorExitMessageKey(MatchOutcome.success(List.of())));
    }

    @Test
    void spectatorExitFailuresKeepTheirExistingMessageKeys() {
        assertEquals("spectate-exit-restore-pending", HotPotatoCommand.spectatorExitMessageKey(
                MatchOutcome.failure("restore-failed")));
        assertEquals("spectate-exit-not-available", HotPotatoCommand.spectatorExitMessageKey(
                MatchOutcome.failure("not-spectator")));
    }

    @Test
    void onlyRandomJoinAndNewMapAdministrationCommandsAreExposed() {
        assertTrue(HotPotatoCommand.playerSubcommands().contains("join"));
        assertFalse(HotPotatoCommand.playerSubcommands().contains("join <竞技场>"));
        assertTrue(HotPotatoCommand.adminSubcommands().containsAll(
                List.of("wait", "return", "waittime", "check", "map", "instance")));
        assertFalse(HotPotatoCommand.adminSubcommands().contains("setup"));
        assertFalse(HotPotatoCommand.adminSubcommands().contains("create"));
        assertFalse(HotPotatoCommand.adminSubcommands().contains("start"));
        assertFalse(HotPotatoCommand.adminSubcommands().contains("stop"));
    }
}
