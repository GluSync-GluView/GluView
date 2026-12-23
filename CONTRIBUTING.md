🌐 **English** · [Português](CONTRIBUTING.pt-BR.md)

# Contributing

Thank you for your interest in helping GluView. You can write in English, Portuguese or Spanish.

By taking part, you agree to the [code of conduct](CODE_OF_CONDUCT.md).

## Where to start

| You want to... | Start with |
|---|---|
| Tell us whether a sensor, watch or band worked | [Device report](https://github.com/GluSync-GluView/GluView/issues/new?template=device.yml). No coding needed |
| Make your first code change | [Good first issues](https://github.com/GluSync-GluView/GluView/labels/good%20first%20issue) |
| Set up your environment | [Building GluView](docs/building.md) |
| Understand the code | [Architecture](docs/dev/architecture.md) and [codes used in comments](docs/dev/plans-and-decisions.md) |
| Test without owning the sensor | [Virtual sensors](tools/virtual-sensors/README.md) |
| Ask a question | [Discussions](https://github.com/GluSync-GluView/GluView/discussions) |

## Before opening an issue

- **Never** include your real glucose values, name, email, sensor serial number, token or a log with
  personal data. Use made-up data.
- Security vulnerability: follow [`SECURITY.md`](SECURITY.md), do not open a public issue.

## Pull requests

1. Open an issue before large changes, so we can agree on the approach.
2. Fork the repository, create a branch from `main` and keep each pull request to a single subject.
3. Run the tests: `./gradlew :app:testDebugUnitTest`. CI runs the rest when you open the pull request.
4. Do not send proprietary libraries (Abbott/Sibionics `.so` files), signing keys, `local.properties` or
   APKs. The `.gitignore` already blocks the known cases.
5. By submitting code, you agree to license it under GPLv3 or later, the same as the project (in the
   `wearables-xiaomi` module, under AGPLv3).

## Documentation in two languages

Every page exists twice, side by side: `PAGE.md` in English and `PAGE.pt-BR.md` in Portuguese, each
with a link to the other at the top. Change both in the same pull request. If you only write one of the
languages, say so in the pull request and we will help with the other.

Spanish is optional, page by page: create `PAGE.es.md` and add the link at the top of the other two.

`python tools/check-docs-languages.py` tells you what is missing, and CI runs it too.

## Text and languages

The app speaks Portuguese (default, `values/`), English (`values-en/`) and Spanish (`values-es/`), in
the app itself, in the demo build and on the watch (`wear/`). Every new text goes in **all three
languages in the same PR**: lint (`MissingTranslation`) and `StringsCatalogTest` reject a missing key, a
different placeholder (`%1$s`), a stray `%`, "..." instead of "…", extra spaces and words from another
language.

- Quotes inside the text: use “ ” (straight `"` disappear on screen); an apostrophe is `\'`.
- No hard-coded text: everything goes in `strings*.xml`, and outside the screens use
  `context.withAppLanguage(...)` so it comes out in the language chosen in Settings.
- Neutral Spanish, using "tú"; US English.

| English | Português | Español |
|---|---|---|
| glucose | glicemia / glicose | glucosa |
| low / high | baixa / alta (hipo / hiper only in long text) | baja / alta (hipoglucemia / hiperglucemia) |
| reading | leitura | lectura |
| alert / alarm | alerta / alarme | alerta / alarma |
| warm-up | aquecimento | calentamiento |
| fingerstick | ponta de dedo | punción en el dedo |
| meter | glicosímetro | glucómetro |
| carbs | carboidratos | carbohidratos |
| bolus | bolus | bolo |
| time in range / target range | tempo no alvo / faixa alvo | tiempo en rango / rango objetivo |
| Settings | Ajustes | Ajustes |
| home screen | tela inicial | pantalla de inicio |
| phone | celular | teléfono |
| band / watch | pulseira / relógio | pulsera / reloj |
| watch face | visor (do relógio ou pulseira) | carátula |
| pair | parear | vincular |
| cloud / follower | nuvem / seguidor | nube / seguidor |
| logs | registros (logs) | registros |
| report | relatório | informe |
| password | senha | contraseña |
| sign in / sign out | entrar / sair da conta | iniciar sesión / cerrar sesión |
| passkeys / API keys | chaves de acesso / chaves de API | llaves de acceso / claves de API |
| Do Not Disturb | Não perturbe | No molestar |
| Bedside mode | Modo cabeceira | Modo mesita de noche |
| E.g.: | Ex.: | Ej.: |

## Patient safety

Changes to sensor reading, glucose calculation, alerts or trend need a test and a clear explanation in
the PR. When in doubt, the most conservative behavior wins: the app must never show a value it is not
sure is correct.
