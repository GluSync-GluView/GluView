🌐 [English](architecture.md) · **Português**

# Arquitetura

Visão geral para quem vai mexer no código. Para montar o ambiente, veja
[Compilar o GluView](../building.pt-BR.md).

## O caminho de uma leitura

```mermaid
flowchart LR
    S[Sensor<br>Bluetooth ou NFC] --> G[GlucoseSource<br>uma por sensor]
    O[App oficial, Juggluco<br>ou xDrip+] --> G
    N[Nuvem GluSync<br>seguidor] --> R
    G --> R[GlucoseRepository<br>banco Room]
    R --> V[GluSyncService]
    V --> A[Alertas]
    V --> T[Notificação e widgets]
    V --> W[Relógios e pulseiras]
    V --> I[Nuvem e integrações<br>se ligadas]
    R --> U[Telas]
```

1. O `GluSyncService` roda em primeiro plano e pergunta ao `SensorSourceRegistry` qual `GlucoseSource`
   usar. Cada sensor é uma implementação dessa interface, que só tem `start` e `stop`.
2. A fonte entrega a leitura ao `GlucoseRepository`, que grava no banco e publica a leitura atual.
3. O serviço observa a leitura atual e aciona alertas, notificação, relógios e, se estiverem ligadas, a
   nuvem e as integrações.
4. As telas leem do repositório. Nenhuma tela fala direto com o sensor para mostrar glicemia.

**Regra que vale em todo lugar:** leitura velha nunca aparece como atual. Na dúvida, o app mostra que não
há leitura.

## Pastas do repositório

### No build do Gradle

| Pasta | O que é |
|---|---|
| `app/` | O app do celular: telas, serviço, sensores, banco e integrações |
| `wear/` | O app do relógio Wear OS |
| `wear-contract/` | O formato das mensagens entre celular e relógio, usado pelos dois lados |
| `therapy-core/` | Contas de insulina, carboidrato, previsão, calibração e variabilidade, sem Android |
| `mirror-core/` | Espelhamento entre celulares e o servidor web local lido pelos relógios |
| `wearables-core/` | O que é comum às pulseiras: fila de comandos, alertas, vibração e reconexão |
| `wearables-xiaomi/` | Pulseiras Xiaomi novas. **Licença AGPL-3.0**, por usar código do Gadgetbridge |
| `keks/` | Autenticação do Dexcom G7, em Java, vinda do xDrip+ |
| `compiler-cli/` | Compila visores no servidor com as mesmas fontes do `app/` |

### Fora do Gradle

| Pasta | O que é |
|---|---|
| `garmin/` | App e mostrador para Garmin (Monkey C) |
| `zeppos/`, `zeppos-face/`, `zeppos-band7/` | App e mostrador para Zepp OS 3, e app para Mi Band 7 e Amazfit Band 7 |
| `docs/` | Guia de uso; `docs/dev/` é para quem programa |
| `release-notes/` | O texto que o app mostra em cada atualização, em três idiomas |
| `tools/` | Publicação, extração das bibliotecas e [sensores virtuais](../../tools/virtual-sensors/README.pt-BR.md) para testar sem aparelho |
| `signing/` | Prova pública da troca da chave de assinatura. **Não há chave privada aqui** |

## Dentro do `app/`

Caminho base: `app/src/main/java/com/gluview/app/`.

| Pacote | O que tem |
|---|---|
| `ui/screen/` | Uma pasta por tela, em Jetpack Compose com ViewModel |
| `ui/navigation/` | As rotas entre as telas |
| `service/` | O serviço em primeiro plano e as tarefas agendadas |
| `data/source/` | `GlucoseSource`, `SensorSourceRegistry` e a lista de sensores (`SensorVariantCatalog`) |
| `data/libre2/`, `data/sibionics/`, `data/dexcom/`… | Um pacote por sensor, com o protocolo dele |
| `data/repository/` | Quem lê e grava os dados para o resto do app |
| `data/local/`, `data/datastore/` | Banco Room e preferências |
| `data/remote/` | A API do GluSync e o login |
| `data/integration/`, `data/aaps/`, `data/ownnightscout/`, `data/health/` | Dexcom Share, AndroidAPS, Nightscout próprio e Health Connect |
| `domain/` | Cálculos sem Android: AGP, momentos do dia, resumo, faixas |
| `alert/`, `notification/`, `widget/`, `bedside/` | Alertas, notificações, widgets e modo cabeceira |
| `watchface/`, `wearables/`, `wear/` | Desenho do visor e envio para pulseiras e relógios |
| `demo/` | O modo demonstração, separado dos dados reais |

O código em C++ fica em `app/src/main/cpp/` e faz a ponte com as bibliotecas do FreeStyle Libre.

## Tarefas comuns

**Adicionar um sensor**

1. Crie o pacote em `data/<sensor>/`, com o protocolo separado do Bluetooth para poder testá-lo.
2. Implemente `GlucoseSource` e registre-a no `SensorSourceRegistry`.
3. Inclua o sensor em `DataSourceType` e no `SensorVariantCatalog`, com a situação `UNTESTED`. Ela só
   muda para `WORKS` depois de um teste com sensor real.
4. Escreva testes com mensagens de exemplo e, se der, um sensor virtual em `tools/virtual-sensors/`.

**Mudar um texto:** edite os três idiomas no mesmo pull request. As regras e o vocabulário estão no
[CONTRIBUTING](../../CONTRIBUTING.pt-BR.md#textos-e-idiomas).

**Mudar uma tela:** há testes que geram imagens das telas em `app/src/test/.../visualaudit/`. Use-os para
comparar antes e depois.
