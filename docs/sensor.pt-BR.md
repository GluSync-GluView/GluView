🌐 [English](sensor.md) · **Português**

# Configurar o sensor (paciente)

O GluView lê alguns sensores de glicemia direto por Bluetooth/NFC. Ele **não substitui o
aplicativo oficial do fabricante**: use-o como complemento, mantenha o app ou leitor oficial como
sua referência e siga as instruções de uso do fabricante, inclusive o prazo de uso do sensor.
Veja o [aviso médico](medical-notice.pt-BR.md).

## Sensores, por modelo e região de compra

**Nenhum sensor precisa de liberação**: todos os da lista podem ser escolhidos por qualquer conta,
sem pedido nem aprovação. Só a nuvem e o acompanhamento são por pedido (veja
[Primeiros passos](getting-started.pt-BR.md)).

A região é a de **venda** do sensor, não a de fabricação. Ela importa porque o mesmo modelo usa
protocolos diferentes conforme o mercado.

Cada sensor aparece na lista com um rótulo honesto:

- **Funciona** — validado com sensor real no GluView.
- **Em teste** — está sendo testado com sensor real, sem conclusão ainda.
- **Sem teste com sensor real** — implementado e testado só no computador/simulador. Ao escolher,
  o app avisa; confira as leituras com o glicosímetro antes de confiar nelas.

| Na lista do app | Situação |
|---|---|
| FreeStyle Libre 2 Plus **SA** (América do Sul) | Funciona — testado com sensor vendido no Brasil |
| FreeStyle Libre 2 Plus **NA** / Libre 2 **NA** (América do Norte) | Sem teste com sensor real — mesmo protocolo do brasileiro, ainda sem teste com sensor dos EUA |
| FreeStyle Libre 2 / 2 Plus **EU** (Europa) | Sem teste com sensor real — lido do jeito do Juggluco; veja [abaixo](#freestyle-libre-europeu) |
| FreeStyle Libre 3 / 3 Plus e Lingo | Sem teste com sensor real |
| Sibionics GS1 **CN** (China) | Funciona — caixa chinesa 硅基动感 |
| Sibionics GS1 **SA** (América do Sul) | Em teste |
| Sibionics GS3 | Sem teste com sensor real |
| Sibionics GS1 Eco | Sem teste com sensor real — conecta e guarda os registros, **ainda não mostra glicemia**; veja [abaixo](#sibionics-gs1-eco) |
| Accu-Chek SmartGuide | Funciona — testado com sensor real |
| Smart 2.0 Medlevensohn | Sem teste com sensor real |
| Dexcom G6 | Sem teste com sensor real — pede o ID do transmissor (6 caracteres) |
| Dexcom G7 | Sem teste com sensor real — exige o G7 já pareado pelo app oficial da Dexcom no mesmo celular e o código de pareamento de 4 dígitos |
| Leitores MiaoMiao, Bubble e Atom (com sensor Libre) | Sem teste com sensor real |
| App oficial do sensor (notificação) | Em teste — lê o número que o app do fabricante mostra; veja [abaixo](#pelo-app-oficial-do-sensor) |
| Juggluco / xDrip+ (broadcast) | Sem teste com sensor real — recebe a leitura que esses apps transmitem no celular |

Na ativação do FreeStyle Libre por NFC o app lê a região gravada no sensor e corrige a escolha
sozinho.

A leitura direta do FreeStyle Libre e do Sibionics exige aparelho de 64 bits. Ela usa bibliotecas
dos próprios fabricantes, que não fazem parte do código-fonte do GluView, só para que você acesse
os dados do **seu** sensor. O APK das Releases já as traz. Num app compilado sem elas, o sensor aparece
como "indisponível neste aparelho".

## Pareamento

1. Na aba **Sensor**, toque em **Trocar de sensor** (ou **Configurar sensor**, na primeira vez).
2. Escolha o seu sensor pelo modelo e pela região de compra e siga o assistente: Sibionics lê o
   código da caixa e conecta por Bluetooth; FreeStyle Libre é ativado encostando o celular no
   sensor (NFC); Accu-Chek SmartGuide pede o número de série e o PIN da tampa; Dexcom G6 pede o ID
   do transmissor e Dexcom G7 pede o código de pareamento de 4 dígitos do aplicador.
3. Depois de pareado, a Home mostra a glicemia ao vivo e o status do sensor (conectado, dias de
   uso, bateria).

**Sensor já em uso:** dá para conectar um Sibionics que já estava colocado. O app baixa o histórico guardado no
sensor, põe cada leitura na hora certa e só então mostra a glicemia atual; isso pode levar alguns minutos.

**LO e HI:** quando a glicemia está abaixo ou acima do que o sensor mede, o app mostra **LO** ou **HI** no lugar do
número e trata como baixa ou alta urgente. Confira com o glicosímetro.

**Avisar antes do fim do sensor** (na aba Sensor, vem ligado): uma notificação 24 horas antes, outra 2
horas antes e outra no fim do prazo previsto pelo fabricante. Vale para os sensores cujo prazo o GluView
conhece. Na leitura pelo app oficial, por Juggluco/xDrip+ ou pela nuvem não há aviso, porque o GluView
não sabe quando o sensor foi colocado.

## FreeStyle Libre europeu

Desde a versão 1.8.7 o GluView lê o Libre 2 e o Libre 2 Plus vendidos na Europa, do jeito que o
Juggluco faz. **Ainda não foi testado com sensor real**: confira as leituras com o glicosímetro.

1. Encoste o celular no sensor. O GluView ativa o sensor novo, mostra o aquecimento ou a glicemia e liga
   o Bluetooth dele.
2. Depois disso, as glicemias chegam a cada minuto pelo Bluetooth.

Há uma **calibração opcional**, desligada de fábrica, na tela do Libre 2: cada glicemia de ponta de dedo
registrada no Diário vira uma calibração, e o efeito diminui com os dias. Ela só existe para os sensores
europeus.

## Sibionics GS1 Eco

**O GluView ainda não mostra glicemia nem dá alertas com o GS1 Eco.** Ele conecta, guarda os registros do
transmissor e recupera os que perdeu. O cálculo que transforma esses registros em glicemia ainda não foi
confirmado. Acompanhe com o glicosímetro.

1. Inicie o sensor pelo app oficial da Sibionics. O GluView só lê: não inicia nem encerra sensor.
2. Feche o app oficial por completo. Enquanto ele está conectado, o transmissor não aparece para o GluView.
3. No GluView, escolha **Sibionics GS1 Eco** e escaneie os dois códigos, em qualquer ordem: o do sensor
   (14 caracteres) e o do transmissor (10 caracteres, começa com P).
4. Veja o andamento na aba Sensor: situação, registros guardados e o último registro.

Enquanto o GluView estiver conectado, **o app oficial não recebe leituras nem avisa**. Para voltar a ele, toque em
**Parar de usar este sensor** no GluView e abra o app oficial.

Você pode ajudar a liberar a glicemia [gravando a conversa do app oficial](dev/sibionics-eco-capture.pt-BR.md).

## Pelo app oficial do sensor

Se o seu sensor só funciona com o app do fabricante (ou se você prefere continuar com ele), o
GluView pode ler a glicemia **da notificação fixa** desse app. No assistente, escolha **Pelo app
oficial › App oficial do sensor**:

1. Toque em **Liberar acesso às notificações** e ligue o GluView na lista do Android.
2. Escolha, entre os apps instalados, qual é o do seu sensor.
3. Toque em **Concluir**. Continue usando o app oficial normalmente.

**A opção está bloqueada ou cinza?** O Android 13 ou mais novo bloqueia esse acesso em apps
instalados fora da Play Store. Abra as informações do app GluView, toque em ⋮ (no alto) e em
**Permitir configurações restritas**; depois volte ao assistente e libere o acesso.

Apps reconhecidos: Dexcom (G6, G7, ONE, ONE+, Stelo), FreeStyle Libre (inclusive o LibreLink brasileiro),
CamAPS FX, Medtronic, Eversense, AiDEX/LinX, Juggluco, xDrip+, Diabox, Ottai, Sinocare/iCan,
SiSensing, Kakao Healthcare, Suswel, Glucotech, Diabeloop, Medtrum, Signos, Gluroo, CareSens Air e
Omnipod 5. A lista é fixa e vem de três projetos abertos que já fazem essa leitura (xDrip+,
GlucoDataHandler e Strimma); o GluView não adivinha apps fora dela. Ficaram de fora o LibreLinkUp
(mostra a glicemia de **outra** pessoa) e o AndroidAPS (o GluView já envia para ele).

O que muda em relação à leitura direta:

- **Sem histórico.** O GluView só sabe o que o app mostrou enquanto o celular estava ligado; se a
  notificação ficou parada, não há como buscar as leituras perdidas.
- **Os alertas do app oficial continuam valendo.** O GluView não cala nem substitui os alertas
  do app. Nos apps que mostram a glicemia numa notificação fixa, as outras notificações (alertas)
  não viram leitura.
- **Valor repetido demais é ignorado.** Se o app mostra o mesmo número em mais de 7 leituras
  seguidas (10 no Medtronic), o GluView para de gravar até o número mudar: é sinal de notificação
  travada.
- **Confira os primeiros valores** com os do app oficial: o formato da notificação muda de app para
  app e nem todos foram testados num aparelho de verdade.

Sem o acesso às notificações, a Home e a aba **Sensor** mostram um aviso com o botão para liberar.

## Juggluco ou xDrip+ (broadcast)

O Juggluco e o xDrip+ podem transmitir cada leitura para outros apps do celular. Escolha **Pelo app
oficial › Juggluco / xDrip+ (broadcast)** e ligue o envio em um deles:

- **Juggluco:** nos ajustes, ligue o "xDrip broadcast" e marque o GluView entre os apps que
  recebem.
- **xDrip+:** em Configurações › Configurações entre aplicativos, ligue "Transmitir localmente" e
  inclua `com.gluview.app` em "Identificar receptor".

Ainda sem teste num celular de verdade: confira os primeiros valores com o app que envia.

## Dexcom

O GluView **não substitui o app oficial da Dexcom**, que continua sendo a referência. No **G7**, o
primeiro pareamento do sensor precisa ser feito pelo app oficial neste mesmo celular (o pareamento
inicial usa credenciais do app oficial, que o GluView não tem). Depois disso o GluView lê o sensor
com o código de pareamento de 4 dígitos, mostra o aquecimento (30 min), o fim da vida (10 dias + 12 h
de tolerância) e falhas como estado do sensor — nunca como glicemia — e busca no sensor as leituras
perdidas enquanto o celular esteve longe (até 24 h).

## Avisos do sensor

Em **Sensor › Aviso de saúde do sensor**, dá pra configurar avisos de "sem sinal" e "sensor além
da vida nominal" — são só informativos, **nunca interrompem a leitura**. Usar o sensor além do
prazo indicado pelo fabricante é contra a orientação dele e fica por sua conta e risco.

## Histórico de sensores

A aba **Sensor** mostra os últimos sensores usados (até 3 meses), útil pra saber quando
trocar o próximo.
