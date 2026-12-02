package com.ingsis.snippet

import com.ingsis.snippet.clients.LanguageClient
import com.ingsis.snippet.clients.PermissionClient
import com.ingsis.snippet.observability.REQUEST_ID
import com.ingsis.snippet.observability.REQUEST_ID_HEADER
import com.ingsis.snippet.snippets.SnippetRepository
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.slf4j.MDC
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.core.task.TaskDecorator
import org.springframework.http.MediaType
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Lo que queda en el log de un pedido para seguirlo por los servicios: la línea del pedido (con el usuario), lo que
 * hizo y, si se lo rechazó, por qué. Todo con el `requestId` que mandó nginx, que en texto va entre corchetes.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ExtendWith(OutputCaptureExtension::class)
class RequestLogsTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val repository: SnippetRepository,
    @Autowired private val logContextPropagation: TaskDecorator,
) {
    @MockitoBean
    private lateinit var languageClient: LanguageClient

    @MockitoBean
    private lateinit var permissionClient: PermissionClient

    @AfterEach
    fun cleanUp() = repository.deleteAll()

    private fun CapturedOutput.logLine(message: String) = out.lines().single { it.endsWith(message) }

    private fun CapturedOutput.line(text: String) = out.lines().single { text in it }

    private fun create() =
        mockMvc.post("/snippets") {
            with(asUser("auth0|ana"))
            header(REQUEST_ID_HEADER, "abc-123")
            contentType = MediaType.APPLICATION_JSON
            content = """{"name": "Saludo", "description": "Imprime", "language": "printscript", "version": "1.1", "content": "1;"}"""
        }

    @Test
    fun `crear un snippet deja una linea al llegar, con para que es, y otra al responder con el usuario`(output: CapturedOutput) {
        create().andExpect { status { isCreated() } }

        assertTrue("requestId=abc-123" in output.line("→ Llega POST /snippets: crear un snippet"))
        val response = output.line("← Responde 201 (")
        listOf("requestId=abc-123", "user=auth0|ana", "method=POST", "path=/snippets", "status=201", "durationMs=").forEach {
            assertTrue(it in response, response)
        }
        val order = listOf("→ Llega POST /snippets", "Se creó el snippet", "← Responde 201").map { output.out.indexOf(it) }
        assertEquals(order.sorted(), order, "se loguean en el orden en que pasan")
    }

    @Test
    fun `crear un snippet deja en el log que se creo, con el snippet y el id del pedido`(output: CapturedOutput) {
        create()

        val id = repository.findAll().single().id
        val line = output.logLine("Se creó el snippet")
        listOf("requestId=abc-123", "snippetId=$id", "ownerId=auth0|ana").forEach { assertTrue(it in line, line) }
    }

    @Test
    fun `un pedido rechazado deja por que se lo rechazo`(output: CapturedOutput) {
        val id = UUID.randomUUID()

        mockMvc
            .get("/snippets/$id") {
                with(asUser("auth0|ana"))
                header(REQUEST_ID_HEADER, "abc-123")
            }.andExpect { status { isNotFound() } }

        assertTrue("requestId=abc-123" in output.out.lines().single { "Se rechazó el pedido con 404" in it })
        assertTrue("requestId=abc-123" in output.line("← Responde 404 ("))
    }

    @Test
    fun `un pedido sin token tambien queda en el log`(output: CapturedOutput) {
        mockMvc.get("/snippets") { header(REQUEST_ID_HEADER, "abc-123") }

        assertTrue("requestId=abc-123" in output.line("← Responde 401 ("))
    }

    @Test
    fun `el health check no se loguea`(output: CapturedOutput) {
        mockMvc.get("/actuator/health")

        assertTrue(output.out.lines().none { "/actuator/health" in it && ("→ Llega" in it || "← Responde" in it) })
    }

    @Test
    fun `lo que corre con Async lleva el MDC de quien lo lanzo y despues lo deja como estaba`() {
        var seen: String? = null
        val task = MDC.putCloseable(REQUEST_ID, "abc-123").use { logContextPropagation.decorate { seen = MDC.get(REQUEST_ID) } }

        task.run()

        assertEquals("abc-123", seen)
        assertNull(MDC.get(REQUEST_ID))
    }
}
