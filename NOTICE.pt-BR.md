🌐 [English](NOTICE.md) · **Português**

# Avisos e créditos

GluView — Copyright (C) 2026 os autores do GluView.

Este programa é software livre: você pode redistribuí-lo e/ou modificá-lo sob os termos da GNU
General Public License, publicada pela Free Software Foundation, versão 3 da licença ou (a seu
critério) qualquer versão posterior. Ele é distribuído na esperança de ser útil, mas **SEM
NENHUMA GARANTIA**, nem mesmo a garantia implícita de COMERCIALIZAÇÃO ou ADEQUAÇÃO A UM
PROPÓSITO ESPECÍFICO. Veja o arquivo [`LICENSE`](LICENSE).

## Código derivado de outros projetos (GPLv3 ou compatível)

| Projeto | O que veio dele | Onde está no GluView |
|---|---|---|
| [Juggluco](https://github.com/j-kaltes/Juggluco) — Jaap Korthals Altes | Ponte nativa para a biblioteca da Abbott (Libre 2 Plus), subenv JNI, processamento do streaming, montagem da biblioteca assinada; protocolo Sibionics GS3 V2 (RC4) e V3 (AES-OFB) e reset GS2 (commit `Common/src/main/cpp/sibionics3/`, `handleData.cpp`); Libre 2 / 2 Plus europeu: ativação e leitura por NFC, desbloqueio e leitura do Bluetooth, estado do algoritmo e a calibração opcional por ponta de dedo (`Common/src/main/cpp/calibrate/`, versão 11.5.7) | `app/src/main/cpp/` (`jnisub.cpp`, `libre2_stream.cpp`, `libre2_bridge.cpp`, `libre2_hooks.cpp`), `tools/extract_native_libs.py`, `app/src/main/java/com/gluview/app/data/sibionics/` (`SibionicsGS3Protocol.kt`, `SibionicsV112Protocol.kt`), `app/src/main/java/com/gluview/app/data/libre2/` (`Libre2EuScanner.kt`, `Libre2EuBleManager.kt`, `Libre2EuSource.kt`, `Libre2EuCalibration.kt`, `Libre2EuCalibrator.kt`) |
| [Juggluco](https://github.com/j-kaltes/Juggluco) — Jaap Korthals Altes | FreeStyle Libre 3 / 3 Plus e Lingo: autorização do sensor (`Common/src/main/cpp/libre3/process/`, com as chaves fixas do aplicativo e as tabelas que o Juggluco publica sob a GPLv3), protocolo Bluetooth, ativação por NFC e recuperação do histórico (versões 11.5.x) | `app/src/main/cpp/libre3/`, `app/src/main/java/com/gluview/app/data/libre3/` |
| [xDrip+](https://github.com/NightscoutFoundation/xDrip) — Nightscout Foundation e colaboradores | Protocolo e handshake do Dexcom G6; fluxo do Dexcom G7 (autenticação, registro 0x4E, histórico 0x59, estados do sensor) portado de `g5model/Ob1G5StateMachine`, `EGlucoseRxMessage2`, `BackFillTxMessage2`, `BackFillStream`, `CalibrationState` (commit `7c14016d5f1c05e4b1687e955c644431a496e9a2`) | `app/src/main/java/com/gluview/app/data/dexcom/` |
| [libkeks do xDrip+](https://github.com/NightscoutFoundation/xDrip/tree/master/libkeks) — JamOrHam | Autenticação EC-JPAKE do Dexcom G7 (cópia sem alterações de lógica; tirados só o `Umbilical` e o `@Keep`), mesmo commit acima; interface `IPluginDA` do módulo `ipluginda` | `keks/` |
| [WatchDrip](https://github.com/bigdigital/watchdrip) — bigdigital | Gerador e codificador de visor da Mi Band 5/6 | `app/src/main/java/com/gluview/app/watchface/miband/`, `compiler-cli/` |
| [iglu](https://github.com/irinagain/iglu) — Irina Gaynanova e colaboradores (GPL-2 ou posterior) | MAGE por médias móveis (`mage_ma_single.R`, Fernandes et al. 2022) e interpolação na grade de 5 min (`CGMS2DayByDay`), portados para Kotlin; fórmulas de LBGI/HBGI/ADRR; dados de exemplo `example_data_5_subject` e saídas de referência `mage_ground_truth.csv`, usados só nos testes | `therapy-core/src/main/kotlin/com/gluview/therapy/Variability.kt`, `therapy-core/src/test/resources/iglu/` |
| [Strimma](https://github.com/psjostrom/strimma) — psjostrom (GPL-3) | Leitor de notificações: lista de pacotes `CGM_PACKAGES`/`ONGOING_NOT_REQUIRED`, ordem dos textos (TextViews do `contentView` → título → texto → ticker), hora da leitura (`when` → `postTime` → agora) e as regras de `GlucoseParser`; casos de `GlucoseParserTest`/`AttemptingNotificationTest` usados como fixtures. Reescrito em Kotlin, sem cópia literal | `app/src/main/java/com/gluview/app/data/notificationsource/` |
| [xDrip+](https://github.com/NightscoutFoundation/xDrip) — Nightscout Foundation e colaboradores | Leitor de notificações: lista `UiBasedCollector.coOptedPackages`/`coOptedPackagesAll`, a trava de valor repetido (`isJammed`: 6 iguais, Medtronic 9) e o formato do broadcast `BgEstimate` recebido do Juggluco/xDrip+. Reescrito em Kotlin | `data/notificationsource/`, `data/broadcast/XdripBroadcastIn.kt` |
| [T1DMDROID](https://github.com/0xdeadf1sh/T1DMDROID) — 0xdeadf1sh (GPL-3) | Segunda opinião do protocolo AiDEX X/LinX (Smart 2.0): vetores de `aidex_session.rs`/`AidexSessionCodec` (IV, pedido de chave, chave de sessão, quadro cifrado, tabela de comandos, respostas 0x110–0x123), usados só nos testes, e a regra de nunca reativar um sensor em uso (0x31/0x20). Sem cópia de código | `app/src/test/java/com/gluview/app/data/medlevensohn/MedLevensohnCrossCheckTest.kt`, `app/src/main/java/com/gluview/app/data/medlevensohn/MedLevensohnSession.kt` |
| [Juggluco](https://github.com/j-kaltes/Juggluco) — Jaap Korthals Altes | Sibionics GS1 Eco (V120): formato dos pacotes, comandos, ordem da conversa e chaves de autenticação (`Common/src/main/cpp/sibionics/`). Reescrito em Kotlin | `app/src/main/java/com/gluview/app/data/sibionics/SibionicsV120Frames.kt`, `SibionicsV120Session.kt` |
| [JugglucoNG / Glucy](https://github.com/ctqvva/JugglucoNG) — ctqvva (GPL-3) | Sibionics GS1 Eco: leitura da sensibilidade no código de 14 letras do sensor (`SibionicsProbeSensitivity.kt`) e o cálculo da glicemia, uma tradução para Kotlin do algoritmo V1.1.6A da Sibionics (`SibionicsExactV116A.kt`), com 130 linhas de referência nos testes; commit `62afd53`. O algoritmo original é da Sibionics; quem o traduziu publicou a tradução sob a GPL-3 | `app/src/main/java/com/gluview/app/data/sibionics/EcoSensorCode.kt`, `v116a/SibionicsV116A.kt`, `app/src/test/resources/sibionics/v116a_startup.csv` |

Também com base no [GlucoDataHandler](https://github.com/pachi81/GlucoDataHandler) — Michael Pach
(MIT): lista de pacotes por prefixo de `PackageUtils.getReceiverFilter()`, intervalo de cada app,
diferença mínima de 50 s entre leituras e a recusa de IOB/COB do `NotificationReceiver`, reescritos
em Kotlin em `data/notificationsource/`. Aviso de copyright da licença MIT: "Copyright (c) 2023
Michael Pach".

A chave do Sibionics GS1 Eco internacional e o formato do nome do transmissor vêm do
[SibionicsKit](https://github.com/ETolboom/SibionicsKit) (MIT, commit `4c64138`), assim como a ordem dos comandos que
iniciam e encerram um sensor. Parte dos códigos da caixa e a multiplicação por 1,035 depois do cálculo vêm do
[gs1-p2-bridge](https://github.com/igorsatsyuk/gs1-p2-bridge) (MIT, commit `76ca138`). Avisos de copyright da
licença MIT: "Copyright (c) 2026 Nightscout Foundation" e "Copyright (c) 2026 igorsatsyuk".

Projetos usados como referência de protocolo, sem cópia de código: Gadgetbridge (Mi Band),
DiaBLE (identificação de sensores Libre).

## Outros componentes

- Fontes Roboto (`app/src/main/assets/fonts/`): Apache License 2.0.
- Bibliotecas de terceiros do build (AndroidX, Retrofit, OkHttp, SignalR, RxAndroidBle etc.): cada
  uma sob a própria licença, listadas em `gradle/libs.versions.toml`.

## Bibliotecas proprietárias e marcas

As bibliotecas nativas da Abbott e da Sibionics **não fazem parte deste repositório nem desta
licença**: pertencem aos respectivos fabricantes. O APK publicado nas Releases as inclui; quem compila
por conta própria as extrai dos aplicativos oficiais (ver
[Bibliotecas nativas dos sensores](docs/build-native-libs.pt-BR.md)). Os pacotes
`com.abbottdiabetescare…`, `com.algorithm…` e `com.no.sisense…` existem só porque a interface JNI dessas bibliotecas exige esses nomes.

FreeStyle Libre e LibreLink são marcas da Abbott. SIBIONICS é marca da Sibionics. Dexcom, Accu-Chek,
Mi Band e demais nomes pertencem aos seus donos. O GluView não é afiliado, patrocinado nem aprovado
por nenhum desses fabricantes.

## Uso do nome GluView

A licença cobre o código, não o nome nem o ícone. Versões modificadas distribuídas por terceiros
devem usar **outro nome, outro ícone e outro nome de pacote** (o `com.gluview.app` é do GluView
oficial e está sendo registrado na verificação de desenvolvedor do Google; no build, por exemplo,
`-Pgluview.applicationIdSuffix=.meufork`) e deixar claro que não são o GluView oficial. O GluView é um
projeto sem fins lucrativos; o nome não pode ser usado para vender o app ou sugerir uma versão
oficial paga.

## Módulo :wearables-xiaomi (AGPL-3.0, separado)

O módulo wearables-xiaomi/ (suporte a Mi Band 7/8/9 e dispositivos Xiaomi novos, plano 21 F7.4) é licenciado sob **GNU Affero General Public License v3.0 (AGPL-3.0)** para compatibilizar a inclusão de código derivado do [Gadgetbridge](https://codeberg.org/Freeyourgadget/Gadgetbridge) (AGPL-3.0). Arquivos copiados/adaptados do Gadgetbridge preservam os cabeçalhos de copyright/licença originais e o módulo contém seu próprio arquivo LICENSE (AGPL-3.0). Nada de código AGPL é colocado fora desse módulo; o restante do GluView permanece GPLv3 conforme a licença principal.
