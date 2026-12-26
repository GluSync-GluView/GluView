🌐 [English](building.md) · **Português**

# Compilar o GluView

## Requisitos

| O quê | Versão |
|---|---|
| JDK | 17 (vem com o Android Studio) |
| Android SDK Platform | 36 (o app compila com a 36 e tem a 35 como alvo) |
| NDK | 27.0.12077973 |
| CMake | 3.22.1 |

O jeito mais fácil é abrir a pasta no Android Studio e aceitar o que ele oferecer para instalar. Pela
linha de comando, crie um `local.properties` na raiz com o caminho do SDK (`sdk.dir=...`).

## App do celular

```bash
./gradlew :app:assembleDebug        # Windows: gradlew.bat :app:assembleDebug
```

O APK sai em `app/build/outputs/apk/debug/`.

**Sem as bibliotecas dos fabricantes**, que não estão neste repositório, o app compila e funciona, mas o
FreeStyle Libre 2 Plus e o Sibionics GS1 aparecem como indisponíveis. Para incluí-las, veja
[Bibliotecas nativas dos sensores](build-native-libs.pt-BR.md).

### Opções

| Opção | Para quê |
|---|---|
| `-Pgluview.serverUrl=https://seu-servidor` | Usar outro servidor GluSync em vez do oficial |
| `-Pgluview.applicationIdSuffix=.meufork` | Mudar o nome do pacote. Obrigatório para distribuir uma versão modificada (veja o [NOTICE](../NOTICE.pt-BR.md#uso-do-nome-gluview)) |

## App de demonstração

```bash
./gradlew :app:assembleDemo
```

Gera o "GluView Demo" (`com.gluview.app.demo`), que instala ao lado do app normal. A glicemia é
inventada e vem de um servidor falso embutido, sem sensor e sem rede. Entre com qualquer e-mail e senha.
Serve para gravar telas e testar a interface.

Quem só quer conhecer o app não precisa dele: a versão normal tem a opção **Conhecer com dados
fictícios** na tela de login.

## App do relógio Wear OS

```bash
./gradlew :wear:assembleDebug
```

Os apps de Garmin e Zepp OS usam ferramentas próprias: veja [`garmin/`](../garmin/README.pt-BR.md),
[`zeppos/`](../zeppos/README.pt-BR.md), [`zeppos-band7/`](../zeppos-band7/README.pt-BR.md) e
[`zeppos-face/`](../zeppos-face/README.pt-BR.md).

## Testes

```bash
./gradlew :app:testDebugUnitTest                  # o principal
./gradlew :app:testDebugUnitTest --tests "*Agp*"  # só uma parte
```

O CI roda também os testes dos outros módulos, o lint, a versão de publicação sem assinatura, os testes dos apps Zepp
(`node --test`) e a busca de segredos. A lista completa está em [`ci.yml`](../.github/workflows/ci.yml).
