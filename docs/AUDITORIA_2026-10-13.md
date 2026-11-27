# Auditoría de SendUb — 13 de octubre de 2026

> **Estado al 14 de octubre:** esta es la fotografía anterior a los cambios. Los 12 hallazgos se abordaron en la remediación 2.0. Ver [migración, correcciones y límites de validación](E:/Webs%20Uber/SendUb/docs/MIGRACION_2.0.md). Las afirmaciones siguientes sobre código/20 tests describen la versión auditada, no el estado nuevo.

## Alcance y límites

Revisión estática de los siete archivos Kotlin de producción, manifest, configuración de accesibilidad, Gradle, reglas ProGuard y los 20 tests declarados del parser. No se modificó código de la aplicación, no se compiló, no se ejecutaron Gradle ni tests y no se probó en teléfonos ni Android Auto. Se respetó la indicación de no ejecutar estas herramientas del plan existente.

Los hallazgos describen rutas de fallo observables en el código; los escenarios propuestos abajo todavía requieren validación en dispositivos. No son mediciones de rendimiento ni una certificación de seguridad. El APK existente pesa 10.427.749 bytes (9,94 MiB); no se verificó que corresponda al código actual.

Prioridades: **P1** = corregir primero por seguridad, destino incorrecto o pérdida de entrega; **P2** = fiabilidad y casos de borde. No se encontraron evidencias suficientes para afirmar un fallo general de compilación.

## Hallazgos

### 1. [P1] Cualquier cliente de la red puede enviar destinos

**Evidencia:** [TcpNetworkBridge.kt](E:/Webs%20Uber/SendUb/app/src/main/java/com/sendub/app/TcpNetworkBridge.kt), líneas 49–53 y 83–95.

El servidor se enlaza a todas las interfaces, acepta JSON y responde ACK sin identidad del emisor, secreto de emparejamiento ni protección contra replay. El cliente tampoco autentica al receptor: cualquier servicio que devuelva PONG puede ser seleccionado. La comunicación utiliza sockets sin cifrado.

**Impacto:** un equipo que pueda alcanzar el puerto puede inyectar rutas; un receptor falso puede recibir destinos. El alcance depende de la red y su aislamiento, no es necesariamente exposición a Internet.

**Propuesta:** emparejamiento explícito entre A y B, autenticación mutua y cifrado del canal; identidad del dispositivo independiente de su IP. No considerar una baliza UDP ni un PONG como prueba de confianza.

### 2. [P1] El ACK no confirma que el destino haya sido atendido

**Evidencia:** [TcpNetworkBridge.kt](E:/Webs%20Uber/SendUb/app/src/main/java/com/sendub/app/TcpNetworkBridge.kt), líneas 37 y 90–93; [ReceiverService.kt](E:/Webs%20Uber/SendUb/app/src/main/java/com/sendub/app/ReceiverService.kt), líneas 112–123.

ACK:OK se escribe antes de emitir el evento. El servidor arranca antes de registrar el consumidor. SharedFlow tiene replay=0: extraBufferCapacity=10 no conserva eventos cuando no hay suscriptores. Existe una ventana de arranque donde se puede confirmar un destino y perderlo. Tampoco se devuelve al emisor el resultado de preparar/abrir el mapa.

**Propuesta:** establecer el consumidor antes de aceptar conexiones y utilizar una cola acotada con semántica explícita de entrega. ACK solo tras aceptar el mensaje en esa cola; separar estados «aceptado», «notificado» y «apertura solicitada». No afirmar que Android Auto inició navegación solo porque llegó un ACK.

**Fuente:** [semántica de SharedFlow](https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines.flow/-shared-flow/).

### 3. [P1] Los reintentos pueden abrir el mismo destino varias veces

**Evidencia:** [TcpNetworkBridge.kt](E:/Webs%20Uber/SendUb/app/src/main/java/com/sendub/app/TcpNetworkBridge.kt), líneas 144–163 y 181–188; [IntentParserHelper.kt](E:/Webs%20Uber/SendUb/app/src/main/java/com/sendub/app/IntentParserHelper.kt), líneas 15–20.

Si el receptor procesa el destino pero se pierde o demora el ACK, el emisor reenvía el mismo JSON. No existe messageId ni deduplicación en el receptor. Son hasta tres intentos con la configuración normal. Los envíos concurrentes tampoco tienen una política que impida que un destino antiguo llegue después de uno nuevo.

**Propuesta:** ID estable por envío, respuesta asociada a ese ID y registro acotado de mensajes ya procesados. Definir explícitamente qué sucede cuando hay un destino nuevo mientras otro está pendiente.

### 4. [P1] El filtro web restringe por accidente todos los hosts a /maps

**Evidencia:** [AndroidManifest.xml](E:/Webs%20Uber/SendUb/app/src/main/AndroidManifest.xml), líneas 140–159.

Los hosts y pathPrefix están en el mismo intent-filter. Android combina esos atributos: /maps no queda limitado únicamente a las líneas de www.google.com, goo.gl o yandex.ru. Por ello un enlace como https://waze.com/?ll=-16.5000,-68.1500 o https://maps.app.goo.gl/ABC123 no satisface ese filtro web, aunque sus hosts estén declarados.

**Propuesta:** filtros separados según la combinación host/ruta. Además, un enlace corto compartido como texto sigue sin poder extraerse si no incluye coordenadas o query: el parser no expande redirecciones. Resolver enlaces cortos solo con hosts permitidos, límites de redirecciones/tiempo y validación de cada destino de red; no descargar arbitrariamente cualquier URL.

**Fuente:** [combinación de elementos data en Android](https://developer.android.com/guide/topics/manifest/data-element).

### 5. [P1] Accesibilidad puede capturar origen o búsquedas antiguas

**Evidencia:** [SendUbAccessibilityService.kt](E:/Webs%20Uber/SendUb/app/src/main/java/com/sendub/app/SendUbAccessibilityService.kt), líneas 112–129 y 166–197.

La captura devuelve la primera coordenada o el primer editable no bloqueado del árbol. No identifica el campo destino ni espera a que la ruta nueva esté preparada. En una pantalla con origen y destino, el primero puede ser el origen; durante la carga puede ser una búsqueda anterior. Ver una app de conductor en los últimos 15 segundos tampoco prueba que Maps haya sido abierto por esa app: abrir Maps manualmente justo después cumple la misma condición.

**Propuesta:** extracción específica por app/pantalla, verificar el paquete del árbol activo, identificar el campo destino y esperar estabilidad de la información. Cuando la captura sea ambigua, no enviar automáticamente ni ejecutar BACK. Validar con capturas reales de Uber, Yango, InDrive y versiones de cada mapa.

### 6. [P1] Una captura fallida queda bloqueada durante 60 segundos

**Evidencia:** [SendUbAccessibilityService.kt](E:/Webs%20Uber/SendUb/app/src/main/java/com/sendub/app/SendUbAccessibilityService.kt), líneas 135–163.

lastSentDestination y lastSentAt se actualizan antes de saber si el envío funcionó. Si B está desconectado y el usuario reabre la misma ruta tras recuperar conexión dentro de 60 segundos, la captura se descarta. La ventana también se desarma antes de la entrega.

**Propuesta:** separar «en curso» y «entregado»; confirmar deduplicación solo tras éxito y liberar el estado tras fallo. Mantener protección contra eventos repetidos mientras el envío está en curso.

### 7. [P1] La notificación de respaldo no garantiza apertura automática

**Evidencia:** [ReceiverService.kt](E:/Webs%20Uber/SendUb/app/src/main/java/com/sendub/app/ReceiverService.kt), líneas 151–162 y 189–207.

Sin permiso de superposición se usa full-screen intent, pero no se comprueba canUseFullScreenIntent en API 34+. Android 14 limita su concesión predeterminada a llamadas y alarmas. Incluso con permiso, una pantalla desbloqueada puede recibir una notificación heads-up en lugar de abrir la actividad. Si además se deniegan notificaciones, el usuario puede quedarse sin una vía visible de apertura. La notificación caduca a los ocho segundos.

**Propuesta:** comprobar capacidades/permisos, conservar una acción «Abrir destino» y describir honestamente cuándo se requiere un toque. No depender de full-screen como mecanismo universal de navegación automática. Probar bloqueado/desbloqueado, con/sin overlay y con/sin notificaciones.

**Fuentes:** [cambios de Android 14](https://developer.android.com/about/versions/14/behavior-changes-14), [comportamiento de full-screen intents](https://source.android.com/docs/core/permissions/fsi-limits).

### 8. [P2] El descubrimiento UDP ignora el puerto anunciado

**Evidencia:** [TcpNetworkBridge.kt](E:/Webs%20Uber/SendUb/app/src/main/java/com/sendub/app/TcpNetworkBridge.kt), líneas 295–296 y 385–395; [MainActivity.kt](E:/Webs%20Uber/SendUb/app/src/main/java/com/sendub/app/MainActivity.kt), líneas 600–605.

Aunque llegue SENDUB_BEACON:9999, el resultado contiene el tcpPort que recibió autoDiscover, no 9999. La interfaz tampoco copia discovered.port. Además se acepta la baliza sin comprobar que exista un receptor TCP válido en ese equipo.

**Propuesta:** parsear y validar el puerto anunciado, verificar la identidad/conectividad y guardar IP y puerto juntos. Cubrir el caso A=8888, B=9999.

### 9. [P2] La interfaz puede mostrar receptor activo con servidor fallido

**Evidencia:** [ReceiverService.kt](E:/Webs%20Uber/SendUb/app/src/main/java/com/sendub/app/ReceiverService.kt), líneas 70–98 y 104–128; [TcpNetworkBridge.kt](E:/Webs%20Uber/SendUb/app/src/main/java/com/sendub/app/TcpNetworkBridge.kt), líneas 69–72.

isServiceRunningFlow pasa a true antes de completar bind. Si el puerto está ocupado, TcpServer publica Error, pero la interfaz sigue usando el booleano del servicio. La baliza continúa anunciando un receptor que no escucha. startServers retorna si tcpServer no es null, incluso si su arranque falló.

**Propuesta:** estado tipado «iniciando / escuchando / error / detenido» derivado del servidor real; iniciar baliza solo tras bind exitoso y permitir recuperación controlada tras fallo.

### 10. [P2] Los cambios de puerto y rol no reconfiguran los servicios

**Evidencia:** [MainActivity.kt](E:/Webs%20Uber/SendUb/app/src/main/java/com/sendub/app/MainActivity.kt), líneas 325–342 y 761–764; [ReceiverService.kt](E:/Webs%20Uber/SendUb/app/src/main/java/com/sendub/app/ReceiverService.kt), líneas 104–118; [SenderInterceptorActivity.kt](E:/Webs%20Uber/SendUb/app/src/main/java/com/sendub/app/SenderInterceptorActivity.kt), líneas 31–55; [SendUbAccessibilityService.kt](E:/Webs%20Uber/SendUb/app/src/main/java/com/sendub/app/SendUbAccessibilityService.kt), líneas 107–149.

Editar el puerto guarda preferencias, pero el servidor ya iniciado conserva su puerto anterior hasta detenerlo y reiniciarlo. Cambiar a emisor no detiene el receptor. El flag is_sender_mode no se consulta en los dos mecanismos de captura: elegir receptor no inhibe los envíos automáticos.

**Propuesta:** aplicar configuraciones válidas mediante una acción explícita, reiniciar el listener cuando corresponda y hacer que el rol controle la ejecución real, no solo las tarjetas visibles. No sobrescribir silenciosamente el puerto persistido con 8888 mientras el usuario escribe un valor incompleto.

### 11. [P2] Validación de coordenadas inconsistente

**Evidencia:** [IntentParserHelper.kt](E:/Webs%20Uber/SendUb/app/src/main/java/com/sendub/app/IntentParserHelper.kt), líneas 26–42, 67–73 y 201–245.

El parser comprueba rangos, pero NavigationPayload.isValid no lo hace: JSON con lat=999 y lng=999 se acepta por TCP. Las expresiones exigen decimales, por lo que geo:-16,-68 no se reconoce. En un /maps/dir/ con Plus Code literal en el destino, la rama de ruta puede devolver el texto después de haber convertido + en espacio, antes de alcanzar la corrección específica de Plus Codes.

**Propuesta:** una validación común para JSON y parser: coordenadas finitas y dentro de rango, campos coherentes y query limitada. Admitir coordenadas enteras; decodificar componentes de URI sin confundir Plus Code con espacios de formularios.

### 12. [P2] Lecturas de red y concurrencia sin límites completos

**Evidencia:** [TcpNetworkBridge.kt](E:/Webs%20Uber/SendUb/app/src/main/java/com/sendub/app/TcpNetworkBridge.kt), líneas 59–62, 120–130 y 178–184; [SenderDispatcher.kt](E:/Webs%20Uber/SendUb/app/src/main/java/com/sendub/app/SenderDispatcher.kt), líneas 24–25 y 58–62.

El cliente usa readLine sin límite. El servidor limita caracteres almacenados, pero ignora CR y no tiene plazo absoluto por mensaje ni máximo explícito de clientes activos. soTimeout limita inactividad entre lecturas, no la duración total de una conexión con tráfico continuo. withTimeoutOrNull no cierra por sí mismo un Socket bloqueado, así que ocho segundos no constituyen un límite duro para toda entrada posible.

**Propuesta:** límites en ambas direcciones, plazo absoluto, cierre del socket al cancelar y semáforo para clientes concurrentes. Conservar CancellationException en vez de tratar toda cancelación como un fallo de red reintentable.

## Optimizaciones priorizadas

1. **Descubrimiento dirigido antes del barrido.** B responde a SENDUB_PROBE, pero A nunca lo envía. Escuchar solo 400 ms una baliza emitida cada 2 s es frágil. Priorizar último receptor verificado y probe/respuesta; usar información de la red activa antes de probar subredes ajenas.
2. **Limitar el barrido y terminar con el primer receptor verificado.** Hay nueve prefijos fijos × 49 IP y tres × 204 IP: hasta 1.053 intentos, más los prefijos locales adicionales, descontando las IP propias. La segunda fase lanza 204 tareas por prefijo sin límite explícito; awaitAll espera todos los resultados. Falta barrido de IP altas en otras subredes: B=192.168.1.200 puede no encontrarse si la baliza no llega. Diseñar concurrencia acotada, plazo global y cancelación efectiva; medir latencia y cantidad de conexiones antes/después.
3. **Heartbeat ligado al ciclo de vida visible.** [MainActivity.kt](E:/Webs%20Uber/SendUb/app/src/main/java/com/sendub/app/MainActivity.kt):159–180 mantiene su loop mientras la composición exista, no solo mientras la actividad esté visible. Utilizar repeatOnLifecycle y recopilación de estado consciente del ciclo de vida. La configuración se guarda en cada tecla: usar borrador validado y aplicación explícita.
4. **Revisar energía antes de eliminar el wake lock.** [ReceiverService.kt](E:/Webs%20Uber/SendUb/app/src/main/java/com/sendub/app/ReceiverService.kt):313–320 adquiere un PARTIAL_WAKE_LOCK por 24 horas y la baliza transmite cada dos segundos. Medir en trayectos y con pantalla apagada; valorar bloqueo corto por procesamiento y frecuencia adaptable, comprobando que no se pierda recepción durante suspensión.
5. **Optimizar release.** [build.gradle.kts](E:/Webs%20Uber/SendUb/app/build.gradle.kts):55–62 tiene minificación desactivada. Evaluar R8 y shrinkResources, sustituyendo las reglas keep globales por las mínimas necesarias. Comparar tamaño, arranque y navegación en APK release; no prometer un porcentaje de ahorro sin medición. [Documentación oficial](https://developer.android.com/topic/performance/app-optimization/enable-app-optimization).
6. **Reducir superficie de UI y estado.** MainActivity tiene 1.006 líneas; separar tarjetas y estado de conexión de la composición principal. La justificación principal es mantenibilidad y verificabilidad; reducir recomposiciones solo donde el perfil demuestre costo relevante.

## Mejoras de producto y UX

- Asistente por rol: «Este teléfono envía» / «Este teléfono recibe», con permisos específicos para cada uno; no pedir todo de entrada.
- Emparejamiento por QR/PIN con identidad estable y reconexión tras cambio de IP, sin convertir la baliza en autenticación.
- Estado real y simple: receptor disponible, destino pendiente/aceptado, acción requerida y último error; el PING actual solo comprueba el teléfono, no conexión con Android Auto.
- Un botón para reenviar el último destino fallido, sin volver a abrir Uber/Yango.
- Diagnóstico ampliable y opcional. Hoy se guardan intents completos en preferencias y se registran destinos; revisar minimización, retención y exclusión de datos de diagnóstico de backups (allowBackup=true).
- Excluir SendUb del selector de mapas del propio receptor. Actualmente el chooser geo puede ofrecer su SenderInterceptorActivity, reenviando el destino en lugar de navegar. Usar destinos explícitos y excluir el componente propio también en fallbacks.
- Separar origen/destino del diseño de pantalla capturado y añadir una pausa visible de captura automática.
- Revisar tamaños de texto de 11–13 sp, cabecera con varias insignias y contenido con fuente grande/pantalla estrecha en dispositivos reales; no se hizo auditoría visual en esta sesión.

## Compatibilidad futura: no confundirla con un bug actual

La app apunta hoy a SDK 34. ReceiverService declara connectedDevice|dataSync. Al migrar a target 35+, evaluar si dataSync corresponde realmente a este canal entre dispositivos: ese tipo está sujeto a un límite de seis horas en segundo plano por 24 horas en las condiciones documentadas. No afirmar que ese límite ya está causando fallos con la configuración actual. [Fuente oficial](https://developer.android.com/develop/background-work/services/fgs/timeout).

## Plan sugerido de corrección

1. **Integridad y confianza:** emparejamiento/autenticación, validación única, ID de mensaje, cola y ACK con significado definido.
2. **Navegación correcta:** filtros por host/ruta, extracción de destino por app, deduplicación solo tras éxito y respaldo de apertura visible.
3. **Conexión fiable:** puerto anunciado, estado real del servidor, aplicación de rol/configuración y reconexión.
4. **Optimización medida y UX:** descubrimiento acotado, energía/ciclo de vida, release optimizado y simplificación de pantalla.

## Validación pendiente

Los 20 tests existentes cubren parseRawString y un round-trip JSON; no cubren entrega TCP, descubrimiento, accesibilidad, estados del servicio ni permisos. Añadir casos de regresión y probar en dos teléfonos:

- Inicio del receptor con puerto ocupado; cambiar puerto mientras está iniciado.
- Baliza que anuncia 9999 cuando A conserva 8888; IP alta en la subred real; baliza no recibida.
- Entrega procesada con ACK perdido; dos destinos enviados rápidamente; envío inmediato al iniciar B.
- Captura con B desconectado y recuperación dentro de 60 segundos.
- Maps con campos origen/destino, contenido antiguo durante carga y apertura manual después de Uber/Yango.
- Cambiar rol con receptor/accesibilidad activos; chooser con SendUb instalado.
- geo:-16,-68, coordenadas JSON fuera de rango, enlace corto y Plus Code literal en ruta /dir/.
- Android 14+ bloqueado/desbloqueado; denegar overlay/notificaciones; matar proceso y volver a conectar red.
- Trayecto prolongado con pantalla apagada: medir consumo, latencia, reintentos y entregas perdidas.

No se implementaron estas correcciones ni se ejecutaron estos escenarios.
