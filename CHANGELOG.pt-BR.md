🌐 [English](CHANGELOG.md) · **Português**

# Histórico de versões

O que mudou em cada versão do GluView, da mais nova para a mais antiga. O texto completo de cada uma, em
português, inglês e espanhol, está em [`release-notes/`](release-notes) e nas
[Releases](https://github.com/GluSync-GluView/GluView/releases).

"Sem teste real" quer dizer que o recurso foi testado só em simulador, nunca com o aparelho de verdade.

## 1.8.12 (27/12/2026)

**Novo**
- Dois ajustes em Configurar alertas, ligados de fábrica e que podem ser desligados: **Avisar quando o silêncio
  acabar** e **Manter o alarme de baixa sem sinal**. Os dois usam só os tipos de alerta que você deixou ligados
  em cada faixa: com os alertas desligados, nada toca.
- Quando o sensor mostra **LO** ou **HI** (abaixo ou acima do que ele mede), o GluView mostra LO ou HI e trata
  como baixa ou alta urgente. Antes a leitura era descartada.
- Modo seguidor: a notificação, os widgets, os alertas, o relógio e as pulseiras dizem de quem é a glicemia.
- **Sibionics GS1 Eco, em teste** (sem teste real): o GluView inicia o sensor, lê e calcula a glicemia sem o app
  oficial. Antes de encerrar um sensor que ainda está no transmissor, ele pede confirmação. A glicemia nunca foi
  conferida com ponta de dedo, por isso não vai para o AndroidAPS, o Nightscout próprio nem o Dexcom Share, e fica fora
  da correção na calculadora de dose. Não use o GluSync como fonte de glicemia do AndroidAPS com esse sensor. Enquanto
  o GluView estiver conectado, o app oficial não recebe leituras.

**Corrigido**
- **Alarme com o celular no silencioso ou no vibrar:** em aparelhos Samsung, o sistema mostrava o alarme e não tocava som
  nenhum. Agora o GluView toca, no volume de alarme do celular, até você abrir o app ou dispensar o aviso. Vale para as
  faixas em que você ligou **Alarme** ou **Ignora o Não perturbe**. No modo "Som" nada muda.
- **Alarmes com o celular sem espaço:** o alarme de baixa, as repetições, a ligação e o SMS não dependem mais de a leitura
  ser gravada. O app ficava calado ou fechava. Um aviso sem som diz que o histórico não está sendo guardado (segue
  **Avisar sobre o sensor**).
- **Ligação automática:** a glicemia que oscilava no limite da urgente (54, 56, 54…) adiava a ligação sem parar, e ela nunca
  saía. Agora a contagem vale enquanto for baixa. Na mesma baixa, outra ligação só depois de 30 minutos.
- **SMS de alerta:** diz a hora da medição, sai no máximo a cada 15 minutos (e mais um se a baixa virar urgente), e mensagem
  longa não é mais recusada. Se o Android não conseguir enviar, a tela inicial e a Saúde dos alarmes avisam.
- O "Sem sinal" que começa durante uma baixa também se repete, se você deixou a repetição ligada. A voz diz a idade da baixa.
- **Sibionics:** a baixa que chega quando o sinal volta toca na hora. Ela podia ficar calada até o número mudar.
- **Calibração por ponta de dedo:** ela não esconde mais uma baixa. O alarme de baixa usa o menor valor entre o calibrado e o
  do sensor, e a calibração que sobe 55 ou 70 em mais de 20 mg/dL não é aplicada. As medidas do sensor anterior não valem no
  novo, mesmo com o mesmo transmissor, e ligar a calibração não parece mais uma queda rápida. O sensor cujo início o GluView
  não conhece diz que não a aceita.
- Baixa que começa durante a soneca avisa quando ela termina, se a glicemia ainda estiver fora da faixa.
- Modo seguidor: as leituras de cada pessoa ficam separadas. Trocar de pessoa não mistura mais histórico,
  variação, gráfico nem alertas.
- Modo seguidor: o acompanhamento continua com o app fechado, e o "Sem sinal" vale para a pessoa acompanhada.
- Baixa com queda rápida (↓↓) é tratada como baixa: usa o alarme, a ligação e o SMS da faixa da baixa.
- Sibionics: conectar um sensor já em uso não desloca mais as leituras no tempo. O histórico entra na hora certa
  e só a leitura atual aparece como atual.
- Sibionics GS1 SA (em teste): o código da calibração sai da parte certa do número de série. Se ele não for
  aceito, o app avisa e não mostra glicemia.
- Sibionics GS3 (sem teste com sensor real): o valor e a seta estavam errados.
- Perfil terapêutico: digitar 2,5 guarda 2,5. Antes podia guardar 2,0 e aumentar a dose de correção. Com valor
  incompleto ou horário repetido, o app marca o campo e não salva. **Se você usa casas decimais no perfil,
  confira os valores.**
- Relógio Wear OS: ao trocar de conta, sair dela ou acompanhar outra pessoa, o relógio apaga a glicemia, o
  acesso à nuvem e o resumo do dia anteriores. Precisa atualizar também o app do relógio (sem teste de verdade).
- Visor das pulseiras Xiaomi: sem leitura nova, a glicemia velha dá lugar a "--".
- Alarmes: a repetição, a ligação automática e o "Sem sinal" saem na hora com o celular dormindo, e um envio lento à
  nuvem não atrasa mais o próximo alarme.
- Alarmes: esquecer o sensor cancela o que estava marcado, e desligar a repetição ou a ligação vale na hora, mesmo com a
  baixa já em curso. Uma baixa que continua depois de mais de duas horas sem sinal volta a tocar.
- Alarmes: abrir o app não toca mais por uma glicemia de horas atrás, que passa a aparecer como "Sem sinal". A baixa ainda
  toca se for de menos de duas horas e **Manter o alarme de baixa sem sinal** estiver ligado.
- Alarmes: com a mesma opção ligada, a baixa que chega atrasada, quando o app já avisou "Sem sinal", também toca. Antes ela
  passava calada.
- Alarmes: se o Android encerrar o app no meio de uma baixa, o alarme volta a tocar quando ele religa, com a repetição e a
  ligação que você deixou ligadas.
- Ligação automática e SMS: o app pede a permissão quando você liga o recurso, e a Saúde dos alarmes mostra quando ela falta.
- **Calculadora de bolus:** uma baixa nos últimos 60 minutos impede a sugestão de insulina até uma medição melhor (eram
  15 minutos). Se o AndroidAPS esteve ativo nas últimas 12 horas, ela não sugere dose. Insulina anotada com o relógio do
  celular adiantado continua na conta.
- **Calibração:** o ajuste fino do Sibionics e a calibração por ponta de dedo não se somam mais. Cada ponta de dedo
  vale só com o ajuste fino que estava ligado quando ela foi feita: se você mudar o ajuste, calibre de novo.
- Sensores: Sibionics, SmartGuide e MedLevensohn seguem tentando reconectar, sem desistir. O SmartGuide busca as horas que
  perdeu. Tirar a permissão de Bluetooth não fecha mais o app, e a leitura volta sozinha quando você devolve a permissão
  (G6, G7, SmartGuide e MedLevensohn) ou religa o Bluetooth (Libre 3, G7 e leitores acoplados).
- Trocar ou ativar um sensor: sair da tela no meio não deixa mais o app parado, sem leitura.
- Ajuste fino do Sibionics: só aceita uma correção pequena (fator de 0,7 a 1,4), com leitura de menos de 10 minutos, sensor
  com mais de 2 horas de uso e glicemia estável. Antes de gravar, mostra como 55, 70 e 180 vão aparecer. O valor do medidor
  é lido na unidade que você escolheu. **Se você já usa um ajuste, confira em Ajustes avançados do sensor.**
- Ajuste fino do Sibionics: restaurar o valor de fábrica passa a valer também na cópia da sua conta, e reinstalar o app com o
  mesmo sensor traz o ajuste de volta e avisa você (sem teste de verdade).
- SmartGuide: a ponta de dedo da calibração é lida na unidade que você escolheu, com vírgula ou ponto, e aparece em mg/dL e
  mmol/L para você conferir antes de enviar. Antes "6,5" virava 65 mg/dL. Se o sensor não confirmar, o app diz isso em vez
  de "aceita", e sair da tela não perde mais o resultado (sem teste de verdade).
- SmartGuide: o **LO** que chega depois de um tempo sem sinal, ou com o app reiniciado, passa a valer e toca a baixa urgente.
  Se ele se repetir por 15 minutos sem nenhuma leitura recente para conferir, também vale, e o aviso do sensor pede a
  ponta de dedo (sem teste de verdade).
- **Libre 2 Plus e Libre 3** pedem a permissão de Bluetooth antes de ativar o sensor. Sem ela o sensor era ativado e nenhuma
  leitura chegava, e com o Libre 2 o app fechava. Se você recusar, a tela diz o que falta e tem um botão para permitir, e a
  aba Sensor também (sem teste de verdade).
- Configurar sensor: com o Bluetooth desligado ou sem a permissão, o Dexcom G7 diz isso em vez de mandar parear de novo. No
  Android 9 a 11, o app pede para ligar a localização do celular, que a busca do sensor precisa.
- Sibionics China: código de calibração errado é recusado com aviso e não mostra glicemia. Um código longo demais fechava o app.
- Dexcom G7: uma chave recusada não é mais repetida para sempre, e o app não volta ao sensor anterior nem
  mostra o novo como vencido.
- **Libre 2 Plus brasileiro** (sem teste com sensor real):
  - encostar outro sensor que não ativa não atrapalha mais o que está em uso;
  - ao reiniciar, o app usa a hora certa da última leitura por NFC. Vale a partir da próxima vez que você encostar o
    celular no sensor;
  - a calibração que ficava na tela do sensor não mudava a glicemia e saiu. Esse sensor não aceita calibração por ponta
    de dedo.
- Depois de um buraco nas leituras a seta não aparece, e um sensor novo não herda a idade do anterior (Libre 3, G7, Libre 2
  europeu e leitores acoplados). No MedLevensohn e no SmartGuide a seta e a variação falsas também saíram.
- Leitura pela notificação de outro app: tempo, limite, faixa e previsão ("expira em 72 horas") não viram mais glicemia, e a
  medida ao lado deles continua sendo lida.
- Celulares com página de memória de 16 KB: o Libre passa a carregar, e o Sibionics também a partir do Android 16, pelo modo
  de compatibilidade do sistema (sem teste de verdade).
- **Privacidade:** o exercício lido do Health Connect fica no celular, como diz a política. O que já tinha ido para a nuvem
  continua lá até você apagar.
- Troca de conta: o Pushover, a lista de seguidores avisados e o histórico de sensores da pessoa anterior não passam para a
  seguinte. Alarmes e limites são do celular e ficam como estão.
- Backup: restaurar não muda mais o endereço do servidor, e guardar menos dias espera os 7 dias em que dá para desistir.
- Nuvem e Nightscout próprio: as leituras recuperadas do sensor também são enviadas, nenhuma é pulada, e o histórico local
  sobe quando a nuvem é liberada. Um servidor ocupado não encerra mais a sua sessão.
- Entrada por passkey: se ela falhar no fim, o celular não fica com o acesso de uma conta e o e-mail de outra.
- Diário: a correção feita durante o envio não se perde, o registro apagado não volta e um registro recusado não trava os
  outros.
- Início: o cartão de 24 h mostra só as últimas 24 horas.
- Relatórios: 70 e 180 contam como dentro do alvo em todos eles, como no AGP. O seu tempo no alvo pode subir um pouco.
- Pulseiras: o alerta passa na frente do visor que está sendo enviado (sem teste de verdade).
- Servidor local em "só neste celular": relógios e apps que usam `127.0.0.1` passam a conectar (sem teste de verdade).
- Espelho: o alarme de "link caído" funciona também depois de reiniciar o celular, e o link não cai mais por mensagens fora
  de ordem nem a cada leitura nova.
- IFTTT: o teste avisa quando a chave está errada ou não há internet.
- **Diário, registro de insulina:** nenhuma insulina vem marcada; você escolhe antes de salvar. Antes a basal podia ir no lugar
  da rápida, e a dose não entrava na insulina ativa da calculadora. O toque no lembrete abre com a insulina dele. **Confira os
  registros recentes de insulina.**
- **Diário e histórico não se apagam mais sozinhos.** Uma resposta vazia da nuvem apagava os registros do diário deste celular.
  Agora um registro só sai quando o servidor confirma que foi apagado em outro aparelho. Leitura antiga só sai do celular
  depois que o GluSync confirma que tem ela; sem a nuvem liberada, nada é apagado. Se a hora do celular saltar dias, a limpeza
  espera.
- Diário: a correção feita em outro celular num registro antigo chega em até um dia.
- **Mi Band 5 e 6, visor desenhado:** ele era uma foto, e a glicemia ficava parada na pulseira. Agora vai de novo a cada leitura
  nova, no intervalo da **Atualização automática**; com ela desligada, o app recusa visor com glicemia e explica. Sem leitura
  nova, aparece "--", também no visor padrão. Reenvie o visor que já está na pulseira. (Sem teste real.)
- Visor desenhado: a glicemia, a variação e a meta aparecem na sua unidade, e LO e HI aparecem como LO e HI.
- Mi Band 5: o visor do editor e o da loja usam o protocolo dela, e não o da Mi Band 6 (sem teste real).
- Mi Band: "Atualizar a cada nova medição" não reenvia mais o visor quando não há leitura nova.
- **"Sem sinal":** 40 minutos com o mesmo valor no Sibionics não disparam mais o aviso. A leitura velha perde a cor e a seta
  também no Android Auto, nas telas de quem acompanha, na cabeceira, no Garmin e no Zepp. O prazo pode ser mudado com qualquer
  sensor, em Ajustes.
- **Hora do celular:** acertar o relógio com um sensor em uso não estraga mais o histórico, e uma leitura com data no futuro não
  aparece como atual.
- **Modo nuvem:** a leitura mostra a hora em que foi medida, e uma mais velha não toma o lugar da mais nova.
- **Queda rápida:** é medida nas próprias leituras e passa a tocar também com Sibionics, Libre 3, SmartGuide, MedLevensohn e
  Libre 2. Um buraco nas leituras não conta como queda.
- **Conexão com o sensor:** uma conexão aberta que parou de mandar leituras é refeita sozinha, também com o celular dormindo.
  "Conectado" só aparece com a glicemia ligada. Sensor que recusa a conversa ou que já acabou gera um aviso que diz o que fazer
  (sem teste de verdade).
- Sibionics: quando o próprio sensor avisa que a medida não é confiável, ela fica só no gráfico, sem alarme, dose nem envio, e
  depois de um tempo o app avisa. Medida com o sensor muito frio ou muito quente continua valendo para os alarmes, mas não para
  a dose.
- Sibionics: a troca de sensor é gravada de uma vez só, e o sensor novo não herda nada do anterior. Tocar num sensor que não
  combina com o código da caixa é recusado, e refazer a configuração do que já está conectado funciona.
- Sibionics GS3 e Sibionics Brasil (sem teste com sensor real): uma resposta que não chega não prende mais as leituras, e um GS3
  de versão desconhecida é avisado em vez de ficar tentando.
- **Dexcom G7:** com sensores antigos pareados, o app tenta um de cada vez até o certo aceitar o código. O de 15 dias não é mais
  dado como vencido aos 10. Problema temporário não aparece mais como falha do sensor (sem teste de verdade).
- Dexcom G6 e G7: o histórico que faltou é pedido de novo na conexão seguinte, o aquecimento não dispara "Sem sinal", e a bateria
  fraca do transmissor é avisada (sem teste de verdade).
- Libre 3: leitura que o sensor marca com erro não vale, a mesma leitura não entra duas vezes, e LO e HI valem também no
  histórico (sem teste de verdade).
- Libre 2 europeu: ativar um sensor novo pede confirmação, e ler o sensor de outra pessoa mostra a glicemia só naquela tela (sem
  teste de verdade).
- **Libre 2 Plus brasileiro** (sem teste com sensor real): a seta vem da taxa que o sensor informa, e não da diferença entre duas
  leituras; a conexão que cai volta sem esperar um minuto; cada sensor começa com o próprio início; encostar o celular preenche
  até 8 horas que faltaram; girar o celular não corta a leitura; e o histórico não se repete.
- SmartGuide e MedLevensohn: a primeira hora do MedLevensohn não vira a glicemia atual, dado que chega corrompido é recusado, e
  quando há mais de um sensor por perto a pessoa escolhe qual é o dela (sem teste de verdade).
- MiaoMiao, Bubble e Atom voltam para "Em breve": nunca foram testados com um leitor de verdade.
- **Alertas e lembretes:** o que o silêncio noturno calou é conferido no fim dele. O histórico diz o que tocou, o que foi calado e
  o que o Android bloqueou. Lembrete vencido com o celular desligado é entregue com atraso, por até duas horas.
- **Tempo no alvo e médias:** a mesma conta em todas as telas, com a faixa do seu perfil. Os números dos relatórios podem mudar
  um pouco.
- **Servidor local e espelho:** porta ocupada é tentada de novo, os relógios leem com a senha ligada, e só a rede de casa é
  aceita.
- Quem acompanha outra pessoa: a tela para de consultar quando está fechada, o que gasta menos bateria e internet.
- Log de suporte: leva os dados do erro, e não só a mensagem. Os registros antigos são apagados também no modo seguidor.
- **Envio à nuvem:** cada leitura vai com o nome do sensor que a mediu, e não mais "GluView-Sibionics" para todos. Uma leitura
  recusada não segura as outras, buracos longos sobem em partes, e o histórico continua de onde parou quando a nuvem é liberada
  de novo. Mudar um limite e sair logo da tela não deixa mais a nuvem com o valor antigo.
- **Ajustes:** se o arquivo de ajustes estragar, o app usa a última cópia e avisa para você conferir. Antes voltava calado aos
  limites de fábrica e sem sensor.
- **Backup:** um arquivo com limite, horário ou intervalo que não serve é recusado inteiro, dizendo onde está o erro. Antes um
  "Baixo" em 0 era aceito e o alarme não tocava. O diário entra completo ou não entra.
- **Calculadora de bolus:** diz por que uma glicemia ficou fora da conta (velha, com data no futuro, LO ou HI, sensor aquecendo,
  em teste ou à espera de calibração). SmartGuide em Modo Tendência e Dexcom com a marca "somente exibição" não entram mais na
  dose nem vão para o AndroidAPS; os alarmes continuam. Uma baixa vista pelo sensor anterior ainda vale depois da troca.
- **Calculadora:** a confirmação pergunta quanto você aplicou, e é esse número que vai para o diário. Refeição e insulina são
  gravadas juntas. Carboidrato, insulina e ponta de dedo fora do possível são recusados com aviso, dose acima do seu máximo pede
  confirmação, e o toque duplo não grava duas vezes. O perfil novo abre em branco.
- **Broadcast do xDrip+:** qualquer app do celular pode mandar essa glicemia, então ela só vale para dose depois que você escolhe
  o app de origem em Sensor. **Quem usa essa fonte precisa escolher uma vez.** Gráfico e alarmes não mudam.
- **AndroidAPS:** refeição e insulina registradas em seguida, ou pelo relógio com o app fechado, são as duas perguntadas, com
  aviso e marca no diário. O carboidrato quebrado não volta mais em dobro, e a tela avisa quando a glicemia ficou retida.
- **Relógio Wear OS:** o registro do diário só aparece como gravado quando o celular confirma; o que ficou para trás é mandado de
  novo, e o recusado avisa. Ponta de dedo e avisos seguem a sua unidade. Uma chave recusada pela nuvem é trocada, e o alerta some
  da tela quando a glicemia normaliza.
- **Pulseiras:** um alerta que não chega continua sendo tentado enquanto valer (até 30 minutos) e leva a hora. A tela mostra a
  última falha de entrega. Na Xiaomi, o intervalo da noite vale e a queda rápida aparece com duas setas.
- **Garmin, Zepp OS e Wear OS:** "Pareado" e "entregue" só aparecem quando o relógio dá sinal de vida. Dois alertas seguidos
  chegam os dois. Atualize também o app do relógio, ou o alerta aparece como não confirmado.
- **Trocar de conta no mesmo celular:** os envios da pessoa anterior (Dexcom Share, Nightscout próprio, IFTTT, outros apps,
  AndroidAPS, Health Connect e espelhamento), o perfil e a calculadora são desligados antes de a conta nova valer. O app pergunta
  o que manter e apaga a senha ou chave do resto. Quem entra lê e aceita os termos. O relógio perde o acesso ao sair, e a
  pulseira deixa de mostrar o último número.
- **Senhas e chaves:** a chave das pulseiras, do IFTTT e do Pushover passam a ser guardadas cifradas. Uma falha passageira do
  Android não apaga mais a sua sessão: o app espera e tenta de novo, e o sensor continua lendo e avisando.
- **Health Connect:** uma falha em um tipo de dado não para os outros, e a leitura que chega atrasada do sensor também é enviada.
  LO, HI, leitura parada ou que o sensor avisou não ser confiável não vão. O GS1 Eco também não vai, porque está em teste.

**Segurança**
- Servidor local: páginas abertas no celular não conseguem mais ler a sua glicemia, e uma conexão cortada não fecha o app. Sem
  senha, outros apps do celular ainda conseguem: defina uma se você não quer isso.
- Um link numa página não faz mais o celular falar a glicemia. O assistente e o atalho do ícone continuam funcionando.
- As cópias de relatórios, backups e logs exportados saem do cache do app depois de 24 horas e quando você sai da conta.
- Bibliotecas com falhas publicadas foram atualizadas.

## 1.8.11 (23/12/2026)

**Novo**
- O aviso "Baixa urgente sem alerta" da tela inicial tem o botão **Estou ciente**, para quem desligou esses
  alertas de propósito. O aviso sai da tela inicial, continua em Configurar alertas › Saúde dos alarmes e volta
  se você religar o alerta e desligar de novo. Os avisos de notificações desligadas e de alarme bloqueado não
  podem ser dispensados.

## 1.8.10 (22/12/2026)

**Novo**
- Saúde dos alarmes, em Configurar alertas: mostra o que no celular pode impedir um alerta de tocar e tem um
  alarme de teste.
- O alerta "Sem sinal" diz o motivo quando o app sabe, como Bluetooth desligado ou celular sem internet.
- O relógio Wear OS pode avisar sozinho quando a leitura para e, com o celular longe, em baixa e alta (beta,
  vem desligado; sem teste de verdade).
- O modo cabeceira pode voltar sozinho depois de o celular reiniciar (vem desligado) e ler direto do Nightscout,
  do Juggluco ou do xDrip+ (sem teste de verdade).
- Aviso 24 horas e 2 horas antes do fim do sensor, e no fim do prazo.
- Dá para conferir se o APK publicado saiu do código público.

**Corrigido**
- PDF do Perfil AGP: os textos não saem mais uns sobre os outros.
- Calendário, gráfico, tempo no alvo, padrão, perfil AGP e relatório médico não mostram mais um erro falso
  quando você troca de período ou muda um ajuste durante o carregamento.
- Com o sensor em aquecimento, a calculadora de bolus não usa mais a glicemia para corrigir a dose e mostra o
  aviso. Glicemia baixa continua sem nenhuma sugestão de insulina.
- Smart 2.0 Medlevensohn: a primeira hora passa a contar como aquecimento na tela inicial, no alerta
  "Sem sinal" e na calculadora de bolus.
- Sensor que para de mandar dados na primeira hora não fica mais "em aquecimento" para sempre: o alerta
  "Sem sinal" volta a tocar.

## 1.8.9 (20/12/2026)

**Novo**
- O histórico de sensores passa para a aba Sensor e vale para qualquer sensor.
- Modo de leitura e Transmissor reaproveitado (GS2) vão para os ajustes avançados do sensor.

**Corrigido**
- No modo "Todas, com as confirmadas marcadas no gráfico", a glicemia grande e a hora seguem o último
  ponto cheio do gráfico, não mais a leitura provisória.

## 1.8.8 (20/12/2026)

**Corrigido**
- No modo "Precisas a cada 5min", a hora embaixo da glicemia é a da última medição do gráfico. Antes podia
  parecer mais recente do que era.

## 1.8.7 (12/12/2026)

**Novo**
- Leitura do Libre 2 e do Libre 2 Plus europeus, com calibração opcional por ponta de dedo (sem teste real).

## 1.8.6 (12/12/2026)

**Corrigido**
- Quando o sensor para de mandar leitura, a glicemia grande aparece riscada e em cinza, com o aviso "Sensor
  sem sinal". Antes o último valor podia ser tomado pelo atual.

## 1.8.5 (07/12/2026)

**Corrigido**
- A atualização volta a instalar por cima da versão anterior, o que falhava na 1.8.4.

## 1.8.4 (07/12/2026)

**Novo**
- Relatório Glicemias por horário: de 1 a 12 meses em PDF, uma folha por mês.
- Perfil AGP com as datas que você escolher.

**Atenção**
- Esta versão não instalava por cima da anterior. Use a 1.8.5 ou mais nova.

## 1.8.2 (06/12/2026)

**Novo**
- Aba AAPS no lugar da aba Bomba: estado enviado pelo AndroidAPS, atalhos, trocas de cânula, insulina e
  bateria, e guias de uso.
- Os visores de relógio mostram os dados do AAPS recebidos nos últimos 15 minutos.

## 1.8.1 (06/12/2026)

**Novo**
- Espanhol em todo o app e nos relógios. Aparelho em outro idioma abre o app em inglês.

**Corrigido**
- O alerta Sem sinal toca em todos os modos, não só na nuvem.
- O re-alarme repete enquanto a glicemia não sai da zona, e a hipo prevista dá menos aviso falso.
- O modo nuvem não grava mais a mesma leitura várias vezes com hora errada.
- O app não fecha mais ao abrir depois de trocar de celular.
- Textos cortados com a fonte grande, e dezenas de correções em português e inglês.

## 1.8.0 (04/12/2026)

**Novo**
- Nightscout próprio: glicemia e diário direto para o seu servidor, também sem conta.
- Leitura pela notificação do app oficial do sensor, ou pelo envio do Juggluco e do xDrip+.
- Modo cabeceira, com alarme contínuo.
- Estatísticas LBGI, HBGI e MAGE, e a semana com os 7 dias sobrepostos.
- Carboidrato e insulina rápida do diário vão para o AndroidAPS como registro, depois da sua confirmação.

**Corrigido**
- Medlevensohn: glicemia alta não é mais recusada, e a conexão se refaz sozinha.
- "Registrar refeição" não prende mais na tela Nova refeição.

**Atenção**
- A doação pelo app foi desligada.

## 1.7.0 (03/12/2026)

**Novo**
- Integração com o AndroidAPS no mesmo celular, sem internet: envia as leituras e mostra IOB, COB, basal,
  bomba e previsões.

**Corrigido**
- Mudar uma refeição ou insulina que já foi para a nuvem não deixa mais o registro duplicado.

**Atenção**
- O GluView nunca manda dose. Com a integração ligada, a calculadora de bolus fica travada.

## 1.6.2 (29/11/2026)

**Novo**
- Modo demonstração: 45 dias de glicemia fictícia, sem conta e sem sensor.

## 1.6.1 (28/11/2026)

**Novo**
- Accu-Chek SmartGuide validado com sensor real: passa a aparecer como "Funciona".

## 1.6.0 (28/11/2026)

**Novo**
- Perfil com tipo de diabetes, faixa-alvo e horários habituais.
- Calendário com a média de cada dia, momentos do dia e resumo comparado com o período anterior.

## 1.5.1 (22/11/2026)

**Novo**
- Busca nos ajustes, que abre a tela e destaca o item encontrado.
- O cartão do sensor mostra o serial, e os gráficos lembram o período escolhido.

## 1.5.0 (22/11/2026)

**Novo**
- Vibração configurável por aparelho e alertas no relógio Wear OS.
- Visor em mais modelos Mi Band e Amazfit, e na Mi Band 8, 9 e 9 Active (sem teste real).
- Libre 3 e 3 Plus, Libre 2 europeu e leitores MiaoMiao, Bubble e Atom (sem teste real).
- Envio para o Dexcom Share e espelhamento entre celulares pela internet, sem servidor.

## 1.4.2 (21/11/2026)

**Novo**
- Accu-Chek SmartGuide: calibração com ponta de dedo direto no app.

**Corrigido**
- Accu-Chek SmartGuide: fim do defeito falso durante o aquecimento.
- O app não fecha mais sozinho ao ligar o celular com um widget na tela.

## 1.4.1 (15/11/2026)

**Novo**
- Dá para ocultar o resumo das 24 h e o diário na tela inicial.

**Corrigido**
- O gráfico não muda mais de tamanho ao arrastar.

## 1.4.0 (15/11/2026)

**Novo**
- Todos os sensores liberados para qualquer conta, cada um com a situação do teste.
- Dexcom G6 e G7 (sem teste real).
- Perfil AGP em PDF.
- Alertas que ignoram o Não Perturbe e notificação ao vivo no Android 16.
- Envio das leituras para outros apps do celular.

## 1.3.0 (15/11/2026)

**Novo**
- Health Connect e a tela Padrões, que cruza a glicemia com exercício, sono e ciclo.
- Registro no diário pelo relógio Wear OS.
- Tela inicial com gráfico maior, que se arrasta para voltar no tempo.

**Corrigido**
- Widgets que não carregavam em alguns celulares.

**Atenção**
- Termos de uso atualizados (versão 4).

## 1.2.0 (11/11/2026)

**Novo**
- Diário completo, com busca de alimentos, e lembretes de medir, aplicar insulina e tomar remédio.

## 1.1.2 (11/11/2026)

**Novo**
- Relógio Wear OS: busca a glicemia na nuvem por até 30 dias longe do celular.

## 1.1.1 (08/11/2026)

**Novo**
- A escolha do sensor fica em um só lugar, na aba Sensor.

## 1.1.0 (08/11/2026)

**Novo**
- App para relógios Wear OS, em beta (testado só em emulador).
- Estatísticas calculadas no celular quando a nuvem não está liberada.

**Corrigido**
- Accu-Chek SmartGuide, prévia de visores e compartilhamento de arquivos.

## 1.0.12 (07/11/2026)

**Novo**
- Leitura do Accu-Chek SmartGuide para quem foi aprovado no teste.

## 1.0.11 (01/11/2026)

**Atenção**
- Primeira versão assinada com a chave nova. Instala por cima, sem perder dados.

## 1.0.10 (01/11/2026)

**Atenção**
- O app passa a exigir Android 9 ou mais novo.
- Prepara a troca da chave de assinatura.

## 1.0.9 (01/11/2026)

**Atenção**
- Termos de uso e política de privacidade atualizados (versão 3), com novo aceite.

## 1.0.8 (31/10/2026)

**Novo**
- Sensores organizados por modelo e região, com a região do Libre detectada na ativação.
- Quem só segue outra pessoa não precisa mais pedir a nuvem.

## 1.0.7 (31/10/2026)

**Novo**
- Código aberto, sob a licença GPLv3.

**Atenção**
- A conta gratuita passa a ser obrigatória. Quem já usava sem conta pode adiar.
- A nuvem e o acompanhamento passam a depender de liberação.
