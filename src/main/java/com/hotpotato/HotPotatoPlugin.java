package com.hotpotato;

import com.hotpotato.api.HotPotatoApi;
import org.bukkit.plugin.ServicePriority;
import com.hotpotato.command.HotPotatoCommand;
import com.hotpotato.config.MessageService;
import com.hotpotato.config.PluginSettings;
import com.hotpotato.data.StatsRepository;
import com.hotpotato.listener.HotPotatoListener;
import com.hotpotato.player.PendingRestoreRepository;
import com.hotpotato.matchmaking.MatchmakingManager;
import com.hotpotato.ui.SidebarService;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;

public final class HotPotatoPlugin extends JavaPlugin {
    private PluginSettings settings;
    private MessageService messages;
    private StatsRepository statsRepository;
    private PendingRestoreRepository restoreRepository;
    private MatchmakingManager matchmaking;
    private SidebarService sidebar;
    private CoreApi api;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        saveResourceIfMissing("stats.yml");
        saveResourceIfMissing("matchmaking.yml");

        settings = PluginSettings.load(getConfig());
        messages = new MessageService(getDataFolder());
        mergeMessageDefaults();
        statsRepository = new StatsRepository(getDataFolder(), null);
        statsRepository.load();
        restoreRepository = new PendingRestoreRepository(getDataFolder(), getLogger());
        restoreRepository.load(getServer());
        sidebar = new SidebarService(messages);
        matchmaking = new MatchmakingManager(
                this,
                statsRepository,
                sidebar,
                restoreRepository,
                settings,
                messages
        );
        matchmaking.load();
        api = new CoreApi(matchmaking, statsRepository);
        getServer().getServicesManager().register(HotPotatoApi.class, api, this, ServicePriority.Normal);

        HotPotatoCommand command = new HotPotatoCommand(this, statsRepository, matchmaking);
        if (getCommand("hpl") != null) {
            getCommand("hpl").setExecutor(command);
            getCommand("hpl").setTabCompleter(command);
        }
        getServer().getPluginManager().registerEvents(new HotPotatoListener(this, matchmaking), this);
        getLogger().info("HotPotato 已启用，目标 Paper 1.21.11。");
    }

    @Override
    public void onDisable() {
        if (matchmaking != null) {
            matchmaking.shutdown();
        }
        if (api != null) {
            api.close();
            getServer().getServicesManager().unregister(HotPotatoApi.class, api);
        }
        if (restoreRepository != null) restoreRepository.save();
        if (statsRepository != null) {
            statsRepository.save();
        }
        getLogger().info("HotPotato 已安全关闭。");
    }

    public void reloadPluginFiles() {
        reloadConfig();
        PluginSettings loadedSettings = PluginSettings.load(getConfig());
        mergeMessageDefaults();
        if (matchmaking != null) {
            matchmaking.reload(loadedSettings, messages);
        }
        settings = loadedSettings;
    }

    public PluginSettings settings() {
        return settings;
    }

    public MessageService messages() {
        return messages;
    }

    private void saveResourceIfMissing(String name) {
        File file = new File(getDataFolder(), name);
        if (!file.exists()) {
            saveResource(name, false);
        }
    }

    private void mergeMessageDefaults() {
        try (InputStream resource = getResource("messages.yml")) {
            if (resource == null) {
                messages.load();
            } else {
                messages.mergeDefaults(resource);
            }
        } catch (IOException | RuntimeException exception) {
            throw new IllegalStateException("Cannot load messages.yml: " + exception.getMessage(), exception);
        }
    }
}
