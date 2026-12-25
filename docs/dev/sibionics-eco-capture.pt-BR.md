🌐 [English](sibionics-eco-capture.md) · **Português**

# Gravar a conversa do Sibionics GS1 Eco

**Você não precisa disto para usar o GS1 Eco no GluView.** É só para quem quiser ajudar a conferir o suporte, que vem de
projetos abertos: a gravação mostra o que o app oficial faz com um sensor de verdade. Ela responde três perguntas:

1. Qual chave o app usa com o transmissor vendido no seu país.
2. Em que ordem ele manda os comandos.
3. Quais valores crus viram cada glicemia, para comparar com o cálculo do GluView.

Você só usa o app oficial, como todo dia. O GluView não participa e nada é enviado ao sensor.

> **O relatório de bugs do Android tem muito mais do que o Bluetooth**: aplicativos, contas e parte do que
> aconteceu no celular. Guarde no seu computador e nunca publique. Para pedir ajuda, mande só o `resumo.txt`.

## O que você precisa

- Um celular Android com o app oficial já lendo o GS1 Eco.
- Um computador com Python 3.10 ou mais novo e uma cópia deste repositório.

## 1. Ligar a gravação

1. Ative as **Opções do desenvolvedor**: em Ajustes, sobre o telefone, toque sete vezes no número da versão.
2. Nas Opções do desenvolvedor, procure **Bluetooth HCI** e ligue o registro. O nome exato muda de marca para
   marca. Se aparecer uma lista, escolha **Ativado**, não **Ativado (filtrado)**.
3. Desligue e ligue o Bluetooth. Sem isso a gravação não começa.

## 2. Usar o app oficial

1. Feche o app oficial por completo e abra de novo. A chave só aparece quando a conexão começa.
2. Espere a glicemia aparecer e deixe pelo menos 30 minutos.
3. Deixe o celular em outro cômodo por 10 minutos e volte. Isso grava uma reconexão com histórico.
4. Anote de 5 a 10 valores com o horário, ou exporte os dados do app oficial do mesmo período.

**Não encerre o sensor só para gravar.** Se a troca for acontecer de qualquer jeito, deixe a gravação ligada
durante ela: mostra como um sensor novo começa.

## 3. Tirar o arquivo do celular

Nas Opções do desenvolvedor, toque em **Gerar relatório de bugs** e espere a notificação. Compartilhe o `.zip`
com o seu computador, de preferência pelo cabo. Com o `adb`, o equivalente é:

```
adb bugreport C:\gravacoes\eco.zip
```

Depois, desligue o registro Bluetooth HCI.

## 4. Decifrar

Na pasta do repositório:

```
python tools/sibionics-eco-log.py C:\gravacoes\eco.zip
```

A ferramenta não usa a internet e cria a pasta `eco-decifrado` ao lado do arquivo:

| Arquivo | O que tem | Pode compartilhar? |
|---|---|---|
| `resumo.txt` | A chave do app, a ordem dos comandos e quantos registros chegaram | Sim. O endereço do transmissor não aparece |
| `registros.csv` | Um registro por minuto, com os valores crus | Não. São dados de saúde |
| `quadros.csv` | Todas as mensagens, em ordem | Não. São dados de saúde |

O **valor cru não é glicemia**. Não use para decidir nada.

## Se algo der errado

| Mensagem | O que fazer |
|---|---|
| O relatório não tem o registro Bluetooth | Confira a opção Bluetooth HCI e desligue e ligue o Bluetooth. Algumas marcas não incluem o registro no relatório |
| Pacotes vieram cortados | O registro estava filtrado. Escolha **Ativado** e grave de novo |
| Nenhuma conversa com o transmissor | O app oficial não se conectou durante a gravação. Repita o passo 2 |
| Chave: não apareceu | A conexão já estava aberta. Feche o app, desligue e ligue o Bluetooth e abra de novo |
| Quase tudo “não decifrado” | O fabricante mudou o protocolo. Abra uma issue com o `resumo.txt` |
