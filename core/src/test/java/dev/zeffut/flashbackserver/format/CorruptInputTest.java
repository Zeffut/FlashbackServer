package dev.zeffut.flashbackserver.format;

import dev.zeffut.flashbackserver.verify.ReplayVerifier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.zip.*;

import static org.junit.jupiter.api.Assertions.*;

class CorruptInputTest {
    @Test
    void rejectsImpossibleLengthsBeforeAllocation() throws IOException {
        for (int length : new int[]{-1, Integer.MAX_VALUE}) {
            var bytes = new ByteArrayOutputStream();
            VarCodec.writeVarInt(new DataOutputStream(bytes), length);
            var input = new DataInputStream(new ByteArrayInputStream(bytes.toByteArray()));
            assertThrows(IOException.class, () -> VarCodec.readString(input));

            var header = ByteBuffer.allocate(9).putInt(ChunkWriter.MAGIC).put((byte) 0).putInt(length);
            assertThrows(IOException.class, () -> ChunkReader.read(header.array()));
            for (int snapshotSize : new int[]{0, 5}) {
                var chunk = ByteBuffer.allocate(16).putInt(ChunkWriter.MAGIC)
                        .put((byte) 1).put((byte) 1).put((byte) 'a')
                        .putInt(snapshotSize).put((byte) 0).putInt(length);
                assertThrows(IOException.class, () -> ChunkReader.read(chunk.array()));
            }
        }
    }

    @Test
    void reportsMissingOrNullMetadata(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("broken.flashback");
        for (String json : new String[]{null, "null", "{}", "{\"chunks\":null}"}) {
            try (var zip = new ZipOutputStream(Files.newOutputStream(file))) {
                if (json != null) {
                    zip.putNextEntry(new ZipEntry("metadata.json"));
                    zip.write(json.getBytes(StandardCharsets.UTF_8));
                }
            }
            var report = FlashbackValidator.validate(file);
            assertFalse(report.valid());
            assertTrue(report.problems().getFirst().contains("metadata.json"));
            var decode = ReplayVerifier.verify(file, null);
            assertEquals(1, decode.errors());
            assertTrue(decode.problems().getFirst().contains("metadata.json"));
        }
    }
}
