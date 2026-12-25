cmake_minimum_required(VERSION 3.22.1)
project(gluview)

# Ponte nativa FIEL ao Juggluco (modo DYNLINK) para a libDataProcessing.so da Abbott — versão
# LibreLink 2.5.2, que EXPORTA os símbolos JNI (initialize/P1/P2/getProductFamily/…) e não tem
# JNI_OnLoad. Basta dlopen + dlsym + chamar com o JNIEnv real. Sem fake-VM, sem RegisterNatives.
#
# Duas bibliotecas separadas:
# - gluviewlibre2: Libre 2 Plus (Gen2) — usa libDataProcessing.so via DYNLINK
# - gluviewlibre3: Libre 3 / Lingo — whitebox crypto/authorization (fresh/saved auth, kAuth 149B)
#   implementação nativa completa (port Juggluco GPLv3), SEM depender de libDataProcessing.so

# Build reproduzível (docs/verify-apk.md): o build-id é um hash que inclui o caminho da pasta de quem
# compila. Sem ele, o mesmo código gera a mesma biblioteca em qualquer PC.
add_link_options(-Wl,--build-id=none)

# Aparelhos com página de memória de 16 KB (Android 15+) só carregam biblioteca alinhada a 16 KB; com os 4 KB
# de costume, Libre 2 e Libre 3 não abriam neles. Vale também nos de 4 KB. As da Abbott já vêm com 64 KB; as da
# Sibionics vêm com 4 KB e dependem do modo de compatibilidade do Android 16 (pageSizeCompat no manifesto).
add_link_options(-Wl,-z,max-page-size=16384)

# Aparelho 32 bits (armeabi-v7a, ex.: Moto Z2 Play do seguidor): as pontes dependem de ganchos arm64
# e as bibliotecas da Abbott/Sibionics só existem em arm64 — o app não oferece esses sensores ali
# (NativeSensorSupport). Só uma biblioteca de marcação: garante a pasta lib/armeabi-v7a (e a
# instalação em aparelho 32 bits) mesmo que as dependências androidx deixem de trazer .so ali.
if(ANDROID_ABI STREQUAL "armeabi-v7a")
    add_library(gluviewabimarker SHARED abi_marker.c)
    return()
endif()

# Libre 2 Plus bridge
add_library(gluviewlibre2 SHARED
    libre2_bridge.cpp
    libre2_stream.cpp
    libre2_hooks.cpp
    jnisub.cpp
)

set_target_properties(gluviewlibre2 PROPERTIES CXX_STANDARD 20 CXX_STANDARD_REQUIRED ON)

find_library(log-lib log)
target_link_libraries(gluviewlibre2 ${log-lib} dl)

# subtrace.c usa designated initializers e retornos "vazios" (trampolins) — silenciar é fiel ao Juggluco.
target_compile_options(gluviewlibre2 PRIVATE -O2 -Wno-return-type -Wno-writable-strings -DLOGSUB)

# Libre 3 / Lingo bridge (whitebox crypto, authorization)
add_subdirectory(libre3)
