package com.ingsis.snippet.clients

import com.ingsis.snippet.observability.OUTGOING_ROUTES
import com.ingsis.snippet.observability.describe
import com.ingsis.snippet.observability.withLogContext
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.http.HttpRequest
import org.springframework.http.client.ClientHttpRequestExecution
import org.springframework.http.client.ClientHttpRequestInterceptor
import org.springframework.http.client.ClientHttpResponse
import java.io.IOException
import java.net.URI

/**
 * Dos líneas en el log por cada llamado HTTP que hace el servicio: una al pedir (`→ Le pide a language-service:
 * validar el código`) y otra al recibir la respuesta (`← language-service respondió 200 (23 ms)`). Con el
 * `requestId` del pedido (o del mensaje del stream) en el MDC, se ve a quién se le pidió qué y en qué orden.
 * permission-service y language-service escriben sus propias líneas con el mismo id entre las dos; asset-service,
 * que es de la cátedra y no lo recibe, aparece solo acá.
 *
 * Sin la query: la de Auth0 (buscar usuarios para compartir) lleva lo que escribió el usuario. Las de
 * permission-service sí quedan en su propio log.
 *
 * La respuesta va en INFO aunque sea un 4xx (un permiso que no existe es un 404 esperado), y en WARN si es un 5xx
 * o si no hubo respuesta (timeout, conexión rechazada); en ese caso la excepción sigue subiendo.
 */
class OutgoingCallLogging : ClientHttpRequestInterceptor {
    override fun intercept(
        request: HttpRequest,
        body: ByteArray,
        execution: ClientHttpRequestExecution,
    ): ClientHttpResponse {
        val target = serviceName(request.uri)
        val method = request.method.name()
        val path = request.uri.rawPath
        val what = OUTGOING_ROUTES.describe(method, path) ?: "$method $path"
        withLogContext("target" to target, "method" to method, "path" to path) { log.info("→ Le pide a {}: {}", target, what) }
        val started = System.nanoTime()
        try {
            val response = execution.execute(request, body)
            val status = response.statusCode.value()
            val ms = (System.nanoTime() - started) / 1_000_000
            withLogContext("target" to target, "method" to method, "path" to path, "status" to status, "durationMs" to ms) {
                if (status >= 500) {
                    log.warn("← {} respondió {} ({} ms)", target, status, ms)
                } else {
                    log.info("← {} respondió {} ({} ms)", target, status, ms)
                }
            }
            return response
        } catch (e: IOException) {
            val ms = (System.nanoTime() - started) / 1_000_000
            withLogContext("target" to target, "method" to method, "path" to path, "durationMs" to ms) {
                log.warn("← {} no respondió ({} ms): {}", target, ms, e.toString())
            }
            throw e
        }
    }

    /** En la red de Docker el host es el nombre del servicio. En local todos son localhost: se distinguen por el puerto. */
    private fun serviceName(uri: URI): String =
        when {
            uri.host.endsWith("auth0.com") -> "Auth0"
            uri.host == "localhost" && uri.port != -1 -> "localhost:${uri.port}"
            else -> uri.host
        }

    private companion object {
        val log: Logger = LoggerFactory.getLogger(OutgoingCallLogging::class.java)
    }
}
