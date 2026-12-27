package dev.zeffut.flashbackserver.record;

import org.bukkit.plugin.Plugin;

import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Submit under the manager's lifecycle lock, drain after releasing it. */
public final class PendingSaves {
    private final Set<CompletableFuture<Path>> writes = ConcurrentHashMap.newKeySet();

    public CompletableFuture<Path> submit(Plugin plugin, Callable<Path> write) {
        CompletableFuture<Path> task = new CompletableFuture<>();
        writes.add(task);
        Runnable run = () -> {
            try {
                task.complete(write.call());
            } catch (Throwable failure) {
                task.completeExceptionally(failure);
            } finally {
                writes.remove(task);
            }
        };
        // Bukkit cancels plugin tasks on disable. A virtual thread can finish independently.
        if (plugin.isEnabled()) Thread.startVirtualThread(run);
        else run.run();
        // Caller cancellation must not remove an unfinished write from the drain.
        return task.copy();
    }

    public void drain(Plugin plugin) {
        try {
            CompletableFuture.allOf(writes.toArray(CompletableFuture[]::new)).get(15, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            plugin.getLogger().warning("Interrupted while draining replay saves");
        } catch (ExecutionException | TimeoutException e) {
            plugin.getLogger().warning("Failed to drain replay saves: " + e);
        }
    }
}
