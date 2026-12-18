package com.itriguero.homeclock;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.junit.Assume.assumeTrue;

/**
 * Contrato diario contra las fuentes reales.
 *
 * No se ejecuta en el CI normal: cada test empieza con una assumption sobre
 * HOMECLOCK_CONTRACT. El workflow contract.yml la activa a diario para
 * detectar cambios de API o de HTML antes de que rompan la app.
 *
 * Cubierto aquí:
 * - 365Scores, por el camino real de Scores365Source/MatchesClient.
 * - 365Scores, búsqueda de equipos y lookup por ID con TeamSearchClient.
 * - Open-Meteo geocoding, por CitySearchClient.search.
 * - RFEF, por el camino real de RfefClient.fetch (calendario, endpoint
 *   por jornada y fallback de la página inicial).
 * - Celta, solo parseMatch (parser estático, sin Android).
 *
 * Fuera del contrato:
 * - RfefClient.fetch/CeltaClient.fetch necesitan Context (filesDir) y no
 *   aportan nada al parser que ya se valida aquí.
 */
public class SourceContractTest {

    private static final int TIMEOUT_MS = 15_000;
    private static final String CELTA_AJAX_URL =
            "https://rccelta.es/wp/wp-admin/admin-ajax.php";
    // Misma UA que RfefClient/CeltaClient: el contrato reproduce la petición real.
    private static final String SOURCE_UA =
            "Mozilla/5.0 (Linux; Android 15) HomeClock/1.0";

    /** Los tests solo corren cuando el workflow diario activa el contrato. */
    private static void requireContract() {
        String flag = System.getenv("HOMECLOCK_CONTRACT");
        if (flag == null) flag = System.getProperty("homeclock.contract");
        assumeTrue("1".equals(flag));
    }

    @Test
    public void scores365ServesCoherentMatchesNearToday() throws Exception {
        requireContract();

        LocalDate today = LocalDate.now();
        List<LocalDate> dates = Arrays.asList(
                today.minusDays(3), today.minusDays(2), today.minusDays(1),
                today,
                today.plusDays(1), today.plusDays(2), today.plusDays(3));

        int daysWithMatches = 0;
        int knownStatuses = 0;
        List<String> emptyDays = new ArrayList<>();
        List<String> errors = new ArrayList<>();

        for (LocalDate date : dates) {
            SourceResult<List<Match>> result = new Scores365Source().fetch(date);

            // Un reintento: el API público devuelve 429/5xx puntuales.
            if (isFailure(result)) {
                Thread.sleep(2_000L);
                result = new Scores365Source().fetch(date);
            }

            assertNotNull("365Scores no devolvió resultado para " + date, result);
            if (!result.isOk()) {
                errors.add(date + " -> " + result.state
                        + (result.error == null ? "" : " (" + result.error + ")"));
                continue;
            }
            if (result.state == SourceState.EMPTY) {
                emptyDays.add(date.toString());
                continue;
            }

            assertNotNull("365Scores devolvió OK sin lista para " + date, result.data);
            assertFalse("365Scores devolvió OK con lista vacía para " + date,
                    result.data.isEmpty());

            daysWithMatches++;
            for (Match match : result.data) {
                assertCoherent365Match(date, match);
                if (match.status != MatchStatus.UNKNOWN) knownStatuses++;
            }
        }

        if (!errors.isEmpty()) {
            fail("365Scores falló en " + errors.size() + " fecha(s): " + errors);
        }
        assertTrue("365Scores no devolvió partidos en ninguna fecha de " + dates
                        + ". ¿API caída o parser roto? Fechas vacías: " + emptyDays,
                daysWithMatches > 0);
        assertTrue("365Scores devolvió partidos pero ningún estado reconocible; "
                + "revisa MatchStatusMapper y statusGroup/statusText",
                knownStatuses > 0);
    }

    private static boolean isFailure(SourceResult<?> result) {
        return result != null && result.state != SourceState.OK
                && result.state != SourceState.EMPTY;
    }

    private static void assertCoherent365Match(LocalDate date, Match match) {
        assertNotNull("Partido sin estado para " + date, match.status);
        assertEquals("sourceId inesperado en el partido " + match.id,
                Scores365Source.ID, match.sourceId);

        assertNotNull("homeName nulo en el partido " + match.id, match.homeName);
        assertNotNull("awayName nulo en el partido " + match.id, match.awayName);
        assertFalse("homeName vacío en el partido " + match.id,
                match.homeName.trim().isEmpty());
        assertFalse("awayName vacío en el partido " + match.id,
                match.awayName.trim().isEmpty());

        assertNotNull("trackedName nulo en el partido " + match.id, match.trackedName);
        assertTrue("trackedName no coincide con ningún equipo en el partido " + match.id,
                match.trackedName.equals(match.homeName)
                        || match.trackedName.equals(match.awayName));

        assertTrue("startMillis inválido en el partido " + match.id,
                match.startMillis > 0);
        long dayStart = date.atStartOfDay(ZoneId.systemDefault())
                .toInstant().toEpochMilli();
        long sixHours = 6L * 60 * 60 * 1000;
        long thirtyHours = 30L * 60 * 60 * 1000;
        assertTrue("startMillis fuera de la fecha " + date + " para el partido "
                        + match.id,
                match.startMillis >= dayStart - sixHours
                        && match.startMillis <= dayStart + thirtyHours);

        // Un partido en juego o terminado no puede empezar en el futuro lejano.
        if (match.isInPlay() || match.isFinished()) {
            assertTrue("Partido " + match.status + " con inicio futuro: " + match.id,
                    match.startMillis <= System.currentTimeMillis() + sixHours);
        }
    }

    @Test
    public void openMeteoGeocodingFindsTresCantosWithValidCoordinates() throws Exception {
        requireContract();

        List<CitySearchClient.Result> results = CitySearchClient.search("Tres Cantos");

        assertNotNull("Open-Meteo no devolvió lista para Tres Cantos", results);
        assertFalse("Open-Meteo no devolvió resultados para Tres Cantos",
                results.isEmpty());

        CitySearchClient.Result tresCantos = null;
        for (CitySearchClient.Result result : results) {
            assertTrue("Latitud inválida para " + result.name + ": " + result.lat,
                    result.lat >= -90.0 && result.lat <= 90.0);
            assertTrue("Longitud inválida para " + result.name + ": " + result.lon,
                    result.lon >= -180.0 && result.lon <= 180.0);
            if (tresCantos == null
                    && result.name.toLowerCase(Locale.ROOT).contains("tres cantos")) {
                tresCantos = result;
            }
        }

        assertNotNull("Open-Meteo no devolvió ningún resultado llamado Tres Cantos: "
                + describe(results), tresCantos);
    }

    private static String describe(List<CitySearchClient.Result> results) {
        StringBuilder sb = new StringBuilder();
        for (CitySearchClient.Result result : results) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(result.name).append(" (").append(result.lat)
                    .append(", ").append(result.lon).append(')');
        }
        return sb.toString();
    }

    @Test
    public void scores365GameDetailServesEventsAndLineups() throws Exception {
        requireContract();

        Match finished = null;
        LocalDate today = LocalDate.now();
        for (int i = 0; i <= 7 && finished == null; i++) {
            SourceResult<List<Match>> result =
                    new Scores365Source().fetch(today.minusDays(i));
            if (result.state != SourceState.OK || result.data == null) continue;
            for (Match candidate : result.data) {
                if (candidate != null && candidate.id > 0
                        && candidate.isFinished()
                        && "Fútbol".equals(candidate.sport)) {
                    finished = candidate;
                    break;
                }
            }
        }
        assumeTrue("No hay partido de fútbol finalizado en 365Scores", finished != null);

        SourceResult<MatchDetail> result = MatchDetailClient.fetch(finished, true);
        assertEquals(SourceState.OK, result.state);
        MatchDetail detail = result.data;
        assertNotNull("El detalle no puede ser nulo", detail);
        assertFalse("El detalle no trae eventos", detail.events.isEmpty());
        assertNotNull("El detalle no trae alineaciones local", detail.homeLineup);
        assertNotNull("El detalle no trae alineaciones visitante", detail.awayLineup);
        assertTrue("El detalle no trae estadio ni árbitro",
                detail.venue != null || !detail.officials.isEmpty());
        if (detail.hasStats) {
            assertFalse("El detalle dice tener stats pero no hay categorías",
                    detail.statCategories.isEmpty());
        }
    }

    @Test
    public void rfefFetchStillServesCurrentJourney() throws Exception {
        requireContract();

        String html = httpGet(RfefClient.resultsUrl(LocalDate.now(ZoneId.of("Europe/Madrid"))));
        assertNotNull("RFEF devolvió una respuesta nula", html);
        assertFalse("RFEF devolvió una página vacía", html.trim().isEmpty());

        // Caída de la RFEF: responde 200 con su página de error del servicio
        // web. No es un cambio de estructura, así que ese día se salta; el
        // fallo rojo queda reservado para cuando cambie el HTML.
        assumeTrue("La RFEF está caída (página de error del servicio web)",
                !html.contains("Error al obtener los datos del servicio web"));

        JSONArray pageMatches = RfefClient.parseMatches(html);
        assertTrue("La página inicial de RFEF no contiene ningún partido de As Celtas",
                pageMatches.length() > 0);
        LocalDate date = LocalDate.parse(pageMatches.getJSONObject(0).getString("date"));

        File dir = new File(System.getProperty("java.io.tmpdir"),
                "homeclock-rfef-contract-" + System.nanoTime());
        assertTrue("No se pudo crear el directorio temporal", dir.mkdirs());
        try {
            RfefClient.FetchResult result = RfefClient.fetch(dir, date,
                    new RfefClient.Transport() {
                        @Override
                        public String get(String url) throws Exception {
                            return httpGet(url);
                        }

                        @Override
                        public String post(String url, String body) throws Exception {
                            return postForm(url, body);
                        }
                    });

            assertFalse("RFEF sirvió el partido desde caché", result.fromCache);
            assertFalse("RFEF no devolvió el partido de la jornada actual",
                    result.matches.isEmpty());
            Match match = result.matches.get(0);
            assertEquals("As Celtas", match.trackedName);
            assertEquals("La fecha del partido no coincide con la de la página",
                    date, Instant.ofEpochMilli(match.startMillis)
                            .atZone(ZoneId.of("Europe/Madrid")).toLocalDate());
        } finally {
            //noinspection ResultOfMethodCallIgnored
            new File(dir, "rfef_cache.json").delete();
            //noinspection ResultOfMethodCallIgnored
            new File(dir, "rfef_cache.json.tmp").delete();
            //noinspection ResultOfMethodCallIgnored
            dir.delete();
        }
    }

    @Test
    public void celtaMatchParserHandlesLiveCalendar() throws Exception {
        requireContract();

        LocalDate today = LocalDate.now();
        List<String> seasons = Arrays.asList(
                SeasonResolver.forDate(today),
                SeasonResolver.forDate(today.minusYears(1)));

        List<JSONObject> celtaMatches = new ArrayList<>();
        boolean sawCalendar = false;
        String lastResponse = "";

        for (String season : seasons) {
            JSONObject root = new JSONObject(postForm(
                    CELTA_AJAX_URL, celtaCompetitionBody(season)));
            JSONObject calendar = root.optJSONObject("match_calendar");
            if (calendar != null) {
                sawCalendar = true;
                collectCeltaMatches(calendar, celtaMatches);
            } else {
                lastResponse = root.toString();
            }
        }

        assertTrue("Celta ya no devuelve match_calendar en la competición. Respuesta: "
                + truncate(lastResponse), sawCalendar);

        if (celtaMatches.isEmpty()) {
            // Sin partidos de Copa en las temporadas consultadas, se prueba el
            // calendario completo (liga + copa) antes de rendirse.
            JSONObject root = new JSONObject(postForm(CELTA_AJAX_URL,
                    "action=" + encode("get_full_season_matches")
                            + "&team_id=138738"
                            + "&year=" + encode(SeasonResolver.forDate(today))));
            JSONObject calendar = root.optJSONObject("match_calendar");
            if (calendar != null) {
                collectCeltaMatches(calendar, celtaMatches);
            }
        }

        assumeTrue("Celta no publica partidos de As Celtas en las temporadas "
                        + seasons + "; no hay datos reales con los que validar parseMatch",
                !celtaMatches.isEmpty());

        for (JSONObject raw : celtaMatches) {
            JSONObject parsed = CeltaClient.parseMatch(raw);
            assertNotNull("CeltaClient.parseMatch devolvió null para un partido real "
                    + "de As Celtas: " + truncate(raw.toString()), parsed);

            assertTrue("Fecha inválida en Celta: " + parsed.optString("date"),
                    parsed.optString("date").matches("\\d{4}-\\d{2}-\\d{2}"));
            assertTrue("start inválido en Celta: " + parsed.optLong("start"),
                    parsed.optLong("start") > 0);
            assertFalse("Equipo local vacío en Celta",
                    parsed.optString("home").trim().isEmpty());
            assertFalse("Equipo visitante vacío en Celta",
                    parsed.optString("away").trim().isEmpty());
            assertTrue("El partido de Celta no incluye a As Celtas",
                    containsCelta(parsed.optString("home"))
                            || containsCelta(parsed.optString("away")));
        }
    }

    @Test
    public void scores365TeamSearchFindsRealMadridFootballAndBasketball() throws Exception {
        requireContract();

        List<TrackedTeam> results = searchTeamsWithRetry("Real Madrid", 131L, 204L);
        assertNotNull("365Scores no devolvió resultados para Real Madrid", results);
        assertFalse("365Scores devolvió una búsqueda vacía para Real Madrid",
                results.isEmpty());
        assertTrue("La búsqueda debe respetar el límite de 12 resultados",
                results.size() <= 12);

        TrackedTeam football = findTeam(results, 131L);
        TrackedTeam basketball = findTeam(results, 204L);
        assertNotNull("365Scores ya no devuelve el Real Madrid de fútbol (131). "
                + "Resultados: " + describeTeams(results), football);
        assertNotNull("365Scores ya no devuelve el Real Madrid de baloncesto (204). "
                + "Resultados: " + describeTeams(results), basketball);
        assertEquals("Deporte inesperado para el 131",
                TrackedTeam.SPORT_FOOTBALL, football.sportId);
        assertEquals("Deporte inesperado para el 204",
                TrackedTeam.SPORT_BASKETBALL, basketball.sportId);
        assertFalse("El nombre del 131 está vacío", football.name.trim().isEmpty());
        assertFalse("El nombre del 204 está vacío", basketball.name.trim().isEmpty());
    }

    @Test
    public void scores365TeamSearchFindsRayoVallecano() throws Exception {
        requireContract();

        List<TrackedTeam> results = searchTeamsWithRetry("Rayo Vallecano", 174L);
        assertNotNull("365Scores no devolvió resultados para Rayo Vallecano", results);
        assertNotNull("365Scores ya no devuelve el Rayo Vallecano (174). "
                + "Resultados: " + describeTeams(results),
                findTeam(results, 174L));
    }

    @Test
    public void scores365TeamSearchDoesNotFakeAsCeltas() throws Exception {
        requireContract();

        List<TrackedTeam> results = searchTeamsWithRetry("As Celtas");
        assertNotNull("365Scores no devolvió resultados para As Celtas", results);
        for (TrackedTeam team : results) {
            assertFalse("365Scores ya incluye un equipo llamado As Celtas ("
                            + team.competitorId + "); revisa la entrada curada "
                            + "de TeamSearchClient",
                    "as celtas".equals(team.name.trim().toLowerCase(Locale.ROOT)));
        }

        List<TrackedTeam> curated = TeamSearchClient.curated("As Celtas");
        assertEquals("La entrada curada de As Celtas debe ser única",
                1, curated.size());
        assertEquals(TrackedTeam.PROVIDER_AS_CELTAS, curated.get(0).provider);
        assertEquals(TrackedTeam.AS_CELTAS_ID, curated.get(0).competitorId);
    }

    @Test
    public void scores365CompetitorLookupFindsBasketballRealMadrid() throws Exception {
        requireContract();

        TrackedTeam team = fetchTeamWithRetry(204L);
        assertNotNull("365Scores no devolvió el competidor 204", team);
        assertEquals("Real Madrid", team.name);
        assertEquals(TrackedTeam.SPORT_BASKETBALL, team.sportId);
    }

    private static List<TrackedTeam> searchTeamsWithRetry(String query,
                                                          long... requiredIds)
            throws Exception {
        List<TrackedTeam> results = searchTeamsOnce(query);
        if (!hasAllTeams(results, requiredIds)) {
            // 365Scores a veces sirve una respuesta parcial: un reintento evita
            // confundirlo con un cambio de API.
            Thread.sleep(2_000L);
            results = searchTeamsOnce(query);
        }
        return results;
    }

    private static List<TrackedTeam> searchTeamsOnce(String query) throws Exception {
        try {
            return TeamSearchClient.search(query);
        } catch (TeamSearchClient.TeamSearchException e) {
            if (!isRetryableTeamSearch(e)) throw e;
            Thread.sleep(2_000L);
            return TeamSearchClient.search(query);
        }
    }

    private static boolean hasAllTeams(List<TrackedTeam> teams, long... ids) {
        for (long id : ids) {
            if (findTeam(teams, id) == null) return false;
        }
        return true;
    }

    private static String describeTeams(List<TrackedTeam> teams) {
        if (teams == null) return "null";
        StringBuilder sb = new StringBuilder("[");
        for (TrackedTeam team : teams) {
            if (sb.length() > 1) sb.append(", ");
            sb.append(team.competitorId).append(' ').append(team.name)
                    .append(" (deporte ").append(team.sportId).append(')');
        }
        return sb.append(']').toString();
    }

    private static TrackedTeam fetchTeamWithRetry(long id) throws Exception {
        try {
            return TeamSearchClient.fetchById(id);
        } catch (TeamSearchClient.TeamSearchException e) {
            if (!isRetryableTeamSearch(e)) throw e;
            Thread.sleep(2_000L);
            return TeamSearchClient.fetchById(id);
        }
    }

    private static boolean isRetryableTeamSearch(
            TeamSearchClient.TeamSearchException e) {
        if (e.kind == TeamSearchClient.TeamSearchException.Kind.OFFLINE
                || e.kind == TeamSearchClient.TeamSearchException.Kind.TIMEOUT) {
            return true;
        }
        return e.kind == TeamSearchClient.TeamSearchException.Kind.HTTP
                && e.httpStatus >= 500;
    }

    private static TrackedTeam findTeam(List<TrackedTeam> teams, long id) {
        if (teams == null) return null;
        for (TrackedTeam team : teams) {
            if (team.competitorId == id) return team;
        }
        return null;
    }

    private static String celtaCompetitionBody(String season) throws Exception {
        return "action=" + encode("get_competition_season_matches")
                + "&team_id=138738"
                + "&year=" + encode(season)
                + "&competition=" + encode("copa_de_la_reina");
    }

    private static void collectCeltaMatches(JSONObject calendar, List<JSONObject> out) {
        Iterator<String> keys = calendar.keys();
        while (keys.hasNext()) {
            JSONObject month = calendar.optJSONObject(keys.next());
            if (month == null) continue;

            JSONArray matches = month.optJSONArray("matches");
            if (matches == null) continue;

            for (int i = 0; i < matches.length(); i++) {
                JSONObject match = matches.optJSONObject(i);
                if (match == null) continue;

                JSONObject local = match.optJSONObject("local_team");
                JSONObject visitor = match.optJSONObject("visitor_team");
                if (local == null || visitor == null) continue;

                if (containsCelta(local.optString("name", ""))
                        || containsCelta(visitor.optString("name", ""))) {
                    out.add(match);
                }
            }
        }
    }

    private static boolean containsCelta(String name) {
        return name != null && name.toLowerCase(Locale.ROOT).contains("celta");
    }

    private static String httpGet(String url) throws Exception {
        try {
            return httpGetOnce(url);
        } catch (IOException e) {
            // Caída puntual de la fuente: un reintento evita un rojo falso.
            Thread.sleep(2_000L);
            return httpGetOnce(url);
        }
    }

    private static String httpGetOnce(String url) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(TIMEOUT_MS);
        conn.setReadTimeout(TIMEOUT_MS);
        conn.setRequestProperty("User-Agent", SOURCE_UA);
        conn.setRequestProperty("Accept-Language", "es-ES,es;q=0.9");
        try {
            int code = conn.getResponseCode();
            if (code != 200) throw new IOException("HTTP " + code + " en " + url);
            return read(conn);
        } finally {
            conn.disconnect();
        }
    }

    private static String postForm(String url, String body) throws Exception {
        try {
            return postFormOnce(url, body);
        } catch (IOException e) {
            Thread.sleep(2_000L);
            return postFormOnce(url, body);
        }
    }

    private static String postFormOnce(String url, String body) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(TIMEOUT_MS);
        conn.setReadTimeout(TIMEOUT_MS);
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setRequestProperty("User-Agent", SOURCE_UA);
        conn.setRequestProperty("Accept-Language", "es-ES,es;q=0.9");
        conn.setRequestProperty("Content-Type",
                "application/x-www-form-urlencoded; charset=UTF-8");
        conn.setRequestProperty("X-Requested-With", "XMLHttpRequest");
        try {
            try (OutputStream out = conn.getOutputStream()) {
                out.write(body.getBytes(StandardCharsets.UTF_8));
            }
            int code = conn.getResponseCode();
            if (code != 200) throw new IOException("HTTP " + code + " en " + url);
            return read(conn);
        } finally {
            conn.disconnect();
        }
    }

    private static String read(HttpURLConnection conn) throws Exception {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) sb.append(line).append('\n');
        }
        return sb.toString();
    }

    private static String encode(String value) throws Exception {
        return URLEncoder.encode(value, "UTF-8");
    }

    private static String truncate(String text) {
        if (text == null) return "";
        return text.length() <= 300 ? text : text.substring(0, 300) + "…";
    }
}
