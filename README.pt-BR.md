<div align="center">

<img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" width="88" alt="">

# GluView

**App Android gratuito e de código aberto que lê sensores de glicose direto por Bluetooth e NFC.**

[![CI](https://github.com/GluSync-GluView/GluView/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/GluSync-GluView/GluView/actions/workflows/ci.yml)
[![Última versão](https://img.shields.io/github/v/release/GluSync-GluView/GluView?label=vers%C3%A3o)](https://github.com/GluSync-GluView/GluView/releases/latest)
[![Licença: GPL-3.0-or-later](https://img.shields.io/badge/licen%C3%A7a-GPL--3.0--or--later-blue)](LICENSE)

🌐 [English](README.md) · **Português**

### [⬇ Baixar para Android](https://github.com/GluSync-GluView/GluView/releases/latest)

Android 9 ou mais novo · em português, inglês e espanhol

<img src="docs/images/pt-BR/home.png" width="290" alt="Tela inicial do GluView: glicemia atual com a seta de tendência, resumo de 24 horas e gráfico das últimas 3 horas">

</div>

> [!WARNING]
> O GluView **não é um dispositivo médico** e **não substitui o aplicativo oficial do seu sensor**, o
> medidor de ponta de dedo nem orientação profissional. Use o app oficial como referência.
> Leia o [aviso médico](docs/medical-notice.pt-BR.md) antes de usar.

## O que ele faz

- **Lê o sensor no seu celular** e guarda as leituras nele, sem precisar de internet.
- **Alertas** de glicemia baixa, alta, hipo prevista e sem sinal, com opção de tocar mesmo no Não
  Perturbe.
- **Relatórios para o médico**: perfil AGP e glicemias por horário, os dois em PDF.
- **Calendário, diário e lembretes** de refeição, insulina, ponta de dedo e remédio.
- **Glicemia à vista**: widgets, notificação fixa, modo cabeceira, Android Auto e relógios.
- **Conversa com** Nightscout, AndroidAPS e Health Connect, se você ligar.
- **Seguidores**: família e cuidadores veem a glicemia ao vivo, se você convidar.

| Calendário | Um dia | Resumo | Perfil AGP |
|:---:|:---:|:---:|:---:|
| <img src="docs/images/pt-BR/calendar.png" width="190" alt="Calendário do mês colorido pelo tempo na meta"> | <img src="docs/images/pt-BR/day.png" width="190" alt="Um dia com o gráfico e a glicemia de cada momento"> | <img src="docs/images/pt-BR/summary.png" width="190" alt="Resumo de sete dias comparado com o período anterior"> | <img src="docs/images/pt-BR/agp.png" width="190" alt="Perfil AGP com percentis por hora do dia"> |

Todas as imagens mostram dados fictícios.

## Experimente sem conta e sem sensor

Instale o app e, na tela de login, toque em **Conhecer com dados fictícios**. Ele abre com 45 dias de
glicemia inventada, não envia nada e apaga tudo quando você sai.

Para usar de verdade, o app pede uma **conta gratuita**. Não há anúncios, e seus dados não são vendidos
nem compartilhados. As leituras ficam só no seu celular, a menos que você peça a nuvem e ela seja
liberada.

<div align="center">

<img src="docs/images/pt-BR/demo.gif" width="270" alt="GluView no modo demonstração: tela inicial, calendário e resumo">

</div>

## Sensores

A região é a de **venda** do sensor. O app mostra a mesma situação na hora de escolher.

| Situação | Sensores |
|---|---|
| ✅ **Funciona**: testado com sensor real | FreeStyle Libre 2 Plus (América do Sul) · Sibionics GS1 (China) · Accu-Chek SmartGuide |
| 🧪 **Em teste** | Sibionics GS1 (América do Sul) · leitura pela notificação do app oficial do sensor |
| ⚠️ **Sem teste com sensor real** | FreeStyle Libre 2 e 2 Plus (Europa e América do Norte) · FreeStyle Libre 3, 3 Plus e Lingo · Sibionics GS3 · Sibionics GS1 Eco (glicemia em teste) · Dexcom G6 e G7 · Smart 2.0 Medlevensohn · leituras enviadas pelo Juggluco ou xDrip+ |
| 🔜 **Em breve** | Leitores MiaoMiao, Bubble e Atom (nunca testados com um leitor de verdade) |

Tem algum das linhas "Em teste" e "Sem teste com sensor real"? [Conte como foi](https://github.com/GluSync-GluView/GluView/issues/new?template=pt-BR-device.yml),
mesmo que tenha simplesmente funcionado. Mais detalhes no [guia do sensor](docs/sensor.pt-BR.md).

## Relógios e pulseiras

| Situação | Aparelhos |
|---|---|
| ✅ **Funciona**: testado com aparelho real | Mi Band 6 |
| 🧪 **Beta**: testado só em emulador | Wear OS 3 ou mais novo (Galaxy Watch 4 em diante, Pixel Watch) |
| ⚠️ **Sem teste com aparelho real** | Mi Band 4, 5, 8, 9 e 9 Active · vários modelos Amazfit |
| 🛠 **Para desenvolvedores**: você mesmo compila | [Garmin](garmin/README.pt-BR.md) · [Zepp OS](zeppos/README.pt-BR.md) · [Mi Band 7 e Amazfit Band 7](zeppos-band7/README.pt-BR.md) |

O passo a passo está no [guia de wearables](docs/wearables.pt-BR.md).

## Documentação

- **Para usar:** [instalação](docs/installation.pt-BR.md), [primeiros passos](docs/getting-started.pt-BR.md),
  [sensor](docs/sensor.pt-BR.md), [acompanhamento](docs/following.pt-BR.md), [wearables](docs/wearables.pt-BR.md),
  [modo cabeceira](docs/bedside-mode.pt-BR.md) e [perguntas frequentes](docs/faq.pt-BR.md)
- **Seus dados:** [política de privacidade](docs/privacy.pt-BR.md)
- **O que mudou em cada versão:** [histórico de versões](CHANGELOG.pt-BR.md)

Toda página tem no topo o link para ler em inglês.

## Compilar

```bash
./gradlew :app:assembleDebug        # Windows: gradlew.bat :app:assembleDebug
```

Requisitos, testes e as bibliotecas opcionais dos sensores estão em
[Compilar o GluView](docs/building.pt-BR.md). A organização do código está em
[Arquitetura](docs/dev/architecture.pt-BR.md). Também dá para
[conferir se o APK publicado saiu deste código](docs/verify-apk.pt-BR.md).

## Contribuir

Código, traduções e relatos de aparelhos reais são bem-vindos, em português, inglês ou espanhol. Comece
pelo [CONTRIBUTING.md](CONTRIBUTING.pt-BR.md) e pelas
[issues para iniciantes](https://github.com/GluSync-GluView/GluView/labels/good%20first%20issue).

- Dúvidas e ideias: [Discussions](https://github.com/GluSync-GluView/GluView/discussions)
- Problema de segurança: **nunca em issue pública**, veja o [SECURITY.md](SECURITY.pt-BR.md)

Se o GluView te ajuda, uma ⭐ ajuda outras pessoas a encontrá-lo.

## Licença e marcas

Licença [GPL-3.0 ou posterior](LICENSE), exceto o módulo `wearables-xiaomi`, que é AGPL-3.0. Os créditos
de terceiros e as regras de uso do nome estão no [NOTICE.md](NOTICE.pt-BR.md).

O GluView é independente e sem fins lucrativos. Não tem afiliação, patrocínio nem aprovação de Abbott,
Sibionics, Dexcom, Roche, Xiaomi ou qualquer outro fabricante. As marcas aparecem só para indicar
compatibilidade.

A leitura do Libre 2 Plus e do Sibionics GS1 depende de bibliotecas que pertencem aos fabricantes. Elas
não estão neste repositório nem são cobertas pela licença dele; o APK das Releases as inclui. Titulares
de direitos podem escrever para `glusync.gluview@gmail.com`: toda mensagem é tratada com prioridade.
