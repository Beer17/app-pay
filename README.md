# Pago Fácil — App Android + Backend Java

Aplicación de cobro por QR CoDi (Pey) para pequeños negocios. El backend expone una API REST en Java; la app Android nativa (Kotlin) se conecta a esa API para autenticar, crear cobros y consultar su estado en tiempo real.

## Estructura del repositorio

```text
.
├── app/                          ← App Android nativa (Kotlin, Activities)
│   ├── build.gradle.kts
│   └── src/main/java/com/example/appapy/
│       ├── ApiClient.kt          ← Cliente HTTP (OkHttp + Moshi)
│       ├── LoginActivity.kt      ← Login real contra el backend
│       ├── RegisterActivity.kt
│       ├── DashboardActivity.kt  ← Resumen del día desde la API
│       ├── ChargeActivity.kt     ← Teclado de cobro
│       ├── GeneratingQrActivity.kt ← Llama a POST /api/charges
│       ├── QrActiveActivity.kt   ← Muestra QR real + polling de estado
│       ├── PaidActivity.kt       ← Monto confirmado por el servidor
│       ├── HistoryActivity.kt    ← Historial desde la API
│       ├── SettingsActivity.kt   ← Logout real (invalida token)
│       └── AppData.kt            ← Preferencias de UI locales
│
└── untitled/                     ← Backend Java + Web UI
    ├── build.gradle.kts
    ├── src/main/java/org/example/
    │   ├── Main.java             ← Punto de entrada del servidor
    │   ├── ApiServer.java        ← Rutas HTTP y CORS
    │   ├── BackendService.java   ← Lógica de negocio
    │   ├── Database.java         ← H2 con schema auto-migrante
    │   ├── PeyClient.java        ← Cliente real de api.pey.mx
    │   ├── PeyGateway.java       ← Interfaz (facilita pruebas)
    │   ├── PeyWebhookVerifier.java
    │   └── ApiException.java
    ├── src/main/resources/       ← Web UI (SPA vanilla JS)
    │   ├── index.html
    │   ├── app.js
    │   └── *.css / logo.svg
    ├── src/test/                 ← Tests de integración Java
    └── android/                  ← App WebView (carga la Web UI)
```

---

## Requisitos previos

| Herramienta | Versión mínima |
|---|---|
| JDK | 17 |
| Android SDK | platform-tools + platforms;android-35 + build-tools;35.0.0 |
| Variables de entorno | `JAVA_HOME`, `ANDROID_HOME` |

---

## Correr el backend localmente

```powershell
cd untitled
.\gradlew.bat run
```

El servidor queda en `http://127.0.0.1:8080`.  
La Web UI está disponible en esa misma URL en el navegador.

### Variables de entorno opcionales

| Variable | Descripción | Defecto |
|---|---|---|
| `PAGO_FACIL_HOST` | Interfaz de escucha | `127.0.0.1` |
| `PAGO_FACIL_PORT` | Puerto HTTP | `8080` |
| `PAGO_FACIL_ENV` | Entorno; `production` exige PostgreSQL | desarrollo |
| `PAGO_FACIL_DB_PATH` | Ruta base de H2, usada si no se configura PostgreSQL | `data/pagofacil` |
| `PAGO_FACIL_DATABASE_URL` | URL JDBC `jdbc:postgresql://host:puerto/base?sslmode=require` | — |
| `PAGO_FACIL_DATABASE_USER` | Usuario de la base PostgreSQL | — |
| `PAGO_FACIL_DATABASE_PASSWORD` | Contraseña de la base; solo como secreto del servidor | — |
| `PAGO_FACIL_CORS_ORIGINS` | Orígenes CORS separados por comas | Ver `ApiServer.java` |
| `PEY_API_KEY` | API key de Pey (producción) | — |
| `PEY_WEBHOOK_SECRET` | Secreto Standard Webhooks de Pey | — |

> Sin `PEY_API_KEY`, el endpoint `POST /api/charges` responde `503`. Esto es intencional.

### Conectar el backend con Supabase

1. En Supabase, abre **Connect** y copia el host, puerto, base de datos y usuario de la modalidad de conexión adecuada para tu servidor (directa o pooler). No compartas la contraseña en el chat ni la guardes en el repositorio.
2. Configura los secretos del servicio backend: `PAGO_FACIL_DATABASE_URL` con formato `jdbc:postgresql://<host>:<puerto>/<base>?sslmode=require`, `PAGO_FACIL_DATABASE_USER` y `PAGO_FACIL_DATABASE_PASSWORD`. La contraseña va en su propia variable, nunca dentro del URL. El servidor agrega `sslmode=require` si se omite y rechaza modos que permitan conexiones sin cifrar.
3. Configura `PAGO_FACIL_ENV=production` en el despliegue. Si falta la configuración PostgreSQL, el backend se detiene en vez de iniciar por error una H2 local.
4. Reinicia el servicio y revisa sus logs de arranque; `Database.fromEnvironment()` abre la conexión y prepara el esquema antes de iniciar la API.

La conexión es JDBC directa desde el backend: no se usa una clave `anon`/`service_role`, ni se incluye ninguna credencial en Android. El esquema se crea/actualiza al iniciar, pero los datos que ya existan en una H2 local **no se copian automáticamente** a Supabase; respalda y migra esos datos por separado antes de cambiar producción. `sslmode=require` cifra el tráfico, pero no valida por sí solo la identidad del servidor; para una verificación estricta configura `sslmode=verify-full` con el certificado raíz indicado por Supabase.

### Correr los tests del backend

```powershell
cd untitled
.\gradlew.bat test
```

---

## Compilar la app Android nativa (`app/`)

La app apunta al backend mediante `PAGO_FACIL_API_BASE_URL`.

**Emulador** (usa `10.0.2.2` que apunta al `localhost` del host):
```powershell
# El defecto ya es http://10.0.2.2:8080 — compilar sin propiedad extra
.\gradlew.bat :app:assembleDebug
```

**Dispositivo físico** (apuntar a la IP de tu máquina en la red local):
```powershell
.\gradlew.bat :app:assembleDebug -PPAGO_FACIL_API_BASE_URL=http://192.168.1.X:8080
```

**Producción** (requiere HTTPS):
```powershell
.\gradlew.bat :app:assembleRelease -PPAGO_FACIL_API_BASE_URL=https://api.tu-dominio.example
```

APK generado en `app/build/outputs/apk/debug/app-debug.apk`.

Instalar en dispositivo:
```powershell
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

---

## Compilar la app WebView (`untitled/android/`)

Esta app carga la Web UI como asset local y usa el backend vía HTTPS.

```powershell
.\untitled\gradlew.bat -p untitled\android :app:assembleDebug -PPAGO_FACIL_API_BASE_URL=https://api.tu-dominio.example
```

`PAGO_FACIL_API_BASE_URL` es opcional al compilar, pero es obligatorio para conectar la WebView con el backend. La URL debe ser HTTPS y accesible desde el dispositivo; el APK incluido en esta entrega se compiló sin URL y sirve para revisar la interfaz, no para iniciar sesión ni ejecutar operaciones API.

---

## API endpoints

| Método | Ruta | Descripción |
|---|---|---|
| `GET` | `/api/health` | Estado del servicio |
| `POST` | `/api/auth/register` | Crear cuenta |
| `POST` | `/api/auth/login` | Iniciar sesión |
| `GET` | `/api/auth/me` | Usuario autenticado |
| `POST` | `/api/auth/logout` | Cerrar sesión |
| `PUT` | `/api/auth/password` | Cambiar contraseña autenticado; conserva la sesión actual e invalida las demás |
| `GET` | `/api/accounts` | Listar perfiles de cobro del usuario |
| `POST` | `/api/accounts` | Crear perfil de cobro |
| `PUT` | `/api/accounts/{id}/default` | Elegir perfil predeterminado |
| `DELETE` | `/api/accounts/{id}` | Eliminar perfil sin cobros asociados |
| `GET` | `/api/charges` | Listar cobros con paginación, búsqueda, estado, fechas y perfil |
| `POST` | `/api/charges` | Crear cobro + QR Pey, asociado a perfil/campaña opcional |
| `GET` | `/api/charges/{id}` | Detalle de un cobro |
| `DELETE` | `/api/charges/{id}` | Cancelar cobro PENDING |
| `GET` | `/api/reports/daily` | Corte por fecha, zona horaria IANA y perfil opcional |
| `GET/POST` | `/api/coupons/campaigns` | Consultar/crear campañas de cupones |
| `PUT` | `/api/coupons/campaigns/{id}/deactivate` | Evitar nuevas emisiones de una campaña |
| `GET` | `/api/public/coupons/{token}` | Ver una promoción emitida, sin datos del cliente |
| `POST` | `/api/coupons/issues/{token}/redeem` | Registrar un canje único por el negocio emisor |
| `GET` | `/api/premium` | Consultar plan e interés persistido |
| `POST` | `/api/premium/interest` | Solicitar información; no inicia suscripción/cobro |
| `POST` | `/api/assistant/messages` | Respuestas FAQ para Premium activo (20 por hora) |
| `POST` | `/api/webhooks/pey` | Webhook de pago de Pey |

---

## Notas de producción

Antes de exponer a Internet:
- Configurar PostgreSQL/Supabase y realizar una migración versionada de esquema/datos; el backend ya admite PostgreSQL, pero no migra automáticamente los archivos H2 locales
- TLS terminado en proxy/gateway (el servidor no incluye TLS)
- `PEY_API_KEY` y `PEY_WEBHOOK_SECRET` en variables de entorno del servidor, nunca en el repo
- Rate limiting, auditoría, política de privacidad, revisión regulatoria CoDi
- Release APK firmado (`signingConfigs` en `build.gradle.kts`)

---

## Bitácora de trabajo UX/UI y APKs

Registro de los cambios y verificaciones realizados para esta entrega (4 de diciembre de 2026). Los APK aquí indicados son compilaciones debug para pruebas, no versiones de producción.

### Cambios anotados

- **Estados y recuperación:** se añadieron mensajes y reintentos para el resumen del dashboard y el historial; los datos no disponibles se muestran como `—` en vez de ceros. Si la creación de un cobro queda en un resultado incierto, la acción lleva al historial para evitar repetir el cobro a ciegas; los reintentos conservan los datos del cobro.
- **Resumen e importe:** el historial y el dashboard calculan los cobros pagados del día. El teclado de cobro acepta centavos explícitos y permite volver a editar un importe recibido al reintentar.
- **Accesibilidad y celular:** se añadieron regiones de anuncios accesibles, descripciones para controles, objetivos táctiles mayores, foco visible en web y soporte de movimiento reducido. Se mejoraron los mensajes accesibles de carga, error y conectividad.
- **Confirmación de pago:** se incorporaron animación y opciones de sonido/vibración con respeto a la preferencia de movimiento reducido. El sonido usa recursos de plataforma/sintetizados; no se añadió un asset de marca con licencia.
- **Diseño pendiente:** la base visual existente se conserva. La identidad final (logo y tipografía aprobados) y los mockups de Figma para landing, login, dashboard, cobro y corte siguen pendientes de definición/aprobación.

### Verificación y artefactos

- `node --check untitled\src\main\resources\app.js`: correcto.
- Gradle `:app:testDebugUnitTest :app:assembleDebug`, usando el wrapper de `untitled/` desde la raíz del proyecto: pruebas y compilación debug correctas.
- Gradle `:app:assembleDebug`, usando el wrapper de `untitled/android/` desde la raíz del proyecto: compilación debug de WebView correcta.
- La verificación de firma con `apksigner verify --verbose` terminó correctamente para ambas APK.
- APK nativa: [`app-debug.apk`](app/build/outputs/apk/debug/app-debug.apk) — SHA-256 `6FBE32CD508DCF44A564D29561B35C3F9AFB69B504AF14C6930521772B45DBA1`.
- APK WebView: [`app-debug.apk`](untitled/android/app/build/outputs/apk/debug/app-debug.apk) — SHA-256 `7F9E8E4E4313BAED3E7F42BBC46F54BD3ECB0A47C8720E4ADE42C57E7E10ECCC`.
- No se instaló ni probó en un dispositivo: ADB no detectó ningún dispositivo conectado. La auditoría formal con TalkBack/VoiceOver/NVDA queda pendiente.

### Pendientes conocidos

- Completar la revisión de textos y criterios de aceptación de todos los estados por flujo, y validar accesibilidad en dispositivos/lectores de pantalla.
- Incorporar, si se aprueba, el asset final de sonido con autoría, licencia y enlace; completar identidad visual y mockups de diseño.
- Los cobros reales requieren credenciales de Pey y la configuración del webhook; los perfiles internos no son cuentas bancarias ni reemplazan la configuración de liquidación de Pey.

### Funciones adicionales revisadas e integradas

- **#30 Registro/inicio de sesión — integrado:** el cliente web usa el backend de autenticación existente; las pruebas cubren registro, acceso autenticado y aislamiento por usuario.
- **#39 Historial y corte — integrado:** el historial consulta API con estado, texto, rango de fechas, perfil, paginación y total filtrado. El corte agrega pagos confirmados usando la fecha local y la zona horaria elegida.
- **#127 Varias cuentas — integrado como perfiles de cobro:** crear, elegir predeterminado y eliminar perfiles no asociados a cobros; el cobro registra el perfil seleccionado. No se piden datos bancarios.
- **#129 Cupones — flujo funcional:** campañas del negocio, selección al crear cobro, emisión tras webhook firmado, página pública con términos y vencimiento, y canje único por el propietario. El negocio debe definir términos y validar sus obligaciones legales antes de publicar.
- **#40 Premium — integración parcial real:** el plan/estado se guarda por usuario y la CTA registra una solicitud de información. Precio, suscripción, cobro y activación quedan pendientes de aprobación comercial y proveedor de pagos.
- **#93 Asistente — integración parcial real:** acceso condicionado a plan Premium activo, límite de 20 mensajes por hora y respuestas FAQ predefinidas. No se conecta a un modelo externo ni almacena el contenido de preguntas; activar Premium requiere un proceso de suscripción no implementado.

### Verificación de esta entrega

- `.\untitled\gradlew.bat -p untitled test`: suite de integración completa correcta, incluidos permisos de perfiles, filtros/paginación, corte horario, emisión/canje idempotente, cancelaciones, gating Premium y límite del asistente.
- `node --check untitled\src\main\resources\app.js`: correcto.
- `.\untitled\gradlew.bat -p . :app:testDebugUnitTest :app:assembleDebug`: correcto; se reportó una advertencia del Android Gradle Plugin sobre `compileSdk` 35.
- `.\untitled\gradlew.bat -p untitled\android :app:assembleDebug`: correcto; se reportó una advertencia del SDK XML.
- `apksigner verify --verbose`: ambas APK verificadas (la WebView informó avisos de metadatos `META-INF`, pero la firma v1/v2 fue verificada).
- APK WebView actualizada: [`app-debug.apk`](untitled/android/app/build/outputs/apk/debug/app-debug.apk) — SHA-256 `103824C66BE99D4083C8331DAD7E7C437A6EE7FA275E36DDB56006FD9CA845AC` (2.4 MB, sin URL de API configurada).
- APK Android nativa: [`app-debug.apk`](app/build/outputs/apk/debug/app-debug.apk) — SHA-256 `6FBE32CD508DCF44A564D29561B35C3F9AFB69B504AF14C6930521772B45DBA1` (8.6 MB; las funciones nuevas descritas aquí están en la WebView/backend, no en sus pantallas nativas).
- No se instaló en un dispositivo: no había dispositivo ADB conectado. Para probar flujos conectados en Android, recompila la WebView con una URL de backend HTTPS accesible y configura Pey/webhook para pagos reales.

En las siguientes tareas que afecten el proyecto, añadiré aquí una entrada con los cambios, las verificaciones ejecutadas y lo que quede pendiente.

### Bitácora — integración de Supabase (4 de diciembre de 2026)

- Añadí el driver PostgreSQL y configuración JDBC del backend por `PAGO_FACIL_DATABASE_URL`, `PAGO_FACIL_DATABASE_USER` y `PAGO_FACIL_DATABASE_PASSWORD`; TLS es obligatorio y `PAGO_FACIL_ENV=production` impide iniciar con H2 por accidente.
- Adapté el DDL para PostgreSQL conservando H2 en desarrollo local y agregué pruebas para validar configuración, TLS, separación de secretos y el fallback local.
- `javac --release 17` compiló `Database.java`. No pude ejecutar la suite Gradle: la configuración global apunta a un JDK 17 inexistente y Gradle 8.13/Kotlin DSL no acepta el JBR local `25.0.4.1`.
- Queda pendiente cargar los valores del proyecto en el gestor de secretos del servidor y comprobar una conexión real. No se modificaron las apps Android, por lo que no se generó una APK en esta tarea.
