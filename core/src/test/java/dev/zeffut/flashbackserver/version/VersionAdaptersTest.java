package dev.zeffut.flashbackserver.version;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class VersionAdaptersTest {

    @Test
    void selectsDedicatedAdapterForMinecraft262() throws ReflectiveOperationException {
        Field adapters = VersionAdapters.class.getDeclaredField("ADAPTERS_BY_VERSION");
        adapters.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<String, String> byVersion = (Map<String, String>) adapters.get(null);

        assertEquals(
                "dev.zeffut.flashbackserver.version.v26_2.V26_2Adapter",
                byVersion.get("26.2"));
    }

    @Test
    void selectsDedicatedAdapterForMinecraft263() throws ReflectiveOperationException {
        Field adapters = VersionAdapters.class.getDeclaredField("ADAPTERS_BY_VERSION");
        adapters.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<String, String> byVersion = (Map<String, String>) adapters.get(null);

        assertEquals(
                "dev.zeffut.flashbackserver.version.v26_3.V26_3Adapter",
                byVersion.get("26.3"));
    }

    @Test
    void selectsDedicatedAdapterForMinecraft264() throws ReflectiveOperationException {
        Field adapters = VersionAdapters.class.getDeclaredField("ADAPTERS_BY_VERSION");
        adapters.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<String, String> byVersion = (Map<String, String>) adapters.get(null);

        assertEquals(
                "dev.zeffut.flashbackserver.version.v26_4.V26_4Adapter",
                byVersion.get("26.4"));
        assertEquals(
                "dev.zeffut.flashbackserver.version.v26_4.V26_4Adapter",
                byVersion.get("26.4.1"));
    }
}
