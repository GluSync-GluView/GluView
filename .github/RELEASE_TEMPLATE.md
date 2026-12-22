<!--
Template for the notes of a version. The text of the Release and what the app shows on update come from the
files release-notes/<version>.pt.txt, .en.txt and .es.txt, read by tools/publish-release.ps1.

- Plain text, no links or bold: the app shows it exactly as it is in the file.
- One change per line, in the words of the people who use it. Delete any heading left empty.
- Under "Heads-up": what the person needs to do, what no longer exists and what was not tested on a real
  device.
- A security flaw is only mentioned after it is fixed and agreed with whoever reported it.
- Repeat the summary in CHANGELOG.md and CHANGELOG.pt-BR.md, in the same commit.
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
