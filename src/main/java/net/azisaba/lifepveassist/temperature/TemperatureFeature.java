package net.azisaba.lifepveassist.temperature;

import net.azisaba.lifepveassist.database.DBConnector;
import net.azisaba.lifepveassist.database.DatabaseConfig;
import net.azisaba.lifepveassist.temperature.armor.ArmorInspector;
import net.azisaba.lifepveassist.temperature.command.TemperatureSubCommand;
import net.azisaba.lifepveassist.temperature.config.TemperatureConfig;
import net.azisaba.lifepveassist.temperature.core.TemperaturePenaltyApplier;
import net.azisaba.lifepveassist.temperature.core.TemperatureService;
import net.azisaba.lifepveassist.temperature.listener.TemperatureLifecycleListener;
import net.azisaba.lifepveassist.temperature.mythic.TemperatureMythicListener;
import net.azisaba.lifepveassist.temperature.storage.TemperatureRepository;
import net.azisaba.lifepveassist.temperature.ui.BossBarController;
import net.azisaba.lifepveassist.temperature.ui.TemperatureVisualController;
import net.azisaba.lifepveassist.temperature.ui.WarningController;
import net.azisaba.lifepveassist.temperature.zone.ZoneManager;
import org.bukkit.Bukkit;
import org.bukkit.event.HandlerList;
import org.bukkit.plugin.java.JavaPlugin;

import java.sql.SQLException;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;

/**
 * LifePvEAssist 内の温度管理機能のライフサイクル管理クラス。
 * {@code temperature.enabled-worlds} が空のサーバーでは DB 接続を含め一切起動せず、
 * 起動時 DB 障害時は温度機能のみ安全に停止します。
 */
public final class TemperatureFeature {

    private final JavaPlugin plugin;
    private final DBConnector dbConnector = new DBConnector();

    private ExecutorService joinExecutor;
    private ExecutorService dbExecutor;
    private TemperatureService service;
    private ZoneManager zoneManager;
    private TemperatureSubCommand subCommand;
    private TemperatureLifecycleListener lifecycleListener;
    private TemperatureMythicListener mythicListener;
    private boolean active;

    public TemperatureFeature(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    /**
     * プラグイン起動時 ({@code onEnable}) から呼ばれる初期化エントリポイント。
     */
    public void enable() {
        enableInternal(true);
    }

    private void enableInternal(boolean initialPluginEnable) {
        if (active) {
            return;
        }
        // 万一前回の途中失敗で残存リソースがあれば確実に解放してから初期化する
        unregisterListeners();

        TemperatureConfig initialConfig = TemperatureConfig.fromSection(
                plugin.getConfig().getConfigurationSection("temperature"),
                plugin.getLogger()
        );

        if (!initialConfig.isFeatureEnabled()) {
            plugin.getLogger().info("[Temperature] enabled-worlds が空のため、温度機能および DB 接続を起動しません。");
            this.active = false;
            return;
        }

        DatabaseConfig dbConfig = DatabaseConfig.fromSection(
                plugin.getConfig().getConfigurationSection("database")
        );

        try {
            dbConnector.init(dbConfig);
            TemperatureRepository repository = new TemperatureRepository(dbConnector.getDataSource());
            repository.initTables();

            // Join 待機・読み取り専用再取得と、定期保存・ロック延長・Zone操作を別プールに分離して飢餓を防ぐ
            AtomicInteger joinSeq = new AtomicInteger(1);
            this.joinExecutor = Executors.newFixedThreadPool(4, r -> {
                Thread t = new Thread(r, "LifePvEAssist-TempJoin-" + joinSeq.getAndIncrement());
                t.setDaemon(true);
                return t;
            });
            AtomicInteger dbSeq = new AtomicInteger(1);
            this.dbExecutor = Executors.newFixedThreadPool(2, r -> {
                Thread t = new Thread(r, "LifePvEAssist-TempDB-" + dbSeq.getAndIncrement());
                t.setDaemon(true);
                return t;
            });

            String rawOwner = initialConfig.serverName() + "-" + UUID.randomUUID().toString().substring(0, 8);
            String lockOwner = rawOwner.length() > 64 ? rawOwner.substring(0, 64) : rawOwner;

            ArmorInspector armorInspector = new ArmorInspector(plugin);
            BossBarController bossBarController = new BossBarController();
            WarningController warningController = new WarningController();
            TemperatureVisualController visualController = new TemperatureVisualController();
            TemperaturePenaltyApplier penaltyApplier = new TemperaturePenaltyApplier(visualController);
            this.zoneManager = new ZoneManager(plugin, repository, dbExecutor);
            this.zoneManager.loadSync(initialConfig.serverName());

            this.service = new TemperatureService(
                    plugin, initialConfig, lockOwner, armorInspector, repository,
                    zoneManager, bossBarController, warningController,
                    visualController, penaltyApplier, joinExecutor, dbExecutor
            );
            this.subCommand = new TemperatureSubCommand(
                    plugin, service, armorInspector, zoneManager, this::reload
            );

            this.lifecycleListener = new TemperatureLifecycleListener(plugin, service);
            Bukkit.getPluginManager().registerEvents(this.lifecycleListener, plugin);
            if (Bukkit.getPluginManager().getPlugin("MythicMobs") != null) {
                this.mythicListener = new TemperatureMythicListener(plugin, service);
                Bukkit.getPluginManager().registerEvents(this.mythicListener, plugin);
                // プラグイン起動時 (PlugMan 等のホットリロード) のみ MythicMobs スキル連携を自動再バインドする
                if (initialPluginEnable && Bukkit.getPluginManager().isPluginEnabled("MythicMobs")
                        && !Bukkit.getOnlinePlayers().isEmpty()) {
                    Bukkit.getScheduler().runTask(plugin, () -> {
                        plugin.getLogger().info("[Temperature] ホットリロードを検知したため MythicMobs のスキル連携を再バインドします。");
                        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "mm reload");
                    });
                }
            }

            service.start();
            this.active = true;
            plugin.getLogger().info("[Temperature] 温度管理機能を有効化しました (server="
                    + initialConfig.serverName() + ", worlds=" + initialConfig.enabledWorlds() + ")。");
        } catch (SQLException | RuntimeException e) {
            plugin.getLogger().log(Level.SEVERE,
                    "[Temperature] DB の初期化に失敗したため、温度機能のみ安全に停止します（LifePvEAssist の他機能には影響しません）。", e);
            disable();
        }
    }

    public void reload() {
        plugin.reloadConfig();
        if (!active) {
            TemperatureConfig next = TemperatureConfig.fromSection(
                    plugin.getConfig().getConfigurationSection("temperature"),
                    plugin.getLogger()
            );
            if (next.isFeatureEnabled()) {
                enableInternal(false);
            }
            return;
        }
        TemperatureConfig next = TemperatureConfig.fromSection(
                plugin.getConfig().getConfigurationSection("temperature"),
                plugin.getLogger()
        );
        service.reloadConfig(next);
        zoneManager.reloadAsync(next.serverName());
    }

    public void disable() {
        this.active = false;
        unregisterListeners();
        if (service != null) {
            service.shutdown();
            service = null;
        }
        shutdownExecutor(joinExecutor);
        joinExecutor = null;
        shutdownExecutor(dbExecutor);
        dbExecutor = null;
        dbConnector.close();
        zoneManager = null;
        subCommand = null;
    }

    private void unregisterListeners() {
        if (lifecycleListener != null) {
            HandlerList.unregisterAll(lifecycleListener);
            lifecycleListener = null;
        }
        if (mythicListener != null) {
            HandlerList.unregisterAll(mythicListener);
            mythicListener = null;
        }
    }

    private static void shutdownExecutor(ExecutorService executor) {
        if (executor == null) {
            return;
        }
        executor.shutdown();
        try {
            executor.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    public boolean isActive() {
        return active;
    }

    public TemperatureSubCommand getSubCommand() {
        return subCommand;
    }
}
