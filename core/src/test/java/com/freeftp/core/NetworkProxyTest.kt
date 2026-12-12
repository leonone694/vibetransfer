package com.freeftp.core

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.*

class NetworkProxyTest {
    @Test fun route() {
        val endpoint = "127.0.0.1:1080"
        assertEquals(endpoint, NetworkProxy.resolve(NetworkProxy.GLOBAL, endpoint))
        assertEquals("", NetworkProxy.resolve("", endpoint))
        assertEquals("localhost:7890", NetworkProxy.resolve("localhost:7890", endpoint))
        for (invalid in listOf("localhost", "user@host:123", "host:0", "host:65536", "host:123/path"))
            assertFalse(NetworkProxy.valid(invalid))
        for (p in Protocol.entries) {
            assertTrue(NetworkProxy.environment("", p).isEmpty())
            assertTrue(NetworkProxy.environment(endpoint, p).values.all { it.endsWith(endpoint) })
        }
    }
}
