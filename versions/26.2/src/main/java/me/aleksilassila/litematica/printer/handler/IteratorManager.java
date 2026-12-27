package me.aleksilassila.litematica.printer.handler;

import fi.dy.masa.litematica.data.DataManager;
import fi.dy.masa.malilib.util.LayerMode;
import fi.dy.masa.malilib.util.position.LayerRange;
import java.util.Objects;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.core.spatial.PlayerHeightFilter;
import me.aleksilassila.litematica.printer.enums.IterationOrderType;
import me.aleksilassila.litematica.printer.printer.PrinterBox;
import me.aleksilassila.litematica.printer.utils.ConfigUtils;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Vec3i;
import org.jetbrains.annotations.Nullable;

/**
 * 搜索范围管理器。
 * 只在客户端主线程捕获玩家位置、层范围与遍历设置，生成扫描边界。
 * 实际坐标遍历和形状过滤统一由 {@link AsyncSearchCoordinator} 完成。
 */
public class IteratorManager {
    private PrinterBox box;

    private BlockPos lastEyePos;
    private int lastExpandRange = -1;
    private int lastLayerMin = Integer.MIN_VALUE;
    private int lastLayerMax = Integer.MIN_VALUE;
    private int lastLayerSingle = Integer.MIN_VALUE;
    private int lastLayerAbove = Integer.MIN_VALUE;
    private int lastLayerBelow = Integer.MIN_VALUE;
    @Nullable
    private Direction.Axis lastLayerAxis = null;
    @Nullable
    private LayerMode lastLayerMode = null;
    @Nullable
    private PlayerHeightFilter lastHeightFilter = null;
    @Nullable
    private PrinterBox lastBox;

    private boolean needsRebuild;

    public IteratorManager() {
        this.needsRebuild = true;
    }

    /**
     * 根据玩家位置和配置重建 PrinterBox，返回是否需要重置扫描状态。
     */
    public boolean tryBuildBox(LocalPlayer player, PlayerHeightFilter heightFilter, boolean useRenderLayers) {
        Objects.requireNonNull(heightFilter, "heightFilter");
        BlockPos eyeBP = new BlockPos(new Vec3i(
                (int) Math.round(player.getX()),
                (int) Math.round(player.getEyeY()),
                (int) Math.round(player.getZ())));

        double effectiveRange = ConfigUtils.getEffectiveRange();
        int currentRange = (int) Math.ceil(effectiveRange);

        LayerMode layerMode = LayerMode.ALL;
        Direction.Axis layerAxis = null;
        int layerMin = 0, layerMax = 0, layerSingle = 0, layerAbove = 0, layerBelow = 0;
        if (useRenderLayers) {
            LayerRange layerRange = DataManager.getRenderLayerRange();
            layerMode = layerRange.getLayerMode();
            layerAxis = layerRange.getAxis();
            layerMin = layerRange.getLayerRangeMin();
            layerMax = layerRange.getLayerRangeMax();
            layerSingle = layerRange.getLayerSingle();
            layerAbove = layerRange.getLayerAbove();
            layerBelow = layerRange.getLayerBelow();
        }

        boolean needRebuild = this.needsRebuild
                || this.box == null
                || !this.box.equals(lastBox)
                || lastEyePos == null
                || !lastEyePos.equals(eyeBP)
                || lastExpandRange != currentRange
                || layerMin != lastLayerMin
                || layerMax != lastLayerMax
                || layerSingle != lastLayerSingle
                || layerAbove != lastLayerAbove
                || layerBelow != lastLayerBelow
                || layerAxis != lastLayerAxis
                || layerMode != lastLayerMode
                || heightFilter != lastHeightFilter;

        if (needRebuild) {
            lastEyePos = eyeBP;
            lastExpandRange = currentRange;
            lastLayerMin = layerMin;
            lastLayerMax = layerMax;
            lastLayerSingle = layerSingle;
            lastLayerAbove = layerAbove;
            lastLayerBelow = layerBelow;
            lastLayerAxis = layerAxis;
            lastLayerMode = layerMode;
            lastHeightFilter = heightFilter;

            int discreteExtent = Math.max(0, (int) Math.floor(effectiveRange));
            int minX = eyeBP.getX() - discreteExtent;
            int maxX = eyeBP.getX() + discreteExtent;
            int minY = eyeBP.getY() - discreteExtent;
            int maxY = eyeBP.getY() + discreteExtent;
            int minZ = eyeBP.getZ() - discreteExtent;
            int maxZ = eyeBP.getZ() + discreteExtent;

            if (layerMode != LayerMode.ALL) {
                switch (layerMode) {
                    case SINGLE_LAYER -> {
                        switch (layerAxis) {
                            case Y -> { minY = layerSingle; maxY = layerSingle; }
                            case X -> { minX = layerSingle; maxX = layerSingle; }
                            case Z -> { minZ = layerSingle; maxZ = layerSingle; }
                        }
                    }
                    case LAYER_RANGE -> {
                        switch (layerAxis) {
                            case Y -> { minY = Math.max(minY, layerMin); maxY = Math.min(maxY, layerMax); }
                            case X -> { minX = Math.max(minX, layerMin); maxX = Math.min(maxX, layerMax); }
                            case Z -> { minZ = Math.max(minZ, layerMin); maxZ = Math.min(maxZ, layerMax); }
                        }
                    }
                    case ALL_BELOW -> {
                        switch (layerAxis) {
                            case Y -> maxY = Math.min(maxY, layerBelow);
                            case X -> maxX = Math.min(maxX, layerBelow);
                            case Z -> maxZ = Math.min(maxZ, layerBelow);
                        }
                    }
                    case ALL_ABOVE -> {
                        switch (layerAxis) {
                            case Y -> minY = Math.max(minY, layerAbove);
                            case X -> minX = Math.max(minX, layerAbove);
                            case Z -> minZ = Math.max(minZ, layerAbove);
                        }
                    }
                }
            }

            switch (heightFilter) {
                case BELOW_PLAYER -> maxY = Math.min(maxY, (int) Math.floor(player.getY()));
                case ABOVE_PLAYER -> minY = Math.max(minY, (int) Math.ceil(player.getY()));
                case ALL -> { }
            }

            box = new PrinterBox(minX, minY, minZ, maxX, maxY, maxZ);
            lastBox = box;

            box.iterationMode = (IterationOrderType) Configs.Core.ITERATION_ORDER.getOptionListValue();
            box.xIncrement = !Configs.Core.X_REVERSE.getBooleanValue();
            box.yIncrement = !Configs.Core.Y_REVERSE.getBooleanValue();
            box.zIncrement = !Configs.Core.Z_REVERSE.getBooleanValue();

            this.needsRebuild = false;
            return true;
        }

        this.needsRebuild = false;
        return false;
    }

    public void markNeedsRebuild() {
        this.needsRebuild = true;
    }

    public boolean isNeedsRebuild() {
        return needsRebuild;
    }

    @Nullable
    public PrinterBox getBox() {
        return box;
    }

    public boolean hasBox() {
        return box != null;
    }

}
