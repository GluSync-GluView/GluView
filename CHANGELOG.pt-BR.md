🌐 [English](CHANGELOG.md) · **Português**

# Histórico de versões

O que mudou em cada versão do GluView, da mais nova para a mais antiga. O texto completo de cada uma, em
português, inglês e espanhol, está em [`release-notes/`](release-notes) e nas
[Releases](https://github.com/GluSync-GluView/GluView/releases).

"Sem teste real" quer dizer que o recurso foi testado só em simulador, nunca com o aparelho de verdade.

## Próxima versão

**Novo**
- Dois ajustes em Configurar alertas, ligados de fábrica e que podem ser desligados: **Avisar quando a soneca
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
