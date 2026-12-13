# Android v2: aviso de pago con sonido y vibración (#79)

Épica: #73 (Apps móviles: Android) · 11 de diciembre de 2026

## Qué se implementó

La app Android nativa (`app/`, paquete `com.example.appapy`) avisa el pago **solo cuando el servidor lo confirma**:

1. `ChargeActivity` teclea el monto y `GeneratingQrActivity` crea el cobro con
   `POST /api/charges`; el servidor responde con el QR real de Pey.
2. `QrActiveActivity` muestra el QR y consulta el estado del cobro:
   primera consulta inmediata al abrir y luego cada **2 segundos**
   (`POLL_INTERVAL_MS`). Antes el intervalo era de 4 s, lo que no garantizaba
   el aviso en menos de 3 segundos del criterio de aceptación.
3. Al recibir `PAID` del servidor pasa a `PaidActivity`, que muestra el monto
   confirmado por el servidor (`total_received`, no el tecleado) y reproduce
   el aviso **una sola vez** (guarda `payment_feedback_played`):
   - sonido: `ToneGenerator` (tono de confirmación), si el ajuste de sonido
     de Configuración está activo (`AppData.isSoundEnabled`);
   - vibración: `Vibrator`/`VibratorManager`, patrón 100 ms–60 ms–130 ms, si
     el ajuste de vibración está activo (`AppData.isVibrationEnabled`);
   - la animación de la marca respeta el ajuste de animaciones del sistema.
4. Botones «Nuevo cobro» (vuelve al teclado de cobro) y «Inicio».
   Si el cobro vence, `ExpiredQrActivity` ofrece verificar el pago de nuevo o
   crear otro QR.

La PWA/web (`untitled/src/main/resources/app.js`) sigue el mismo flujo:
consulta cada 2 s (`startChargePolling`), y `playPaymentFeedback()` suena con
WebAudio y vibra con `navigator.vibrate`, con interruptores de sonido y
vibración en la pantalla de pago. El `AudioContext` ahora es compartido y se
desbloquea con el primer toque (`pointerdown`): Safari/iOS deja suspendido un
contexto creado sin gesto del usuario, así que el aviso sonaba solo en
algunos navegadores.

## Criterios de aceptación (#79)

| Criterio | Estado |
|---|---|
| Pago real de $0.01 → suena y muestra «Pago recibido» en <3 s | El peor caso por diseño es ~2 s + la latencia de una consulta. **Pendiente la prueba en un teléfono físico con un pago real** (este entorno no tiene credenciales de Pey ni dispositivo ADB); si al probarla falla, el issue se reabre, igual que en #161. |
| Si se corta la conexión y vuelve, no se pierde el aviso | Cumplido por diseño: el polling no se detiene ante errores. Android muestra el aviso de red y el botón «Reintentar» mientras el bucle sigue consultando; la web muestra «seguiremos consultando» y reanuda sola. Al volver la conexión se detecta `PAID`/`EXPIRED` del servidor. |
| Nada en la app marca un cobro como pagado | Cumplido: en Android (`QrActiveActivity`) y en la web (`refreshActiveCharge`) el estado `PAID` solo llega de `GET /api/charges/{id}`; el único lugar que escribe `PAID` es el backend, al procesar el webhook firmado de Pey (`BackendService`). |
| Nota de implementación en `docs/implementacion/` | Este documento. |

## Canal de avisos (SSE) frente a consulta continua

Los contratos de Hackton-2026 (`specs/001-backend-mvp/contracts/canal-avisos.md`)
definen un canal SSE `GET /api/cobros/{id}/eventos`, implementado en el backend
Python de ese repositorio. El backend Java de **este** repositorio (`untitled/`)
no expone ese endpoint SSE: el aviso se implementa con la consulta continua
cada 2 s, que actúa a la vez como canal y como respaldo ante cortes. Adoptar el
SSE aquí requiere exponer el endpoint en `ApiServer` (con el límite de canales
y los eventos `estado`/`pago`/`vencido`/`fin` del contrato) y un cliente SSE en
Android; es trabajo adicional al alcance de esta integración.

## Relación con #161

El doble toque en una tecla del teclado de cobro en Safari (iPhone) ya estaba
corregido en el código de este repo (`button { touch-action: manipulation }`
en `hakaton.css`, viewport sin `user-scalable=no` ni `maximum-scale`, teclas
como `<button data-key>`), y el issue #161 ya estaba cerrado en Hackton-2026
(PR #200). Lo que faltaba aquí era la prueba de regresión: se agregó
`PwaDoubleTapZoomTest` en el backend, que también guarda el intervalo de 2 s
del aviso (#79).

## Verificación (11 dic 2026)

- Backend: `gradlew -p untitled test --tests "org.example.PwaDoubleTapZoomTest"`
  → 2 pruebas correctas.
- `node --check untitled/src/main/resources/app.js` → correcto.
- Android: `:app:testDebugUnitTest :app:assembleDebug` → correcto.
- WebView: `:app:assembleDebug` (desde `untitled/android`) → correcto.
- `apksigner verify` correcto en ambas APK exportadas en la raíz del workspace:
  - `PagoFacil-debug.apk` (nativa) — SHA-256
    `787b0884f0ef12a73bd4da99a7ad14ebb61ef48268b983e9a1f6f47a458dafc3`
  - `PagoFacil-WebView-debug.apk` — SHA-256
    `053ce762e6d3bbdad8a320dc5cedf16de4bd7a60a657cda16ae072ea5c3d6304`
- No se instaló en un dispositivo físico (sin ADB en este entorno): la prueba
  del pago real de $0.01 queda como QA pendiente, junto con TalkBack.
