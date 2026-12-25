🌐 [English](faq.md) · **Português** · [Español](faq.es.md)

# Perguntas frequentes

**Preciso de conta pra usar o app?**
Sim, mas ela é **grátis**, sem anúncios e sem exploração de dados. Com a conta, o app funciona
inteiro no aparelho; suas leituras só vão para a nuvem se você pedir e a nuvem for liberada. Veja
[Primeiros passos](getting-started.pt-BR.md).

**Por que a nuvem e o acompanhamento precisam de liberação?**
Porque têm custo de servidor e o projeto é gratuito e sem fins lucrativos. O pedido é feito em
**Ajustes › Conta › Nuvem e acompanhamento**. Quem só acompanha outra pessoa não precisa pedir.

**Preciso pedir liberação para usar um sensor?**
**Não.** Todos os sensores da lista estão liberados para qualquer conta. O rótulo de cada um
("Funciona", "Em teste", "Sem teste com sensor real") diz o quanto ele já foi validado. Só a nuvem
e o acompanhamento são por pedido.

**O GluView substitui o app oficial do sensor ou meu medidor de ponta de dedo?**
**Não.** O GluView é um complemento independente. Use o app e os equipamentos oficiais como
referência. Veja o [aviso médico](medical-notice.pt-BR.md).

**O GluView é do fabricante do meu sensor?**
Não. É um projeto independente, de código aberto e sem fins lucrativos, sem afiliação com nenhum
fabricante.

**Qual opção escolho na lista de sensores?**
O modelo e a **região onde o sensor foi vendido** (ex.: FreeStyle Libre 2 Plus SA para sensor
comprado no Brasil). Veja [Configurar o sensor](sensor.pt-BR.md). O FreeStyle Libre corrige a região
sozinho na ativação.

**O que é o Perfil AGP?**
É o relatório padrão internacional de monitorização contínua (Ambulatory Glucose Profile): percentis
da glicose por hora do dia, glicose média, GMI, variabilidade (CV), tempo com sensor ativo e tempo
em cada faixa (muito baixa < 54, baixa 54–69, alvo 70–180, alta 181–250, muito alta > 250 mg/dL).
Fica em **Ajustes › Diagnóstico e Suporte › Relatório médico › Perfil AGP**, para 7, 14 ou 30 dias ou para
as datas que você escolher, e exporta em PDF para levar ao médico.
O consenso pede pelo menos 14 dias e 70% de sensor ativo; com menos, o app mostra o AGP com um
aviso. É calculado no aparelho, sem nuvem, e **não é diagnóstico**.

**Dá para levar ao médico a glicemia dia a dia?**
Sim. Em **Ajustes › Diagnóstico e Suporte › Relatório médico › Glicemias por horário**, escolha de 1 a 12
meses. O PDF sai com uma folha por mês, os dias nas linhas e 8 horários nas colunas; cada valor é a
média de 1 hora antes até 1 hora depois. Funciona sem conta e sem internet.

**Dá para conhecer o app sem criar conta?**
Sim. Na tela de login, toque em **Conhecer com dados fictícios**: o app abre com 45 dias de glicemia
inventada, sem sensor e sem enviar nada, e apaga tudo quando você sai.

**Os alarmes tocam com o Não Perturbe ligado?**
Depende do que você escolher em **Configurar alertas**, faixa por faixa:
- **Ignora o Não perturbe**: o alerta toca mesmo assim, como um alarme. Com o **acesso ao Não
  perturbe** dado ao GluView, ele passa sempre (menos no Silêncio total). Sem esse acesso, ele só
  passa se o seu Não perturbe deixar alarmes passarem (o padrão do Android); o app avisa na tela e
  tem um botão para permitir o acesso.
- **Vibra no Não perturbe**: o alerta respeita o Não Perturbe, mas vibra em vez de ficar mudo.
- Nenhum dos dois: o alerta respeita o Não Perturbe e fica em silêncio.

A hipoglicemia urgente já vem marcada para ignorar o Não Perturbe; se você desmarcar, o app mostra
um aviso permanente. No modo **Silêncio total** o Android não deixa nenhum app tocar. O histórico
de alertas registra quando um alerta foi silenciado, só vibrou ou não conseguiu furar o Não Perturbe.

**Não quero nenhum alarme. Como desligo tudo?**
Em **Configurar alertas**, desligue os tipos de alerta de cada faixa (inclusive **Sem sinal**) e a opção **Antecipar
hipo**. **Avisar quando a soneca acabar** e **Manter o alarme de baixa sem sinal** não tocam por cima disso: só usam os
tipos que você deixou ligados.

**O que acontece quando a soneca acaba?**
Se a glicemia ainda estiver fora da faixa, o alerta toca. Para não ser avisado, desligue **Avisar quando a soneca
acabar** em **Configurar alertas**.

**A ligação ou o SMS automático não sai. Por quê?**
O Android só deixa o GluView ligar ou mandar SMS com a sua permissão. O app pede quando você liga o recurso em
**Configurar alertas**; se você negar, a **Saúde dos alarmes** mostra o que falta e tem o botão para permitir.

**Como sei se os alarmes vão tocar mesmo?**
Em **Configurar alertas › Saúde dos alarmes** o app lista o que, neste celular, pode impedir um alerta
de ser ouvido: notificações desligadas, canal silenciado, volume de alarme baixo, Não perturbe, economia
de bateria, serviço parado. Cada item tem um botão que abre o ajuste certo, e os graves aparecem também
na Home. Se você desligou de propósito os alertas da baixa urgente, toque em **Estou ciente** e o aviso
sai da Home; ele continua nessa lista e volta à Home se você religar o alerta e desligar de novo.
**Testar alarme em 10 segundos** toca um alarme de teste: apague a tela e espere. Lista vazia não é
garantia, por isso faça o teste e mantenha os alertas do app oficial do sensor ligados.

**Dá para ver a glicemia na barra de status (Android 16 / barra Now da Samsung)?**
Sim, no Android 16: ligue **Ajustes › Geral › Glicemia na barra de status**. A notificação fixa vira
uma "notificação ao vivo": a glicemia aparece num chip na barra de status e na tela de bloqueio (na
Samsung com One UI 8, na barra Now), com a posição nas faixas. Nesse modo a notificação fica sem o
gráfico. Sem leitura recente, o chip mostra `--`. Em Android mais antigo, ou se o Android não
permitir, a notificação continua a de sempre.

**O app funciona sem internet?**
A leitura do sensor e tudo que é local (gráficos, alertas, notificação, Mi Band) funciona sem
internet. Enviar e receber dados da nuvem precisa de conexão.

**Por que a leitura às vezes demora um pouco pra atualizar em dados móveis?**
Pra poupar dados móveis, o app manda só a leitura mais recente a cada alguns minutos nesse modo —
o histórico completo é sincronizado de uma vez ao conectar no Wi-Fi. Dá pra ajustar o intervalo em
**Ajustes › Sincronização**.

**O Android disse que o app é de um "desenvolvedor não verificado". É seguro?**
Se o arquivo veio das [Releases do GitHub](https://github.com/GluSync-GluView/GluView/releases/latest),
é o app oficial: o aviso aparece porque o registro do GluView na verificação de desenvolvedor do
Google ainda está em andamento. Veja [Instalação](installation.pt-BR.md#verificação-de-desenvolvedor-do-google).

**Como confiro se o APK saiu do código público?**
Compile a mesma versão e compare com o APK da Release: veja [Conferir o APK](verify-apk.pt-BR.md).

**A versão 1.0.11 trocou a chave de assinatura. Preciso fazer alguma coisa?**
Não. A atualização instala por cima, como sempre, e mantém dados, conta e pareamento. A chave nova
está em [Instalação](installation.pt-BR.md#chave-de-assinatura).

**Posso ser paciente e seguidor ao mesmo tempo?**
Sim — marque os dois perfis ao criar a conta.

**Meus dados ficam seguros?**
Veja a [política de privacidade](privacy.pt-BR.md). Outra pessoa só vê seus dados se você aceitar
um vínculo de acompanhamento com ela, e você pode revogá-lo quando quiser.

**Como reporto um problema?**
Abra uma issue no GitHub, sem colocar sua glicemia, e-mail ou número de série, ou use **Ajustes ›
Diagnóstico e Suporte › Ver e exportar logs**. Problemas de segurança: siga o
[`SECURITY.md`](../SECURITY.pt-BR.md), nunca uma issue pública.
