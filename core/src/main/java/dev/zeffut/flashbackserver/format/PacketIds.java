package dev.zeffut.flashbackserver.format;

import java.util.Map;
import java.util.Optional;

/**
 * Protocol-version-keyed table of clientbound PLAY packet ids.
 *
 * <p>Add a new row to {@link #TABLE} whenever a new Minecraft protocol version is supported.
 * The table is consulted by {@link FlashbackValidator#validateRenderable} to decide which
 * id-specific checks to apply; an absent entry causes graceful degradation (agnostic-floor
 * checks only, with an informational problem noting the unknown protocol).
 */
public final class PacketIds {

    /**
     * Packet id set for a single Minecraft protocol version.
     *
     * @param login      clientbound PLAY LoginPacket id
     * @param position   clientbound PLAY PlayerPositionPacket id
     * @param chunk      clientbound PLAY LevelChunkWithLightPacket id
     * @param playerInfo clientbound PLAY PlayerInfoUpdatePacket id
     */
    public record Ids(int login, int position, int chunk, int playerInfo) {}

    /**
     * Protocol version → clientbound PLAY packet ids.
     *
     * <p>770 = MC 1.21.5 (confirmed via docs/research/r3-spike.md).
     * 776 = MC 26.2 and 777 = MC 26.3 are derived from each version's
     * {@code GameProtocols.CLIENTBOUND_TEMPLATE} registration order (bundle delimiter is id 0).
     * 778 = MC 26.4: CLIENTBOUND_TEMPLATE inserts one packet (ADD_ENTITY_MOTION, right after
     * ADD_ENTITY) before all four tracked packets and is otherwise identical to 26.3, so every
     * id is the 777 id + 1 (bytecode diff of the 26.3 / 26.4 GameProtocols, 2026-12-11).
     * Add rows per supported version.
     */
    private static final Map<Integer, Ids> TABLE = Map.of(
        770, new Ids(43, 65, 39, 63),
        776, new Ids(48, 70, 44, 68),
        777, new Ids(49, 71, 45, 69),
        778, new Ids(50, 72, 46, 70),
        // 779 = MC 26.4.1: GameProtocols bytecode is identical to 26.4 (javap diff, 2026-12-26),
        // so the clientbound PLAY ids are unchanged.
        779, new Ids(50, 72, 46, 70)
    );

    private PacketIds() {}

    /**
     * Returns the {@link Ids} for the given Minecraft protocol version, or
     * {@link Optional#empty()} if the version is not in the table.
     */
    public static Optional<Ids> forProtocol(int protocolVersion) {
        return Optional.ofNullable(TABLE.get(protocolVersion));
    }
}
