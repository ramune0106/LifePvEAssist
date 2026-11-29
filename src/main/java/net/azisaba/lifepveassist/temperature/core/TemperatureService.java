package net.azisaba.lifepveassist.temperature.core;

import net.azisaba.lifepveassist.temperature.armor.ArmorInspector;
import net.azisaba.lifepveassist.temperature.config.TemperatureConfig;
import net.azisaba.lifepveassist.temperature.model.ArmorTempResistance;
import net.azisaba.lifepveassist.temperature.model.PlayerTemperatureState;
import net.azisaba.lifepveassist.temperature.model.TemperatureCalculator;
import net.azisaba.lifepveassist.temperature.model.TemperatureDeathCause;
import net.azisaba.lifepveassist.temperature.model.TemperatureEvaluation;
import net.azisaba.lifepveassist.temperature.storage.TemperatureRepository;
import net.azisaba.lifepveassist.temperature.ui.BossBarController;
import net.azisaba.lifepveassist.temperature.ui.TemperatureVisualController;
import net.azisaba.lifepveassist.temperature.ui.WarningController;
import net.azisaba.lifepveassist.temperature.zone.TemperatureZone;
import net.azisaba.lifepveassist.temperature.zone.ZoneManager;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.logging.Level;

/**
 * 温度管理機能のコアサービス。
 * 毎秒 (20tick) の5ステップ固定パイプライン、Join 後の DB 読込＋オフライン回復、
 * 読み取り専用モードからの自動復帰、メモリ＆dirty フラグ定期保存、免除処理、死亡処理を統括します。
 */
public class TemperatureService {

    private static final MiniMessage MINI = MiniMessage.miniMessage();
    private static final long READ_ONLY_RETRY_INTERVAL_MILLIS = 5_000L;

    private final Plugin plugin;
    private final String lockOwner;
    private final ArmorInspector armorInspector;
    private final TemperatureRepository repository;
    private final ZoneManager zoneManager;
    private final BossBarController bossBarController;
    private final WarningController warningController;
    private final TemperatureVisualController visualController;
    private final TemperaturePenaltyApplier penaltyApplier;
    private final ExecutorService joinExecutor;
    private final ExecutorService dbExecutor;

    private volatile TemperatureConfig config;
    private volatile boolean running;
    private final Map<UUID, PlayerTemperatureState> states = new ConcurrentHashMap<>();

    private BukkitTask mainTickTask;
    private BukkitTask autoSaveTask;

    public TemperatureService(
            Plugin plugin,
            TemperatureConfig initialConfig,
            String lockOwner,
            ArmorInspector armorInspector,
            TemperatureRepository repository,
            ZoneManager zoneManager,
            BossBarController bossBarController,
            WarningController warningController,
            TemperatureVisualController visualController,
            TemperaturePenaltyApplier penaltyApplier,
            ExecutorService joinExecutor,
            ExecutorService dbExecutor
    ) {
        this.plugin = plugin;
        this.config = initialConfig;
        this.lockOwner = lockOwner;
        this.armorInspector = armorInspector;
        this.repository = repository;
        this.zoneManager = zoneManager;
        this.bossBarController = bossBarController;
        this.warningController = warningController;
        this.visualController = visualController;
        this.penaltyApplier = penaltyApplier;
        this.joinExecutor = joinExecutor;
        this.dbExecutor = dbExecutor;
    }

    public TemperatureConfig getConfig() {
        return config;
    }

    public void reloadConfig(TemperatureConfig nextConfig) {
        this.config = nextConfig;
        restartAutoSave();
    }

    public void start() {
        this.running = true;
        for (Player player : Bukkit.getOnlinePlayers()) {
            onPlayerJoin(player);
        }
        this.mainTickTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tickAllPlayers, 20L, 20L);
        restartAutoSave();
    }

    private void restartAutoSave() {
        if (autoSaveTask != null) {
            autoSaveTask.cancel();
            autoSaveTask = null;
        }
        long periodTicks = Math.max(10, config.storage().saveIntervalSeconds()) * 20L;
        // メインスレッド上の tickAllPlayers と競合せずにスナップショット取得・dirty リセットを行い、
        // 実 DB 書き込みは直後に dbExecutor へ非同期委譲するため同期タイマーで起動する
        this.autoSaveTask = Bukkit.getScheduler().runTaskTimer(plugin, this::flushDirtyPlayersAsync, periodTicks, periodTicks);
    }

    public void shutdown() {
        this.running = false;
        if (mainTickTask != null) {
            mainTickTask.cancel();
            mainTickTask = null;
        }
        if (autoSaveTask != null) {
            autoSaveTask.cancel();
            autoSaveTask = null;
        }

        // オンライン中かつロックを正当に所有しているプレイヤーのみ保存する（オフライン済みプレイヤーの二重上書きを防ぐ）
        Map<UUID, Double> snapshot = new HashMap<>();
        for (Player player : Bukkit.getOnlinePlayers()) {
            PlayerTemperatureState state = states.get(player.getUniqueId());
            if (state != null) {
                visualController.clearVisualEffects(player, state);
                if (state.isLoaded() && !state.isReadOnly()) {
                    snapshot.put(player.getUniqueId(), state.getTemperature());
                }
            }
        }

        bossBarController.clearAll();
        zoneManager.clearAllPreviews();
        states.clear();

        if (!snapshot.isEmpty()) {
            try {
                repository.savePlayersAndReleaseLocksBatch(lockOwner, snapshot);
            } catch (SQLException e) {
                plugin.getLogger().log(Level.SEVERE, "[Temperature] サーバー停止時の温度一括保存に失敗しました。", e);
            }
        }
    }

    /**
     * Join 後に移動元サーバーのロック解放を待ってから DB の最新温度を読み込みます。
     * 読み込み完了までは温度処理を一時保留し、他サーバーがロックを保持し続けている場合は読み取り専用モードで待機しつつ定期再取得します。
     */
    public void onPlayerJoin(Player player) {
        UUID uuid = player.getUniqueId();
        TemperatureConfig cfg = this.config;
        long joinTime = System.currentTimeMillis();

        PlayerTemperatureState state = new PlayerTemperatureState(uuid, cfg.defaultTemp(), joinTime);
        states.put(uuid, state);

        joinExecutor.execute(() -> {
            TemperatureRepository.LoadedPlayerRow row;
            try {
                row = repository.loadAndAcquireLock(
                        uuid,
                        lockOwner,
                        cfg.defaultTemp(),
                        cfg.storage().joinLoadMaxWaitMillis(),
                        cfg.storage().lockTimeoutMillis()
                );
            } catch (SQLException e) {
                plugin.getLogger().log(Level.SEVERE, "[Temperature] プレイヤー温度の DB 読み込みに失敗しました: " + uuid, e);
                runOnMainThreadIfRunning(() -> {
                    if (states.get(uuid) == state) {
                        states.remove(uuid, state);
                        if (player.isOnline()) {
                            player.kick(MINI.deserialize("<red>温度データの読み込みに失敗しました。時間をおいて再接続してください。"));
                        }
                    }
                });
                return;
            }

            // loadAndAcquireLock は最大 joinLoadMaxWaitMillis 待機するため、待機完了後の現在時刻で経過秒数を算出する
            long loadedAt = System.currentTimeMillis();
            runOnMainThreadIfRunning(() -> {
                PlayerTemperatureState current = states.get(uuid);
                if (current != state || !player.isOnline()) {
                    // 別セッション（同一サーバー再Join）へ切り替わっていない場合のみロック解放する
                    if (current == null && row.lockAcquired()) {
                        double releaseTemp = computeEffectiveTemperature(row, cfg, loadedAt);
                        dbExecutor.execute(() -> {
                            try {
                                repository.savePlayerAndReleaseLock(uuid, lockOwner, releaseTemp);
                            } catch (SQLException e) {
                                plugin.getLogger().log(Level.WARNING,
                                        "[Temperature] Join 読込中に切断されたプレイヤーのロック解放に失敗しました: " + uuid, e);
                            }
                        });
                    }
                    if (current == state) {
                        states.remove(uuid, state);
                    }
                    return;
                }

                boolean active = applyLoadedRow(current, row, this.config, loadedAt);
                if (!active) {
                    current.setLastLockRetryMillis(loadedAt);
                    plugin.getLogger().warning("[Temperature] 他サーバーが温度ロックを保持中のため読み取り専用モードにします: " + uuid);
                    if (this.config.isEnabledWorld(player.getWorld())) {
                        bossBarController.updateReadOnly(player, this.config, current.getTemperature());
                    }
                    return;
                }

                if (this.config.isEnabledWorld(player.getWorld())) {
                    evaluateAndApply(player, current, this.config, System.currentTimeMillis(), false);
                }
            });
        });
    }

    /**
     * 読み取り専用モードのプレイヤーに対して、待機なし (maxWait=0) でロック再取得を試行します。
     */
    private void retryAcquireLockIfDue(Player player, PlayerTemperatureState state, TemperatureConfig cfg, long now) {
        if (state.isLockRetryInFlight() || (now - state.getLastLockRetryMillis()) < READ_ONLY_RETRY_INTERVAL_MILLIS) {
            return;
        }
        UUID uuid = player.getUniqueId();
        state.setLockRetryInFlight(true);
        state.setLastLockRetryMillis(now);

        joinExecutor.execute(() -> {
            TemperatureRepository.LoadedPlayerRow row;
            try {
                row = repository.loadAndAcquireLock(
                        uuid,
                        lockOwner,
                        cfg.defaultTemp(),
                        0L,
                        cfg.storage().lockTimeoutMillis()
                );
            } catch (SQLException e) {
                plugin.getLogger().log(Level.WARNING, "[Temperature] 読み取り専用からのロック再取得に失敗しました: " + uuid, e);
                runOnMainThreadIfRunning(() -> {
                    if (states.get(uuid) == state) {
                        state.setLockRetryInFlight(false);
                    }
                });
                return;
            }

            long loadedAt = System.currentTimeMillis();
            runOnMainThreadIfRunning(() -> {
                PlayerTemperatureState current = states.get(uuid);
                if (current != state || !player.isOnline()) {
                    if (current == null && row.lockAcquired()) {
                        double releaseTemp = computeEffectiveTemperature(row, cfg, loadedAt);
                        dbExecutor.execute(() -> {
                            try {
                                repository.savePlayerAndReleaseLock(uuid, lockOwner, releaseTemp);
                            } catch (SQLException e) {
                                plugin.getLogger().log(Level.WARNING,
                                        "[Temperature] 切断済みプレイヤーの再取得ロック解放に失敗しました: " + uuid, e);
                            }
                        });
                    }
                    return;
                }

                state.setLockRetryInFlight(false);
                if (!state.isReadOnly()) {
                    return;
                }

                if (row.lockAcquired()) {
                    applyLoadedRow(state, row, this.config, loadedAt);
                    plugin.getLogger().info("[Temperature] ロックを再取得できたため通常管理へ復帰しました: " + uuid);
                    if (this.config.isEnabledWorld(player.getWorld())) {
                        evaluateAndApply(player, state, this.config, System.currentTimeMillis(), false);
                    }
                } else {
                    state.setTemperature(row.temperature());
                    if (this.config.isEnabledWorld(player.getWorld())) {
                        bossBarController.updateReadOnly(player, this.config, state.getTemperature());
                    }
                }
            });
        });
    }

    private static boolean applyLoadedRow(
            PlayerTemperatureState state,
            TemperatureRepository.LoadedPlayerRow row,
            TemperatureConfig cfg,
            long loadedAtMillis
    ) {
        return TemperatureCalculator.applyLoadedPlayerState(
                state,
                row.temperature(),
                row.previousUpdatedAtMillis(),
                row.existed(),
                row.lockAcquired(),
                cfg.defaultTemp(),
                cfg.recovery().delaySeconds(),
                cfg.recovery().ratePerSecond(),
                loadedAtMillis
        );
    }

    private static double computeEffectiveTemperature(
            TemperatureRepository.LoadedPlayerRow row,
            TemperatureConfig cfg,
            long loadedAtMillis
    ) {
        return TemperatureCalculator.computeEffectiveTemperature(
                row.temperature(),
                row.previousUpdatedAtMillis(),
                row.existed(),
                cfg.defaultTemp(),
                cfg.recovery().delaySeconds(),
                cfg.recovery().ratePerSecond(),
                loadedAtMillis
        );
    }

    /**
     * Quit 時に最終温度（絶対値）を保存し、ロックを解放 ({@code locked=false}) します。
     */
    public void onPlayerQuit(Player player) {
        UUID uuid = player.getUniqueId();
        PlayerTemperatureState state = states.remove(uuid);
        bossBarController.hide(player);
        zoneManager.clearPreview(uuid);

        if (state != null) {
            visualController.clearVisualEffects(player, state);
            state.setBypassEnabled(false);
            if (state.isLoaded() && !state.isReadOnly()) {
                double finalTemp = state.getTemperature();
                dbExecutor.execute(() -> {
                    try {
                        boolean released = repository.savePlayerAndReleaseLock(uuid, lockOwner, finalTemp);
                        if (!released) {
                            plugin.getLogger().warning("[Temperature] Quit 時の温度保存をスキップしました（ロック非所有）: " + uuid);
                        }
                    } catch (SQLException e) {
                        plugin.getLogger().log(Level.WARNING, "[Temperature] Quit 時の温度保存に失敗しました: " + uuid, e);
                    }
                });
            }
        }
    }

    public void onWorldChange(Player player) {
        PlayerTemperatureState state = states.get(player.getUniqueId());
        if (!config.isEnabledWorld(player.getWorld())) {
            if (state != null) {
                visualController.clearVisualEffects(player, state);
                state.resetZoneStay();
            }
            bossBarController.hide(player);
        } else if (state != null && state.isReadOnly()) {
            bossBarController.updateReadOnly(player, config, state.getTemperature());
        } else if (state != null && state.isLoaded()) {
            // 対象外 → 対象ワールド: 自然回復タイマーをリセットして再開
            long now = System.currentTimeMillis();
            state.setLastExternalChangeMillis(now);
            state.resetZoneStay();
            evaluateAndApply(player, state, config, now, false);
        }
    }

    /**
     * PlayerDeathEvent (HIGH) を処理し、温度由来死亡時のグローバル死亡メッセージ差し替えと
     * 死亡時デフォルト温度へのリセットを実行します。
     */
    public void handlePlayerDeath(PlayerDeathEvent event) {
        Player player = event.getEntity();
        PlayerTemperatureState state = states.get(player.getUniqueId());
        if (state == null) {
            return;
        }

        if (state.getPendingDeathCause() != TemperatureDeathCause.NONE) {
            String template = (state.getPendingDeathCause() == TemperatureDeathCause.HEAT)
                    ? config.penalties().lethal().heatDeathMessage()
                    : config.penalties().lethal().coldDeathMessage();
            if (template != null && !template.isBlank()) {
                String formatted = template
                        .replace("<player>", player.getName())
                        .replace("<temp>", BossBarController.formatTemp(state.getPendingDeathTemperature()));
                Component customDeathMessage = MINI.deserialize(formatted);
                event.deathMessage(customDeathMessage);
            }
        }

        visualController.clearVisualEffects(player, state);
        state.clearPendingDeath();
        state.resetZoneStay();
        if (!state.isReadOnly()) {
            state.setTemperature(config.defaultTemp());
            state.setLastExternalChangeMillis(System.currentTimeMillis());
            state.setLastWarningMillis(0L);
            state.setLastDamageMillis(0L);
            state.setDirty(true);
        }
    }

    public boolean isTotemBlockPending(Player player) {
        PlayerTemperatureState state = states.get(player.getUniqueId());
        return state != null && state.isTotemBlockPending();
    }

    public boolean isFreezeOverlayManaged(Player player) {
        PlayerTemperatureState state = states.get(player.getUniqueId());
        return state != null && state.isFreezeOverlayApplied();
    }

    /**
     * 指定プレイヤーの温度バイパスモードを ON/OFF 切り替えます。
     *
     * @param player 対象プレイヤー
     * @return 切り替え後にバイパスモードが有効であれば {@code true}、無効（または状態未登録）であれば {@code false}
     */
    public boolean toggleBypass(Player player) {
        PlayerTemperatureState state = states.get(player.getUniqueId());
        if (state == null) {
            return false;
        }
        boolean next = !state.isBypassEnabled();
        state.setBypassEnabled(next);
        if (next) {
            visualController.clearVisualEffects(player, state);
            state.resetZoneStay();
        }
        return next;
    }

    public boolean isBypassEnabled(Player player) {
        PlayerTemperatureState state = states.get(player.getUniqueId());
        return state != null && state.isBypassEnabled();
    }

    public boolean isExempt(Player player, PlayerTemperatureState state) {
        if (state != null && state.isBypassEnabled()) {
            return true;
        }
        GameMode gm = player.getGameMode();
        return gm == GameMode.CREATIVE || gm == GameMode.SPECTATOR;
    }

    public double getTemperature(Player player) {
        PlayerTemperatureState state = states.get(player.getUniqueId());
        return state != null ? state.getTemperature() : config.defaultTemp();
    }

    public boolean isLoaded(Player player) {
        PlayerTemperatureState state = states.get(player.getUniqueId());
        return state != null && state.isLoaded();
    }

    public boolean isReadOnly(Player player) {
        PlayerTemperatureState state = states.get(player.getUniqueId());
        return state != null && state.isReadOnly();
    }

    /**
     * 設定された上限 ({@code armor.max-bonus}) を適用済みの防具温度耐性を取得します。
     */
    public ArmorTempResistance inspectArmor(Player player) {
        return inspectArmor(player, this.config);
    }

    private ArmorTempResistance inspectArmor(Player player, TemperatureConfig cfg) {
        return armorInspector.inspectPlayer(player, cfg.armor().maxBonus());
    }

    /**
     * MythicMobs 経由の温度加算・減算（対象ワールド内・非免除・読み込み済みプレイヤーのみ有効）。
     */
    public void addTemperatureFromMythic(Player player, double delta, boolean resetRecoveryTimer) {
        if (!Double.isFinite(delta)) {
            return;
        }
        TemperatureConfig cfg = this.config;
        if (!cfg.isEnabledWorld(player.getWorld())) {
            return;
        }
        PlayerTemperatureState state = states.get(player.getUniqueId());
        if (state == null || !state.isLoaded() || state.isReadOnly() || isExempt(player, state)) {
            return;
        }
        applyDirectTemperatureChange(player, state, cfg, state.getTemperature() + delta, resetRecoveryTimer);
    }

    /**
     * MythicMobs 経由の温度設定（対象ワールド内・非免除・読み込み済みプレイヤーのみ有効）。
     */
    public void setTemperatureFromMythic(Player player, double value, boolean resetRecoveryTimer) {
        if (!Double.isFinite(value)) {
            return;
        }
        TemperatureConfig cfg = this.config;
        if (!cfg.isEnabledWorld(player.getWorld())) {
            return;
        }
        PlayerTemperatureState state = states.get(player.getUniqueId());
        if (state == null || !state.isLoaded() || state.isReadOnly() || isExempt(player, state)) {
            return;
        }
        applyDirectTemperatureChange(player, state, cfg, value, resetRecoveryTimer);
    }

    /**
     * MythicMobs 経由の温度リセット（対象ワールド内・非免除・読み込み済みプレイヤーのみ有効）。
     */
    public void resetTemperatureFromMythic(Player player) {
        setTemperatureFromMythic(player, config.defaultTemp(), true);
    }

    /**
     * 管理コマンド経由の温度設定（救済・デバッグ用に対象外ワールドでも実行可能）。
     */
    public boolean setTemperatureByAdmin(Player player, double value) {
        if (!Double.isFinite(value)) {
            return false;
        }
        PlayerTemperatureState state = states.get(player.getUniqueId());
        if (state == null || !state.isLoaded() || state.isReadOnly()) {
            return false;
        }
        TemperatureConfig cfg = this.config;
        double clamped = TemperatureCalculator.clampTemperature(value, cfg.defaultTemp());
        long now = System.currentTimeMillis();
        state.setTemperature(clamped);
        state.setLastExternalChangeMillis(now);
        state.setDirty(true);
        if (cfg.isEnabledWorld(player.getWorld())) {
            evaluateAndApply(player, state, cfg, now, false);
        }
        return true;
    }

    public boolean addTemperatureByAdmin(Player player, double delta) {
        if (!Double.isFinite(delta)) {
            return false;
        }
        PlayerTemperatureState state = states.get(player.getUniqueId());
        if (state == null || !state.isLoaded() || state.isReadOnly()) {
            return false;
        }
        return setTemperatureByAdmin(player, state.getTemperature() + delta);
    }

    public boolean resetTemperatureByAdmin(Player player) {
        return setTemperatureByAdmin(player, config.defaultTemp());
    }

    public TemperatureEvaluation evaluateCurrent(Player player) {
        TemperatureConfig cfg = this.config;
        double temp = getTemperature(player);
        ArmorTempResistance res = inspectArmor(player, cfg);
        return evaluateWithConfig(temp, cfg, res);
    }

    private void applyDirectTemperatureChange(
            Player player,
            PlayerTemperatureState state,
            TemperatureConfig cfg,
            double newTemp,
            boolean resetRecoveryTimer
    ) {
        double clamped = TemperatureCalculator.clampTemperature(newTemp, cfg.defaultTemp());
        long now = System.currentTimeMillis();
        state.setTemperature(clamped);
        if (resetRecoveryTimer) {
            state.setLastExternalChangeMillis(now);
        }
        state.setDirty(true);
        evaluateAndApply(player, state, cfg, now, false);
    }

    /**
     * 毎秒 (20tick) の5ステップ固定パイプライン。
     */
    private void tickAllPlayers() {
        long now = System.currentTimeMillis();
        TemperatureConfig cfg = this.config;
        for (Player player : Bukkit.getOnlinePlayers()) {
            tickPlayer(player, cfg, now);
        }
    }

    private void tickPlayer(Player player, TemperatureConfig cfg, long now) {
        PlayerTemperatureState state = states.get(player.getUniqueId());

        if (!cfg.isEnabledWorld(player.getWorld())) {
            if (state != null) {
                visualController.clearVisualEffects(player, state);
                state.resetZoneStay();
                if (state.isReadOnly()) {
                    retryAcquireLockIfDue(player, state, cfg, now);
                }
            }
            bossBarController.hide(player);
        } else if (state == null) {
            // Join 直後の状態未登録時は処理しない
        } else if (state.isReadOnly()) {
            visualController.clearVisualEffects(player, state);
            state.resetZoneStay();
            bossBarController.updateReadOnly(player, cfg, state.getTemperature());
            retryAcquireLockIfDue(player, state, cfg, now);
        } else if (!state.isLoaded()) {
            // DB 読み込み完了まで待機
        } else if (player.isDead()) {
            visualController.clearVisualEffects(player, state);
            state.resetZoneStay();
        } else if (isExempt(player, state)) {
            // 免除中（クリエイティブ・スペクテイター・バイパス ON）は温度変化・デメリットすべて停止し BossBar のみ維持
            visualController.clearVisualEffects(player, state);
            state.resetZoneStay();
            ArmorTempResistance res = inspectArmor(player, cfg);
            TemperatureEvaluation eval = evaluateWithConfig(state.getTemperature(), cfg, res);
            bossBarController.update(player, cfg, eval, res);
        } else {
            applyZoneOrRecovery(player, state, cfg, now);
            evaluateAndApply(player, state, cfg, now, true);
        }
    }

    private void applyZoneOrRecovery(Player player, PlayerTemperatureState state, TemperatureConfig cfg, long now) {
        // Step 2: Zone 判定・適用（プレイヤーごとの個別滞在秒数カウント）
        TemperatureZone activeZone = zoneManager.findStrongestZoneAt(player.getLocation());
        if (activeZone != null) {
            int stayed = state.tickZoneStay(activeZone.name().toLowerCase(Locale.ROOT));
            if (stayed % activeZone.intervalSeconds() == 0) {
                double next = TemperatureCalculator.clampTemperature(
                        state.getTemperature() + activeZone.delta(), cfg.defaultTemp());
                state.setTemperature(next);
                state.setLastExternalChangeMillis(now);
                state.setDirty(true);
            }
        } else {
            // ゾーンを出た時点でタイマーリセット（ゾーン内は自然回復なし）
            if (state.getCurrentZoneKey() != null) {
                state.resetZoneStay();
                state.setLastExternalChangeMillis(now);
            }

            // Step 3: 自然回復（ゾーン外かつ最後の外部変化から delay 秒経過で回復。自然回復ではタイマーをリセットしない）
            long delayMillis = cfg.recovery().delaySeconds() * 1000L;
            if ((now - state.getLastExternalChangeMillis()) >= delayMillis) {
                double current = state.getTemperature();
                if (Math.abs(current - cfg.defaultTemp()) > 1e-6) {
                    double next = TemperatureCalculator.stepRecovery(
                            current, cfg.defaultTemp(), cfg.recovery().ratePerSecond());
                    state.setTemperature(next);
                    state.setDirty(true);
                }
            }
        }
    }

    private void evaluateAndApply(
            Player player,
            PlayerTemperatureState state,
            TemperatureConfig cfg,
            long now,
            boolean allowPeriodicDamage
    ) {
        if (player.isDead() || !player.isOnline()) {
            return;
        }

        // Step 4: 防具耐性の再集計（上限キャップ適用）
        ArmorTempResistance resistance = inspectArmor(player, cfg);
        TemperatureEvaluation eval = evaluateWithConfig(state.getTemperature(), cfg, resistance);

        // BossBar 更新
        bossBarController.update(player, cfg, eval, resistance);

        if (isExempt(player, state)) {
            visualController.clearVisualEffects(player, state);
            return;
        }

        // Step 5-1: 即死判定（二重実行防止 + トーテム無効化）
        if (eval.triggerLethal()) {
            penaltyApplier.executeLethalIfNeeded(player, state, eval);
            return;
        }

        // Step 5-2: 第1段階（鈍足・盲目）
        if (eval.applySlownessBlindness()) {
            penaltyApplier.applyStage1Effects(player, cfg.penalties().stage1());
        }

        // Step 5-3: 第2段階（継続ダメージ）
        if (allowPeriodicDamage && eval.applyContinuousDamage()) {
            // 継続ダメージでプレイヤーが死亡した場合は、以降の視界演出・警告処理をスキップする
            if (penaltyApplier.applyPeriodicDamageIfDue(player, state, cfg.penalties().stage2(), eval, now)) {
                return;
            }
        }

        // Step 5-4: 視界エフェクト（4部位でも維持）
        visualController.updateVisualEffects(player, state, cfg.penalties().stage2(), eval);

        // Step 5-5: 警告 Title
        warningController.update(player, cfg.warning(), state, eval, now);
    }

    private TemperatureEvaluation evaluateWithConfig(double temp, TemperatureConfig cfg, ArmorTempResistance resistance) {
        return TemperatureCalculator.evaluate(
                temp,
                cfg.defaultTemp(),
                cfg.baseMinLimit(),
                cfg.baseMaxLimit(),
                resistance,
                cfg.penalties().stage1().offsetFromLethal(),
                cfg.penalties().stage2().offsetFromLethal(),
                cfg.warning().offsetFromLethal(),
                cfg.armor().stage1ImmunityPieces(),
                cfg.armor().stage2DamageImmunityPieces()
        );
    }

    /**
     * dirty フラグが立っているプレイヤーのみを非同期トランザクションで DB へ定期保存します。
     * 保存失敗時の dirty 復元やロック喪失（0行更新）の読み取り専用移行は、必ずメインスレッドに戻し
     * スナップショット取得時点の state インスタンスと一致する場合のみ反映します。
     */
    private void flushDirtyPlayersAsync() {
        Map<UUID, Double> dirtySnapshot = new HashMap<>();
        Map<UUID, PlayerTemperatureState> stateSnapshot = new HashMap<>();
        List<UUID> loadedUuids = new ArrayList<>();
        for (Map.Entry<UUID, PlayerTemperatureState> entry : states.entrySet()) {
            PlayerTemperatureState state = entry.getValue();
            if (state.isLoaded() && !state.isReadOnly()) {
                UUID uuid = entry.getKey();
                loadedUuids.add(uuid);
                stateSnapshot.put(uuid, state);
                if (state.isDirty()) {
                    dirtySnapshot.put(uuid, state.getTemperature());
                    state.setDirty(false);
                }
            }
        }
        if (dirtySnapshot.isEmpty() && loadedUuids.isEmpty()) {
            return;
        }
        dbExecutor.execute(() -> {
            if (!dirtySnapshot.isEmpty()) {
                try {
                    Set<UUID> lostLockUuids = repository.savePlayersKeepLockBatch(lockOwner, dirtySnapshot);
                    if (!lostLockUuids.isEmpty()) {
                        runOnMainThreadIfRunning(() -> markLostLocksReadOnlyOnMain(lostLockUuids, stateSnapshot, "定期オートセーブ"));
                    }
                } catch (SQLException e) {
                    plugin.getLogger().log(Level.WARNING, "[Temperature] 定期オートセーブに失敗しました。次回リトライします。", e);
                    runOnMainThreadIfRunning(() -> restoreDirtyOnMain(dirtySnapshot.keySet(), stateSnapshot));
                }
            }
            List<UUID> renewOnly = loadedUuids.stream()
                    .filter(u -> !dirtySnapshot.containsKey(u))
                    .toList();
            if (!renewOnly.isEmpty()) {
                try {
                    Set<UUID> lostLockUuids = repository.renewLocksBatch(lockOwner, renewOnly);
                    if (!lostLockUuids.isEmpty()) {
                        runOnMainThreadIfRunning(() -> markLostLocksReadOnlyOnMain(lostLockUuids, stateSnapshot, "ロック有効期限の延長"));
                    }
                } catch (SQLException e) {
                    plugin.getLogger().log(Level.WARNING, "[Temperature] データベースのロック有効期限の延長に失敗しました。", e);
                }
            }
        });
    }

    private void restoreDirtyOnMain(Set<UUID> uuids, Map<UUID, PlayerTemperatureState> stateSnapshot) {
        for (UUID uuid : uuids) {
            PlayerTemperatureState current = states.get(uuid);
            if (current != null && current == stateSnapshot.get(uuid) && !current.isReadOnly()) {
                current.setDirty(true);
            }
        }
    }

    private void markLostLocksReadOnlyOnMain(
            Set<UUID> lostLockUuids,
            Map<UUID, PlayerTemperatureState> stateSnapshot,
            String context
    ) {
        long now = System.currentTimeMillis();
        for (UUID uuid : lostLockUuids) {
            PlayerTemperatureState current = states.get(uuid);
            if (current == null || current != stateSnapshot.get(uuid)) {
                // Quit 済み、または同一サーバーへ再 Join された新しいセッションの state には干渉しない
                continue;
            }
            current.setLoaded(false);
            current.setReadOnly(true);
            current.setDirty(false);
            current.setLastLockRetryMillis(now);
            plugin.getLogger().warning("[Temperature] " + context + " でロック喪失を検知したため読み取り専用モードへ移行しました: " + uuid);
        }
    }

    private void runOnMainThreadIfRunning(Runnable task) {
        if (!running || !plugin.isEnabled()) {
            return;
        }
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (running) {
                task.run();
            }
        });
    }
}
