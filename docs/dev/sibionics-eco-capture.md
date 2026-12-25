🌐 **English** · [Português](sibionics-eco-capture.pt-BR.md)

# Record the Sibionics GS1 Eco conversation

**You do not need this to use the GS1 Eco with GluView.** It is only for people who want to help check the support, which
comes from open projects: the recording shows what the official app does with a real sensor. It answers three questions:

1. Which key the app uses with the transmitter sold in your country.
2. In what order it sends the commands.
3. Which raw values become each glucose value, to compare with GluView's calculation.

You just use the official app, as you do every day. GluView takes no part and nothing is sent to the sensor.

> **An Android bug report holds much more than Bluetooth**: apps, accounts and part of what happened on the
> phone. Keep it on your computer and never publish it. To ask for help, send only `resumo.txt`.

## What you need

- An Android phone with the official app already reading the GS1 Eco.
- A computer with Python 3.10 or newer and a copy of this repository.

## 1. Turn the recording on

1. Enable **Developer options**: in Settings, about phone, tap the build number seven times.
2. In Developer options, look for **Bluetooth HCI** and turn the log on. The exact name changes between brands.
   If a list appears, choose **Enabled**, not **Enabled filtered**.
3. Turn Bluetooth off and on. Without this the recording does not start.

## 2. Use the official app

1. Close the official app completely and open it again. The key only shows up when the connection starts.
2. Wait for the glucose to appear and leave it for at least 30 minutes.
3. Leave the phone in another room for 10 minutes and come back. This records a reconnection with history.
4. Write down 5 to 10 values with their times, or export the official app's data for the same period.

**Do not end the sensor just to record it.** If you are going to change it anyway, keep the recording on while
you do: it shows how a new sensor starts.

## 3. Get the file off the phone

In Developer options, tap **Take bug report** and wait for the notification. Share the `.zip` with your
computer, preferably over the cable. With `adb`, the equivalent is:

```
adb bugreport C:\recordings\eco.zip
```

Then turn the Bluetooth HCI log off.

## 4. Decode it

In the repository folder:

```
python tools/sibionics-eco-log.py C:\recordings\eco.zip
```

The tool does not use the internet and creates the folder `eco-decifrado` next to the file (its output is in
Portuguese):

| File | What it has | Can you share it? |
|---|---|---|
| `resumo.txt` | The app key, the order of the commands and how many records arrived | Yes. The transmitter address is not shown |
| `registros.csv` | One record per minute, with the raw values | No. It is health data |
| `quadros.csv` | Every message, in order | No. It is health data |

The **raw value is not glucose**. Do not use it to decide anything.

## If something goes wrong

| Message | What to do |
|---|---|
| O relatório não tem o registro Bluetooth (no Bluetooth log in the report) | Check the Bluetooth HCI option and turn Bluetooth off and on. Some brands leave the log out of the report |
| Pacotes vieram cortados (packets were cut) | The log was filtered. Choose **Enabled** and record again |
| Nenhuma conversa com o transmissor (no conversation with the transmitter) | The official app did not connect during the recording. Repeat step 2 |
| Chave: não apareceu (the key did not appear) | The connection was already open. Close the app, turn Bluetooth off and on and open it again |
| Mostly “não decifrado” (not decoded) | The manufacturer changed the protocol. Open an issue with `resumo.txt` |
