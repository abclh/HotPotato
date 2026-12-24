package com.hotpotato.ui;

import com.hotpotato.config.MessageService;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;
import org.bukkit.scoreboard.DisplaySlot;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.Scoreboard;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 每位参与者独立的 sidebar，避免把“是否为持有者”覆盖给其他玩家。 */
public final class SidebarService {
    private final MessageService messages;
    private final Map<UUID, Scoreboard> boards = new HashMap<>();

    public SidebarService(MessageService messages) {
        this.messages = messages;
    }

    public void show(Player player, String titleKey, String linesKey, Map<String, ?> values) {
        Scoreboard board = boards.computeIfAbsent(player.getUniqueId(), ignored -> createBoard());
        Objective objective = board.getObjective("hpl");
        if (objective == null) {
            objective = createObjective(board);
        }
        if (objective.getDisplaySlot() != DisplaySlot.SIDEBAR) objective.setDisplaySlot(DisplaySlot.SIDEBAR);
        String title = messages.legacy(titleKey, values);
        if (!title.equals(objective.getDisplayName())) objective.setDisplayName(title);

        var obsolete = new HashSet<>(board.getEntries());
        List<String> templates = messages.list(linesKey);
        int score = templates.size();
        for (int index = 0; index < templates.size(); index++) {
            String line = messages.legacyFromTemplate(templates.get(index), values);
            if (line.isEmpty()) {
                line = ChatColor.RESET.toString();
            }
            String uniqueEntry = makeUnique(line, index);
            obsolete.remove(uniqueEntry);
            var current = objective.getScore(uniqueEntry);
            if (!current.isScoreSet() || current.getScore() != score) current.setScore(score);
            score--;
        }
        obsolete.forEach(board::resetScores);
        if (player.getScoreboard() != board) {
            player.setScoreboard(board);
        }
    }

    public void remove(Player player, org.bukkit.scoreboard.Scoreboard original) {
        boards.remove(player.getUniqueId());
        if (original != null && player.isOnline()) {
            player.setScoreboard(original);
        }
    }

    public void clearAll() {
        boards.clear();
    }

    private Scoreboard createBoard() {
        Scoreboard board = Bukkit.getScoreboardManager().getNewScoreboard();
        createObjective(board);
        return board;
    }

    private Objective createObjective(Scoreboard board) {
        return board.registerNewObjective("hpl", "dummy", messages.legacy("sidebar.title", Map.of()));
    }

    private String makeUnique(String line, int index) {
        String suffix = ChatColor.COLOR_CHAR + Integer.toHexString(index % 16);
        return line + suffix;
    }
}
