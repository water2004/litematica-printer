package me.aleksilassila.litematica.printer.handler.search;

import fi.dy.masa.litematica.world.SchematicWorldHandler;
import java.util.List;
import java.util.Objects;
import me.aleksilassila.litematica.printer.enums.IterationOrderType;
import me.aleksilassila.litematica.printer.enums.RadiusShapeType;
import me.aleksilassila.litematica.printer.handler.ModuleManager;
import me.aleksilassila.litematica.printer.handler.search.AsyncSearchCoordinator.SearchRequest;
import me.aleksilassila.litematica.printer.handler.search.SearchGeometry.SearchBounds;
import me.aleksilassila.litematica.printer.handler.search.SearchGeometry.TileSpec;
import me.aleksilassila.litematica.printer.handler.search.SearchGeometry.WorkspaceFilter;
import me.aleksilassila.litematica.printer.handler.search.SnapshotPages.PageRange;
import me.aleksilassila.litematica.printer.handler.search.SnapshotPages.SnapshotPageCache;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/** Exercise the actual planner, capture and cursor without publishing any jobs. */
public final class SearchHeightChecks {
    private SearchHeightChecks() {}

    public static void verify(Minecraft client) {
        checkEdge(client, client.level.getMaxY(), 1);
        checkEdge(client, client.level.getMinY(), -1);
        System.out.println("[SearchHeight] PASS build limits, halo and missing chunk sections");
    }

    private static void checkEdge(Minecraft client, int edge, int outward) {
        var schematic = Objects.requireNonNull(SchematicWorldHandler.getSchematicWorld());
        var boundary = new BlockPos(4, edge, 4);
        var outside = boundary.offset(0, outward, 0);
        var inside = boundary.offset(0, -2 * outward, 0);
        checkMissingSection(client.level, boundary, outside, Blocks.VOID_AIR.defaultBlockState());
        checkMissingSection(schematic, boundary, outside, Blocks.AIR.defaultBlockState());

        var round = round(client, edge, edge + outward);
        int visited = 0;
        for (var unit : round.prepare()) {
            var capture = round.capture(unit);
            var cursor = capture.snapshot().cursor(capture.targetBit());
            while (cursor.advance()) {
                if (!boundary.equals(cursor.pos())
                        || cursor.currentState() != client.level.getBlockState(boundary)
                        || cursor.requiredState() != schematic.getBlockState(boundary)) {
                    throw new AssertionError("Unexpected boundary sample at " + cursor.pos());
                }
                if (!cursor.currentView().containsState(inside)
                        || !cursor.requiredView().containsState(inside)
                        || cursor.currentView().containsState(outside)
                        || cursor.requiredView().containsState(outside)
                        || !cursor.currentView().getBlockState(outside).is(Blocks.VOID_AIR)
                        || !cursor.requiredView().getBlockState(outside).is(Blocks.AIR)) {
                    throw new AssertionError("Incorrect snapshot halo at " + boundary);
                }
                visited++;
            }
            unit.releasePages();
        }
        if (visited != 1) throw new AssertionError("Expected one sample at " + boundary + ", got " + visited);
        for (int distance : new int[] {1, 16}) {
            int y = edge + distance * outward;
            if (!round(client, y, y).prepare().isEmpty()) {
                throw new AssertionError("Planned out-of-world search at Y=" + y);
            }
        }
    }

    private static SearchRound round(Minecraft client, int from, int to) {
        var request = new SearchRequest(
                ModuleManager.PRINT, client.level, SchematicWorldHandler.getSchematicWorld(),
                bounds(from, to), WorkspaceFilter.NONE, List.of(), new Vec3(4, from, 4),
                2, RadiusShapeType.CUBE, true, 2, null, -1, -1);
        return new SearchRound(List.of(request));
    }

    private static SearchBounds bounds(int from, int to) {
        return new SearchBounds(4, Math.min(from, to), 4, 4, Math.max(from, to), 4,
                IterationOrderType.XYZ, true, true, true);
    }

    private static void checkMissingSection(
            Level source, BlockPos boundary, BlockPos outside, BlockState fallback) {
        // Let the cache see one more section than the chunk actually owns, without mutating the chunk.
        int minY = source.getMinY() - (outside.getY() < source.getMinY() ? 16 : 0);
        int height = source.getHeight() + 16;
        var cache = new SnapshotPageCache(source, fallback, minY, height);
        var bounds = bounds(boundary.getY(), outside.getY());
        cache.include(bounds, 0);
        var tile = new TileSpec(0, 4, bounds.minY(), 4, 4, bounds.maxY(), 4);
        var window = cache.register(PageRange.around(tile, 0, minY, minY + height - 1), 1);
        var view = cache.capture(window).view();
        if (!view.containsState(boundary)
                || view.getBlockState(boundary) != source.getBlockState(boundary)
                || view.getBlockState(outside) != fallback) {
            throw new AssertionError("Incorrect section fallback at " + outside);
        }
        cache.release(window);
    }
}
