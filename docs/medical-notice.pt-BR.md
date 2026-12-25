🌐 [English](medical-notice.md) · **Português**

# Aviso médico e de boa-fé

## Não é um dispositivo médico

O GluView é uma ferramenta pessoal de **visualização e acompanhamento** de dados de glicemia. Ele:

- **Não é um dispositivo médico** e não possui certificação ou registro em nenhum órgão regulador
  (ANVISA, FDA ou equivalente).
- **Não substitui o aplicativo oficial do fabricante do seu sensor**, o leitor oficial, um medidor
  de glicemia de ponta de dedo, nem orientação médica profissional. Use o app e os equipamentos
  oficiais como sua referência principal; o GluView é um complemento.
- Depende de hardware externo (sensor de glicemia, smartwatch) — não funciona sozinho.
- Mostra estimativas geradas a partir do sinal do sensor, sujeitas a atraso, lacunas e imprecisão.
  Os valores podem divergir do app oficial e do seu medidor.
- Tem uma **calculadora de bolus opcional**, desligada por padrão, que sugere dose de insulina. Leia
  [a seção dela](#calculadora-de-bolus) antes de ligar.

**Nunca tome decisões de tratamento (insulina, alimentação, medicamentos) só pelo GluView.**
Confirme com medição de ponta de dedo ou com o app oficial e siga a orientação do seu médico. Em
caso de emergência, procure atendimento médico imediatamente — o app não garante alertas em tempo
real.

## Calculadora de bolus

O GluView tem uma calculadora que **sugere** uma dose de insulina rápida. Ela só funciona depois que
você aceita o aviso e preenche o perfil de terapia, em Ajustes › Calculadora de bolus.

- **Combine o perfil com o seu médico.** Sensibilidade, relação carbo, alvo, duração da insulina e
  bolus máximo mudam a dose. Com um valor errado, a sugestão também sai errada.
- **Confirme antes de aplicar.** Meça na ponta de dedo ou confira no app oficial. Quem decide e
  aplica a dose é você.
- **Ela só faz a conta.** Não aplica insulina nem manda dose para caneta ou bomba. "Registrar no
  diário" apenas anota.
- **Ela não sabe tudo.** Carboidrato contado errado, insulina que faltou no diário e leitura errada do
  sensor mudam o resultado. Exercício, doença e álcool não entram na conta.
- **As proteções têm limite.** Se a última medição dos últimos 60 minutos, do sensor ou da ponta de dedo,
  foi de 70 mg/dL ou menos, ela não sugere insulina até você medir de novo. Mas, sem uma leitura dos
  últimos 15 minutos e sem baixa conhecida, a conta segue só com o carboidrato e a insulina ativa, sem
  saber se você está com hipoglicemia. A sugestão nunca passa do bolus máximo do perfil, o que não
  quer dizer que seja segura para você.
- **A previsão das próximas 3 horas e o carboidrato indicado também são estimativas.**

**Não use a calculadora** se você suspeita de hipoglicemia, se o sensor está em aquecimento, se a
leitura não combina com o que você sente ou se você usa bomba de insulina: o GluView pode não saber o
que a bomba já aplicou. Com a integração com o AndroidAPS ligada, ou com o AndroidAPS ativo nas
últimas 12 horas, ela não sugere dose; use a calculadora do AndroidAPS.

## Projeto independente, de boa-fé

- O GluView é **independente, sem fins lucrativos e de código aberto** (GPLv3). Não é afiliado,
  patrocinado, autorizado nem aprovado por Abbott, Sibionics, Dexcom, Roche, Xiaomi ou qualquer
  outro fabricante. As marcas citadas pertencem aos seus donos e aparecem só para indicar
  compatibilidade.
- A leitura direta de alguns sensores usa as **bibliotecas dos próprios fabricantes**, que não
  fazem parte do código-fonte do GluView, com o único objetivo de permitir que cada pessoa acesse
  os dados do **próprio** sensor (interoperabilidade). O GluView não altera o firmware do sensor.
- Siga as instruções de uso do fabricante, inclusive o prazo de uso do sensor, e use o suporte
  oficial do fabricante para defeitos do sensor.
- **Fabricantes ou titulares de direitos** que tenham qualquer objeção podem escrever para
  `glusync.gluview@gmail.com`. Toda manifestação será tratada de boa-fé e com prioridade.

Ao usar o GluView, você reconhece e aceita essas condições (ver também os Termos de Uso dentro do
app e a [política de privacidade](privacy.pt-BR.md)).
