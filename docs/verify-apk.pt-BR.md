🌐 [English](verify-apk.md) · **Português**

# Conferir se o APK saiu do código público

Cada Release do GluView traz o SHA-256 do APK. Ele prova que o arquivo não mudou no caminho, mas não
prova de qual código ele saiu. Para conferir isso, compile você mesmo a mesma versão e compare o
conteúdo com o do APK publicado.

## O que você precisa

- As ferramentas de [Compilar o GluView](building.pt-BR.md), nas
  versões exatas do campo `build` do `manifest.json` da Release (JDK, NDK e CMake; o Gradle e o plugin
  do Android já vêm fixados no repositório).
- As bibliotecas da Abbott e da Sibionics, extraídas por você dos APKs oficiais, como em
  [Bibliotecas nativas](build-native-libs.pt-BR.md). O GluView não pode redistribuí-las.
- Python 3.

## Passo a passo

1. Baixe da [Release](https://github.com/GluSync-GluView/GluView/releases/latest) o `GluView-<versão>.apk`
   e o `manifest.json`. Anote o `commit` e o `versionCode` do manifesto.
2. Baixe o código daquele commit:

   ```bash
   git clone https://github.com/GluSync-GluView/GluView
   cd GluView
   git checkout <commit>
   ```

3. Extraia as bibliotecas dos fabricantes (`tools/extract_native_libs.py`).
4. Compile com o `versionCode` do manifesto. Ele é a hora em que o build foi feito; sem fixar, o seu
   sairia diferente:

   ```bash
   ./gradlew :app:assembleRelease -Pgluview.versionCode=<versionCode>
   ```

   Não configure assinatura: o seu APK sai como `app-release-unsigned.apk`.
5. Compare:

   ```bash
   python tools/compare_apks.py GluView-<versão>.apk app/build/outputs/apk/release/app-release-unsigned.apk
   ```

`IGUAIS` quer dizer que todos os arquivos dentro dos dois APKs são idênticos, menos a assinatura, que só
quem publica consegue fazer. Se aparecer `DIFERENTES`, a lista mostra quais arquivos mudaram.

Para o relógio, use `:wear:assembleRelease` e compare com `GluView-Wear-<versão>.apk`.

## Sem as bibliotecas dos fabricantes

Dá para comparar com `--sem-bibliotecas`, que ignora esses arquivos e lista quais foram. Nesse caso o
`classes*.dex` também pode sair diferente, porque o app guarda se as bibliotecas existiam na hora de
compilar. A conferência completa precisa delas.

## Limites

- **Vale para as versões depois da 1.8.9.** Até ela, o build guardava dados da pasta de quem compilou, e a
  comparação acusa diferenças que não são do código.
- **Compile num clone novo.** A compilação incremental do Kotlin gera código equivalente, mas não idêntico.
- **Perfil de inicialização.** Os dois arquivos `assets/dexopt/baseline.prof` e `.profm` podem variar a cada
  build. São uma lista de métodos que o Android prepara antes, sem código. O comparador avisa e segue.
- **O que já foi conferido:** em 22/12/2026, o mesmo código compilado do zero em duas pastas do mesmo PC
  (Windows) deu APKs iguais no celular (3.609 arquivos) e no relógio (444), fora o perfil acima. Entre
  PCs diferentes, e entre Windows e Linux, ainda não foi verificado.
- Isto prova que o APK corresponde ao código público. Não prova que o código está certo: leia o
  [aviso médico](medical-notice.pt-BR.md).
