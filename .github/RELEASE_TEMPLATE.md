<!--
Modelo das notas de uma versão. O texto da Release e o que o app mostra na atualização saem dos arquivos
release-notes/<versão>.pt.txt, .en.txt e .es.txt, lidos por tools/publish-release.ps1.

- Texto puro, sem links nem negrito: o app mostra do jeito que está no arquivo.
- Uma mudança por linha, na língua de quem usa. Apague o título que ficar vazio.
- Em "Atenção": o que a pessoa precisa fazer, o que deixou de existir e o que não foi testado em
  aparelho real.
- Falha de segurança só entra depois de corrigida e combinada com quem avisou.
- Repita o resumo no CHANGELOG.md, no mesmo commit.
-->

Português (`<versão>.pt.txt`):

```
Novo:
- ...

Corrigido:
- ...

Atenção:
- ...
```

English (`<versão>.en.txt`):

```
New:
- ...

Fixed:
- ...

Heads-up:
- ...
```

Español (`<versão>.es.txt`):

```
Nuevo:
- ...

Corregido:
- ...

Atención:
- ...
```
