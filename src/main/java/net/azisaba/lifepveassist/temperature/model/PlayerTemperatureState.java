package net.azisaba.lifepveassist.temperature.model;

import org.bukkit.WorldBorder;

import java.util.UUID;

/**
 * オンラインプレイヤーごとの温度ランタイム状態。
 * すべてのフィールド読み書きは Bukkit メインスレッド上でのみ行います。
 */
public class PlayerTemperatureState {

    private final UUID uuid;
    private double temperature;
    private boolean loaded;
    private boolean readOnly;
    private boolean dirty;
    private boolean bypassEnabled;

    private long lastLockRetryMillis;
    private boolean lockRetryInFlight;

    /** 即死ライン到達時のみ true（不死のトーテム無効化・二重即死防止に使用） */
    private boolean totemBlockPending;
    private TemperatureDeathCause pendingDeathCause = TemperatureDeathCause.NONE;
    private double pendingDeathTemperature;

    private long lastExternalChangeMillis;
    private long lastWarningMillis;
    private long lastDamageMillis;

    private String currentZoneKey;
    private int zoneStaySeconds;

    private boolean visualFireApplied;
    private WorldBorder appliedRedWorldBorder;
    private WorldBorder previousWorldBorder;
    private String previousWorldBorderWorldName;
    private boolean freezeOverlayApplied;

    public PlayerTemperatureState(UUID uuid, double initialTemperature, long nowMillis) {
        this.uuid = uuid;
        this.temperature = initialTemperature;
        this.loaded = false;
        this.readOnly = false;
        this.dirty = false;
        this.bypassEnabled = false;
        this.lastExternalChangeMillis = nowMillis;
    }

    // --- Getters / Setters ---

    public UUID getUuid() { return uuid; }

    public double getTemperature() { return temperature; }
    public void setTemperature(double temperature) { this.temperature = temperature; }

    public boolean isLoaded() { return loaded; }
    public void setLoaded(boolean loaded) { this.loaded = loaded; }

    public boolean isReadOnly() { return readOnly; }
    public void setReadOnly(boolean readOnly) { this.readOnly = readOnly; }

    public boolean isDirty() { return dirty; }
    public void setDirty(boolean dirty) { this.dirty = dirty; }

    public boolean isBypassEnabled() { return bypassEnabled; }
    public void setBypassEnabled(boolean bypassEnabled) { this.bypassEnabled = bypassEnabled; }

    public long getLastLockRetryMillis() { return lastLockRetryMillis; }
    public void setLastLockRetryMillis(long lastLockRetryMillis) { this.lastLockRetryMillis = lastLockRetryMillis; }

    public boolean isLockRetryInFlight() { return lockRetryInFlight; }
    public void setLockRetryInFlight(boolean lockRetryInFlight) { this.lockRetryInFlight = lockRetryInFlight; }

    public boolean isTotemBlockPending() { return totemBlockPending; }
    public void setTotemBlockPending(boolean totemBlockPending) { this.totemBlockPending = totemBlockPending; }

    public TemperatureDeathCause getPendingDeathCause() { return pendingDeathCause; }
    public void setPendingDeathCause(TemperatureDeathCause pendingDeathCause) { this.pendingDeathCause = pendingDeathCause; }

    public double getPendingDeathTemperature() { return pendingDeathTemperature; }
    public void setPendingDeathTemperature(double pendingDeathTemperature) { this.pendingDeathTemperature = pendingDeathTemperature; }

    public long getLastExternalChangeMillis() { return lastExternalChangeMillis; }
    public void setLastExternalChangeMillis(long lastExternalChangeMillis) { this.lastExternalChangeMillis = lastExternalChangeMillis; }

    public long getLastWarningMillis() { return lastWarningMillis; }
    public void setLastWarningMillis(long lastWarningMillis) { this.lastWarningMillis = lastWarningMillis; }

    public long getLastDamageMillis() { return lastDamageMillis; }
    public void setLastDamageMillis(long lastDamageMillis) { this.lastDamageMillis = lastDamageMillis; }

    public String getCurrentZoneKey() { return currentZoneKey; }

    public boolean isVisualFireApplied() { return visualFireApplied; }
    public void setVisualFireApplied(boolean visualFireApplied) { this.visualFireApplied = visualFireApplied; }

    public WorldBorder getAppliedRedWorldBorder() { return appliedRedWorldBorder; }
    public void setAppliedRedWorldBorder(WorldBorder appliedRedWorldBorder) { this.appliedRedWorldBorder = appliedRedWorldBorder; }

    public WorldBorder getPreviousWorldBorder() { return previousWorldBorder; }
    public void setPreviousWorldBorder(WorldBorder previousWorldBorder) { this.previousWorldBorder = previousWorldBorder; }

    public String getPreviousWorldBorderWorldName() { return previousWorldBorderWorldName; }
    public void setPreviousWorldBorderWorldName(String previousWorldBorderWorldName) { this.previousWorldBorderWorldName = previousWorldBorderWorldName; }

    public boolean isFreezeOverlayApplied() { return freezeOverlayApplied; }
    public void setFreezeOverlayApplied(boolean freezeOverlayApplied) { this.freezeOverlayApplied = freezeOverlayApplied; }

    // --- State operations ---

    /**
     * 温度由来死亡の一時フラグおよび付随情報をクリアします。
     */
    public void clearPendingDeath() {
        this.totemBlockPending = false;
        this.pendingDeathCause = TemperatureDeathCause.NONE;
        this.pendingDeathTemperature = 0.0;
    }

    /**
     * 同一の温度変化ゾーン (TemperatureZone) 内に連続して滞在している秒数を 1 秒分カウントアップします。
     * 別ゾーンへ移動した場合は 1 秒から再カウントし、ゾーン外 ({@code null}) の場合は 0 にリセットします。
     *
     * @param zoneKey 現在滞在中のゾーン識別キー（ゾーン外の場合は {@code null}）
     * @return 現在の連続滞在秒数
     */
    public int tickZoneStay(String zoneKey) {
        if (zoneKey == null) {
            this.currentZoneKey = null;
            this.zoneStaySeconds = 0;
            return 0;
        }
        if (zoneKey.equals(this.currentZoneKey)) {
            this.zoneStaySeconds++;
        } else {
            this.currentZoneKey = zoneKey;
            this.zoneStaySeconds = 1;
        }
        return this.zoneStaySeconds;
    }

    /**
     * 温度変化ゾーンの連続滞在カウントをリセットします。
     */
    public void resetZoneStay() {
        this.currentZoneKey = null;
        this.zoneStaySeconds = 0;
    }
}
