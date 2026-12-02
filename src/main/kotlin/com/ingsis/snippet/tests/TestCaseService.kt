package com.ingsis.snippet.tests

import com.ingsis.snippet.clients.CodeError
import com.ingsis.snippet.clients.LanguageClient
import com.ingsis.snippet.clients.RunOutcome
import com.ingsis.snippet.observability.withLogContext
import com.ingsis.snippet.snippets.SnippetAccess
import com.ingsis.snippet.snippets.SnippetDeletedEvent
import com.ingsis.snippet.snippets.SnippetUpdatedEvent
import com.ingsis.snippet.storage.ContentStore
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.context.event.EventListener
import org.springframework.scheduling.annotation.Async
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.event.TransactionPhase
import org.springframework.transaction.event.TransactionalEventListener
import org.springframework.transaction.support.TransactionTemplate
import java.util.UUID

data class TestCaseData(
    val name: String,
    val inputs: List<String>,
    val outputs: List<String>,
)

data class TestCaseResponse(
    val id: UUID,
    val name: String,
    val inputs: List<String>,
    val outputs: List<String>,
    val status: TestStatus,
)

/**
 * El resultado de correr un test: pasa si el snippet termina sin error e imprime exactamente los
 * outputs esperados, en el mismo orden.
 */
data class TestRunResponse(
    val passed: Boolean,
    val expected: List<String>,
    val actual: List<String>,
    val error: CodeError?,
)

/**
 * Devuelve [TestCaseResponse] y no la entidad: las listas se cargan de forma perezosa y tienen
 * que leerse dentro de la transacción.
 */
@Service
class TestCaseService(
    private val repository: TestCaseRepository,
    private val access: SnippetAccess,
    private val contents: ContentStore,
    private val languageClient: LanguageClient,
    transactionManager: PlatformTransactionManager,
) {
    /** Para leer los tests a correr: sus inputs y outputs se cargan de forma perezosa. */
    private val readOnly = TransactionTemplate(transactionManager).apply { isReadOnly = true }

    /**
     * Solo el owner crea tests (US8). No se corre el snippet para verificarlos: un test
     * "inválido", cuyos outputs no son los que el snippet produce, también se guarda.
     */
    @Transactional
    fun create(
        snippetId: UUID,
        userId: String,
        data: TestCaseData,
    ): TestCaseResponse {
        val snippet = access.requireOwner(snippetId, userId)
        val test = repository.save(TestCase(snippet, data.name, data.inputs.toMutableList(), data.outputs.toMutableList()))
        withLogContext("snippetId" to snippetId, "testId" to test.id) { log.info("Se creó un test del snippet") }
        return test.toResponse()
    }

    /** Los tests los ve cualquiera que pueda ver el snippet, incluido alguien a quien se lo compartieron (US7). */
    @Transactional(readOnly = true)
    fun list(
        snippetId: UUID,
        userId: String,
    ): List<TestCaseResponse> {
        access.requireReader(snippetId, userId)
        return repository.findAllBySnippetIdOrderByName(snippetId).map { it.toResponse() }
    }

    /**
     * US6: correr un test desde la vista del snippet. Lo puede correr cualquiera que vea el
     * snippet (US9 habla de "un snippet al que tengo acceso"). Se espera a que termine: para ver
     * el output a medida que se evalúa (US9) está el WebSocket de `/execution`.
     *
     * El resultado queda guardado en el test, igual que cuando se corre solo (US16).
     */
    @Transactional
    fun run(
        snippetId: UUID,
        testId: UUID,
        userId: String,
    ): TestRunResponse {
        val snippet = access.requireReader(snippetId, userId)
        val test = find(testId, snippetId)
        val outcome = languageClient.run(contents.load(snippetId), snippet.language, snippet.version, test.inputs.toList())
        val passed = test.record(outcome)
        withLogContext("snippetId" to snippetId, "testId" to testId, "passed" to passed) {
            log.info(if (passed) "Se corrió el test: pasó" else "Se corrió el test: falló")
        }
        return TestRunResponse(passed, test.outputs.toList(), outcome.outputs, outcome.error)
    }

    /**
     * Solo el owner edita un test, y se reemplazan todos sus datos, igual que al actualizar un
     * snippet. Vuelve a `PENDING`: el resultado que tenía era de los inputs y outputs anteriores.
     */
    @Transactional
    fun update(
        snippetId: UUID,
        testId: UUID,
        userId: String,
        data: TestCaseData,
    ): TestCaseResponse {
        access.requireOwner(snippetId, userId)
        val test = find(testId, snippetId)
        test.name = data.name
        test.inputs.apply {
            clear()
            addAll(data.inputs)
        }
        test.outputs.apply {
            clear()
            addAll(data.outputs)
        }
        test.status = TestStatus.PENDING
        // Si se estaba corriendo por un update del snippet, era con los inputs y outputs anteriores.
        test.pendingRun = null
        withLogContext("snippetId" to snippetId, "testId" to testId) { log.info("Se actualizó un test del snippet") }
        return test.toResponse()
    }

    /** Solo el owner borra un test. */
    @Transactional
    fun delete(
        snippetId: UUID,
        testId: UUID,
        userId: String,
    ) {
        access.requireOwner(snippetId, userId)
        repository.delete(find(testId, snippetId))
        withLogContext("snippetId" to snippetId, "testId" to testId) { log.info("Se borró un test del snippet") }
    }

    /** Los tests se borran con su snippet, en la misma transacción que lo borra. */
    @EventListener
    fun deleteAll(event: SnippetDeletedEvent) {
        repository.deleteAll(repository.findAllBySnippetId(event.snippetId))
    }

    /**
     * US16: en la misma transacción que el update, todos los tests del snippet vuelven a `PENDING`,
     * porque el resultado que tenían era del código anterior. Así, cuando el PUT responde, nadie ve
     * resultados viejos mientras se corren de nuevo ([runAll]): la UI consulta los tests hasta que
     * ninguno esté `PENDING`.
     *
     * Cada test queda esperando el resultado de la corrida de este update ([SnippetUpdatedEvent.revision]):
     * si había otra en curso, por un update anterior, ya no va a poder guardar el suyo.
     */
    @EventListener
    fun markPending(event: SnippetUpdatedEvent) {
        repository.findAllBySnippetId(event.snippet.id!!).forEach {
            it.status = TestStatus.PENDING
            it.pendingRun = event.revision
        }
    }

    /**
     * US16: cada vez que se actualiza un snippet se corren todos sus tests. Corre después de que
     * el update se guardó, en otro hilo: el PUT no espera a que terminen, y ningún resultado lo
     * modifica ni lo deshace. Cada test queda `PASSED` o `FAILED`; uno que no se pudo correr queda
     * `PENDING` y no frena a los demás.
     *
     * Si el owner vuelve a actualizar el snippet antes de que termine, las dos corridas se cruzan: cada
     * una corre su versión del código. Para que la del código anterior no pise a la del nuevo, cada
     * resultado se guarda solo si el test sigue esperando el de esta corrida ([TestCaseRepository.recordRun]);
     * si no, se descarta. Lo mismo si se editó el test mientras corría. Cada resultado se guarda en su
     * propia transacción, así la UI ve cada test a medida que termina y no se traban filas mientras se
     * espera a language-service.
     *
     * Corre en el executor que arma Spring Boot (`spring.task.execution.*`).
     */
    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    fun runAll(event: SnippetUpdatedEvent) {
        val snippet = event.snippet
        val pending =
            readOnly.execute {
                repository
                    .findAllBySnippetIdAndPendingRun(snippet.id!!, event.revision)
                    .map { TestToRun(it.id!!, it.inputs.toList(), it.outputs.toList()) }
            }!!
        for (test in pending) {
            withLogContext("snippetId" to snippet.id, "testId" to test.id) {
                try {
                    val outcome = languageClient.run(event.content, snippet.language, snippet.version, test.inputs)
                    val status = if (outcome.passes(test.expected)) TestStatus.PASSED else TestStatus.FAILED
                    if (repository.recordRun(test.id, event.revision, status) == 0) {
                        log.info("Se descartó el resultado del test: el snippet o el test cambiaron mientras corría")
                    } else {
                        withLogContext("status" to status) { log.info("Se corrió el test automáticamente: {}", status) }
                    }
                } catch (e: RuntimeException) {
                    log.warn("No se pudo correr el test", e)
                }
            }
        }
    }

    /**
     * US9: el test que se va a correr por `/execution`, con lo que hace falta para correrlo y
     * para saber al final si pasó. Lo puede correr cualquiera que vea el snippet, como [run].
     */
    @Transactional(readOnly = true)
    fun toRun(
        snippetId: UUID,
        testId: UUID,
    ): TestToRun {
        val test = find(testId, snippetId)
        return TestToRun(test.id!!, test.inputs.toList(), test.outputs.toList())
    }

    /** US9: guarda el resultado de un test que se corrió por `/execution`. */
    @Transactional
    fun record(
        snippetId: UUID,
        testId: UUID,
        outcome: RunOutcome,
    ) {
        find(testId, snippetId).record(outcome)
    }

    /** Devuelve si pasó y lo deja guardado en el test. */
    private fun TestCase.record(outcome: RunOutcome): Boolean {
        val passed = outcome.passes(outputs)
        status = if (passed) TestStatus.PASSED else TestStatus.FAILED
        return passed
    }

    /** Un test que existe pero es de otro snippet tampoco está en este. */
    private fun find(
        testId: UUID,
        snippetId: UUID,
    ): TestCase = repository.findByIdAndSnippetId(testId, snippetId) ?: throw TestCaseNotFoundException(testId)

    private fun TestCase.toResponse() = TestCaseResponse(id!!, name, inputs.toList(), outputs.toList(), status)

    private companion object {
        val log: Logger = LoggerFactory.getLogger(TestCaseService::class.java)
    }
}

/** Un test listo para correr: sus inputs y los outputs que se esperan. */
data class TestToRun(
    val id: UUID,
    val inputs: List<String>,
    val expected: List<String>,
)

/**
 * Un test pasa si el snippet termina sin error e imprime exactamente los outputs esperados, en el
 * mismo orden.
 */
fun RunOutcome.passes(expected: List<String>): Boolean = error == null && outputs == expected

class TestCaseNotFoundException(
    id: UUID,
) : RuntimeException("No existe el test $id en este snippet")
