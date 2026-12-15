package dev.adrian.chestindex.server.scan;

import dev.adrian.chestindex.ChestIndex;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import dev.adrian.chestindex.core.store.ScanLog;
import dev.adrian.chestindex.core.anvil.AnvilWorldView;
import dev.adrian.chestindex.core.anvil.ChunkExtractor;
import dev.adrian.chestindex.core.anvil.NbtCompound;
import dev.adrian.chestindex.core.anvil.OriginClassifier;
import dev.adrian.chestindex.core.anvil.OriginResolver;
import dev.adrian.chestindex.core.util.MonsterRooms;
import dev.adrian.chestindex.core.anvil.RegionFile;
import dev.adrian.chestindex.core.anvil.WorldLayout;
import dev.adrian.chestindex.core.model.ContainerRecord;
import dev.adrian.chestindex.core.store.StringPalette;
import dev.adrian.chestindex.core.model.Origin;
import dev.adrian.chestindex.core.util.BlockKey;
import dev.adrian.chestindex.core.util.BuiltEvidence;
import dev.adrian.chestindex.core.util.ShulkerMachines;
import dev.adrian.chestindex.server.QueryService;
import dev.adrian.chestindex.server.TrackerService;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public final class RegionScanner {
    private static final int APPLY_BUDGET_PER_TICK = 256;

    private static final int QUEUE_LIMIT = 4096;

    private static final long APPLY_SLICE_NANOS = 4_000_000L;

    private static final long TICK_TIME_BUDGET_NANOS = 45_000_000L;

    private final TrackerService tracker;
    private final Queue<Batch> pending = new ConcurrentLinkedQueue<>();
    private final AtomicInteger queueDepth = new AtomicInteger();
    private final AtomicBoolean running = new AtomicBoolean();
    private final AtomicBoolean cancelled = new AtomicBoolean();

    private final AtomicInteger chunksRead = new AtomicInteger();
    private final AtomicInteger regionsRead = new AtomicInteger();
    private final AtomicInteger regionsTotal = new AtomicInteger();
    private final AtomicInteger containersFound = new AtomicInteger();
    private final AtomicInteger chunksSkippedLoaded = new AtomicInteger();
    private final AtomicInteger chunksFailed = new AtomicInteger();

    private volatile Thread worker;

    public RegionScanner(TrackerService tracker) {
        this.tracker = tracker;
    }

    private record Batch(String dimensionId, long chunkKey, List<ContainerRecord> containers, StringPalette palette) {}

    public record Progress(boolean running, int regionsRead, int regionsTotal, int chunksRead,
                           int containersFound, int chunksSkippedLoaded, int chunksFailed) {
        public boolean isComplete() {
            return !running && regionsTotal > 0 && regionsRead >= regionsTotal;
        }
    }

    public boolean isRunning() {
        return running.get();
    }

    public Progress progress() {
        return new Progress(running.get(), regionsRead.get(), regionsTotal.get(), chunksRead.get(),
                containersFound.get(), chunksSkippedLoaded.get(), chunksFailed.get());
    }

    private static long sizeOf(Path file) {
        try {
            return Files.size(file);
        } catch (IOException e) {
            return -1;
        }
    }

    private static long modifiedAt(Path file) {
        try {
            return Files.getLastModifiedTime(file).toMillis();
        } catch (IOException e) {
            return -1;
        }
    }

    private static void writeLog(ScanLog log, Path file) {
        try {
            log.write(file);
        } catch (IOException e) {
            ChestIndex.LOG.warn("Could not write the scan log {}: {}", file, e.toString());
        }
    }

    public void forgetScanned(Path logFile) {
        ScanLog log = new ScanLog();
        writeLog(log, logFile);
    }

    public void cancel() {
        cancelled.set(true);
        Thread current = worker;
        if (current != null) current.interrupt();
    }

    public boolean start(Path worldRoot, long tick) {
        return start(worldRoot, tick, Map.of(), true);
    }

    public boolean start(Path worldRoot, long tick, Map<String, Set<Long>> refine, boolean scan) {
        if (!running.compareAndSet(false, true)) return false;

        cancelled.set(false);
        chunksRead.set(0);
        regionsRead.set(0);
        regionsTotal.set(0);
        containersFound.set(0);
        chunksSkippedLoaded.set(0);
        chunksFailed.set(0);

        Thread thread = new Thread(() -> {
            try {
                if (!refine.isEmpty()) refineChunks(worldRoot, refine, tick);
                if (scan && !cancelled.get()) {
                    scanWorld(worldRoot, tick);
                } else if (!refine.isEmpty()) {
                    announceFinished("re-check");
                }
            } catch (Throwable t) {
                ChestIndex.LOG.error("Region scan failed", t);
            } finally {
                running.set(false);
                worker = null;
            }
        }, "ChestIndex-RegionScan");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        worker = thread;
        thread.start();
        return true;
    }

    private static final int LOG_EVERY = 25;

    private void scanWorld(Path worldRoot, long tick) throws IOException {
        List<WorldLayout.DimensionRegions> dimensions = WorldLayout.discover(worldRoot);
        if (dimensions.isEmpty()) {
            ChestIndex.LOG.warn("No region directories found under {}", worldRoot);
            return;
        }

        List<Path> allRegions = new ArrayList<>();
        List<String> owners = new ArrayList<>();
        for (WorldLayout.DimensionRegions dimension : dimensions) {
            for (Path file : WorldLayout.regionFiles(dimension.regionDir())) {
                allRegions.add(file);
                owners.add(dimension.dimensionId());
            }
        }
        regionsTotal.set(allRegions.size());

        Path logFile = tracker.scanLogFile();
        ScanLog log = ScanLog.read(logFile);

        List<Path> pending = new ArrayList<>();
        List<String> pendingOwners = new ArrayList<>();
        for (int i = 0; i < allRegions.size(); i++) {
            Path file = allRegions.get(i);
            if (log.isCurrent(file.toString(), sizeOf(file), modifiedAt(file))) {
                regionsRead.incrementAndGet();
                continue;
            }
            pending.add(file);
            pendingOwners.add(owners.get(i));
        }

        ChestIndex.LOG.info("Region scan starting: {} of {} region files need reading "
                        + "across {} dimension(s)",
                pending.size(), allRegions.size(), dimensions.size());

        Set<String> trackedIds = tracker.containerTypes().known();

        AtomicInteger next = new AtomicInteger();
        AtomicInteger sinceWrite = new AtomicInteger();
        Runnable work = () -> {
            int i;
            while (!cancelled.get() && (i = next.getAndIncrement()) < pending.size()) {
                Path file = pending.get(i);
                long size = sizeOf(file);
                long modifiedAt = modifiedAt(file);

                scanRegion(file, pendingOwners.get(i), trackedIds, tick);
                if (cancelled.get()) return;
                regionsRead.incrementAndGet();

                synchronized (log) {
                    log.mark(file.toString(), size, modifiedAt);
                    if (sinceWrite.incrementAndGet() >= LOG_EVERY) {
                        sinceWrite.set(0);
                        writeLog(log, logFile);
                    }
                }
            }
        };

        List<Thread> helpers = new ArrayList<>();
        for (int h = 1; h < workerCount(pending.size()); h++) {
            Thread helper = new Thread(work, "ChestIndex-RegionScan-" + h);
            helper.setDaemon(true);
            helper.setPriority(Thread.MIN_PRIORITY);
            helper.start();
            helpers.add(helper);
        }
        work.run();
        for (Thread helper : helpers) {
            try {
                helper.join();
            } catch (InterruptedException interrupted) {
                cancelled.set(true);
                helpers.forEach(Thread::interrupt);
            }
        }

        synchronized (log) {
            writeLog(log, logFile);
        }

        ChestIndex.LOG.info("Region scan {}: {} chunks, {} containers, {} failed, "
                        + "{} regions skipped as unchanged",
                cancelled.get() ? "cancelled" : "complete",
                chunksRead.get(), containersFound.get(), chunksFailed.get(),
                allRegions.size() - pending.size());

        announceFinished("scan");
    }

    private static int workerCount(int regions) {
        int spare = Runtime.getRuntime().availableProcessors() / 2;
        return Math.max(1, Math.min(Math.min(4, spare), regions));
    }

    private void announceFinished(String what) {
        MinecraftServer server = dev.adrian.chestindex.server.Trackers.server();
        if (server == null) return;

        boolean wasCancelled = cancelled.get();
        int chunks = chunksRead.get();
        int containers = containersFound.get();
        int failed = chunksFailed.get();

        server.execute(() -> {
            Component message = Component.literal("ChestIndex  ")
                    .withStyle(ChatFormatting.GRAY)
                    .append(Component.literal(what + (wasCancelled ? " cancelled" : " finished"))
                            .withStyle(ChatFormatting.WHITE))
                    .append(Component.literal("  ·  ").withStyle(ChatFormatting.DARK_GRAY))
                    .append(Component.literal(String.format("%,d", containers))
                            .withStyle(ChatFormatting.WHITE))
                    .append(Component.literal(" containers in ").withStyle(ChatFormatting.GRAY))
                    .append(Component.literal(String.format("%,d", chunks))
                            .withStyle(ChatFormatting.WHITE))
                    .append(Component.literal(" chunks").withStyle(ChatFormatting.GRAY));

            if (failed > 0) {
                message = message.copy()
                        .append(Component.literal("  ·  ").withStyle(ChatFormatting.DARK_GRAY))
                        .append(Component.literal(String.format("%,d unreadable", failed))
                                .withStyle(ChatFormatting.GRAY));
            }

            Component line = message;
            for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                if (QueryService.gamemasters().check(player.permissions())) {
                    player.sendSystemMessage(line);
                }
            }
        });
    }

    private void scanRegion(Path file, String dimensionId, Set<String> trackedIds, long tick) {
        int[] region = RegionFile.parseCoords(file.getFileName().toString());
        if (region == null) return;

        StringPalette localPalette = new StringPalette();
        int localDimensionId = localPalette.intern(dimensionId);

        Map<Long, List<ContainerRecord>> byChunk = new LinkedHashMap<>();
        List<ChunkExtractor.StructureBox> regionBoxes = new ArrayList<>();
        List<Long> regionSpawners = new ArrayList<>();

        try (RegionFile regionFile = RegionFile.open(file)) {
            for (int[] local : regionFile.presentChunks()) {
                if (cancelled.get()) return;
                throttle();
                if (cancelled.get()) return;

                int chunkX = region[0] * 32 + local[0];
                int chunkZ = region[1] * 32 + local[1];
                try {
                    NbtCompound chunk = regionFile.readChunk(local[0], local[1], ChunkExtractor.CHUNK_KEYS);
                    if (chunk == null) continue;

                    ChunkExtractor.ChunkContents contents = ChunkExtractor.extract(
                            chunk, trackedIds, localDimensionId, localPalette, tick);

                    regionBoxes.addAll(contents.structureBoxes());
                    regionSpawners.addAll(contents.spawners());
                    byChunk.put(BlockKey.chunkKey(chunkX, chunkZ), contents.containers());
                    chunksRead.incrementAndGet();
                } catch (IOException torn) {
                    chunksFailed.incrementAndGet();
                }
            }
        } catch (IOException e) {
            ChestIndex.LOG.warn("Skipping region {}: {}", file.getFileName(), e.toString());
            return;
        }

        int chestTypeId = localPalette.lookup(MonsterRooms.CHEST_ID);
        try (AnvilWorldView world = new AnvilWorldView(file.getParent())) {
            for (Map.Entry<Long, List<ContainerRecord>> entry : byChunk.entrySet()) {
                List<ContainerRecord> classified = OriginClassifier.classify(entry.getValue(), regionBoxes,
                        regionSpawners, chestTypeId);
                classified = resolveGuesses(classified, chestTypeId, world);
                classified = settle(classified, localPalette, world);
                containersFound.addAndGet(classified.size());
                pending.add(new Batch(dimensionId, entry.getKey(), classified, localPalette));
                queueDepth.incrementAndGet();
            }
        }
    }

    private static List<ContainerRecord> resolveGuesses(List<ContainerRecord> containers, int chestTypeId,
                                                        AnvilWorldView world) {
        List<ContainerRecord> resolved = null;
        for (int i = 0; i < containers.size(); i++) {
            ContainerRecord container = containers.get(i);
            if (!container.isPlacementGuess()) continue;
            ContainerRecord decided = OriginResolver.resolve(container, chestTypeId, world);
            if (decided == container) continue;
            if (resolved == null) resolved = new ArrayList<>(containers);
            resolved.set(i, decided);
        }
        return resolved == null ? containers : resolved;
    }

    private static List<ContainerRecord> settle(List<ContainerRecord> containers, StringPalette palette,
                                                AnvilWorldView world) {
        List<ContainerRecord> settled = null;
        for (int i = 0; i < containers.size(); i++) {
            ContainerRecord container = containers.get(i);
            ContainerRecord decided = BuiltEvidence.settle(container,
                    container.origin() == Origin.NATURAL ? world : null);
            if (ShulkerMachines.isShulkerBox(palette.value(container.typeId()))) {
                decided = decided.inMachine(ShulkerMachines.inMachine(container.pos(), world));
            }
            if (decided == container) continue;
            if (settled == null) settled = new ArrayList<>(containers);
            settled.set(i, decided);
        }
        return settled == null ? containers : settled;
    }

    private void refineChunks(Path worldRoot, Map<String, Set<Long>> chunksByDimension, long tick) throws IOException {
        Set<String> trackedIds = tracker.containerTypes().known();
        int total = 0;
        for (Set<Long> chunks : chunksByDimension.values()) total += chunks.size();
        ChestIndex.LOG.info("Settling container origins from an older index: re-reading {} chunk(s)", total);

        for (Map.Entry<String, Set<Long>> dimension : chunksByDimension.entrySet()) {
            Path regionDir = WorldLayout.regionDirFor(worldRoot, dimension.getKey());
            if (regionDir == null) continue;

            StringPalette localPalette = new StringPalette();
            int localDimensionId = localPalette.intern(dimension.getKey());
            Map<Long, RegionFile> open = new LinkedHashMap<>();
            try (AnvilWorldView world = new AnvilWorldView(regionDir)) {
                for (long chunkKey : dimension.getValue()) {
                    if (cancelled.get()) return;
                    throttle();

                    int chunkX = BlockKey.chunkX(chunkKey);
                    int chunkZ = BlockKey.chunkZ(chunkKey);
                    long regionKey = BlockKey.chunkKey(chunkX >> 5, chunkZ >> 5);
                    RegionFile region = open.computeIfAbsent(regionKey, key -> openRegion(regionDir, chunkX >> 5, chunkZ >> 5));
                    if (region == null) continue;

                    NbtCompound chunk;
                    try {
                        chunk = region.readChunk(chunkX & 31, chunkZ & 31, ChunkExtractor.CHUNK_KEYS);
                    } catch (IOException torn) {
                        chunksFailed.incrementAndGet();
                        continue;
                    }
                    if (chunk == null) continue;

                    ChunkExtractor.ChunkContents contents = ChunkExtractor.extract(
                            chunk, trackedIds, localDimensionId, localPalette, tick);
                    int chestTypeId = localPalette.lookup(MonsterRooms.CHEST_ID);
                    List<ContainerRecord> classified = OriginClassifier.classify(contents.containers(),
                            contents.structureBoxes(), contents.spawners(), chestTypeId);
                    classified = resolveGuesses(classified, chestTypeId, world);
                    classified = settle(classified, localPalette, world);

                    chunksRead.incrementAndGet();
                    containersFound.addAndGet(classified.size());
                    pending.add(new Batch(dimension.getKey(), chunkKey, classified, localPalette));
                    queueDepth.incrementAndGet();
                }
            } finally {
                for (RegionFile region : open.values()) {
                    if (region == null) continue;
                    try {
                        region.close();
                    } catch (IOException ignored) {
                    }
                }
            }
        }
    }

    private static RegionFile openRegion(Path regionDir, int regionX, int regionZ) {
        Path file = regionDir.resolve("r." + regionX + "." + regionZ + ".mca");
        if (!Files.isRegularFile(file)) return null;
        try {
            return RegionFile.open(file);
        } catch (IOException unreadable) {
            ChestIndex.LOG.warn("Skipping region {}: {}", file.getFileName(), unreadable.toString());
            return null;
        }
    }

    private void throttle() {
        while (queueDepth.get() > QUEUE_LIMIT && !cancelled.get()) {
            try {
                Thread.sleep(20);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                cancelled.set(true);
                return;
            }
        }
    }

    public int drain(java.util.function.BiPredicate<String, Long> isChunkLoaded,
                     java.util.function.BiConsumer<String, Long> liveScanChunk,
                     long tickTimeNanos) {
        if (tickTimeNanos > TICK_TIME_BUDGET_NANOS) return 0;

        int applied = 0;
        long deadline = System.nanoTime() + APPLY_SLICE_NANOS;
        Batch batch;
        while (applied < APPLY_BUDGET_PER_TICK && (batch = pending.poll()) != null) {
            queueDepth.decrementAndGet();
            if (batch.containers().isEmpty()
                    && tracker.index(batch.dimensionId()).positionsInChunk(batch.chunkKey()).isEmpty()
                    && !isChunkLoaded.test(batch.dimensionId(), batch.chunkKey())) {
                if (System.nanoTime() >= deadline) break;
                continue;
            }
            applied++;

            if (isChunkLoaded.test(batch.dimensionId(), batch.chunkKey())) {
                liveScanChunk.accept(batch.dimensionId(), batch.chunkKey());
                chunksSkippedLoaded.incrementAndGet();
                continue;
            }

            java.util.Set<Long> positions = new java.util.HashSet<>();
            for (ContainerRecord record : batch.containers()) {
                ContainerRecord remapped = tracker.remap(record, batch.palette(), batch.dimensionId());
                if (remapped == null) continue;
                if (remapped.origin() == dev.adrian.chestindex.core.model.Origin.NATURAL
                        && remapped.unlooted()
                        && !dev.adrian.chestindex.config.ChestIndexConfig.get()
                                .indexesGeneratedChests()) {
                    continue;
                }
                tracker.record(batch.dimensionId(), remapped);
                positions.add(remapped.pos());
            }
            tracker.reconcileChunk(batch.dimensionId(), batch.chunkKey(), positions);

            if (System.nanoTime() >= deadline) break;
        }
        return applied;
    }

    public int queuedBatches() {
        return queueDepth.get();
    }
}
