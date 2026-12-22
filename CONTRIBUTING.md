# Como contribuir

Obrigado pelo interesse em ajudar o GluView. Pode escrever em português, inglês ou espanhol.
*Portuguese, English and Spanish are all welcome.*

Ao participar, você aceita o [código de conduta](CODE_OF_CONDUCT.md).

## Por onde começar

| Você quer... | Comece por |
|---|---|
| Contar se um sensor, relógio ou pulseira funcionou | [Relato de aparelho](https://github.com/GluSync-GluView/GluView/issues/new?template=sensor.yml). Não precisa programar |
| Fazer a primeira mudança no código | [Issues para iniciantes](https://github.com/GluSync-GluView/GluView/labels/good%20first%20issue) |
| Montar o ambiente | [Compilar o GluView](docs/compilar.md) |
| Entender o código | [Arquitetura](docs/dev/arquitetura.md) e [siglas dos comentários](docs/dev/planos-e-decisoes.md) |
| Testar sem ter o sensor | [Sensores virtuais](tools/virtual-sensors/README.md) |
| Tirar uma dúvida | [Discussions](https://github.com/GluSync-GluView/GluView-comunidade/discussions) |

## Antes de abrir uma issue

- **Nunca** inclua a sua glicemia real, nome, e-mail, número de série de sensor, token ou log com
  dados pessoais. Use dados sintéticos.
- Vulnerabilidade de segurança: siga o [`SECURITY.md`](SECURITY.md), não abra issue pública.

## Pull requests

1. Abra uma issue antes de mudanças grandes, para combinar a abordagem.
2. Faça um fork, crie uma branch a partir da `main` e mantenha cada pull request em um só assunto.
3. Rode os testes: `./gradlew :app:testDebugUnitTest`. O CI roda o resto quando você abre o pull request.
4. Não envie bibliotecas proprietárias (`.so` da Abbott/Sibionics), chaves de assinatura,
   `local.properties` ou APKs — o `.gitignore` já bloqueia os casos conhecidos.
5. Ao enviar código, você concorda em licenciá-lo sob a GPLv3 ou posterior, a mesma do projeto (no
   módulo `wearables-xiaomi`, sob a AGPLv3).

## Textos e idiomas

O app fala português (padrão, `values/`), inglês (`values-en/`) e espanhol (`values-es/`), no app,
no build demo e no relógio (`wear/`). Todo texto novo entra **nos três idiomas no mesmo PR**: o lint
(`MissingTranslation`) e o `StringsCatalogTest` barram chave faltando, marcador diferente (`%1$s`),
`%` solto, "..." em vez de "…", espaço sobrando e palavra de outro idioma.

- Aspas dentro do texto: use “ ” (as retas `"` somem na tela); apóstrofo é `\'`.
- Nada de texto fixo no código: tudo em `strings*.xml`, e fora das telas use
  `context.withAppLanguage(...)` para sair no idioma escolhido em Ajustes.
- Espanhol neutro, tratamento por "tú"; inglês dos EUA.

| Português | English | Español |
|---|---|---|
| glicemia / glicose | glucose | glucosa |
| baixa / alta (hipo / hiper só em texto longo) | low / high | baja / alta (hipoglucemia / hiperglucemia) |
| leitura | reading | lectura |
| alerta / alarme | alert / alarm | alerta / alarma |
| aquecimento | warm-up | calentamiento |
| ponta de dedo | fingerstick | punción en el dedo |
| glicosímetro | meter | glucómetro |
| carboidratos | carbs | carbohidratos |
| bolus | bolus | bolo |
| tempo no alvo / faixa alvo | time in range / target range | tiempo en rango / rango objetivo |
| Ajustes | Settings | Ajustes |
| tela inicial | home screen | pantalla de inicio |
| celular | phone | teléfono |
| pulseira / relógio | band / watch | pulsera / reloj |
| visor (do relógio ou pulseira) | watch face | carátula |
| parear | pair | vincular |
| nuvem / seguidor | cloud / follower | nube / seguidor |
| registros (logs) | logs | registros |
| relatório | report | informe |
| senha | password | contraseña |
| entrar / sair da conta | sign in / sign out | iniciar sesión / cerrar sesión |
| chaves de acesso / chaves de API | passkeys / API keys | llaves de acceso / claves de API |
| Não perturbe | Do Not Disturb | No molestar |
| Modo cabeceira | Bedside mode | Modo mesita de noche |
| Ex.: | E.g.: | Ej.: |

## Segurança do paciente

Mudanças em leitura de sensor, cálculo de glicemia, alertas ou tendência precisam de teste e de
explicação clara no PR. Na dúvida, o comportamento mais conservador vence: o app nunca deve mostrar
um valor que não tenha certeza de estar correto.
