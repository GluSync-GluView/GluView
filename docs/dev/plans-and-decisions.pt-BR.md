🌐 [English](plans-and-decisions.md) · **Português**

# Planos e decisões citados no código

Os comentários do código citam documentos internos de planejamento, como "Plano 21, F7.4" ou "ADR-0030".
Eles não são públicos e **você não precisa deles para contribuir**: esta página resume o que cada um
trata. O comentário ao lado do código e os testes valem mais que o número. A maior parte dos comentários está
em português.

Em código novo, explique o motivo no próprio comentário em vez de citar um número.

## Decisões (ADR)

| Código | O que decidiu |
|---|---|
| ADR-0005 | A faixa-alvo do perfil muda só cores e resumos. Ela nunca altera os limites de alerta |
| ADR-0029 | O cadastro e os recursos em teste podem ser liberados por etapas, conforme o servidor informa |
| ADR-0030 | A conta é obrigatória e gratuita; quem já usava sem conta pode adiar. A nuvem e o acompanhamento são liberados por pedido. Sem a nuvem, as leituras ficam no aparelho |

## Planos

| Número | Assunto |
|---|---|
| 06 | Visores para relógios e pulseiras: modelo, editor, compilador e biblioteca |
| 09 | Doação por Pix (desligada desde a 1.8.0) |
| 14 | Dois documentos: o app para Wear OS e, nos comentários com `V1`, `V2`…, os sensores virtuais usados nos testes |
| 15 | Escolha do sensor em um único assistente |
| 16 | Visor personalizado no Wear OS 6 |
| 17 | Diário, lembretes e Health Connect |
| 21 | Plano geral: terapia, espelhamento, novos sensores (F6) e pulseiras (F7) |
| 24 | Perfil do paciente, calendário, momentos do dia, resumo e modo demonstração |
| 25 | Integração com o AndroidAPS |
| 27 | Leitura pelo app oficial, Nightscout próprio, modo cabeceira e índices de variabilidade |

## Outras siglas

| Sigla | O que é |
|---|---|
| `F6.1`, `F7.4`… | Fase de um plano, quase sempre o 21 |
| `PT-3`… | Etapa de um plano |
| `AUD-040`… | Item encontrado em uma auditoria do código |
| `L21`, `S14`, `T85`… | Itens de listas antigas de tarefas |
