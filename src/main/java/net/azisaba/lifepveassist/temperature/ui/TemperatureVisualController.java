package net.azisaba.lifepveassist.temperature.ui;

import net.azisaba.lifepveassist.temperature.config.TemperatureConfig;
import net.azisaba.lifepveassist.temperature.model.PlayerTemperatureState;
import net.azisaba.lifepveassist.temperature.model.TemperatureEvaluation;
import org.bukkit.Bukkit;
import org.bukkit.WorldBorder;
import org.bukkit.entity.Player;

/**
 * 高温時の赤い画面枠（偽 WorldBorder）および低温時の凍結オーバーレイ（freezeTicks）を管理するコントローラ。
 */
public class TemperatureVisualController {

    /**
     * 評価結果に応じて高温・低温の視界エフェクトを適用または解除します。
     */
    public void updateVisualEffects(
            Player player,
            PlayerTemperatureState state,
            TemperatureConfig.Stage2PenaltyConfig stage2,
            TemperatureEvaluation eval
    ) {
        if (eval.applyHeatVisual() && stage2.heatFireOverlay()) {
            WorldBorder realBorder = player.getWorld().getWorldBorder();
            if (!state.isVisualFireApplied()) {
                state.setPreviousWorldBorder(player.getWorldBorder());
                state.setPreviousWorldBorderWorldName(player.getWorld().getName());
                WorldBorder redBorder = Bukkit.createWorldBorder();
                redBorder.setCenter(realBorder.getCenter());
                redBorder.setSize(realBorder.getSize());
                redBorder.setDamageAmount(0.0);
                redBorder.setDamageBuffer(0.0);
                redBorder.setWarningDistance(Integer.MAX_VALUE);
                player.setWorldBorder(redBorder);
                state.setAppliedRedWorldBorder(redBorder);
                state.setVisualFireApplied(true);
            } else {
                WorldBorder active = player.getWorldBorder();
                if (active != null && active == state.getAppliedRedWorldBorder()) {
                    active.setCenter(realBorder.getCenter());
                    active.setSize(realBorder.getSize());
                }
            }
        } else if (state.isVisualFireApplied()) {
            restoreWorldBorder(player, state);
        }

        if (eval.applyColdVisual() && stage2.coldFreezeOverlay()) {
            player.lockFreezeTicks(true);
            player.setFreezeTicks(stage2.coldFreezeTicks());
            state.setFreezeOverlayApplied(true);
        } else if (state.isFreezeOverlayApplied()) {
            player.lockFreezeTicks(false);
            player.setFreezeTicks(0);
            state.setFreezeOverlayApplied(false);
        }
    }

    /**
     * 適用中の視界エフェクトをすべて安全に解除します。
     */
    public void clearVisualEffects(Player player, PlayerTemperatureState state) {
        if (state.isVisualFireApplied()) {
            restoreWorldBorder(player, state);
        }
        if (state.isFreezeOverlayApplied()) {
            player.lockFreezeTicks(false);
            player.setFreezeTicks(0);
            state.setFreezeOverlayApplied(false);
        }
    }

    /**
     * 自分が設定した偽 WorldBorder が現在も適用されている場合のみ元へ戻します。
     * 他プラグインが後から別の per-player ボーダーを設定していた場合は上書きせず、
     * 仮想ボーダー（{@code previous.getWorld() == null}）はワールド移動後も復元し、
     * 別ワールド固有のボーダーで {@link UnsupportedOperationException} が発生する場合のみ {@code null} へ戻します。
     */
    private void restoreWorldBorder(Player player, PlayerTemperatureState state) {
        WorldBorder current = player.getWorldBorder();
        WorldBorder applied = state.getAppliedRedWorldBorder();
        if (applied != null && current == applied) {
            WorldBorder previous = state.getPreviousWorldBorder();
            String previousWorld = state.getPreviousWorldBorderWorldName();
            if (previous != null && (previous.getWorld() == null
                    || (previousWorld != null && previousWorld.equals(player.getWorld().getName())))) {
                try {
                    player.setWorldBorder(previous);
                } catch (UnsupportedOperationException e) {
                    player.setWorldBorder(null);
                }
            } else {
                player.setWorldBorder(null);
            }
        }
        state.setAppliedRedWorldBorder(null);
        state.setPreviousWorldBorder(null);
        state.setPreviousWorldBorderWorldName(null);
        state.setVisualFireApplied(false);
    }
}
