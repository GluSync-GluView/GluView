🌐 [English](privacy.md) · **Português**

# Política de privacidade

Resumo: a conta é grátis, sem anúncios, e seus dados **não são vendidos, compartilhados nem usados
para marketing**. Sem pedir a nuvem, suas leituras ficam só no seu aparelho. Este texto é o mesmo
da seção 8 dos Termos de Uso dentro do app (versão 4).

## Responsável

O mantenedor do projeto GluView/GluSync (pessoa física). Contato para qualquer assunto de
privacidade: `glusync.gluview@gmail.com`.

## Que dados tratamos

- **Conta:** e-mail, nome de exibição e senha (guardada só como resumo criptográfico).
- **Saúde:** glicemia, tendência, informações do sensor e, se você usar, dados de bomba de insulina.
  Pela LGPD, são **dados sensíveis** (art. 11).
- **Técnicos:** identificador e estado do sensor e do aparelho e registros de diagnóstico.

## Onde ficam

- As leituras ficam **sempre no seu aparelho**.
- Elas só vão para a **nuvem** (servidor GluSync) se a nuvem estiver liberada para a sua conta
  (Ajustes › Conta › Nuvem e acompanhamento).
- Registros de diagnóstico só saem do aparelho quando você toca em **Enviar log para o suporte**.

## Diário, lembretes e Health Connect

Complemento desta política para os recursos do GluView 1.2 em diante:

- **Diário e lembretes** (refeições, insulina, ponta de dedo, cetona, remédios, exercício, notas e
  horários de lembrete) ficam **só no seu aparelho**. O diário só vai ao GluSync se a nuvem estiver
  liberada para a sua conta; os lembretes nunca saem do aparelho.
- **Health Connect** (desligado por padrão; cada tipo liga separado em Ajustes › Health Connect):
  - o GluView pode **gravar** no Health Connect as leituras do sensor, as pontas de dedo e as
    refeições (carboidrato e calorias) do diário, para outros apps de saúde do seu celular verem;
  - o GluView pode **ler** do Health Connect exercício, sono, ciclo menstrual, refeições e glicemia
    registrados por outros apps. Esses dados ficam **só no aparelho**, servem para o diário e a tela
    Padrões e **nunca são enviados ao GluSync** nem a terceiros;
  - se você ligar "Passos e calorias de hoje", o GluView lê do Health Connect, só com o app aberto,
    o total de passos e de calorias ativas do dia para mostrar no quadro da glicemia; esses números
    não são gravados no GluView nem enviados a lugar nenhum;
  - os Padrões são só observação do que já aconteceu; o GluView não recomenda dose nem tratamento;
  - você pode desligar cada tipo a qualquer momento, apagar no app o que foi lido (Ajustes ›
    Health Connect › Apagar o que foi lido) e revogar as permissões no próprio Health Connect.

## Nightscout próprio

Complemento para o GluView 1.8 em diante. **Desligado por padrão** (Ajustes › Integrações ›
Nightscout próprio):

- se você ligar, o GluView manda, direto do celular, as leituras do sensor deste aparelho e o diário
  dos últimos 30 dias para o **servidor Nightscout que você informar**. Esse servidor é seu (ou de
  quem você escolheu); o GluView e o GluSync não têm acesso a ele e não respondem pelo que ele faz
  com os dados;
- o segredo (API_SECRET) ou o token fica **só no aparelho**, guardado cifrado, e só é usado com o
  endereço que você informou; só endereços `https://` são aceitos;
- desligar para o envio na hora. O que já foi para o seu Nightscout fica lá; apague no próprio
  servidor se quiser.

## Para que usamos

Exibir suas leituras, gerar alertas e relatórios, sincronizar entre aparelhos e permitir o
acompanhamento por quem você autorizar. Dados de saúde são tratados com base no seu
**consentimento específico**, dado ao aceitar os termos no app — o aceite fica registrado (versão,
data e texto aceito). Você pode revogá-lo a qualquer momento.

## O que não fazemos

Não vendemos, não alugamos e não compartilhamos seus dados com terceiros para publicidade ou
marketing; não exibimos anúncios; não usamos seus dados para criar perfis comerciais.

## Com quem os dados podem ficar

- **Pessoas que você autoriza:** só quem tiver um vínculo de acompanhamento aceito por você, que
  pode ser revogado a qualquer momento.
- **Provedores de infraestrutura:** a nuvem usa serviços de hospedagem, banco de dados e envio de
  e-mail, que podem armazenar os dados fora do Brasil, sob as salvaguardas da LGPD para
  transferência internacional (art. 33).

## Por quanto tempo

- Na nuvem: leituras por até **400 dias**.
- No aparelho: pelo prazo que você escolher em Ajustes (padrão de **100 dias**).
- Registros de diagnóstico: **7 dias**.

## Segurança

A comunicação com o servidor é criptografada (HTTPS), as senhas são guardadas só como resumo
criptográfico e as credenciais de acesso ficam cifradas no aparelho. Você é responsável por manter
sua senha e seu aparelho seguros.

## Seus direitos

Você pode pedir **acesso, correção, cópia ou exclusão** dos seus dados e **revogar o
consentimento** escrevendo para `glusync.gluview@gmail.com`.

## Menores de idade

Menores de 18 anos só podem usar o GluView com o acompanhamento e o consentimento de um
responsável legal.
