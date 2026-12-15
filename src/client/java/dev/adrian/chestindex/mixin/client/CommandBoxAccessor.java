package dev.adrian.chestindex.mixin.client;

import com.mojang.brigadier.CommandDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.gen.Accessor;

// 26.4 keeps the server's command tree in a CommandBox; it only exists from 26.4 on.
@Pseudo
@Mixin(targets = "net.minecraft.commands.CommandBox")
public interface CommandBoxAccessor {
    @Accessor("dispatcher")
    CommandDispatcher<?> chestindex$dispatcher();
}
