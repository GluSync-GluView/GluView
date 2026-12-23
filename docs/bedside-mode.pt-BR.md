🌐 [English](bedside-mode.md) · **Português**

# Modo cabeceira

Deixe um celular no carregador ao lado da cama (pode ser um celular antigo, parado na gaveta). A
glicemia aparece em letras grandes, dá para ler de longe, e um alarme acorda quando precisa. Serve
tanto para quem usa o sensor quanto para quem acompanha alguém (pai, mãe, cuidador).

O modo cabeceira **não substitui** os alertas do aplicativo oficial do sensor nem os alertas normais
do GluView, que continuam ligados. Leia o [aviso médico e de boa-fé](medical-notice.pt-BR.md).

## Como abrir

- **Ajustes › App › Modo cabeceira › Abrir o modo cabeceira**.
- Na Home de quem acompanha alguém, há também o ícone de **lua** no topo.
- Atalho: toque e segure o ícone do GluView na tela inicial e escolha **Cabeceira**.
- **Abrir sozinho** (vem desligado): dentro do horário da noite, ligar o carregador já abre o modo
  cabeceira. O Android pede que o GluView possa "sobrepor a outros apps". A tela de ajustes mostra
  o botão **Permitir** enquanto isso faltar.
- **Voltar sozinha depois de reiniciar** (vem desligado): se o celular reiniciar ou o app atualizar
  com a cabeceira aberta, ela volta. Só volta se você não tiver saído dela, com o celular no
  carregador e com a permissão de "sobrepor a outros apps". Quando não consegue voltar, o GluView
  mostra a notificação **A cabeceira parou**, com um toque para abrir de novo.

Para sair, toque na tela e escolha **Sair do modo cabeceira**.

## O que aparece

- A hora.
- A leitura grande com a seta, há quanto tempo chegou e quanto mudou.
- Um gráfico das últimas 3 horas com as linhas dos limites baixo e alto.
- De onde vem a leitura (sensor deste celular, internet pelo GluSync ou Wi-Fi de casa) e se a
  conexão caiu.
- A bateria deste celular e se ele está no carregador.

Sem leitura nova, o número vira "--" e a tela diz qual foi a última leitura e há quantos minutos.

Um toque na tela mostra os botões por alguns segundos: **Silenciar 15 min**, **Silenciar 30 min**
(ou **Reativar alarmes**, se já estiverem silenciados) e **Sair**.

## À noite

- O horário da noite vem do perfil (hora de dormir e de acordar) ou de um horário próprio, em
  Ajustes › Modo cabeceira › Noite.
- À noite a tela fica no brilho mínimo. Quando um alarme toca, ela acende inteira.
- **Tons de vermelho à noite** (opcional): tudo em vermelho escuro, com menos luz no quarto. Como a
  cor deixa de mostrar a faixa, a faixa aparece escrita embaixo do número ("Baixa", "Alta"…).
- A tela fica sempre ligada. Para não marcar a tela, o conteúdo anda alguns pixels a cada 5 minutos.

## O alarme

O alarme da cabeceira toca no **volume escolhido nos ajustes do modo** (não no volume de toque do
celular), vibra e repete até alguém tocar na tela.

- **Tocar fora dos botões** cala aquele alarme por 5 minutos. Se aparecer outro mais grave, ele toca
  mesmo assim.
- **Silenciar 15 min / 30 min** cala também os alertas normais do GluView pelo mesmo tempo: é o mesmo
  silêncio da tela de Alertas.
- Enquanto um alarme está calado, o motivo continua escrito na tela.

O que faz tocar (cada item pode ser desligado):

| Alarme | Quando |
|---|---|
| Glicemia fora da faixa | Só nas faixas que têm algum alerta ligado em **Alertas**, e só com leitura recente |
| Sem leitura nova | Depois do tempo escolhido (10 a 60 min, padrão 20) |
| Sem conexão com o paciente | Internet ou Wi-Fi de casa caiu por mais de 2 min. Não vale para o sensor lido por este celular |
| Carregador e bateria | Carregador desligado durante a noite, ou bateria deste celular em 15% ou menos fora do carregador |

Se houver mais de um ao mesmo tempo, toca o mais importante: hipoglicemia primeiro, depois queda
rápida, falta de conexão, falta de leitura, hiperglicemia e, por último, bateria e carregador.

## De onde vem a leitura

No modo **Automático**, a cabeceira usa a leitura deste celular (o sensor dele, o GluSync ou quem
ele acompanha). Se este celular também espelha alguém pelo **Wi-Fi de casa** (sem servidor), dá
para escolher essa pessoa em Ajustes › Modo cabeceira › De onde vem a leitura. No Automático, o
Wi-Fi de casa só entra quando o celular não tem leitura própria.

### Direto do Nightscout, Juggluco ou xDrip+

Num celular reserva, a cabeceira também pode ler a glicemia sem passar pelo GluSync. Em Ajustes ›
Modo cabeceira, toque em **Ler direto do Nightscout, Juggluco ou xDrip+**:

- **Nightscout:** o endereço que você abre no navegador, com `https://`, e o token ou a senha, se
  houver.
- **Juggluco ou xDrip+:** o IP do celular que lê o sensor, no mesmo Wi-Fi (ex.: `192.168.0.20`).
  Ligue antes o servidor web nesse app. A porta padrão é a 17580.

Use **Testar conexão** antes de salvar: ele diz se conectou, se a senha foi recusada ou se não há leitura.

- **É só para ver.** Essas leituras ficam na cabeceira: não entram no histórico nem nos relatórios, e
  não vão para o GluSync.
- **Os limites de alarme são os do celular reserva.** Confira se são os que você quer.
- Fora da rede de casa só vale `https://`. Dentro dela, a leitura do Juggluco e do xDrip+ vai sem
  criptografia: use só num Wi-Fi em que você confia.
- Se a conexão cair por mais de 2 minutos, toca o alarme **Sem conexão**.
- Dê ao outro celular um **IP fixo** no roteador, senão o endereço pode mudar.

> **Sem teste com Juggluco, xDrip+ e Nightscout de verdade.** Até agora foi testado só com servidores
> simulados. Compare com o app de origem antes de confiar.
> O LibreLinkUp não está na lista: o GluView não entra na conta da Abbott.

## Celular velho

- Deixe sempre no carregador.
- Libere o GluView da **economia de bateria**: sem isso, o Android pode parar o app de madrugada.
  A tela de ajustes mostra o botão **Liberar** enquanto isso faltar.
- Para ninguém sair da tela sem querer, use o **Fixar app** do Android (Configurações › Segurança).
- Se a tela avisar que o GluView parou de receber dados, abra o app uma vez.
- Para a cabeceira voltar depois de uma queda de luz, ligue **Voltar sozinha depois de reiniciar** e
  deixe o celular reserva **sem senha** na tela de bloqueio. Com senha ou PIN, o Android só libera o
  GluView depois do primeiro desbloqueio.
- Se a bateria acabar de vez, a maioria dos celulares não liga sozinha quando a luz volta.
