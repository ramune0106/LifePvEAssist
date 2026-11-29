package net.azisaba.lifepveassist.temperature.core;

import net.azisaba.lifepveassist.temperature.config.TemperatureConfig;
import net.azisaba.lifepveassist.temperature.model.PlayerTemperatureState;
import net.azisaba.lifepveassist.temperature.model.TemperatureDeathCause;
import net.azisaba.lifepveassist.temperature.model.TemperatureEvaluation;
import net.azisaba.lifepveassist.temperature.model.TemperatureSeverity;
import net.azisaba.lifepveassist.temperature.ui.TemperatureVisualController;
import org.bukkit.entity.Player;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

/**
 * 温度評価結果に基づき、第1段階ポーション効果・第2段階継続ダメージ・即死処理を適用するクラス。
 */
public class TemperaturePenaltyApplier {

    private final TemperatureVisualController visualController;

    public TemperaturePenaltyApplier(TemperatureVisualController visualController) {
        this.visualController = visualController;
    }

    /**
     * 即死ライン到達時の即死処理を実行します（二重実行防止 + トーテム無効化フラグ管理）。
     */
    public void executeLethalIfNeeded(Player player, PlayerTemperatureState state, TemperatureEvaluation eval) {
        if (state.isTotemBlockPending()) {
            return;
        }
        TemperatureDeathCause cause = (eval.severity() == TemperatureSeverity.HOT_LETHAL)
                ? TemperatureDeathCause.HEAT
                : TemperatureDeathCause.COLD;
        executeTemperatureKill(player, state, cause, eval.temperature());
    }

    /**
     * 第1段階デメリット（鈍足・盲目）を適用します。
     */
    public void applyStage1Effects(Player player, TemperatureConfig.Stage1PenaltyConfig stage1) {
        int duration = stage1.effectDurationTicks();
        if (stage1.slownessEnabled()) {
            player.addPotionEffect(new PotionEffect(
                    PotionEffectType.SLOWNESS, duration, stage1.slownessAmplifier(), true, false, true));
        }
        if (stage1.blindnessEnabled()) {
            player.addPotionEffect(new PotionEffect(
                    PotionEffectType.BLINDNESS, duration, stage1.blindnessAmplifier(), true, false, true));
        }
    }

    /**
     * 第2段階の継続ダメージを間隔チェック付きで適用します。
     * {@code bypassArmor=true} の場合は衝撃吸収ハートを先に消費し、残余を HP から直接減算します。
     * {@code bypassArmor=false} の通常ダメージ時は、カスタム死亡メッセージ用の死因のみセットし、
     * 不死のトーテム無効化フラグは立てません。
     *
     * @return このダメージによってプレイヤーが死亡した場合 {@code true}
     */
    public boolean applyPeriodicDamageIfDue(
            Player player,
            PlayerTemperatureState state,
            TemperatureConfig.Stage2PenaltyConfig stage2,
            TemperatureEvaluation eval,
            long nowMillis
    ) {
        if (!stage2.damageEnabled() || stage2.damageAmount() <= 0.0) {
            return false;
        }
        long dmgIntervalMillis = stage2.damageIntervalSeconds() * 1000L;
        if ((nowMillis - state.getLastDamageMillis()) < dmgIntervalMillis) {
            return false;
        }
        state.setLastDamageMillis(nowMillis);
        TemperatureDeathCause cause = eval.severity().isHot()
                ? TemperatureDeathCause.HEAT
                : TemperatureDeathCause.COLD;
        applyContinuousDamage(player, state, stage2.damageAmount(), stage2.damageBypassArmor(), cause, eval.temperature());
        return player.isDead();
    }

    private void executeTemperatureKill(
            Player player,
            PlayerTemperatureState state,
            TemperatureDeathCause cause,
            double deathTemp
    ) {
        visualController.clearVisualEffects(player, state);
        state.setTotemBlockPending(true);
        state.setPendingDeathCause(cause);
        state.setPendingDeathTemperature(deathTemp);
        try {
            player.setHealth(0.0);
        } finally {
            // PlayerDeathEvent で処理されなかった場合でもフラグが残留しないよう確実にクリア
            state.clearPendingDeath();
        }
    }

    private void applyContinuousDamage(
            Player player,
            PlayerTemperatureState state,
            double amount,
            boolean bypassArmor,
            TemperatureDeathCause cause,
            double currentTemp
    ) {
        if (player.isDead() || player.getHealth() <= 0.0) {
            return;
        }
        if (bypassArmor) {
            double remaining = amount;
            double absorption = player.getAbsorptionAmount();
            if (absorption > 0.0) {
                double absorbed = Math.min(absorption, remaining);
                player.setAbsorptionAmount(absorption - absorbed);
                remaining -= absorbed;
            }
            if (remaining <= 0.0) {
                return;
            }
            double nextHealth = Math.max(0.0, player.getHealth() - remaining);
            if (nextHealth <= 0.0) {
                executeTemperatureKill(player, state, cause, currentTemp);
            } else {
                player.setHealth(nextHealth);
            }
        } else {
            // 通常ダメージでは不死のトーテムを阻害せず、死亡した場合のメッセージのみ差し替える
            state.setPendingDeathCause(cause);
            state.setPendingDeathTemperature(currentTemp);
            try {
                player.damage(amount);
            } finally {
                state.clearPendingDeath();
            }
        }
    }
}
