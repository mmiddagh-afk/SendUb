# SendUb 2.0 — instalación, cambios y validación

## Actualizar ambos teléfonos

1. Instalar el APK **2.0** en A y B. La versión 1.1 no entiende el protocolo cifrado y no puede comunicarse con 2.0.
2. Con el vehículo detenido, elegir **B · Recibe destinos** en el teléfono del auto y generar un nuevo emparejamiento.
3. En **A · Envía destinos**, escanear el QR de B o escribir su código privado completo. Comparar la identidad mostrada en ambas pantallas. El código es un secreto de 256 bits, no un PIN corto; no compartirlo, guardarlo en notas ni publicarlo.
4. En B revisar/aplicar el puerto e iniciar receptor. En A buscar el receptor emparejado, revisar IP/puerto y pulsar **Aplicar configuración**. Ambos deben compartir una red local que permita tráfico entre clientes.
5. Habilitar notificaciones en B. La superposición es opcional; sin autoapertura, usar **Abrir destino** en la notificación o **Abrir último destino** dentro de SendUb.
6. Activar explícitamente la captura en A; viene pausada por seguridad. Accesibilidad es opcional para mapas con lanzamiento explícito. También puede compartirse un enlace/intento con SendUb cuando captura esté habilitada.
7. Mantener fecha/hora automáticas en ambos teléfonos: el protocolo rechaza mensajes demasiado antiguos o adelantados para limitar replays.

## Cambios implementados

| Auditoría | Corrección y evidencia automatizada |
|---|---|
| 1 · Confianza y privacidad | AES-256-GCM v2; PSK por QR/código; Android Keystore; ningún PING/ACK/payload en plaintext. Tests de clave errónea, ciphertext alterado y plaintext rechazado. |
| 2 · ACK / pérdida al arranque | Persistencia cifrada, acotada y sincronizada antes de ACK; consumidor instalado antes de listener. Tests de recuperación de inbox y rechazo por persistencia fallida. |
| 3 · Reintentos duplicados | ID estable, challenge nuevo por intento, dedup duradero. Test de sockets reales con ACK perdido y almacenamiento en disco: una apertura. Envíos seriales y acotados. |
| 4 · Enlaces | Filtros web separados por restricciones de ruta; hosts alineados con parser. Resolver HTTPS de enlaces cortos permitido, con DNS público fijado, TLS verificado y límites de redirección/tiempo. Tests de manifest y SSRF/redirecciones. |
| 5 · Captura incorrecta | Solo identificadores semánticos de destino, estabilidad y paquete verificado; abstención ante ambigüedad/truncado. Tests de origen, destino, hints y duplicidad de candidatos. |
| 6 · Dedup de fallos | Estados pendiente/entregado separados; solo éxito confirma dedup, fallo libera. Tests de reintento tras fallo. |
| 7 · Apertura de respaldo | Sin depender de pantalla completa ni prometer autoapertura; acción persistente y acceso manual a inbox. Launcher interno no exportado y mapas explícitos excluyen SendUb. |
| 8 · Puerto UDP | Parsear/validar puerto anunciado, autenticar mediante PING y completar IP/puerto juntos como borrador. Tests de anuncios válidos/puertos inválidos. |
| 9 · Estado real | Estado tipado del listener y baliza solo en LISTENING; error de bind visible. Test TCP con puerto ocupado. |
| 10 · Rol/configuración | Aplicación explícita de IPv4/puerto, detener receptor al cambiar rol y reiniciar listener si cambia puerto/clave. Capturas/reintentos vinculados a epoch; inbox vinculado a identidad y revalidado tras IO. Tests de política de configuración. |
| 11 · Parser | Validación única finitud/rangos/pares/longitud, coordenadas enteras, PlusCodes y destino /dir/ sin fallback al origen. Siete regresiones fallaron antes del fix y pasan después. |
| 12 · Límites de red | Frames acotados en ambas direcciones, deadline absoluto, cierre al cancelar y máximo de ocho clientes. Tests de cancelación y cierre de clientes activos. |

### Optimizaciones y UX

- Descubrimiento prioriza dirección guardada verificada y probe UDP; barrido de interfaces reales limitado a 512 candidatos, ocho workers y cinco segundos. El resultado no prueba conexión Android Auto.
- Heartbeat solo durante lifecycle visible, configuración aplicada en vez de escribir cada tecla y pantalla dividida en tarjetas legibles.
- Se eliminó wake lock de 24 horas y tipo dataSync; bloqueo corto de diez segundos durante procesamiento, baliza cada cinco segundos. El impacto en energía y recepción con pantalla apagada **no está medido**. Hay acceso opcional a ajustes de batería si falla durante Doze.
- Release con R8 y reducción de recursos; reglas keep globales retiradas. Tamaño medido se registrará en verificación; no confundir comparación entre versiones con un benchmark aislado de R8.
- Datos de rutas/secretos cifrados, URI completa fuera del JSON/logs, diagnóstico mínimo y backups/transferencia deshabilitados. Inbox retenido hasta 24 horas y purgado al acceder o cada hora mientras servicio corre. No se programó una ejecución de borrado con la app detenida.
- Commit privado fallido revierte el snapshot en memoria; si también falla rollback, se bloquea acceso privado hasta reparación/borrado explícito. No se puede confirmar entrega desde un valor que solo cambió en memoria.
- Las escrituras de rol, captura y configuración también revierten memoria ante commit fallido. Si falla el rollback, se desactivan captura/receptor y se requiere reconfigurar. El botón **Borrar emparejamiento y datos pendientes** repara almacenamiento privado tras confirmación sin borrar rol/IP/puerto.
- El borrado o cambio de identidad invalida escritores asíncronos mediante una revisión de almacenamiento, para que un trabajo anterior no repueble datos eliminados. Después de borrar, generar un **código nuevo** y actualizar A y B; no reutilizar un secreto antiguo con su historial de deduplicación eliminado.

## Decisiones y límites deliberados

- Accesibilidad **no ejecuta BACK automáticamente**: observar la app de conductor antes de Maps no demuestra quién abrió Maps. Es una decisión para no cerrar navegación manual. Los IDs y árboles reales de cada app/OEM deben validarse en dispositivos; si no identifica un destino inequívoco, no envía.
- La notificación y el botón manual ofrecen **el último destino**. Inbox procesa los mensajes aceptados en serie y conserva IDs para deduplicar; no es un historial de viajes navegable.
- ACK significa **aceptado y guardado en B**, no «Maps abrió», «Android Auto conectado» ni «ruta iniciada». Los bloqueos OEM pueden requerir un toque.
- Un scope de proceso sobrevive a finalizar una Activity, **no a la muerte del proceso**. La bandeja de B es durable; la resolución/envío de A en curso no tiene garantía de supervivencia a process kill. El último fallo ya persistido sí puede reenviarse.
- Se conserva minSdk26/targetSdk34 para no mezclar la remediación con migración de plataforma. Las advertencias de SDK/dependencias y compatibilidad de algunos checks Compose de Lint requieren una actualización de herramientas separada y pruebas físicas.
- Los esquemas HERE no soportados se retiraron del manifest para no capturar enlaces que la app no entiende. El fetch de enlaces cortos solo admite HTTPS y hosts explícitos, nunca URLs arbitrarias.

## Pruebas físicas pendientes (no hay dispositivos conectados por ADB)

- QR/cámara y Keystore real entre dos teléfonos; reinstalación, clave nueva y almacenamiento lleno/fallo de escritura.
- Puerto ocupado, cambio de rol/puerto/clave mientras se recibe o se resuelve un enlace, red perdida y cambio de IP.
- Uber/Yango/InDrive → Maps/Waze: verificar que el campo identificado es destino, no origen; captura pausada; abrir Maps manualmente justo después.
- Pantalla bloqueada/desbloqueada, denegar notificaciones/superposición, canales silenciados, mapas ausentes y selector sin SendUb.
- Matar procesos antes/después del ACK y antes/después de solicitar apertura; recuperación manual, sin reautoapertura de registros reclamados.
- Trayecto largo con pantalla apagada/Doze, varias redes Wi-Fi/hotspot, consumo de batería y latencia extremo a extremo.
- Android Auto conectado: confirmar que la app de mapas del teléfono B inicia realmente navegación en el vehículo.

## Verificación automatizada

Ejecutado sobre el código final:

```powershell
rtk proxy .\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:lintDebug :app:assembleRelease :app:testReleaseUnitTest --console=plain
```

- **BUILD SUCCESSFUL**. 86 tests debug y 86 release, cero fallos/errores en ambos.
- Lint debug: **0 errores, 12 avisos**. Permanecen avisos de herramientas/dependencias/SDK e iconos; algunos checks Compose no se ejecutan por incompatibilidad del registro de Lint con el stack actual. No es un análisis completo de todos los checks Compose.
- Revisión independiente de seguridad/concurrencia: hallazgos corregidos y revalidados estáticamente, sin nuevos accionables en ese alcance.
- APK release firmado con v2, certificado igual al APK anterior, **1.476.031 bytes (1,41 MiB)**. APK anterior existente: 10.427.749 bytes (9,94 MiB); reducción entre artefactos **85,85%**. No es comparación aislada de R8 porque cambiaron código y funcionalidades.
- APK entregable: [SendUb-2.0-release.apk](E:/Webs%20Uber/SendUb/SendUb-2.0-release.apk). El APK viejo se conserva intacto.
- `git diff --check`: sin errores; sin commits/push. ADB no detectó dispositivos.

La evidencia está en [tests debug](E:/Webs%20Uber/SendUb/app/build/reports/tests/testDebugUnitTest/index.html), [tests release](E:/Webs%20Uber/SendUb/app/build/reports/tests/testReleaseUnitTest/index.html) y [Lint](E:/Webs%20Uber/SendUb/app/build/reports/lint-results-debug.html). Tests JVM no verifican permisos, hardware, composición real ni comportamiento OEM; no se ejecutaron tests instrumentados por falta de dispositivo. Consumo/latencia extremo a extremo siguen sin medir.
