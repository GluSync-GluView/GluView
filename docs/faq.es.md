🌐 [English](faq.md) · [Português](faq.pt-BR.md) · **Español**

# Preguntas frecuentes

**¿Necesito una cuenta para usar la app?**
Sí, pero es **gratis**, sin anuncios y sin explotación de tus datos. Con la cuenta, toda la app funciona en el dispositivo;
tus lecturas solo van a la nube si lo pides y la nube se aprueba. Mira [Primeros pasos](getting-started.md).

**¿Por qué la nube y el seguimiento necesitan aprobación?**
Porque tienen un costo de servidor y el proyecto es gratuito y sin ánimo de lucro. La solicitud se hace en **Ajustes › Cuenta ›
Nube y seguimiento**. Quien solo sigue a otra persona no tiene que pedirla.

**¿Necesito aprobación para usar un sensor?**
**No.** Todos los sensores de la lista están abiertos para cualquier cuenta. La etiqueta de cada uno ("Funciona", "En prueba",
"Sin prueba con sensor real") te dice hasta dónde se ha validado. Solo la nube y el seguimiento se dan por solicitud.

**¿GluView reemplaza la app oficial del sensor o mi glucómetro?**
**No.** GluView es un complemento independiente. Usa la app y el equipo oficiales como referencia. Mira el
[aviso médico](medical-notice.md).

**¿GluView lo hace el fabricante de mi sensor?**
No. Es un proyecto independiente, de código abierto y sin ánimo de lucro, sin relación con ningún fabricante.

**¿Qué opción elijo en la lista de sensores?**
El modelo y la **región donde se vendió el sensor** (p. ej., FreeStyle Libre 2 Plus SA para un sensor comprado en Brasil). Mira
[Configurar el sensor](sensor.md). El FreeStyle Libre corrige la región por sí solo al activarse.

**¿Qué es el Perfil AGP?**
Es el informe estándar internacional del monitoreo continuo (Ambulatory Glucose Profile): percentiles de glucosa por hora del
día, glucosa media, GMI, variabilidad (CV), tiempo con el sensor activo y tiempo en cada rango (muy baja < 54, baja 54–69,
objetivo 70–180, alta 181–250, muy alta > 250 mg/dL). Está en **Ajustes › Diagnóstico y soporte › Informe médico › Perfil AGP**,
para 7, 14 o 30 días o para las fechas que elijas, y se exporta a PDF para llevarlo a tu médico. El consenso pide al menos 14 días
y 70% de tiempo de sensor activo; con menos, la app muestra el AGP con un aviso. Se calcula en el dispositivo, sin la nube, y
**no es un diagnóstico**.

**¿Puedo llevarle a mi médico la glucosa día por día?**
Sí. En **Ajustes › Diagnóstico y soporte › Informe médico › Glucemias por horario**, elige de 1 a 12 meses. El PDF trae una hoja
por mes, con los días en filas y 8 horarios en columnas; cada valor es el promedio desde 1 hora antes hasta 1 hora después.
Funciona sin cuenta y sin internet.

**¿Puedo probar la app sin crear una cuenta?**
Sí. En la pantalla de inicio de sesión, toca **Conocer con datos ficticios**: la app se abre con 45 días de glucosa inventada, sin
sensor y sin enviar nada, y borra todo cuando sales.

**¿Las alarmas suenan con No molestar activado?**
Depende de lo que elijas en **Configurar alertas**, rango por rango:
- **Ignora No molestar**: la alerta suena de todos modos, como una alarma. Si le diste a GluView el **acceso a No molestar**,
  siempre pasa (excepto en Silencio total). Sin ese acceso, solo pasa si tu No molestar deja pasar las alarmas (lo predeterminado
  en Android); la app te lo dice en pantalla y tiene un botón para permitir el acceso.
- **Vibra en No molestar**: la alerta respeta No molestar, pero vibra en lugar de quedarse muda.
- Ninguna de las dos: la alerta respeta No molestar y se queda en silencio.

La hipoglucemia urgente ya viene configurada para ignorar No molestar; si lo desactivas, la app muestra un aviso permanente. En
modo **Silencio total**, Android no deja que ninguna app suene. El historial de alertas registra cuándo una alerta quedó en
silencio, solo vibró o no pudo ignorar No molestar.

**¿Cómo sé que las alarmas de verdad van a sonar?**
En **Configurar alertas › Estado de las alarmas** la app muestra qué podría impedir en este teléfono que escuches una alerta:
notificaciones desactivadas, un canal silenciado, volumen de alarma bajo, No molestar, optimización de batería, un servicio
detenido. Cada punto tiene un botón que abre el ajuste correcto, y los graves también aparecen en la pantalla de inicio. **Probar
la alarma en 10 segundos** reproduce una alarma de prueba: apaga la pantalla y espera. Una lista vacía no es una garantía, así que
haz la prueba y mantén activadas las alertas de la app oficial del sensor.

**¿Puedo ver la glucosa en la barra de estado (Android 16 / Now Bar de Samsung)?**
Sí, en Android 16: activa **Ajustes › General › Glucosa en la barra de estado**. La notificación permanente se convierte en una
"notificación en vivo": la glucosa aparece en un indicador de la barra de estado y en la pantalla de bloqueo (en Samsung con
One UI 8, en la Now Bar), con su posición en los rangos. En este modo la notificación no tiene gráfico. Sin una lectura reciente,
el indicador muestra `--`. En versiones anteriores de Android, o si Android no lo permite, la notificación queda como siempre.

**¿La app funciona sin internet?**
La lectura del sensor y todo lo local (gráficos, alertas, notificación, Mi Band) funcionan sin internet. Enviar datos a la nube y
recibirlos necesita conexión.

**¿Por qué a veces la lectura tarda en actualizarse con datos móviles?**
Para ahorrar datos móviles, en este modo la app envía solo la lectura más reciente cada pocos minutos. El historial completo se
sincroniza de una vez cuando te conectas a Wi-Fi. Puedes cambiar el intervalo en **Ajustes › Sincronización**.

**Android dijo que la app es de un "desarrollador no verificado". ¿Es segura?**
Si el archivo salió de las [Releases de GitHub](https://github.com/GluSync-GluView/GluView/releases/latest), es la app oficial: el
aviso aparece porque el registro de GluView en la verificación de desarrolladores de Google sigue en curso. Mira
[Instalación](installation.md#google-developer-verification).

**¿Cómo compruebo que el APK salió del código público?**
Compila la misma versión y compárala con el APK de la Release: mira [Verificar el APK](verify-apk.md).

**La versión 1.0.11 cambió la clave de firma. ¿Tengo que hacer algo?**
No. La actualización se instala sobre la versión anterior, como siempre, y conserva los datos, la cuenta y la vinculación. La clave
nueva está en [Instalación](installation.md#signing-key).

**¿Puedo ser paciente y seguidor al mismo tiempo?**
Sí, elige los dos perfiles cuando crees la cuenta.

**¿Mis datos están seguros?**
Mira la [política de privacidad](privacy.md). Otra persona solo ve tus datos si aceptas un vínculo de seguimiento con ella, y puedes
revocarlo cuando quieras.

**¿Cómo informo un problema?**
Abre un issue en GitHub, sin incluir tu glucosa, tu correo ni el número de serie, o usa **Ajustes › Diagnóstico y soporte › Ver y
exportar registros**. Para problemas de seguridad sigue [`SECURITY.md`](../SECURITY.md); nunca abras un issue público.
