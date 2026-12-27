🌐 [English](wearables.md) · **Português**

# Wearables

## Mi Band 6

O GluView gera e envia um visor personalizado direto pra Mi Band 6 (sem precisar do app
Zepp/Mi Fitness aberto) — mostra a glicemia, seta de tendência e um mini-gráfico.

1. Aba **Wearables → Mi Band 6 → Configurar**.
2. Pareie: informe o MAC e a chave de autenticação da band (ou use o botão de parear, se
   disponível no seu Android).
3. Toque em **Enviar o visor padrão com a glicemia atual** pra testar.
4. Ative **Atualização automática** pra manter o visor sempre atualizado — configure o
   intervalo (ex.: a cada 5 min de dia, a cada 30 min à noite).

### Outros modelos Mi Band e Amazfit

> **Sem teste com pulseira real.** Só a Mi Band 6 foi testada de verdade; os outros modelos rodaram numa
> pulseira virtual. Se você tem um deles,
> [conte como foi](https://github.com/GluSync-GluView/GluView/issues/new?template=pt-BR-device.yml).

- **Visor com glicemia:** Mi Band 4 e 5; Amazfit Band 5, Bip, Bip Lite, Bip S, GTR, GTR 2, GTS 2, GTS 2
  mini e T-Rex Pro. Escolha o modelo na mesma tela da Mi Band.
- **Visor e alertas:** Mi Band 8, 9 e 9 Active.

## Construtor de visor

Em **Wearables → Editar visor**, dá pra personalizar posição, tamanho, cor e fonte de cada
elemento (glicemia, gráfico, seta, hora) — inclui modelos prontos pra começar rápido.

Na Mi Band 5 e 6, visor com glicemia precisa da **Atualização automática** ligada: o visor é uma imagem, e o app a
envia de novo a cada leitura nova. Quando as leituras param, "--" toma o lugar da glicemia.

## Relógios Wear OS (beta)

> **Beta, testado em emulador.** Ainda não foi validado num relógio de verdade — se você usa
> Galaxy Watch ou Pixel Watch e puder testar, conte pra gente o que funcionou.

Funciona em relógios com **Wear OS 3 ou mais novo**: Galaxy Watch 4 em diante, Pixel Watch e
outros. Não funciona no Galaxy Watch 3 ou anteriores (sistema Tizen), Apple Watch, Garmin nem
nos relógios Xiaomi com sistema próprio (Watch S1/S3).

**Instalação:** o app do relógio vem na mesma Release do celular, como `GluView-Wear-<versão>.apk`.
Instale pelo computador (`adb install GluView-Wear-<versão>.apk` com o relógio em modo
desenvolvedor e depuração por Wi-Fi) ou por um app instalador de relógio. O app do relógio precisa
ser da **mesma versão e da mesma fonte** do app do celular — senão os dois não se conversam.

**O que aparece no relógio:**

- **Complication** "Glicemia (GluView)": coloque em qualquer mostrador, inclusive os da Samsung
  (toque e segure o mostrador → Personalizar → escolha um espaço → GluView). Mostra o valor e a
  seta; nos tipos maiores, a variação, a hora da medição ou o minigráfico.
- **Tile**: valor grande na cor da faixa, seta, variação, minigráfico e hora da medição.
- **App**: a mesma informação, com o botão **Sincronizar** (busca na nuvem na hora).

**Como os dados chegam:** o celular manda cada leitura nova para o relógio pelo Bluetooth. Se o
celular sumir, o relógio busca sozinho no GluSync (precisa de conta na nuvem) com uma credencial
própria, **só de leitura**, que vale 30 dias e o celular renova sozinho. Ela aparece na sua lista de
chaves como "Relógio Wear OS" e pode ser revogada lá; pedir uma nova (trocar de relógio, por exemplo)
cancela a anterior. No modo só-local, o relógio depende do celular.

**Troca de conta:** quando você sai da conta, entra em outra ou passa a acompanhar outra pessoa, o relógio apaga
a glicemia, o acesso à nuvem e o resumo do dia anteriores. Se ele estiver longe ou desligado, apaga assim que
voltar a falar com o celular. No **modo seguidor**, o relógio mostra o nome da pessoa acompanhada e depende do
celular: ele não busca sozinho na nuvem.

**Alertas:** os alertas de glicemia do GluView chegam ao relógio como notificação do celular,
espelhada pelo próprio sistema (app Pixel Watch ou Galaxy Wearable) — vibram no pulso. No Galaxy
Wearable, confira em **Notificações** que o GluView está ligado. O som de alarme continua tocando no
celular; o relógio vibra conforme as configurações dele. Ainda não testado num relógio de verdade.

**O relógio avisa sozinho (beta):** os alertas acima dependem do celular. Se ele descarrega, trava ou
fica longe, o relógio pode avisar por conta própria. Os dois avisos vêm **desligados**; ligue em
**Configurar alertas › Alertas no pulso e no relógio › O relógio avisa sozinho**:

- **Avisar quando a leitura parar:** vibra uma vez, 2 minutos depois do tempo de "sem sinal", se o
  celular não tiver avisado. Não precisa de internet.
- **Avisar baixa e alta com o celular longe:** o relógio busca a glicemia no GluSync a cada 5 minutos e
  usa os mesmos limites do celular. Precisa da conta na nuvem e de Wi-Fi ou rede celular no relógio, e
  gasta mais bateria. Se o GluSync não tiver leitura nova (por exemplo, porque era o celular desligado
  que lia o sensor), o relógio não tem como saber da baixa: aí ele avisa **sem leitura**.

A soneca e o horário de silêncio do celular valem também no relógio. A tela do app do relógio mostra se
os avisos estão valendo.

> **Não confie só nele.** Isto foi testado por simulação, ainda não num relógio de verdade. O Wear OS pode
> atrasar ou impedir um aviso, e o relógio pode estar sem bateria ou fora do pulso. Mantenha os alertas do
> aplicativo oficial do sensor ligados.

**Dado velho nunca aparece como atual:** sem leitura nova pelo tempo de "sem sinal" configurado no
app do celular (padrão 20 min), o relógio mostra **--** na complication, no tile e no app.

**Status no celular:** em **Wearables → Relógio Wear OS** aparece se o relógio está conectado e se
o GluView está instalado nele. Tocar ali reenvia a leitura atual.

### Visor personalizado no Wear OS 6

Em relógios com **Wear OS 6** (Galaxy Watch 5, 6, 7, Ultra e FE já atualizados; Watch 4 a
confirmar), o construtor de visor também envia o **seu** visor para o relógio:

1. Em **Wearables → Criar visor**, escolha o relógio em *Wearable e compatibilidade* (ex.: Galaxy
   Watch6) e monte o visor ou use um modelo pronto. Componentes que não existem no Wear OS aparecem
   como *Não disponível no Wear OS*.
2. Salve e toque em **Enviar para o relógio**. O celular monta o mostrador, confere com o
   validador oficial do Google e manda.
3. No relógio, abra o GluView e toque em **Usar o visor do GluView** (o relógio pede permissão uma
   vez). Se negar, dá pra escolher à mão: toque e segure o mostrador e escolha *GluView*.

O Wear OS 6 guarda um visor por app: enviar outro visor substitui o anterior. Hora e data são
desenhadas pelo próprio relógio; glicemia, variação, hora da medição e minigráfico vêm da
complication do GluView.

## Outros apps no celular (sem nuvem)

Em **Ajustes › Integrações › Enviar para outros apps do celular**, o GluView pode mandar cada
leitura para apps deste celular que entendem o formato do **xDrip+** (o broadcast
`com.eveningoutpost.dexdrip.BgEstimate`), por exemplo o **AndroidAPS** (fonte "xDrip+"). Nada passa
pela internet. Só recebem os apps que você marcar na lista — a glicemia não vai para qualquer app.
Leitura velha ("sem sinal") e leitura repetida não são enviadas.

O **WatchDrip+** (Mi Band 2–6, Amazfit GTR/GTS/Bip e Zepp OS) não usa esse broadcast: ele conversa
com o xDrip+ por outra interface (a "Broadcast Service API"), que o GluView ainda não tem. Por
enquanto, para esses relógios, use o visor direto da Mi Band 6 ou a nuvem (Nightscout/GluSync).

## Outros wearables

**Garmin e Zepp OS.** Existem apps do GluView para esses relógios, mas **não estão em nenhuma loja nem
nas Releases**: por enquanto, só quem compila o próprio app consegue instalar, e nenhum foi testado num
relógio de verdade.

| Relógio | Código e instruções |
|---|---|
| Garmin (Venu 3, vívoactive 5, fēnix 7, Forerunner 965) | [`garmin/`](../garmin/README.pt-BR.md) |
| Amazfit com Zepp OS 3 (Balance, Active e outros) | [`zeppos/`](../zeppos/README.pt-BR.md) e o mostrador [`zeppos-face/`](../zeppos-face/README.pt-BR.md) |
| Mi Band 7 e Amazfit Band 7 | [`zeppos-band7/`](../zeppos-band7/README.pt-BR.md) |

Eles buscam a glicemia no próprio celular, sem nuvem. Para isso, ligue **Ajustes › App ›
Espelhamento › Servidor web local**. O alerta no pulso só vibra com o app do GluView aberto no relógio, e o
mostrador da Garmin nunca vibra. **Alertas no pulso e no relógio** mostra se o relógio consultou o celular nos
últimos 10 minutos, e o teste só diz "entregue" quando o relógio busca o alerta. No modo seguidor, Garmin e
Zepp OS não recebem a glicemia.

**Huawei** não tem suporte direto. Se o app do relógio espelha notificações, ele pode mostrar a
notificação fixa do GluView. Apps compatíveis com Nightscout apontados para o GluSync também servem.
