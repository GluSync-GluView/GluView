package com.gluview.app.util

import com.google.gson.JsonParser
import java.util.Base64

/** Identificador da conta dentro do token de acesso (campo `sub`), ou null se não der para ler. Não confere a assinatura. */
internal fun accountIdOf(accessToken: String): String? = runCatching {
    val payload = String(Base64.getUrlDecoder().decode(accessToken.split('.')[1]), Charsets.UTF_8)
    JsonParser.parseString(payload).asJsonObject["sub"].asString.takeIf { it.isNotBlank() }
}.getOrNull()
