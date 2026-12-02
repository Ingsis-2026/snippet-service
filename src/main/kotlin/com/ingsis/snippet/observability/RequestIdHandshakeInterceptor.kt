package com.ingsis.snippet.observability

import org.slf4j.MDC
import org.springframework.http.server.ServerHttpRequest
import org.springframework.http.server.ServerHttpResponse
import org.springframework.web.socket.WebSocketHandler
import org.springframework.web.socket.server.HandshakeInterceptor

/**
 * Guarda en la sesión del WebSocket el `requestId` del pedido que la abrió. El handshake es un pedido HTTP y pasa
 * por [RequestIdFilter], pero los mensajes llegan después, en otros hilos, sin nada en el MDC: con esto, los logs
 * de una ejecución llevan el mismo `requestId` que el pedido del navegador que la abrió (el de nginx), y se lo pasan a language-service.
 */
class RequestIdHandshakeInterceptor : HandshakeInterceptor {
    override fun beforeHandshake(
        request: ServerHttpRequest,
        response: ServerHttpResponse,
        wsHandler: WebSocketHandler,
        attributes: MutableMap<String, Any>,
    ): Boolean {
        MDC.get(REQUEST_ID)?.let { attributes[REQUEST_ID] = it }
        return true
    }

    override fun afterHandshake(
        request: ServerHttpRequest,
        response: ServerHttpResponse,
        wsHandler: WebSocketHandler,
        exception: Exception?,
    ) = Unit
}
