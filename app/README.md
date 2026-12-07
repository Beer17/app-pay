# Módulo `:app`

Este módulo contiene la aplicación Android con el flujo de cobro CoDi (demo UI).

## Pantallas

| Vista / pantalla | Activity | Layout |
|------------------|----------|--------|
| Inicio de sesión | `LoginActivity.kt` | `activity_login.xml` |
| Registro | `RegisterActivity.kt` | `activity_register.xml` |
| Dashboard / Inicio | `DashboardActivity.kt` | `activity_dashboard.xml` |
| Cobrar / Teclado | `ChargeActivity.kt` | `activity_charge.xml` |
| Generando QR | `GeneratingQrActivity.kt` | `activity_generating_qr.xml` |
| QR activo | `QrActiveActivity.kt` | `activity_qr_active.xml` |
| Pago recibido | `PaidActivity.kt` | `activity_paid.xml` |
| QR vencido | `ExpiredQrActivity.kt` | `activity_expired_qr.xml` |
| Error | `ErrorActivity.kt` | `activity_error.xml` |
| Historial / Corte | `HistoryActivity.kt` | `activity_history.xml` |
| Ajustes | `SettingsActivity.kt` | `activity_settings.xml` |

## Recursos de UI

- `res/values/colors.xml`: paleta principal (`bg_0`, `neon`, `blue`, `ok`, `verde`, etc.).
- `res/values/themes.xml`: tema oscuro base con acentos neón.
- `res/drawable/bg_screen.xml`: fondo degradado oscuro.
- `res/drawable/bg_panel.xml`: panel translúcido con borde.
- `res/drawable/bg_paid.xml`: fondo verde para pago recibido.
- `res/layout/partial_bottom_nav.xml`: navegación inferior (Inicio, Cobrar, Corte, Ajustes).

## Flujo demo

- `LoginActivity` es la pantalla launcher.
- El cobro navega: Cobrar -> Generando QR -> QR activo.
- Desde QR activo hay botones demo para simular Pago recibido, QR vencido o Error.
- Historial/Ajustes incluyen barra de navegación inferior.