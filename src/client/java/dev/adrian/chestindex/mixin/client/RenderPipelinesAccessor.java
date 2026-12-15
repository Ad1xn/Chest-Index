package dev.adrian.chestindex.mixin.client;

//? if >=26.4 {
/*import net.minecraft.client.renderer.pipeline.RenderPipelines;
import org.spongepowered.asm.mixin.Mixin;

// 26.4 builds see-through pipelines from public parts, so nothing to expose.
@Mixin(RenderPipelines.class)
public interface RenderPipelinesAccessor {
}
*///?} else {
//? if >=26.3 {
/*import com.mojang.renderpearl.api.pipeline.RenderPipeline;
*///?} else {
import com.mojang.blaze3d.pipeline.RenderPipeline;
//?}
import net.minecraft.client.renderer.RenderPipelines;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(RenderPipelines.class)
public interface RenderPipelinesAccessor {
    @Accessor("LINES_SNIPPET")
    static RenderPipeline.Snippet chestindex$linesSnippet() {
        throw new AssertionError();
    }

    @Accessor("DEBUG_FILLED_SNIPPET")
    static RenderPipeline.Snippet chestindex$filledSnippet() {
        throw new AssertionError();
    }
}
//?}
