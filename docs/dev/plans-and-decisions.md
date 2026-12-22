🌐 **English** · [Português](plans-and-decisions.pt-BR.md)

# Plans and decisions mentioned in the code

Comments in the code mention internal planning documents, such as "Plano 21, F7.4" or "ADR-0030". They are not public and **you don't
need them to contribute**: this page sums up what each one is about. The comment next to the code and the tests matter more than the
number. Most comments are in Portuguese, and "Plano" means "Plan".

In new code, explain the reason in the comment itself instead of quoting a number.

## Decisions (ADR)

| Code | What it decided |
|---|---|
| ADR-0005 | The profile's target range changes only colors and summaries. It never changes the alert limits |
| ADR-0029 | Sign-up and features in testing can be released in stages, according to what the server reports |
| ADR-0030 | The account is mandatory and free; those who already used the app without one can postpone it. The cloud and following are approved on request. Without the cloud, readings stay on the device |

## Plans

| Number | Subject |
|---|---|
| 06 | Watch faces for watches and bands: model, editor, compiler and library |
| 09 | Donation via Pix (turned off since 1.8.0) |
| 14 | Two documents: the Wear OS app and, in comments with `V1`, `V2`…, the virtual sensors used in tests |
| 15 | Choosing the sensor in a single wizard |
| 16 | Custom watch face on Wear OS 6 |
| 17 | Diary, reminders and Health Connect |
| 21 | General plan: therapy, mirroring, new sensors (F6) and bands (F7) |
| 24 | Patient profile, calendar, times of day, summary and demo mode |
| 25 | Integration with AndroidAPS |
| 27 | Reading through the official app, your own Nightscout, bedside mode and variability indexes |

## Other codes

| Code | What it is |
|---|---|
| `F6.1`, `F7.4`… | Phase of a plan, almost always number 21 |
| `PT-3`… | Step of a plan |
| `AUD-040`… | Item found in a code audit |
| `L21`, `S14`, `T85`… | Items from old task lists |
