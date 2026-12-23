package org.stuvvion.stuvpayments.webhooks.adapter

import io.netty.resolver.AddressResolver
import io.netty.resolver.AddressResolverGroup
import io.netty.resolver.InetNameResolver
import io.netty.util.concurrent.EventExecutor
import io.netty.util.concurrent.Promise
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.net.UnknownHostException
import java.time.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.reactor.awaitSingle
import org.springframework.http.MediaType
import org.springframework.http.client.reactive.ReactorClientHttpConnector
import org.springframework.web.reactive.function.client.WebClient
import org.stuvvion.stuvpayments.webhooks.application.WebhookSender
import reactor.core.publisher.Mono
import reactor.core.scheduler.Schedulers
import reactor.netty.http.client.HttpClient

/** Envía a una dirección que escribió un cliente: no sigue redirecciones y, salvo [allowLocal], solo se conecta a direcciones públicas. */
class HttpWebhookSender(builder: WebClient.Builder, allowLocal: Boolean) : WebhookSender {
    private val http = HttpClient.newConnection().disableRetry(true).followRedirect(false).let { if (allowLocal) it else it.resolver(PublicAddresses) }
    private val web = builder.clientConnector(ReactorClientHttpConnector(http)).build()

    override suspend fun post(url: String, headers: Map<String, String>, body: String): Int = try {
        web.post().uri(URI(url)).headers { h -> headers.forEach { (k, v) -> h.set(k, v) } }.contentType(MediaType.APPLICATION_JSON).bodyValue(body)
            .exchangeToMono { r -> Mono.just(r.statusCode().value()) }.timeout(Duration.ofSeconds(10)).awaitSingle()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        0
    }
}

/** Resuelve el nombre al conectar y descarta las direcciones internas: comprobarlo antes no basta, porque el DNS puede cambiar entre medias. */
internal object PublicAddresses : AddressResolverGroup<InetSocketAddress>() {
    override fun newResolver(executor: EventExecutor): AddressResolver<InetSocketAddress> = object : InetNameResolver(executor) {
        override fun doResolve(name: String, promise: Promise<InetAddress>) = lookup(name, promise) { it.first() }
        override fun doResolveAll(name: String, promise: Promise<List<InetAddress>>) = lookup(name, promise) { it }

        private fun <T> lookup(name: String, promise: Promise<T>, pick: (List<InetAddress>) -> T) {
            Mono.fromCallable { InetAddress.getAllByName(name).filterNot(::isInternal).ifEmpty { throw UnknownHostException("no public address") } }
                .subscribeOn(Schedulers.boundedElastic()).subscribe({ promise.trySuccess(pick(it)) }, { promise.tryFailure(it) })
        }
    }.asAddressResolver()

    fun isInternal(a: InetAddress): Boolean {
        if (a.isAnyLocalAddress || a.isLoopbackAddress || a.isLinkLocalAddress || a.isSiteLocalAddress || a.isMulticastAddress) return true
        val b = a.address.map { it.toInt() and 0xff }
        return if (b.size == 4) b[0] == 0 || b[0] >= 240 || (b[0] == 100 && b[1] in 64..127) || (b[0] == 192 && b[1] == 0 && b[2] == 0) || (b[0] == 198 && b[1] in 18..19)
        else (b[0] and 0xfe) == 0xfc || (b[0] == 0 && b[1] == 0x64) || (b[0] == 0x20 && b[1] == 0x02) // red privada, NAT64 y 6to4: pueden llevar dentro una dirección interna
    }
}
