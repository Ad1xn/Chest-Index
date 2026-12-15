package dev.adrian.chestindex.client.platform;

//? if >=26.4 {
/*import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompareOp;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.pipeline.RenderPipelines;
import net.minecraft.client.renderer.pipeline.variant.LineRenderPipelineVariant;
import net.minecraft.client.renderer.rendertype.LayeringTransform;
*///?} else if >=26.3 {
/*import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import dev.adrian.chestindex.mixin.client.RenderPipelinesAccessor;
import net.minecraft.client.renderer.RenderPipelines;
*///?} else {
import com.mojang.blaze3d.pipeline.RenderPipeline;
import dev.adrian.chestindex.mixin.client.RenderPipelinesAccessor;
import net.minecraft.client.renderer.RenderPipelines;
//?}
import dev.adrian.chestindex.mixin.client.RenderTypeInvoker;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;

public final class HighlightRenderTypes {
    private HighlightRenderTypes() {}

    private static RenderType throughWalls;
    private static RenderType filledThroughWalls;

    public static RenderType throughWalls() {
        if (!dev.adrian.chestindex.config.ChestIndexConfig.get().highlightThroughWalls) {
            return occluded();
        }
        if (throughWalls == null) {
            throughWalls = build();
        }
        return throughWalls;
    }

    public static RenderType occluded() {
        return RenderTypes.lines();
    }

    public static RenderType filledThroughWalls() {
        if (!dev.adrian.chestindex.config.ChestIndexConfig.get().highlightThroughWalls) {
            return filled();
        }
        if (filledThroughWalls == null) filledThroughWalls = buildFilled();
        return filledThroughWalls;
    }

    public static RenderType filled() {
        return RenderTypes.debugFilledBox();
    }
    //? if >=26.4 {
    /*private static final DepthStencilState NO_DEPTH = new DepthStencilState(CompareOp.ALWAYS_PASS, false);

    private static RenderType build() {
        return create("chestindex:lines_through_walls", RenderTypes.lines(), () -> RenderPipelines.lines(
                new RenderPipelines.LinesParameters(new LineRenderPipelineVariant(
                        "chestindex_through_walls", ColorTargetState.DEFAULT, NO_DEPTH, false), null)));
    }

    // Same as vanilla's debug quads, minus the depth test.
    private static RenderType buildFilled() {
        return create("chestindex:filled_through_walls", RenderTypes.debugFilledBox(), () -> RenderPipeline
                .builder(RenderPipelines.GLOBALS_SNIPPET)
                .withBindGroupLayout(BindGroupLayouts.PROJECTION)
                .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
                .withVertexShader("core/position_color")
                .withFragmentShader("core/position_color")
                .withVertexBinding(0, DefaultVertexFormat.POSITION_COLOR)
                .withCull(false)
                .withPrimitiveTopology(PrimitiveTopology.QUADS)
                .withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
                .withDepthStencilState(NO_DEPTH)
                .withLocation("pipeline/chestindex_filled_through_walls")
                .build());
    }

    private static RenderType create(String name, RenderType fallback,
                                     java.util.function.Supplier<RenderPipeline> pipeline) {
        try {
            return RenderTypeInvoker.chestindex$create(name, RenderSetup.nonOitBuilder(pipeline.get())
                    .setLayeringTransform(LayeringTransform.VIEW_OFFSET_Z_LAYERING)
                    .createRenderSetup());
        } catch (Throwable t) {
            dev.adrian.chestindex.ChestIndex.LOG.warn(
                    "Could not build the see-through marker type {}, falling back: {}",
                    name, t.toString());
            return fallback;
        }
    }
    *///?} else {
    private static RenderType build() {
        return build(RenderPipelinesAccessor.chestindex$linesSnippet(), RenderPipelines.LINES,
                "chestindex_lines_through_walls", "chestindex:lines_through_walls",
                RenderTypes.lines());
    }

    private static RenderType buildFilled() {
        return build(RenderPipelinesAccessor.chestindex$filledSnippet(),
                RenderPipelines.DEBUG_FILLED_BOX,
                "chestindex_filled_through_walls", "chestindex:filled_through_walls",
                RenderTypes.debugFilledBox());
    }

    // 26.3 needs the colour targets from vanilla's pipeline or rendering crashes.
    private static RenderType build(RenderPipeline.Snippet snippet, RenderPipeline vanilla,
                                    String location, String name, RenderType fallback) {
        try {
            RenderPipeline.Builder builder = RenderPipeline
                    .builder(snippet)
                    .withLocation("pipeline/" + location);

            //? if >=26.3 {
            /*java.util.List<com.mojang.renderpearl.api.pipeline.ColorTargetState> targets =
                    vanilla.getColorTargetStates();
            for (int slot = 0; slot < targets.size(); slot++) {
                com.mojang.renderpearl.api.pipeline.ColorTargetState target = targets.get(slot);
                if (target == null) {
                    builder.withUnusedColorTargetState(slot);
                } else {
                    builder.withColorTargetState(slot, target);
                }
            }
            *///?}

            RenderPipeline pipeline = builder
                    //? if >=26.3 {
                    /*.withDepthStencilState(new com.mojang.renderpearl.api.pipeline.DepthStencilState(
                            com.mojang.renderpearl.api.pipeline.CompareOp.ALWAYS_PASS, false))
                    *///?} else if >=26.1 {
                    /*.withDepthStencilState(new com.mojang.blaze3d.pipeline.DepthStencilState(
                            com.mojang.blaze3d.platform.CompareOp.ALWAYS_PASS, false))
                    *///?} else {
                    .withDepthTestFunction(com.mojang.blaze3d.platform.DepthTestFunction.NO_DEPTH_TEST)
                    .withDepthWrite(false)
                    //?}
                    .build();

            return RenderTypeInvoker.chestindex$create(name,
                    RenderSetup.builder(pipeline).createRenderSetup());
        } catch (Throwable t) {
            dev.adrian.chestindex.ChestIndex.LOG.warn(
                    "Could not build the see-through marker type {}, falling back: {}",
                    name, t.toString());
            return fallback;
        }
    }
    //?}
}
