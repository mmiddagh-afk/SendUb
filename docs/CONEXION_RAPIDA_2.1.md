# Conexión rápida · SendUb 2.1

Diseño aprobado por el usuario el 14/10/2026. Protocolo privado v2 sin cambios:
la actualización desde 2.0 conserva el emparejamiento.

## Uso

1. En B elige «Recibe destinos» y pulsa **Preparar receptor**. Crea una clave
   solamente si no existe; una clave ilegible o inválida no se sustituye.
2. Se muestra el **QR y código privado**. A puede escanearlo; alternativamente pulsa
   **Copiar código** y transfiérelo de forma privada a A.
3. En A elige «Envía destinos» y **Escanear QR** o **Pegar código y conectar**.
   Se busca B, se autentica y se guardan IP y puerto automáticamente.
   Ambos teléfonos deben estar en la misma red local sin aislamiento de clientes.
4. Para emparejamientos existentes, **Conectar con B** repite la conexión sin
   cambiar la clave. Si la búsqueda falla, configura la IP en ajustes avanzados.

Si giras la pantalla o se recrea A durante la búsqueda, ésta se cancela sin
guardar una dirección parcial. Pulsa **Conectar con B** para reintentarlo.

La captura continúa siendo una decisión explícita mediante su interruptor.
Android exige autorizar notificaciones/accesibilidad/superposición manualmente.
Los controles ya autorizados y batería sólo aparecen en ajustes avanzados;
allí también están IP, puerto, mapa en B, prueba, regeneración y borrado.

## Privacidad y errores

- Sólo se lee o escribe el portapapeles tras pulsar el botón correspondiente.
- El código copiado está marcado como sensible para Android. Esto no impide
  que otras apps o teclados accedan al portapapeles cuando el sistema lo permite:
  no lo envíes a terceros y borra la copia después de emparejar.
- El secreto no se guarda en el estado de instancia, ni en diagnósticos.
- Un cambio de rol, clave, revisión privada o cancelación invalida la conexión
  pendiente. No se guarda una dirección sin autenticación ni se reporta éxito
  si falla el almacenamiento.

## Verificación

QuickSetupPolicyTest cubre generación sólo por ausencia, conservación de clave,
fallos de lectura/validación, autenticación, direcciones inválidas, guardas de
vigencia, fallo al guardar y propagación de cancelación.

Pendiente en dispositivos reales: escaneo QR, portapapeles, permisos, red local
y apertura de mapas. La incidencia anterior «B conectado pero no abre mapas»
no se declara resuelta por esta simplificación del emparejamiento. Usa **Abrir
último destino** para comprobar el respaldo manual y conserva el estado de
entrega/recepción para diagnosticarla.

### Resultado local verificado

```
rtk proxy .\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:lintDebug :app:assembleRelease :app:testReleaseUnitTest --console=plain
```

- BUILD SUCCESSFUL; 100 tests debug y 100 release, sin fallos ni errores.
- Lint: 0 errores y 12 avisos existentes. Se corrigió la indentación señalada
  en la primera ejecución; no se deshabilitó el control.
- APK: `E:\Webs Uber\SendUb\SendUb-2.1-release.apk`, versión 2.1/code4,
  1.481.528 bytes. Firma v2 verificada y mismo certificado que 2.0.
- SHA-256: `048d79e2117db99ef1c149bbd405cd2f0140c87eccc373e3c8f4bacf9fa697e5`.
- Revisión independiente sin bloqueadores confirmados. ADB sin dispositivos:
  no se ejecutaron pruebas de interfaz ni pruebas físicas en dos teléfonos.
