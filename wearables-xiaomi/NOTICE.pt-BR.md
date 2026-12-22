🌐 [English](NOTICE.md) · **Português**

# NOTICE - módulo :wearables-xiaomi

Este módulo inclui código derivado do **Gadgetbridge** (https://codeberg.org/Freeyourgadget/Gadgetbridge),
licenciado sob a **GNU Affero General Public License versão 3 ou posterior**.

## Arquivos derivados (cabeçalhos preservados)

Os arquivos abaixo, em `gadgetbridge-derived/xiaomi/watches/`, são implementações de referência do
Gadgetbridge, mantidas com os cabeçalhos originais de copyright e licença:

- `MiBand7ProCoordinator.java` — Copyright (C) 2023-2024 José Rebelo
- `MiBand8Coordinator.java` — Copyright (C) 2023-2024 José Rebelo
- `MiBand8ProCoordinator.java` — Copyright (C) 2023 Yoran Vulker
- `MiBand9Coordinator.java` — Copyright (C) 2024
- `MiBand9ProCoordinator.java` — Copyright (C) 2024

Eles **não são compilados** neste módulo; servem de referência para o protocolo protobuf/autenticação
implementado em `modern/XiaomiModernCoordinator.kt` e `modern/XiaomiModernTransport.kt`.

## Licença original

O Gadgetbridge é software livre: você pode redistribuí-lo e/ou modificá-lo sob os termos da GNU Affero
General Public License, publicada pela Free Software Foundation, versão 3 da licença ou (a seu critério)
qualquer versão posterior.

Texto completo da AGPLv3: https://www.gnu.org/licenses/agpl-3.0.txt

## Adições do GluView

Código original deste módulo (não derivado do Gadgetbridge):
- `XiaomiModernSupport.kt` — definições de modelo, classes de dados e interfaces de integração
- `modern/XiaomiModernTransport.kt` — implementação do WearableTransport para o núcleo da F7.1
- `modern/XiaomiModernCoordinator.kt` — autenticação protobuf e gestão de sessão
- `proto/xiaomi.proto` — definições das mensagens protobuf

Essas adições são licenciadas sob a mesma AGPLv3 do módulo.

## Código derivado compilado (plano 21, F7.4, 22/11/2026)

Arquivos em `src/main/java/com/gluview/wearables/xiaomi/protocol/`, adaptados do Gadgetbridge com o cabeçalho
AGPL original (Copyright (C) 2023-2024 José Rebelo, Yoran Vulker e colaboradores):

| Arquivo | Origem no Gadgetbridge |
|---|---|
| `XiaomiCrypto.kt` | `service/devices/xiaomi/XiaomiAuthService.java` (derivação "miwear-auth", AES-CCM de 32 bits; AES-CTR do V2) |
| `XiaomiMessages.kt` | `GBProtobufGenerator/src/main/proto/xiaomi.proto`, `xiaomi/wear_account.proto`, `xiaomi/wear_notification.proto`, `xiaomi/wear_system.proto` (teste de vibração), `XiaomiAuthService.java`, `services/XiaomiNotificationService.java` |
| `XiaomiV1Frames.kt` | `service/devices/xiaomi/XiaomiCharacteristicV1.java`, `XiaomiUuids.java` |
| `XiaomiBandSession.kt` | `XiaomiBleProtocolV1.java`, `XiaomiCharacteristicV1.java`, `XiaomiBleProtocolV2.java`, `XiaomiAuthService.java` |
| `XiaomiV2Frames.kt` | `service/devices/xiaomi/XiaomiSppPacketV2.java`, `XiaomiBleProtocolV2.java`, `XiaomiUuids.java` (Mi Band 9 Active, BLE V2) |

Os testes (`src/test/.../protocol/XiaomiProtocolTest.kt`) usam vetores gerados de forma independente em
Python; a pulseira virtual (`tools/virtual-sensors/xiaomi.py`, GPLv3) implementa o lado da pulseira.
