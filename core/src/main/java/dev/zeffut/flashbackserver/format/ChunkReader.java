package dev.zeffut.flashbackserver.format;

import java.io.*;
import java.util.*;

public final class ChunkReader {
    public record Result(List<ReplayAction> snapshotActions, List<ReplayAction> streamActions) {}

    private ChunkReader() {}

    public static Result read(byte[] bytes) throws IOException {
        var in = new DataInputStream(new ByteArrayInputStream(bytes));

        int magic = in.readInt();
        if (magic != ChunkWriter.MAGIC) throw new IOException("Bad magic: " + Integer.toHexString(magic));

        int count = VarCodec.readVarInt(in);
        if (count < 0) throw new IOException("Negative action registry count: " + count);
        if (count > in.available()) throw new IOException("Oversized action registry: " + count);
        Map<Integer, String> registry = new HashMap<>();
        for (int i = 0; i < count; i++) {
            // Position is the id — identifiers only, no explicit index (matches Flashback's format).
            registry.put(i, VarCodec.readString(in));
        }

        int snapshotSize = in.readInt();
        if (snapshotSize < 0) throw new IOException("Negative snapshot size: " + snapshotSize);

        // Parse snapshot actions from a bounded sub-stream of exactly snapshotSize bytes.
        if (snapshotSize > in.available()) throw new IOException("Oversized snapshot: " + snapshotSize);
        int offset = bytes.length - in.available();
        var snapshot = new DataInputStream(new ByteArrayInputStream(bytes, offset, snapshotSize));
        in.skipNBytes(snapshotSize);
        return new Result(parseActions(registry, snapshot), parseActions(registry, in));
    }

    // Both streams are byte-array backed, so available() is the exact remaining length.
    private static List<ReplayAction> parseActions(Map<Integer, String> registry, DataInputStream in) throws IOException {
        List<ReplayAction> actions = new ArrayList<>();
        while (in.available() > 0) {
            int id = VarCodec.readVarInt(in);
            int size = in.readInt();
            if (size < 0) throw new IOException("Negative payload size: " + size);
            if (size > in.available()) throw new IOException("Oversized payload: " + size);
            byte[] payload = new byte[size];
            in.readFully(payload);
            String identifier = registry.get(id);
            if (identifier == null) throw new IOException("Unknown action id: " + id);
            actions.add(new ReplayAction(identifier, payload));
        }
        return actions;
    }
}
