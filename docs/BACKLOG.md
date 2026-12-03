# HomeClock — Backlog

Ideas y trabajo pendiente, en orden de interés. No es un compromiso de entrega:
sirve para no perder el contexto técnico de cada propuesta.

Estados: 💡 idea · 🔜 siguiente · 🚧 en curso · ✅ hecho
Tamaño orientativo: S (1 día) · M (2-3 días) · L (4-5 días)

Última revisión: 27/11/2026 (versión 1.3.1).

## 1. Varias ciudades guardadas con swipe de tiempo ✅ M

**Implementado:** lista de hasta 8 ciudades, paginador táctil en el bloque de
tiempo, puntos de posición, selección persistida y una sola petición a Open-Meteo
para todas las ciudades.

**Cómo quedó:**

- Ajustes → **Ciudades**: añadir con el buscador de `CitySearchClient`,
  seleccionar tocando la fila, reordenar con ↑/↓ y eliminar con confirmación.
  La primera es la ciudad por defecto.
- `cities_v2` guarda la lista y la clave seleccionada; `CityList`/`CityListCodec`
  migran desde `city/lat/lon` y mantienen el espejo para downgrade.
- `weather_cache_v2` guarda una entrada por ciudad con su timestamp; el merge
  conserva las ausentes y no escribe en fallo.
- `WeatherPager` usa `GestureDetector` + `ValueAnimator`, sin AndroidX, con
  resistencia en los extremos y tres páginas reutilizadas.
- Tests: modelo, codec, migración, cliente multi-ciudad, caché, repositorio,
  pager y `Prefs` con un `SharedPreferences` en memoria.

## 2. Primera ciudad detectada por IP ✅ S

**Implementado:** `IpLocationClient` consulta `ipwho.is` al abrir la app y
promueve la ciudad actual al primer puesto sin borrar ninguna. Si la ciudad ya
está guardada (misma clave o mismo nombre a ≤25 km) se reutiliza; si es nueva se
inserta delante. La lista sigue limitada a 8: si está llena se avisa y no se
añade. En Ajustes hay un botón **Usar mi ubicación** con el mismo comportamiento.

- Sin permisos ni ubicación de Android: el RG3205W no tiene proveedor de red ni
  `android.hardware.location`, así que se usa la IP pública.
- Hasta 3 intentos por arranque (0, 15 min, 2 h) solo con errores recuperables.
  No hay flag vitalicio: el siguiente arranque vuelve a intentarlo.
- Privacidad: el proveedor ve la IP pública y el `User-Agent`; no se envía la
  ubicación del dispositivo, ni la lista de ciudades, ni identificadores.
  Documentado en README.
- La ciudad detectada se puede editar, reordenar o borrar. Si se borra, no
  reaparece automáticamente hasta el siguiente arranque.
- En Ajustes solo se muestra la insignia **Actual**; “Por defecto” y
  “Detectada” se retiraron.

## 3. Detalle de partido en un modal ✅ L

**Implementado:** al tocar una fila se abre un `Dialog` con cabecera, pestañas
de resumen, alineaciones, estadísticas y TV; refresco en vivo y caché de
finalizados.

- 365Scores: eventos, alineaciones, estadísticas, estadio, árbitro y
  `tvNetworks`.
- RFEF/Celta: resumen básico y enlace a su fuente.
- El contrato diario valida el detalle con datos reales.

**Objetivo original:** tocar una fila de partido y abrir un modal con goles, tarjetas,
cambios, alineaciones, estadísticas, estadio y árbitro.

**Viabilidad (verificada contra la API real):**

- `Match.id` ya es el `gameId` de 365Scores y `sourceId` identifica la fuente.
- `GET https://webws.365scores.com/web/game/?gameId=<id>&langId=14&...` devuelve:
  - `events`: goles, tarjetas y sustituciones con minuto, jugador y tipo
    (`eventType.id` / `name`, ya en español: `Gol`, `Tarjeta amarilla`,
    `Substitution`...).
  - `members`: nombres y dorsales para resolver los `playerId` de los eventos.
  - `lineups` por equipo, `officials` (árbitro), `venue` y `topPerformers`.
- `GET .../web/game/stats/?games=<id>` devuelve estadísticas comparadas.
- Los partidos de RFEF y Celta no tienen este detalle: para ellos el modal
  mostraría lo básico (equipos, hora, marcador, competición) y, si existe, el
  enlace a la fuente.

**Comportamiento propuesto:**

- Fila clickable (feedback visual al pulsar).
- `android.app.Dialog` con layout oscuro propio, sin Material:
  cabecera con equipos, marcador y estado; línea temporal de eventos; secciones
  de alineaciones y estadísticas; pie con estadio y árbitro.
- Carga bajo demanda con estado de carga y error. Si el detalle falla, se sigue
  mostrando el resumen que ya tiene la app.
- Partido en vivo: refrescar el modal cada 20-30 s mientras esté abierto.
  Partido finalizado: cachear el detalle (los eventos ya no cambian).
- Ampliar el contrato diario y los fixtures con una respuesta de `/web/game/`.

**Riesgos:** API no oficial y sin documentación; parsear de forma tolerante y
no bloquear la pantalla principal si el detalle no responde.

## 4. Dónde ver cada partido en España ✅ S/M

**Implementado:** pestaña “Dónde ver” en el modal con emisoras de 365Scores,
guía curada por competición (temporada 2026/27) y búsqueda directa.

- `BroadcastCatalog` resuelve LaLiga, Champions, Premier, Copa, ACB, Euroliga,
  2ª Federación Femenina, selección, Copa de la Reina, Supercopa y Europa League.
- `cleanNetworkName` limpia nombres como “DAZN LaLiga (M55 O113)”.
- Aviso de derechos y enlace de búsqueda; sin scrapeo ni streaming no oficial.

**Objetivo original:** indicar en el detalle del partido (o en la fila) por dónde se
puede ver en España.

**Opciones valoradas:**

| Opción | Pros | Contras |
|---|---|---|
| Tabla propia por competición | Sin red, cero dependencias, control total | Los derechos cambian cada temporada y por jornada |
| Scrapear una guía (p. ej. futbolenlatv, BeSoccer) | Más preciso por partido | Sin API oficial, HTML frágil y posible bloqueo |
| Enlace a búsqueda (“dónde ver X vs Y”) | Siempre actualizado, cero mantenimiento | Menos integrado en la UI |

**Recomendación:** empezar por una tabla curada por competición (LaLiga,
Champions, Copa, ACB, Euroliga, selección) con la etiqueta “según competición”,
más un enlace de búsqueda como respaldo. 365Scores no incluye emisoras en el
detalle del partido. Revisar la tabla al inicio de cada temporada.

## 5. Configuración de equipos desde la app ✅ L

**Implementado:** lista editable de hasta 10 equipos, con búsqueda real en
365Scores, activar/desactivar sin borrar, alta por ID, equipos por defecto y
migración automática de los cinco IDs históricos más As Celtas.

- `TrackedTeam` guarda proveedor, ID de competidor, deporte, nombre, nombre
  corto, país, competición, logo y estado. La clave
  `provider:sportId:competitorId` distingue fútbol y baloncesto del mismo club.
- `TrackedTeamList` permite lista vacía, limita a 10, deduplica y expone
  `activeSignature()` para invalidar la caché cuando cambia la selección.
- `TrackedTeamCodec`/`teams_v1` con versión, migración desde la ausencia de
  clave, reparación de JSON roto y modo read-only para versiones futuras.
- `TeamSearchClient` usa `GET /web/search/?query=...`, filtra a fútbol y
  baloncesto, agrupa por deporte y resuelve la competición principal con
  `/web/competitions/`. `curated()` añade As Celtas sin red.
- As Celtas no existe en 365Scores: es una entrada `as-celtas` que activa o
  desactiva las fuentes RFEF y Celta. Si no está activa, no se consultan.
- `MatchesClient` recibe los IDs dinámicos y no hace red con la lista vacía.
  `MatchSource.isEnabledFor` filtra las fuentes y `MatchCache` v2 guarda la
  firma de equipos para no resucitar partidos de equipos borrados.
- `MainActivity` usa nombres cortos dinámicos, marca ambos lados si se
  enfrentan dos equipos seguidos, oculta el panel sin equipos y muestra solo
  las fuentes activas en el pie.
- Ajustes → **Equipos**: logo, nombre, competición/país, badge de deporte,
  checkbox Seguir, borrado con confirmación, contador, estados vacío/todos en
  pausa, búsqueda con debounce, añadir por ID y restaurar defaults.
- Tests: modelo, lista, codec, migración, parser dinámico, caché v2,
  repositorio con fuentes activas, búsqueda y contrato real de 365Scores.

**Nota de fuentes (14/11/2026):** la web de RFEF puede devolver “Error al
obtener los datos del servicio web” y dejar los selects de jornada vacíos. La
app conserva el último calendario cacheado y lo marca como caché; Celta sigue
funcionando con su `admin-ajax.php`.

**Nota de fuentes (23/11/2026):** desde el 23/11 la página de resultados exige
el parámetro `season` para renderizar el calendario. Sin él devuelve el error
anterior con todos los selects vacíos. `RfefClient` añade la temporada actual
(2026-2027 = 22, contando desde 2004-2005 y empezando en julio) y el contrato
diario usa la misma URL, así que también detecta si la RFEF vuelve a cambiar
el parámetro.

**Nota de fuentes (26/11/2026):** la RFEF puede devolver la página con la
jornada actual pero sin opciones en el select de jornadas, y su endpoint por
jornada responde “Error al obtener los datos del servicio web”. `RfefClient`
ya no aborta en ese caso: si no hay calendario, usa la jornada actual de la
página inicial para que una instalación limpia no se quede sin el partido. Solo
lanza error si la página tampoco trae el partido de la fecha pedida.

**Contrato (03/12/2026):** el test diario de RFEF llama a `RfefClient.fetch`
con un directorio temporal y la fecha del partido que muestra la página. Ya no
exige que coincidan a la vez el select de jornadas y el encabezado `Jornada N`;
falla solo si la app no puede servir ese partido. Cubre los estados parciales
del 26/11 (sin select) y del 3/12 (sin encabezado).

## 6. Fallback de fútbol si 365Scores falla 🔜 M

`MatchRepository` reutiliza caché, pero no hay una segunda fuente para los
equipos de 365Scores que sigue el usuario. RFEF y Celta solo cubren a As Celtas.
Habría que elegir una fuente alternativa y normalizarla al modelo `Match`.

## 7. Diagnóstico persistente y aviso de fuente caída ✅ M

**Implementado:** `Diagnostics` mantiene el estado vivo (partidos, tiempo y
salud por fuente) y `DiagnosticsStore` lo persiste con debounce en
`no_backup/diagnostics.json`, con PSS y motivos de salida.

- Caída de fuente: 3 fallos consecutivos y ≥15 min desde el último OK.
- `EMPTY` cuenta como éxito; `fromCache` cuenta como fallo.
- Footer con `⚠` persistido, subtítulo que distingue offline de fallo de
  fuentes, y líneas nuevas en Ajustes: guardado, memoria, última salida y
  fuentes caídas.
- `ApplicationExitInfo` en API 30+; en versiones anteriores la causa puede
  quedar como “desconocida”.
- Sin backup: el diagnóstico es local al dispositivo y no se restaura.

## 8. Soak test de 72 h ✅ M

**Hecho el 27/11/2026 sobre 1.3.1.** 72 h completas, 4320 muestras: 0 crashes,
0 ANRs, proceso vivo y `MainActivity` en primer plano el 100 %, sin cambios de
PID ni de versión. PSS 47,8 → 60,7 MB (+12,6 MB, +27 %), con subidas escalonadas
y mesetas; el criterio automático da PASS por el margen absoluto (<50 MB), pero
la deriva relativa queda para revisar en la próxima release. Detalle en
[`SOAK-1.3.1-72H.md`](SOAK-1.3.1-72H.md).

## 9. Device owner para actualización silenciosa 💡

Solo si se quiere evitar la confirmación final del instalador de Android.
Implica provisionar el dispositivo como *device owner*; no es necesario para el
uso actual.

## 10. Reporte de errores desde la app ✅ M (v1)

**Implementado v1:** Ajustes → **Reportar** muestra una vista previa con versión,
Android/dispositivo, fecha y las líneas de diagnóstico, y permite **compartirla
con el share sheet** o **copiarla**. No incluye IP, coordenadas, ciudades,
equipos ni cuerpos HTTP. No hay envío automático ni issue prerrellenada; eso
queda como v2 opcional.

**Objetivo original:** que los fallos de fuentes, tiempo o crashes lleguen al
desarrollador con contexto útil, sin analítica ni cuentas.

**Lo estándar:** separar registro estructurado, captura de crashes/ANRs y
transporte del informe. Una app normal no puede leer `logcat` completo
(`READ_LOGS` es permiso de sistema); guarda sus propios eventos. Los crashes y
ANRs se leen con `Thread.setDefaultUncaughtExceptionHandler` y
`ApplicationExitInfo` (API 30+).

**Opciones de transporte:**

| Opción | Llega | Cuenta | Backend | Privacidad |
|---|---|---|---|---|
| Share sheet / email | El usuario envía el informe | No | No | Alta |
| GitHub Issue prerrellenada | Notificación de la issue | **Sí, login** | No | Pública |
| Google Forms / Formspree | Email o panel | No | Servicio externo | Media |
| Proxy serverless (Cloudflare Worker) | Email o issue automática | No | Sí, token en el servidor | Configurable |
| Sentry / Crashlytics / ACRA | Panel automático | No | SDK externo | Media |

- **GitHub no permite issues como invitado:** hace falta cuenta y sesión, incluso
  en repos públicos. La URL `issues/new` redirige al login; el cuerpo va en la
  URL (~8 KB) y la issue es pública.
- **Nunca poner un token de GitHub/email en el APK.** Para reportes automáticos,
  un Worker/serverless guarda el token y reenvía a email o crea la issue.
- **Qué incluir:** versión, Android/modelo, timestamps, fuente, estado, error
  truncado, latencia, fallos consecutivos, último OK, PSS y motivo de salida.
  **Qué no:** IP, coordenadas, nombres de ciudades, cuerpos HTTP completos,
  tokens ni trazas.
- **Frecuencia:** solo transiciones (caída/recuperación, fallo de tiempo, crash)
  o informe manual; nada de un POST por refresco. Rate limit y deduplicación.
- **Hecho en v1:** vista previa en Ajustes → Reportar, share sheet del sistema y
  copia al portapapeles, con el diagnóstico ya persistido. Sin issue
  prerrellenada ni envío automático.
- **Pendiente v2:** log de eventos, issue prerrellenada y endpoint serverless
  para reportes automáticos con rate limit y deduplicación.

**Base:** el diagnóstico persistente de 7 y el reporte v1 ya están implementados;
faltaría el log de eventos y el transporte automático para v2.

## Descartado por ahora

- Launcher o modo kiosco: la app se abre a mano sobre Home 2.0.
- Autoarranque tras reinicio o corte de luz.
- Cuentas, backend y analítica.
- AndroidX y dependencias externas: se mantiene el APK pequeño y el build
  reproducible.
