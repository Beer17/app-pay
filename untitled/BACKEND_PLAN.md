# Plan de trabajo del backend de PAGO FÁCIL

## Objetivo

Convertir el prototipo en una aplicación conectada a servicios reales, sin afirmar que un cobro está pagado hasta recibir una confirmación verificable del proveedor. La API inicial se ejecuta en Java; la base H2 añadida en esta primera fase es para desarrollo local, no para producción.

## Fases

1. **Fundación y API MVP — base implementada.** Persistencia local H2 para desarrollo, salud del servicio, registro/inicio/cierre de sesión, propiedad por usuario y consulta paginada de cobros. La confirmación de pago permanece bloqueada a eventos verificables del proveedor.
2. **Conectar la interfaz web y Android — integración de cobros implementada.** Login/registro, creación y consulta del estado de cobros, e historial usan la API. Android requiere `PAGO_FACIL_API_BASE_URL` como propiedad Gradle HTTPS; la app web servida por el backend usa el mismo origen.
3. **Integrar pagos reales — Pey CoDi conectado, pendiente de despliegue.** El backend solicita QR CoDi a Pey desde el servidor y valida webhooks firmados; faltan configurar secretos nuevos, publicar el endpoint HTTPS y verificar el flujo con la cuenta del titular. Pey no ofrece sandbox: una integración contra su API es producción y los pagos enviados a la cuenta de prueba indicada por Pey no se devuelven. No hacer pruebas reales sin autorización y usar montos pequeños.
4. **Cuentas y liquidación.** Definir integración autorizada para consultar/vincular cuentas o recibir liquidaciones. Si no existe un proveedor aprobado, quitar de la interfaz las promesas de vinculación o destino bancario.
5. **Funciones posteriores al MVP.** Añadir corte/reportes; después cupones y canjes, suscripciones Premium y asistente, cada uno con permisos, reglas, límites y protección de datos propios. La interfaz incluye un espacio reservado para Meta WhatsApp Cloud API y el área de chat; no se envían ni reciben mensajes todavía.
6. **Preparación de producción.** El backend ya admite PostgreSQL/Supabase por JDBC con TLS y credenciales externas; H2 sigue disponible para desarrollo. Antes de producción aún se requieren migraciones versionadas, traslado explícito de los datos H2 existentes, rate limiting, recuperación de cuenta, auditoría, copias de seguridad, monitoreo, política de privacidad y revisión regulatoria/contractual.

## Entrega iniciada en esta sesión

- `GET /api/health`
- `POST /api/auth/register`, `POST /api/auth/login`, `GET /api/auth/me`, `POST /api/auth/logout`
- `GET /api/charges?limit=50&offset=0`, `POST /api/charges`, `GET /api/charges/{id}`
- Las contraseñas se derivan con PBKDF2-HMAC-SHA256; las sesiones son tokens aleatorios de portador y solo se almacena su hash.
- Cada operación de cobros valida el propietario; los montos se validan en el servidor y los cobros nuevos quedan `PENDING` hasta recibir una confirmación verificable.

## Configuración local

- `PAGO_FACIL_HOST`: interfaz de escucha; por defecto `127.0.0.1` para desarrollo local.
- `PAGO_FACIL_PORT`: puerto HTTP; por defecto `8080`.
- `PAGO_FACIL_DB_PATH`: ruta base de H2; por defecto `data/pagofacil`.
- `PAGO_FACIL_DATABASE_URL`, `PAGO_FACIL_DATABASE_USER`, `PAGO_FACIL_DATABASE_PASSWORD`: conexión JDBC PostgreSQL, usuario y contraseña; el backend agrega/valida TLS (`sslmode`).
- `PAGO_FACIL_ENV=production`: exige que las variables PostgreSQL estén configuradas para evitar arrancar con H2 en producción.
- `PAGO_FACIL_CORS_ORIGINS`: orígenes permitidos separados por comas; no usar `*`.
- Android: compilar con `-PPAGO_FACIL_API_BASE_URL=https://api.tu-dominio.example`; este valor es la URL base de la API, no una credencial. El origen de WebView ya está permitido por defecto; si se define `PAGO_FACIL_CORS_ORIGINS`, incluir también `https://appassets.androidplatform.net`.
- `PEY_API_KEY`: API key de Pey, solo en el entorno del servidor; no guardarla en el repositorio ni en Android.
- `PEY_WEBHOOK_SECRET`: secreto Standard Webhooks configurado para esa API key en el portal de Pey.
- Meta WhatsApp Cloud API (pendiente): configurar en el servidor las credenciales de Meta (por ejemplo, `META_ACCESS_TOKEN`, `META_PHONE_NUMBER_ID`, `META_APP_SECRET` y `META_VERIFY_TOKEN`) y un webhook HTTPS público. Nunca incluir estos valores en el APK, JavaScript del cliente o repositorio.
- El servidor HTTP actual no debe exponerse directamente a Internet. Para producción se requiere HTTPS mediante un proxy/gateway endurecido y una base administrada.
- Supabase usa PostgreSQL directamente desde el backend; no se necesita ni se debe poner una clave `anon`/`service_role` en Android. La inicialización crea/actualiza el esquema, pero no importa datos H2 anteriores.

## Integración Pey actual

- `POST /api/charges` crea un QR en `https://api.pey.mx/codi/qr` y devuelve `peyQrId`, `qrString` y `qrImage` con estado inicial `PENDING`. Acepta `expiration` en segundos (360–86,400, o `0` para sin vencimiento; defecto 600) y `amount: null`/`0` para monto libre; las referencias CoDi se generan en el servidor.
- `POST /api/webhooks/pey` valida la firma Standard Webhooks y procesa `codi.qr.payment_received`; las entregas y transacciones repetidas son idempotentes. Los cobros de monto fijo solo cambian a `PAID` si el monto recibido coincide; un QR de monto libre acepta cualquier monto positivo confirmado por Pey.
- Sin `PEY_API_KEY` la creación de cobros falla cerrada con `503`; sin `PEY_WEBHOOK_SECRET` los webhooks no se aceptan. Las pruebas automáticas usan HTTP local simulado, no el servicio de producción.
- La clave `sk_live_` compartida en el chat debe revocarse en el portal y sustituirse por una nueva configurada de forma segura en el entorno del servidor.

## Criterios para cerrar el MVP

- La interfaz inicia sesión y muestra exclusivamente los datos persistidos del usuario autenticado.
- Registro, sesión, validación de montos, historial y aislamiento por cuenta están cubiertos por pruebas.
- Ningún flujo de cliente puede confirmar un pago; la recepción se implementa solo junto con el proveedor y la verificación de sus eventos.
- La operación de producción usa PostgreSQL, TLS, secretos gestionados y una política de retención/privacidad aprobada; falta validar la conexión con los valores del proyecto desplegado y completar migraciones versionadas/datos.