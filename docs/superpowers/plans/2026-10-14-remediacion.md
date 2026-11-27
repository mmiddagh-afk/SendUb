# SendUb 2.0 — implementación de la auditoría

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development. Ejecución paralela autorizada expresamente; cada agente tiene propiedad de archivos no solapados.

**Goal:** aplicar los 12 hallazgos y las mejoras de conexión, seguridad, captura, UX y release, con tests ejecutados.

**Architecture:** un secreto aleatorio de 256 bits transferido físicamente entre los teléfonos mediante QR/código largo permite cifrar y autenticar cada solicitud/respuesta con AES-GCM. Mensajes v2 correlacionados y fechados, ID estable en reintentos, aceptación duradera antes de ACK y consumidor serial. La captura es específica de destino y se abstiene ante ambigüedad. Configuración explícita, estado real del listener y descubrimiento autenticado/acotado.

**Tech Stack:** Kotlin, Compose Material3, coroutines, Android Keystore, Java crypto AES/GCM, JUnit4; ZXing para lectura/generación QR.

## Global Constraints
- Paquete com.sendub.app; minSdk26 y targetSdk34 conservados.
- Todos los comandos shell se ejecutan con rtk; no tocar claves de firma ni mostrar secretos.
- Usuario pidió aplicar cambios, subagentes en paralelo y tests al final: reemplaza la instrucción histórica de no Gradle/tests.
- Sin protocolo antiguo inseguro; actualizar A y B y emparejarlos nuevamente.
- Sin commits/push de agentes; integrar cambios en el checkout actual sin sobrescribir archivos de otro agente.
- No prometer autoapertura o conexión Android Auto solo a partir de ACK/PING.
- Datos de navegación/secretos fuera de logs y backups; no recuperar enlaces a hosts/redes arbitrarias.

## Contratos de integración
- PairingStore.key(context): ByteArray?; generate(context): String; importCode(context, code): Boolean; exportCode(context): String?; clear(context); fingerprint(context): String?; readPrivate(context,name): String?; writePrivate(context,name,value:String?): Boolean.
- TcpClient(pairingKey: ByteArray, connectTimeoutMs:Int=1200, readTimeoutMs:Int=1500).ping(host,port): Result<Long>; sendPayloadWithRetry(host,port,payload,maxRetries:Int=2,initialBackoffMs:Long=150,messageId:String=UUID): Result<String>; sendPayload(host,port,payload,messageId:String=UUID): Result<String>.
- TcpServer(port:Int=8888, pairingKey:ByteArray, onPayload:suspend (String,NavigationPayload)->Boolean); serverState: StateFlow<NetworkServerState>; start(); stop(). ACK solo después de onPayload=true. Estado NetworkStatus = STOPPED, STARTING, LISTENING, ERROR; NetworkServerState(status,message).
- UdpDiscoveryBeacon(tcpPort:Int=8888); start(gatewayHint:String?=null); stop(). DiscoveryEngine.autoDiscover(context,tcpPort:Int=8888): DiscoveredDevice? obtiene clave de PairingStore, confirma ping y puerto anunciado; solo interfaces reales, concurrencia/plazo limitados.
- ReceiverService.isServiceRunningFlow: StateFlow<Boolean>; statusFlow:StateFlow<String>; startService(context); stopService(context); toggleService(context). Modo sender detiene receptor; cambio de puerto/clave reinicia solo si estaba activo.
- SenderDispatcher.dispatch(context,payload,onResult:(Result<String>)->Unit={}); retryLast(context,onResult); statusFlow:StateFlow<String>; describe(payload). Comprueba rol/clave/configuración, serializa envíos, guarda último fallo cifrado.

## Trabajo paralelo y controles
### T1 — transporte / confianza / descubrimiento (agente network)
Archivos: TcpNetworkBridge.kt; nuevos SecureProtocol.kt y PairingStore.kt; tests SecureProtocolTest.kt, TcpNetworkBridgeTest.kt y DiscoveryPolicyTest.kt.
- [x] Tests de rechazo de clave errónea, tampering, plaintext, fechas inválidas y respuesta de otra solicitud; red real loopback para ping/ACK/reintento/bind.
- [x] Frames acotados, plazo absoluto y cierre de sockets al cancelar; máximo clientes activos; probe/baliza no equivalen a autenticación.
- [x] Descubrimiento conserva puerto anunciado, verifica receptor con clave, usa red real, termina con primer éxito y plazo global.
- [x] Reportar APIs reales y pruebas a coordinador; no editar servicio/UI/parser.

### T2 — extracción / enlaces / accesibilidad (agente capture)
Archivos: IntentParserHelper.kt, SenderInterceptorActivity.kt, SendUbAccessibilityService.kt; nuevos NavigationLinkResolver.kt y DestinationCapturePolicy.kt; tests respectivos.
- [x] Primero reproducir enteros/rango/PlusCode /dir/ y bloqueo tras fallo; escribir casos origen/destino/ambigüedad y enlace no permitido.
- [x] Validación única, campos/rangos/longitud; enlaces cortos HTTPS allowlist, DNS público, redirecciones/tiempo acotados en IO.
- [x] Captura por identificadores de destino, estabilidad, paquete activo y rol; éxito confirma dedup, fallo la libera; sin BACK ante incertidumbre.
- [x] Interceptor consulta rol y resuelve en scope no ligado a su Activity; no almacenar ni loguear URI completo.

### T3 — configuración / UX (agente ui)
Archivos: MainActivity.kt; nuevos archivos UI/políticas de configuración y tests. Usa los contratos anteriores.
- [x] Configuración validada aplicada explícitamente (IP/puerto); cambiar rol detiene receptor, cambiar puerto/clave reinicia listener si correspondía.
- [x] Emparejamiento QR/código, pausar captura, reintentar último fallo, diagnóstico mínimo y permisos por rol; estados del servidor/entrega reales.
- [x] Heartbeat visible-lifecycle, conservar borradores y fuentes/tamaños accesibles; separar tarjetas y evitar pantalla monolítica.
- [x] No editar dependencia/manifest: solicitar al coordinador Camera/ScanActivity y ZXing.

### T4 — entrega durable / servicio / Android / release (coordinador)
Archivos: ReceiverService.kt, SenderDispatcher.kt, AndroidManifest.xml, accessibility_service_config.xml, Gradle/ProGuard; nuevos DeliveryInbox.kt y pruebas.
- [x] Inbox cifrado y acotado, dedup persistente y consumidor instalado antes de listener; persistencia confirmada antes de ACK.
- [x] Estado de bind real, baliza solo LISTENING, recuperación al reiniciar; quitar dataSync y wake lock de 24h, mantener wake lock corto al procesar.
- [x] Respaldo durable por notificación con botón Abrir, permisos explícitos y texto sin falsa promesa; excluir interceptor propio en chooser/fallback.
- [x] Filtros web separados, backups deshabilitados y permiso QR; versión2.0, R8/shrinkResources y keeps mínimos.

### T5 — revisión y verificación integrada
- [x] Ejecutar baseline `rtk proxy .\gradlew.bat :app:testDebugUnitTest --console=plain`, y pruebas de regresión antes de fixes cuando sea posible.
- [x] Después de integrar, `rtk proxy .\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:lintDebug --console=plain`.
- [x] Revisar con subagente independiente (especificación + calidad, seguridad/concurrencia).
- [x] `rtk proxy .\gradlew.bat :app:assembleRelease :app:testReleaseUnitTest --console=plain`; medir tamaño release frente al APK existente de10.427.749 bytes sin asumir mismo código.
- [x] Resolver todos los fallos reales, documentar límites de pruebas Android/Auto sin dispositivo y cobertura por hallazgo; git diff --check.

## Validación de dispositivo pendiente
La compilación y los tests JVM no prueban OEM/Android Auto ni acceso de cámara, Keystore real, accesibilidad y permisos. Documentar pruebas manuales: QR entre A/B, ruta real con origen/destino, retransmisión de ACK, sin notificaciones, puerto ocupado, rotación/cambio de rol, pantalla apagada y consumo en trayecto.

## Resultado de ejecución — 14 de octubre de 2026
T1–T5 implementados con tres agentes en paralelo y revisión independiente. Baseline20 tests; siete nuevas regresiones del parser fallaron antes de los fixes. Verificación final86 tests por variante debug/release, cero fallos, compilación debug/release y Lint0errores/12avisos. Firma v2 verificada y mismo certificado que APK anterior; deliverable1.476.031 bytes. Pruebas físicas pendientes por ADBsin dispositivos. No commits/push. Detalles y límites en docs/MIGRACION_2.0.md.
