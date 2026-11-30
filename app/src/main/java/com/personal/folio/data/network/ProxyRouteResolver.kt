package com.personal.folio.data.network

import com.personal.folio.domain.model.ProxyProtocol
import com.personal.folio.domain.model.ProxySettings
import com.personal.folio.domain.model.TrafficChannel
import java.net.InetSocketAddress
import java.net.Proxy
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ProxyRouteResolver @Inject constructor() {

    fun resolveProxy(settings: ProxySettings, channel: TrafficChannel): Proxy {
        val enabled = when (channel) {
            TrafficChannel.RSS_WEB -> settings.useProxyForRss
            TrafficChannel.AI_API -> settings.useProxyForAi
        }
        if (!enabled) return Proxy.NO_PROXY
        val host = settings.host.trim()
        val port = settings.port
        if (host.isEmpty() || port !in 1..65535) return Proxy.NO_PROXY

        val proxyType = when (settings.protocol) {
            ProxyProtocol.HTTP -> Proxy.Type.HTTP
            ProxyProtocol.SOCKS5 -> Proxy.Type.SOCKS
        }
        return Proxy(proxyType, InetSocketAddress.createUnresolved(host, port))
    }
}
