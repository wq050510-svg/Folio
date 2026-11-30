package com.personal.folio

import com.personal.folio.data.network.ProxyRouteResolver
import com.personal.folio.domain.model.ProxyProtocol
import com.personal.folio.domain.model.ProxySettings
import com.personal.folio.domain.model.TrafficChannel
import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.InetSocketAddress
import java.net.Proxy

class ProxyRouteResolverTest {

    private val resolver = ProxyRouteResolver()

    @Test
    fun rssProxyOn_aiProxyOff_routesIndependently() {
        val settings = ProxySettings(
            protocol = ProxyProtocol.HTTP,
            host = "127.0.0.1",
            port = 7890,
            useProxyForRss = true,
            useProxyForAi = false
        )

        val rssProxy = resolver.resolveProxy(settings, TrafficChannel.RSS_WEB)
        val aiProxy = resolver.resolveProxy(settings, TrafficChannel.AI_API)

        assertEquals(Proxy.Type.HTTP, rssProxy.type())
        val addr = rssProxy.address() as InetSocketAddress
        assertEquals("127.0.0.1", addr.hostString)
        assertEquals(7890, addr.port)

        // AI stays completely direct (e.g., DeepSeek direct while foreign RSS uses proxy)
        assertEquals(Proxy.NO_PROXY, aiProxy)
    }

    @Test
    fun rssProxyOff_aiProxyOn_socks5RoutesOnlyAi() {
        val settings = ProxySettings(
            protocol = ProxyProtocol.SOCKS5,
            host = "127.0.0.1",
            port = 10808,
            useProxyForRss = false,
            useProxyForAi = true
        )

        val rssProxy = resolver.resolveProxy(settings, TrafficChannel.RSS_WEB)
        val aiProxy = resolver.resolveProxy(settings, TrafficChannel.AI_API)

        assertEquals(Proxy.NO_PROXY, rssProxy)
        assertEquals(Proxy.Type.SOCKS, aiProxy.type())
        val addr = aiProxy.address() as InetSocketAddress
        assertEquals("127.0.0.1", addr.hostString)
        assertEquals(10808, addr.port)
    }

    @Test
    fun invalidPortOrBlankHost_gracefullyFallsBackToDirect() {
        val badPort = ProxySettings(
            protocol = ProxyProtocol.HTTP,
            host = "127.0.0.1",
            port = 0,
            useProxyForRss = true,
            useProxyForAi = true
        )
        assertEquals(Proxy.NO_PROXY, resolver.resolveProxy(badPort, TrafficChannel.RSS_WEB))
        assertEquals(Proxy.NO_PROXY, resolver.resolveProxy(badPort, TrafficChannel.AI_API))

        val blankHost = badPort.copy(host = "   ", port = 7890)
        assertEquals(Proxy.NO_PROXY, resolver.resolveProxy(blankHost, TrafficChannel.RSS_WEB))
    }
}
