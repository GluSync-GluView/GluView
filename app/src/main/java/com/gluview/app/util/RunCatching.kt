package com.gluview.app.util

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * [runCatching] para usar dentro de corrotina: se ELA foi cancelada (a tela trocou de período e
 * começou outra carga), o cancelamento segue adiante em vez de virar falha. Com o runCatching comum, a
 * carga antiga marcava erro por cima do resultado da nova, e a tela dizia que não deu para carregar.
 *
 * Olha o estado da corrotina, e não o tipo da exceção, porque o tempo esgotado de um `withTimeout`
 * também é CancellationException e deve continuar aparecendo como erro.
 */
suspend inline fun <T> runCatchingCancellable(block: () -> T): Result<T> {
    val result = runCatching(block)
    if (result.isFailure) currentCoroutineContext().ensureActive()
    return result
}
